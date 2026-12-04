//! JNI bridge: Kotlin <-> orien-net wallet library.
//!
//! Phase 2 proved the Rust wallet library runs inside the app. Phase 3a
//! added the real wallet surface (create/restore/unlock/balance/receive)
//! on the upstream `Wallet` state machine and `Client`, unmodified
//! (PROTOCOL.md §14.6). Phase 3b adds send / pending / resume / history /
//! show-phrase and restyles the app on the owner's "My PCoin" wallet.
//!
//! OWNER-ORDERED DESIGN CHANGE (29 Nov 2026, PROTOCOL.md §17): the app
//! has NO LOCK and NO PASSWORD. The owner was told plainly that this
//! means the wallet file holds its keys unsealed in app-private storage
//! and a lost phone means lost ORN, and chose it anyway for this test
//! wallet (the phase-3a password entry + Argon2id unseal delay felt
//! laggy to him). This supersedes §14.1 (seal-at-creation) and the
//! SECURITY-REVIEW-2 F3 unsealed-refusal FOR THIS APP'S OWN wallet file:
//! - create/restore write the wallet UNSEALED (upstream default format),
//!   directly at its final path in the app-private files dir — no temp
//!   file of ours is ever created, and the stale-temp sweep still runs
//!   at every entry point so nothing stray is left behind;
//! - the app opens its own unsealed file with no password;
//! - a wallet file sealed by the previous version (v0.2.0) is detected
//!   and migrated ONCE: the user types that password a single time, the
//!   bridge unseals (Argon2id floor still enforced on that one open),
//!   rewrites the file unsealed, and never asks again.
//! What did NOT change: `allowBackup=false`, wallet file only in
//! app-private storage, genesis pinned at compile time, balance honesty
//! (§14.5), the upstream state machine unmodified (§14.6), panic
//! containment + no-payload panic hook, `Zeroizing` for bridge-owned
//! secrets, and zero secret logging.
//!
//! Send design (§17): a deliberate mirror of the official CLI's
//! `submit`/`resume` flow over the same upstream calls — read the
//! account from the validators, drop a checkpoint-cancelled pending
//! order, settle an earlier one, refuse to sign while a different
//! payment is unfinished, sign ONCE through `Wallet::sign` (which
//! persists the signed order before returning: upstream
//! persist-before-sign is the one-time-key reuse protection), then
//! `Client::pay`. If `pay` fails, the payment is PENDING, not lost and
//! not re-signable: the wallet file keeps the signed order, the UI
//! surfaces it, and `resume` finishes that very order. Nothing in this
//! file reimplements WOTS signing or wallet state transitions.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use std::path::PathBuf;
use std::sync::Mutex;
use zeroize::Zeroizing;

/// Mainnet genesis, embedded at compile time from the phase-1 verified copy
/// (`genesis-mainnet.json` in the project root).
/// SHA-256 of the embedded bytes:
/// 6b49dd08d9e6a81600c80ed5d792c3ec2e9ba5eb7945d283f9ce9c9a63234b58
pub static GENESIS_MAINNET_JSON: &str = include_str!("../../genesis-mainnet.json");

/// The pinned genesis, parsed and validated exactly as
/// `orien_net::keys::load_genesis` does for the CLI's genesis file.
fn pinned_genesis() -> Result<orien_ledger::Genesis, String> {
    let genesis: orien_ledger::Genesis = serde_json::from_str(GENESIS_MAINNET_JSON)
        .map_err(|e| format!("embedded genesis does not parse: {e}"))?;
    genesis
        .validate()
        .map_err(|e| format!("embedded genesis is invalid: {e}"))?;
    Ok(genesis)
}

/// Install (once) a panic hook that swallows the payload: panic messages
/// must never reach logcat, because a message could carry sensitive
/// context. Panics are still contained by `catch_unwind` at every export.
fn install_panic_hook() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        std::panic::set_hook(Box::new(|_| {}));
    });
}

// ---------------------------------------------------------------------------
// Wallet core: plain Rust, no JNI types, unit-tested at the bottom of file.
// ---------------------------------------------------------------------------

/// Phase A+B (§18): direct SOL swaps — the escrow primitives, the
/// `orien-swap` driver surface, the kept-swap store and the board
/// client. Kept apart from `core` so the frozen payment path above
/// stays byte-for-byte the code v0.3.x shipped.
mod swaps;

/// Built-in Solana account (§30; unified with the Orien phrase
/// in §39, v0.9.4): the desktop-derived key, transaction
/// building — its own module like the swaps, so the frozen
/// payment path stays untouched.
mod solana;

/// Mini apps, app-payment receipts and the signed exchange list
/// (§43, v0.9.8): the desktop wallet's apps/wallet board.rs +
/// miniapps.rs surface, in the bridge like the swap board — the
/// Market calls, the sign-in proofs (making them for apps and
/// receipts, checking them for app versions and the exchange
/// list). No mining anywhere in this module either.
mod apps;

mod core {
    use super::pinned_genesis;
    use orien_ledger::{AccountId, Genesis, Kind, Signature, SignedOrder, Signer};
    use orien_net::client::{AccountStatus, Client, Done, Head, TransferError, Unfinished};
    use orien_net::keys::{OpenError, Wallet};
    use std::path::{Path, PathBuf};
    use std::time::Duration;
    use zeroize::Zeroizing;

    /// The wallet file's name inside the app's internal files dir.
    pub const WALLET_FILE_NAME: &str = "wallet";

    /// Argon2id floor enforced on the ONE password open that remains:
    /// migrating a v0.2.0 sealed wallet (§14.2 values).
    pub const MIN_ARGON_MEMORY_KIB: u64 = 64 * 1024;
    pub const MIN_ARGON_PASSES: u64 = 3;

    /// How long `Client::pay` waits out an epoch closing — the CLI's
    /// patience in its `finish`.
    const PAY_PATIENCE: Duration = Duration::from_secs(90);

    pub fn wallet_path(dir: &Path) -> PathBuf {
        dir.join(WALLET_FILE_NAME)
    }

    /// SECURITY-REVIEW-2 F2, kept: a create/restore whose process dies
    /// mid-write can leave a `.{name}.tmp-*` file behind (phase 3a built
    /// wallets that way; 3b writes directly at the final path, but the
    /// sweep still runs at every wallet entry point so no stray copy of
    /// key material can persist). Best effort: a temp that cannot be
    /// removed must not wedge the wallet.
    pub fn sweep_stale_temps(dir: &Path) {
        let prefix = format!(".{WALLET_FILE_NAME}.tmp-");
        let Ok(entries) = std::fs::read_dir(dir) else {
            return;
        };
        for entry in entries.flatten() {
            if entry.file_name().to_string_lossy().starts_with(&prefix) {
                let _ = std::fs::remove_file(entry.path());
            }
        }
    }

    pub fn has_wallet(dir: &Path) -> bool {
        sweep_stale_temps(dir);
        wallet_path(dir).is_file()
    }

    fn read_wallet_json(path: &Path) -> Result<serde_json::Value, String> {
        let text = std::fs::read_to_string(path)
            .map_err(|e| format!("cannot read wallet file: {e}"))?;
        serde_json::from_str(&text).map_err(|e| format!("wallet file is damaged: {e}"))
    }

    /// Whether the stored wallet file is sealed with a password — true
    /// only for a wallet written by v0.2.0 (or the CLI with a password).
    /// A damaged or missing file reads as unsealed here; the open paths
    /// produce the real error.
    pub fn wallet_is_sealed(dir: &Path) -> bool {
        sweep_stale_temps(dir);
        let path = wallet_path(dir);
        if !path.is_file() {
            return false;
        }
        read_wallet_json(&path)
            .map(|value| value.get("sealed").map(|s| !s.is_null()).unwrap_or(false))
            .unwrap_or(false)
    }

    /// The wallet's address (and nothing secret), readable without
    /// opening the wallet: the file stores it or derives it.
    pub fn peek_address(dir: &Path) -> Result<String, String> {
        sweep_stale_temps(dir);
        let path = wallet_path(dir);
        if !path.is_file() {
            return Err("no wallet on this device".to_string());
        }
        let (address, _seq) = Wallet::peek(&path).map_err(|e| format!("cannot read wallet: {e}"))?;
        Ok(address.to_string())
    }

    // -- creation / loading (owner-ordered no-lock design, §17) --------

    /// Build a brand-new UNSEALED wallet for `master` at `dir`, written
    /// directly at its final path by upstream `Wallet::from_master`
    /// (which refuses to overwrite). No temp file, no password — the
    /// owner-ordered design (§17). The fee rule from the pinned genesis
    /// is accepted so later orders carry the network's fee.
    fn build_new_wallet(dir: &Path, master: &[u8; 32]) -> Result<Wallet, String> {
        let final_path = wallet_path(dir);
        if final_path.exists() {
            return Err("a wallet already exists on this device".to_string());
        }
        let mut wallet = Wallet::from_master(&final_path, *master, 1)
            .map_err(|e| format!("could not create wallet: {e}"))?;
        wallet.accept_fee(pinned_genesis()?.fee);
        Ok(wallet)
    }

    /// Create a fresh wallet: new random master, unsealed. Returns the
    /// live wallet and its recovery phrase — the phrase is returned
    /// exactly once, for the write-it-down screen.
    pub fn create_wallet(dir: &Path) -> Result<(Wallet, Zeroizing<String>), String> {
        sweep_stale_temps(dir);
        let master = Zeroizing::new(orien_net::keys::random_seed());
        let wallet = build_new_wallet(dir, &master)?;
        let words = wallet
            .phrase()
            .ok_or_else(|| "created wallet has no recovery phrase".to_string())?;
        Ok((wallet, Zeroizing::new(words.join(" "))))
    }

    /// Restore a wallet from its 24-word phrase (checksum-validated by
    /// upstream `phrase::from_words`), unsealed, same as above. The
    /// phrase itself is never returned.
    pub fn restore_wallet(dir: &Path, phrase: &str) -> Result<Wallet, String> {
        sweep_stale_temps(dir);
        let master = Zeroizing::new(
            orien_net::phrase::from_words(phrase).map_err(|e| format!("invalid phrase: {e}"))?,
        );
        build_new_wallet(dir, &master)
    }

    /// Load the app's wallet with NO password — the normal open path of
    /// the no-lock design (§17). A sealed file (v0.2.0) is refused with
    /// a stable message so the UI can route to the one-time migration.
    pub fn load_wallet(dir: &Path) -> Result<Wallet, String> {
        sweep_stale_temps(dir);
        let path = wallet_path(dir);
        if !path.is_file() {
            return Err("no wallet on this device".to_string());
        }
        let mut wallet = Wallet::load(&path).map_err(|e| {
            if let Some(open) = e.downcast_ref::<OpenError>() {
                return match open {
                    OpenError::NeedsPassword => "wallet is sealed".to_string(),
                    OpenError::WrongPassword => "wrong password".to_string(),
                };
            }
            format!("could not open wallet: {e}")
        })?;
        wallet.accept_fee(pinned_genesis()?.fee);
        Ok(wallet)
    }

    /// §14.2, retained for the migration open only: refuse a sealed
    /// file whose stored Argon2id parameters are below the upstream
    /// floor, before any unsealing is attempted.
    pub fn enforce_kdf_floor(path: &Path) -> Result<(), String> {
        let value = read_wallet_json(path)?;
        let Some(sealed) = value.get("sealed") else {
            return Err("wallet file is not sealed; refusing to open it".to_string());
        };
        let memory = sealed.get("memory").and_then(|v| v.as_u64());
        let passes = sealed.get("passes").and_then(|v| v.as_u64());
        match (memory, passes) {
            (Some(m), Some(p)) if m >= MIN_ARGON_MEMORY_KIB && p >= MIN_ARGON_PASSES => Ok(()),
            (Some(_), Some(_)) => Err(
                "this wallet file's password protection is weaker than the minimum this app accepts; refusing to open it"
                    .to_string(),
            ),
            _ => Err("wallet file is damaged: its seal is missing parameters".to_string()),
        }
    }

    /// Open a sealed wallet file with its password (KDF floor first,
    /// stable error messages). Used ONLY by the one-time migration.
    fn open_wallet_sealed(path: &Path, password: &str) -> Result<Wallet, String> {
        enforce_kdf_floor(path)?;
        Wallet::open(path, Some(password)).map_err(|e| {
            if let Some(open) = e.downcast_ref::<OpenError>() {
                return match open {
                    OpenError::WrongPassword => "wrong password".to_string(),
                    OpenError::NeedsPassword => "this wallet needs a password".to_string(),
                };
            }
            format!("could not open wallet: {e}")
        })
    }

    /// One-time migration of a v0.2.0 sealed wallet (§17): open with the
    /// password (once), remove the password — upstream `set_password`
    /// re-saves the file in the unsealed format — then verify on disk
    /// that the seal is really gone. A wrong password changes nothing.
    pub fn migrate_wallet(dir: &Path, password: &str) -> Result<Wallet, String> {
        sweep_stale_temps(dir);
        let path = wallet_path(dir);
        if !path.is_file() {
            return Err("no wallet on this device".to_string());
        }
        let mut wallet = open_wallet_sealed(&path, password)?;
        wallet
            .set_password(None)
            .map_err(|e| format!("could not rewrite wallet without a password: {e}"))?;
        let value = read_wallet_json(&path)?;
        if value.get("sealed").map(|s| !s.is_null()).unwrap_or(false) {
            return Err("migration did not remove the seal; wallet left unchanged".to_string());
        }
        wallet.accept_fee(pinned_genesis()?.fee);
        Ok(wallet)
    }

    /// Delete the wallet file (the migration screen's confirmed
    /// start-fresh path, and Settings). Sweeps temps too. Returns
    /// whether a wallet file was removed.
    pub fn delete_wallet(dir: &Path) -> bool {
        sweep_stale_temps(dir);
        std::fs::remove_file(wallet_path(dir)).is_ok()
    }

    /// The loaded wallet's recovery phrase, for the Settings screen.
    /// No re-auth: the owner removed the lock entirely (§17). The
    /// phrase crosses JNI only here and at creation, both deliberate,
    /// both behind FLAG_SECURE screens that never copy it anywhere.
    pub fn show_phrase(wallet: &Wallet) -> Result<Zeroizing<String>, String> {
        let words = wallet
            .phrase()
            .ok_or_else(|| "this wallet has no recovery phrase".to_string())?;
        Ok(Zeroizing::new(words.join(" ")))
    }

    /// One wallet's recovery phrase, read from ITS OWN directory
    /// (§22): the Settings → Wallets list shows each wallet's
    /// phrase, not just the active one's. The wallet file is
    /// loaded read-only for this — the live wallet in the bridge
    /// state is never touched, nothing is switched.
    pub fn phrase_for_dir(dir: &Path) -> Result<Zeroizing<String>, String> {
        let wallet = load_wallet(dir)?;
        show_phrase(&wallet)
    }

    /// What the home screen shows about the account itself.
    pub struct AccountSummary {
        pub address: String,
        pub account: u32,
        pub next_seq: u64,
    }

    pub fn summarize(wallet: &Wallet) -> AccountSummary {
        AccountSummary {
            address: wallet.address().to_string(),
            account: wallet.account_number().unwrap_or(1),
            next_seq: wallet.next_seq(),
        }
    }

    // -- amounts, addresses, fees ---------------------------------------

    /// Parse a recipient address: exactly an `AccountId` (64 hex
    /// characters), surrounding whitespace trimmed.
    pub fn parse_address(text: &str) -> Result<AccountId, String> {
        text.trim()
            .parse::<AccountId>()
            .map_err(|_| "that is not an Orien address (64 hex characters)".to_string())
    }

    /// Parse an amount that crossed JNI as a decimal string of
    /// billionths: digits only, must fit a u64.
    pub fn parse_amount_units(text: &str) -> Result<u64, String> {
        let text = text.trim();
        if text.is_empty() || !text.bytes().all(|b| b.is_ascii_digit()) {
            return Err("amount is not a whole number of billionths".to_string());
        }
        text.parse::<u64>().map_err(|_| "amount is too large".to_string())
    }

    /// The network's fee for a payment of `amount` units, from the
    /// genesis fee rule — exactly what a signed order will accept
    /// (`Fees::on`, Kind::Payment): 0.1% of the amount, at least
    /// 0.000001 ORN, at most 1 ORN on the pinned mainnet genesis.
    pub fn payment_fee(genesis: &Genesis, amount: u64) -> u64 {
        genesis.fee.on(&Kind::Payment, amount)
    }

    /// The largest payment whose amount + its own fee fits in
    /// `spendable` units — the MAX shortcut. The fee depends on the
    /// amount, so iterate to the fixed point (the fee schedule is a
    /// clamped percentage; a few passes always settle it).
    pub fn max_sendable(genesis: &Genesis, spendable: i128) -> u64 {
        if spendable <= 0 {
            return 0;
        }
        let cap = spendable.min(u64::MAX as i128) as u64;
        // Iterate a = cap − fee(a) to its fixed point. The fee is
        // non-decreasing in the amount, and in its percentage region it
        // grows a thousand times slower than the amount, so this
        // settles within a few passes; the bound is only a formality.
        let mut amount = cap;
        for _ in 0..100 {
            let next = cap.saturating_sub(payment_fee(genesis, amount));
            if next == amount {
                break;
            }
            amount = next;
        }
        // Belt and braces: never hand back an amount that does not fit.
        while amount > 0 && amount as u128 + payment_fee(genesis, amount) as u128 > cap as u128 {
            amount -= 1;
        }
        amount
    }

    // -- network: balance & history --------------------------------------

    /// Balance figures from the validators (§14.5).
    pub struct BalanceInfo {
        pub address: String,
        /// Checkpoint-proven balance, in billionths of ORN. This is the
        /// headline figure: it carries a Merkle proof against the latest
        /// checkpoint's state root.
        pub proven_units: i128,
        /// Quorum-agreed current balance (includes this epoch's movements
        /// that no checkpoint has settled yet), when enough validators
        /// agree; `None` while they don't.
        pub spendable_units: Option<i128>,
        /// The account's payment sequence in the proven/current view.
        pub seq: u64,
        /// The epoch the client has followed the network to.
        pub epoch: u64,
        /// How many validators the genesis committee has.
        pub validators: usize,
        /// How many validators answered this call.
        pub answered: usize,
    }

    // -- followed-client cache (§19) -----------------------------------
    //
    // A fresh `Client::new` knows only the genesis file, so every
    // read used to re-follow the whole chain — hundreds of hourly
    // checkpoints, each verified — before it could ask anything.
    // That, not the validators, was the refresh slowness Wiie felt
    // (PROTOCOL.md §19). Upstream's own CLI solves this exactly the
    // way done here (`Client::resume` + `Head::save`, cli main.rs):
    // remember how far the chain was followed — a `Head` is public,
    // checkpoint-verified data, no secrets — and let the next read
    // start there, so `follow()` only fetches the delta (usually
    // zero or one epoch). The head is cached in memory for the
    // process and, once any JNI call has named the app's files dir,
    // in `<dir>/client-head` across restarts. A missing, stale or
    // foreign-network head is ignored (`Head::load` validates the
    // network id) and the read falls back to a fresh client; a stale
    // head is still a verified prefix, so worst case a few
    // checkpoints are re-fetched. ONLY read paths use this: the send
    // and swap-order paths keep their fresh clients, untouched.

    /// The app's files dir, learned from any dir-taking JNI call.
    static HEAD_DIR: std::sync::Mutex<Option<PathBuf>> = std::sync::Mutex::new(None);
    /// The furthest head this process has followed to.
    static FOLLOWED_HEAD: std::sync::Mutex<Option<Head>> = std::sync::Mutex::new(None);
    /// Serialises the head file's load/save (the follow itself is
    /// not held under it; concurrent readers may both follow, and
    /// `Head::save` replaces the file atomically).
    static HEAD_IO: std::sync::Mutex<()> = std::sync::Mutex::new(());

    pub fn note_wallet_dir(dir: &Path) {
        let mut slot = HEAD_DIR.lock().unwrap_or_else(|p| p.into_inner());
        if slot.as_deref() != Some(dir) {
            *slot = Some(dir.to_path_buf());
        }
    }

    fn head_file() -> Option<PathBuf> {
        HEAD_DIR
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .as_ref()
            .map(|dir| dir.join("client-head"))
    }

    /// A client that starts from the remembered head and follows to
    /// the network's current epoch, remembering the new head. Used
    /// by every read path (balance, history, pending, payment state,
    /// the swap driver's reads); never by a path that signs.
    pub fn followed_client(genesis: &Genesis) -> Client {
        let saved = {
            let memory = FOLLOWED_HEAD
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone();
            match memory {
                Some(head) if head.network == genesis.id() => Some(head),
                _ => {
                    let _io = HEAD_IO.lock().unwrap_or_else(|p| p.into_inner());
                    head_file().and_then(|path| Head::load(&path, genesis))
                }
            }
        };
        let client = match saved {
            Some(head) => Client::resume(genesis, head),
            None => Client::new(genesis),
        };
        client.follow();
        let head = client.head();
        if head.epoch > 0 {
            *FOLLOWED_HEAD.lock().unwrap_or_else(|p| p.into_inner()) = Some(head.clone());
            if let Some(path) = head_file() {
                let _io = HEAD_IO.lock().unwrap_or_else(|p| p.into_inner());
                let _ = head.save(&path);
            }
        }
        client
    }

    pub fn fetch_balance(wallet: &Wallet) -> Result<BalanceInfo, String> {
        fetch_balance_on(wallet, &pinned_genesis()?)
    }

    /// Ask the validators about the wallet's account. Blocking TCP with
    /// upstream's 5-second per-request timeout; callers must keep it
    /// off the UI thread.
    pub fn fetch_balance_on(wallet: &Wallet, genesis: &Genesis) -> Result<BalanceInfo, String> {
        let client = followed_client(genesis);
        let address = wallet.address();
        let status = client.account(&address, wallet.next_seq());
        let proven_units = status.proven.as_ref().map(|a| a.balance).unwrap_or(0);
        let answered = status.views.iter().filter(|view| view.is_some()).count();
        Ok(BalanceInfo {
            address: address.to_string(),
            proven_units,
            spendable_units: status.spendable,
            seq: status.seq,
            epoch: client.epoch(),
            validators: client.validators(),
            answered,
        })
    }

    /// One history entry, mapped from upstream's `Received` record.
    pub struct HistoryEntry {
        pub epoch: u64,
        /// Checkpoint close time (seconds since 1970); `None` for the
        /// epoch under way, whose payments are final already.
        pub time: Option<u64>,
        /// received | sent | mined | fees | claimed | refunded | unstaked
        pub kind: &'static str,
        pub incoming: bool,
        pub amount_units: u64,
        pub counterparty: Option<String>,
        /// The order behind the entry: (sender address, payment number).
        pub order: Option<(String, u64)>,
    }

    pub struct HistoryInfo {
        pub epoch: u64,
        /// The first epoch the answering validators kept history for.
        pub since: u64,
        pub entries: Vec<HistoryEntry>,
    }

    pub fn fetch_history(wallet: &Wallet) -> Result<HistoryInfo, String> {
        fetch_history_on(wallet, &pinned_genesis()?)
    }

    /// The account's activity from one epoch on (§22): the
    /// incremental history read — epochs before `from` are not
    /// re-fetched; the caller merges with its cache.
    pub fn fetch_history_since(wallet: &Wallet, from: u64) -> Result<HistoryInfo, String> {
        fetch_history_on_from(wallet, &pinned_genesis()?, from)
    }

    /// The account's activity from the validators' own records (the
    /// CLI's `activity`): what came in and what it sent, oldest first.
    /// Display-only data — upstream is explicit that history is each
    /// validator's own record, not something validators agree on;
    /// balances never come from here (§14.5).
    pub fn fetch_history_on(wallet: &Wallet, genesis: &Genesis) -> Result<HistoryInfo, String> {
        fetch_history_on_from(wallet, genesis, 0)
    }

    pub fn fetch_history_on_from(
        wallet: &Wallet,
        genesis: &Genesis,
        from: u64,
    ) -> Result<HistoryInfo, String> {
        use orien_ledger::Income;
        let client = followed_client(genesis);
        let address = wallet.address();
        let mut entries = Vec::new();
        let mut since = 0u64;
        let mut next = Some(from);
        // Page by page, as far as the validators' records go (bounded:
        // each page carries up to MAX_ENTRIES entries in whole epochs).
        for _ in 0..100 {
            let Some(at) = next else { break };
            let Some(page) = client.activity(&address, at, orien_net::history::MAX_ENTRIES) else {
                return Err(
                    "no validator answered with this account's activity; try again shortly"
                        .to_string(),
                );
            };
            since = page.since;
            entries.extend(page.entries.iter().map(|entry| HistoryEntry {
                epoch: entry.epoch,
                time: entry.time,
                kind: match entry.income {
                    Income::Payment => "received",
                    Income::Sent => "sent",
                    Income::Mining => "mined",
                    Income::Fees => "fees",
                    Income::Claim => "claimed",
                    Income::Refund => "refunded",
                    Income::Unstaked => "unstaked",
                },
                incoming: entry.income.incoming(),
                amount_units: entry.amount,
                counterparty: entry.counterparty.map(|other| other.to_string()),
                order: entry.order.map(|(sender, number)| (sender.to_string(), number)),
            }));
            next = page.next.filter(|further| *further > at);
        }
        Ok(HistoryInfo { epoch: client.epoch(), since, entries })
    }

    // -- send / pending / resume -----------------------------------------
    //
    // A deliberate mirror of the official CLI's submit/resume flow
    // (crates/cli/src/main.rs), over the same upstream calls. The CLI's
    // helpers are replicated here because the CLI is a binary, not a
    // library; every state transition still happens inside upstream
    // `Wallet`/`Client` (§14.6).

    /// A signed payment that is not final yet.
    #[derive(Clone)]
    pub struct PendingOrder {
        pub seq: u64,
        pub to: String,
        pub amount_units: u64,
        pub fee_units: u64,
        /// Whether it could still gather a quorum, when the network
        /// was asked; `None` when it wasn't.
        pub can_finish: Option<bool>,
    }

    pub(crate) fn pending_of(signed: &SignedOrder) -> PendingOrder {
        PendingOrder {
            seq: signed.order.seq,
            to: signed.order.to.to_string(),
            amount_units: signed.order.amount,
            fee_units: signed.order.max_fee,
            can_finish: None,
        }
    }

    /// How a send (or a resume) ended. `Final` and `Pending` are both
    /// "the request was accepted" outcomes; refusals that happen BEFORE
    /// anything is signed are plain `Err`.
    pub enum SendOutcome {
        Final {
            order: PendingOrder,
            votes: Option<usize>,
            confirmations: Option<usize>,
            in_checkpoint: Option<u64>,
            note: Option<String>,
        },
        /// Signed and persisted, but not final: the outcome is unknown
        /// or the network didn't finish it in time. The SAME order must
        /// be finished via resume — never re-signed.
        Pending {
            order: PendingOrder,
            error: String,
        },
        /// A different payment is already signed and unfinished; this
        /// account can send nothing else until it is final (or a
        /// checkpoint cancels it). Nothing new was signed.
        Blocked {
            order: PendingOrder,
            locked: bool,
        },
    }

    /// True when a checkpoint has cancelled the number `signed` was
    /// made under and retired the key that signed it (CLI's `retired`).
    fn retired(status: &AccountStatus, signed: &SignedOrder) -> bool {
        match &status.signer {
            Some(Signer::Spare(leaf)) if signed.order.seq == status.seq => {
                !matches!(&signed.signature, Signature::Spare(signature) if signature.leaf == *leaf)
            }
            _ => false,
        }
    }

    /// If a checkpoint cancelled the payment this wallet was holding,
    /// let go of it (CLI's `drop_cancelled`). The key that signed it
    /// stays marked spent inside upstream; nothing moved.
    pub(crate) fn drop_cancelled(wallet: &mut Wallet, status: &AccountStatus) {
        let Some(pending) = wallet.pending().filter(|p| retired(status, p)).cloned() else {
            return;
        };
        let _ = wallet.forget(pending.order.seq);
    }

    /// If this wallet signed a payment in an earlier run and that
    /// payment's number has been used since, record it as final
    /// (CLI's `settle_earlier`). Returns the settled order, so a send
    /// that asks for that very payment again can report it instead of
    /// paying twice.
    pub(crate) fn settle_earlier(wallet: &mut Wallet, status: &AccountStatus) -> Option<SignedOrder> {
        let earlier = wallet.pending().filter(|p| p.order.seq < status.seq).cloned()?;
        let _ = wallet.confirm(earlier.order.seq);
        Some(earlier)
    }

    /// Payments under the account's current number that are signed but
    /// not final: those validators have voted for, plus the one this
    /// wallet signed itself, if any — only orders carrying this
    /// wallet's own signature count (CLI's `unfinished`).
    pub(crate) fn unfinished_list(
        client: &Client,
        wallet: &Wallet,
        status: &AccountStatus,
    ) -> Vec<Unfinished> {
        let committee = client.committee();
        let network = committee.network();
        let mut found: Vec<Unfinished> = client
            .unfinished(&wallet.address(), status)
            .into_iter()
            .filter(|payment| wallet.signed_by_this_wallet(&payment.signed, network))
            .collect();
        let live = |own: &&SignedOrder| own.order.seq == status.seq && !retired(status, own);
        if let Some(own) = wallet.pending().filter(live) {
            let digest = own.order.digest(network);
            if !found.iter().any(|payment| payment.digest == digest) {
                found.push(Unfinished { signed: own.clone(), digest, stake: 0 });
            }
        }
        found
    }

    /// True when several payments were signed under one number and the
    /// votes are split so none can reach a quorum (CLI's `is_locked`).
    /// The next checkpoint cancels them all and frees the account.
    pub(crate) fn is_locked(client: &Client, all: &[Unfinished]) -> bool {
        !all.is_empty() && all.iter().all(|payment| !client.can_still_finish(all, payment))
    }

    /// Gather votes + confirmations for an already-signed order and
    /// record it final in the wallet — or report it pending (CLI's
    /// `finish`). The wallet is confirmed ONLY on a final outcome.
    pub(crate) fn finish_payment(
        client: &Client,
        wallet: &mut Wallet,
        signed: &SignedOrder,
    ) -> SendOutcome {
        let order = pending_of(signed);
        match client.pay(signed, PAY_PATIENCE) {
            Ok(Done::Receipt(fin)) => {
                if let Err(e) = wallet.confirm(signed.order.seq) {
                    return SendOutcome::Pending {
                        order,
                        error: format!(
                            "the payment is final, but recording it in the wallet failed: {e}"
                        ),
                    };
                }
                SendOutcome::Final {
                    order,
                    votes: Some(fin.votes),
                    confirmations: Some(fin.confirmations),
                    in_checkpoint: None,
                    note: None,
                }
            }
            Ok(Done::InCheckpoint(epoch)) => {
                if let Err(e) = wallet.confirm(signed.order.seq) {
                    return SendOutcome::Pending {
                        order,
                        error: format!(
                            "the payment is final, but recording it in the wallet failed: {e}"
                        ),
                    };
                }
                SendOutcome::Final {
                    order,
                    votes: None,
                    confirmations: None,
                    in_checkpoint: Some(epoch),
                    note: None,
                }
            }
            Err(e) => SendOutcome::Pending { order, error: explain_transfer_error(&e) },
        }
    }

    /// What a failed payment means for the person who made it (the
    /// CLI's `explain`, minus its command names).
    fn explain_transfer_error(error: &TransferError) -> String {
        match error {
            TransferError::NotConfirmed { .. } => format!(
                "{error}\nNothing is lost. The payment keeps its number and no other payment \
                 can take it. Finish it from the pending banner on the home screen."
            ),
            other if other.closing() => format!(
                "{other}\nThe network was closing an epoch and did not finish in time. \
                 Nothing is lost: the payment is signed and keeps its number. Finish it \
                 from the pending banner on the home screen."
            ),
            other => format!("{other}"),
        }
    }

    /// Read the account and prove at least one validator answered
    /// (CLI's `read_account`).
    pub(crate) fn read_account(
        client: &Client,
        wallet: &Wallet,
    ) -> Result<AccountStatus, String> {
        let status = client.account(&wallet.address(), wallet.next_seq());
        if status.views.iter().all(|view| view.is_none()) {
            return Err("no validator could be reached".to_string());
        }
        Ok(status)
    }

    /// The full send. `Err` = refused BEFORE signing anything (safe to
    /// correct and retry). `Ok` = final, pending (signed — finish via
    /// resume, never re-sign), or blocked by an earlier signed payment.
    pub fn send_payment_full(
        wallet: &mut Wallet,
        genesis: &Genesis,
        to: AccountId,
        amount: u64,
    ) -> Result<SendOutcome, String> {
        if amount == 0 {
            return Err("amount must be more than zero".to_string());
        }
        wallet.accept_fee(genesis.fee);
        let network = genesis.id();
        let client = Client::new(genesis);
        client.follow();
        let status = read_account(&client, wallet)?;
        let seq = status.seq;
        drop_cancelled(wallet, &status);

        // A payment this wallet signed in an earlier run may have gone
        // through since. If it is the very payment asked for now,
        // sending it again would pay twice (CLI's settle_earlier).
        if let Some(earlier) = settle_earlier(wallet, &status) {
            let order = &earlier.order;
            if order.kind == Kind::Payment && order.to == to && order.amount == amount {
                return Ok(SendOutcome::Final {
                    order: pending_of(&earlier),
                    votes: None,
                    confirmations: None,
                    in_checkpoint: None,
                    note: Some(
                        "that payment was already made final earlier; nothing more was sent"
                            .to_string(),
                    ),
                });
            }
        }

        let waiting = unfinished_list(&client, wallet, &status);
        // A vote no validator can back with a payment this wallet's key
        // signed means the key for this number may be in use somewhere
        // this wallet cannot see. Signing now could reuse a one-time
        // key, so refuse (CLI does the same).
        if status.locks.iter().any(|lock| !waiting.iter().any(|p| p.digest == *lock)) {
            return Err(
                "validators have voted on a payment with this number, but none of them could \
                 show a payment signed with this wallet's key. Signing now could reuse a \
                 one-time key, so this wallet will not. Check the balance and try again."
                    .to_string(),
            );
        }
        match waiting.as_slice() {
            [] => match status.spendable {
                Some(balance) if balance < amount as i128 + payment_fee(genesis, amount) as i128 => {
                    return Err(format!(
                        "insufficient funds: the balance the validators agree on is {balance} billionths, the payment is {amount} and the fee {}",
                        payment_fee(genesis, amount)
                    ));
                }
                None => {
                    return Err(
                        "too few validators are caught up on this account; try again shortly"
                            .to_string(),
                    );
                }
                _ => {}
            },
            // The payment asked for is already signed, by this wallet
            // or by another copy of it. Finish that one: signing again
            // is neither needed nor safe.
            [one]
                if one.signed.order.kind == Kind::Payment
                    && one.signed.order.to == to
                    && one.signed.order.amount == amount =>
            {
                if wallet.pending().is_none_or(|own| own.order != one.signed.order) {
                    wallet
                        .adopt(&one.signed, &network)
                        .map_err(|e| format!("could not take over the signed payment: {e}"))?;
                }
                let signed = one.signed.clone();
                return Ok(finish_payment(&client, wallet, &signed));
            }
            several => {
                let mut order = pending_of(&several[0].signed);
                order.can_finish = Some(client.can_still_finish(several, &several[0]));
                return Ok(SendOutcome::Blocked {
                    locked: is_locked(&client, several),
                    order,
                });
            }
        }

        // Sign ONCE. Upstream persists the signed order (and the spent
        // key record) to the wallet file before returning — that is
        // the reuse protection, and it stays intact.
        let signed = wallet
            .sign(Kind::Payment, seq, to, amount, status.signer.as_ref(), &network)
            .map_err(|e| format!("could not sign the payment: {e}"))?;
        Ok(finish_payment(&client, wallet, &signed))
    }

    /// What the home screen's pending banner needs.
    pub struct PendingInfo {
        pub has_pending: bool,
        pub order: Option<PendingOrder>,
        /// A payment this wallet signed turned out to be final already.
        pub settled: bool,
        pub locked: bool,
        /// Whether the validators were reached for this answer.
        pub network: bool,
    }

    pub fn pending_info(wallet: &mut Wallet) -> PendingInfo {
        match pinned_genesis() {
            Ok(genesis) => pending_info_on(wallet, &genesis),
            Err(_) => local_pending_info(wallet),
        }
    }

    fn local_pending_info(wallet: &Wallet) -> PendingInfo {
        let order = wallet.pending().map(pending_of);
        PendingInfo {
            has_pending: order.is_some(),
            order,
            settled: false,
            locked: false,
            network: false,
        }
    }

    pub fn pending_info_on(wallet: &mut Wallet, genesis: &Genesis) -> PendingInfo {
        let Some(local) = wallet.pending().cloned() else {
            return PendingInfo {
                has_pending: false,
                order: None,
                settled: false,
                locked: false,
                network: true,
            };
        };
        let client = followed_client(genesis);
        let status = client.account(&wallet.address(), wallet.next_seq());
        if status.views.iter().all(|view| view.is_none()) {
            // Validators unreachable: report the wallet file's own
            // record; it is signed and waiting either way.
            return PendingInfo {
                has_pending: true,
                order: Some(pending_of(&local)),
                settled: false,
                locked: false,
                network: false,
            };
        }
        if local.order.seq < status.seq {
            // Its number has been used since: the payment is final (or
            // was cancelled — either way nothing is waiting). Settle it
            // in the wallet file too, as send/resume would.
            let settled = settle_earlier(wallet, &status).is_some();
            return PendingInfo {
                has_pending: false,
                order: None,
                settled,
                locked: false,
                network: true,
            };
        }
        if retired(&status, &local) {
            drop_cancelled(wallet, &status);
            return PendingInfo {
                has_pending: false,
                order: None,
                settled: true,
                locked: false,
                network: true,
            };
        }
        let waiting = unfinished_list(&client, wallet, &status);
        let mut order = pending_of(&local);
        if let Some(mine) = waiting.iter().find(|p| p.signed.order == local.order) {
            order.can_finish = Some(client.can_still_finish(&waiting, mine));
        }
        PendingInfo {
            has_pending: true,
            order: Some(order),
            settled: false,
            locked: is_locked(&client, &waiting),
            network: true,
        }
    }

    pub fn resume_payment(wallet: &mut Wallet) -> Result<SendOutcome, String> {
        let genesis = pinned_genesis()?;
        resume_payment_on(wallet, &genesis)
    }

    /// Finish the payment this wallet already signed — the CLI's
    /// `resume`. Never signs anything new.
    pub fn resume_payment_on(
        wallet: &mut Wallet,
        genesis: &Genesis,
    ) -> Result<SendOutcome, String> {
        wallet.accept_fee(genesis.fee);
        let network = genesis.id();
        let client = Client::new(genesis);
        client.follow();
        let status = read_account(&client, wallet)?;
        drop_cancelled(wallet, &status);
        if let Some(earlier) = settle_earlier(wallet, &status) {
            return Ok(SendOutcome::Final {
                order: pending_of(&earlier),
                votes: None,
                confirmations: None,
                in_checkpoint: None,
                note: Some("the payment was already final".to_string()),
            });
        }
        let waiting = unfinished_list(&client, wallet, &status);
        match waiting.as_slice() {
            [] => Err("nothing to finish: no payment from this wallet is waiting".to_string()),
            [one] => {
                let signed = one.signed.clone();
                if wallet.pending().is_none_or(|own| own.order != signed.order) {
                    wallet
                        .adopt(&signed, &network)
                        .map_err(|e| format!("could not take over the signed payment: {e}"))?;
                }
                Ok(finish_payment(&client, wallet, &signed))
            }
            several => {
                // Prefer this wallet file's own signed order.
                if let Some(mine) = wallet
                    .pending()
                    .and_then(|own| several.iter().find(|p| p.signed.order == own.order))
                {
                    let signed = mine.signed.clone();
                    return Ok(finish_payment(&client, wallet, &signed));
                }
                let mut order = pending_of(&several[0].signed);
                order.can_finish = Some(client.can_still_finish(several, &several[0]));
                Ok(SendOutcome::Blocked {
                    locked: is_locked(&client, several),
                    order,
                })
            }
        }
    }

    /// Where one payment stands, read from the validators alone —
    /// no wallet, no signing (§18.6). This is the Sending screen's
    /// parallel poll: `nativeSend`'s own follow-up can take minutes
    /// on a phone (upstream retry/backoff rounds) while the payment
    /// itself is already final, so the screen also asks this, and
    /// the first of the two to prove an outcome routes it. The poll
    /// never signs and never touches the wallet file; it cannot
    /// create, duplicate, or finish a payment.
    #[derive(Clone, Copy, PartialEq, Eq, Debug)]
    pub enum PaymentState {
        /// The payment's number is still the account's current one:
        /// signed (persisted before sign, as always) and unfinished.
        /// `can_finish` is the validators' own answer when they
        /// could show the order; `None` when they couldn't yet.
        Waiting { can_finish: Option<bool> },
        /// The number has been used since — the account read only
        /// advances past a number on a certificate-backed quorum
        /// proof — and the quorum-agreed spendable dropped by at
        /// least the payment: the payment is final. (Without a
        /// before-figure to compare, a used number is reported
        /// final — the same settle semantics as `pending_info`.)
        Final,
        /// The number has been used since, but the agreed spendable
        /// did not drop by the payment: a checkpoint cancelled the
        /// order and nothing moved.
        Gone,
        /// No validator answered, or the balance proof is not
        /// available yet: nothing should be concluded.
        Unknown,
    }

    pub fn payment_state(
        address: &AccountId,
        seq: u64,
        amount: u64,
        before_spendable: Option<i128>,
    ) -> PaymentState {
        match pinned_genesis() {
            Ok(genesis) => payment_state_on(&genesis, address, seq, amount, before_spendable),
            Err(_) => PaymentState::Unknown,
        }
    }

    pub fn payment_state_on(
        genesis: &Genesis,
        address: &AccountId,
        seq: u64,
        amount: u64,
        before_spendable: Option<i128>,
    ) -> PaymentState {
        let client = followed_client(genesis);
        // The hint is the payment's own number: a floor we know the
        // account has reached. (A higher hint would poison the
        // read's balance views, which are gathered at the reported
        // number.) The read advances past that number only on a
        // certificate-backed quorum proof, so `status.seq > seq`
        // means the payment's number has been consumed for real.
        let status = client.account(address, seq);
        if status.views.iter().all(|view| view.is_none()) {
            return PaymentState::Unknown;
        }
        if status.seq > seq {
            return match status.spendable {
                Some(after) => match before_spendable {
                    Some(before) => {
                        if before - after >= amount as i128 {
                            PaymentState::Final
                        } else {
                            PaymentState::Gone
                        }
                    }
                    None => PaymentState::Final,
                },
                // The number is consumed but no quorum balance at the
                // new number yet: conclude nothing, keep polling.
                None => PaymentState::Unknown,
            };
        }
        let waiting = client.unfinished(address, &status);
        let can_finish = waiting
            .iter()
            .find(|payment| payment.signed.order.seq == seq)
            .map(|payment| client.can_still_finish(&waiting, payment));
        PaymentState::Waiting { can_finish }
    }

    /// The MAX shortcut for the loaded wallet: spendable (quorum-agreed)
    /// minus the fee on the resulting amount.
    pub fn max_sendable_now(wallet: &Wallet) -> Result<(u64, u64), String> {
        let genesis = pinned_genesis()?;
        let info = fetch_balance_on(wallet, &genesis)?;
        let spendable = info
            .spendable_units
            .ok_or("too few validators agree on the balance yet; try again shortly")?;
        let amount = max_sendable(&genesis, spendable);
        Ok((amount, payment_fee(&genesis, amount)))
    }
}

/// The one loaded wallet. `None` = no wallet loaded (first run, or the
/// stored wallet is sealed and awaiting migration). Dropping the
/// `Wallet` releases its memory; upstream does not scrub its secret
/// fields on drop (documented limitation, PROTOCOL.md §15).
static STATE: Mutex<Option<orien_net::keys::Wallet>> = Mutex::new(None);

fn state() -> std::sync::MutexGuard<'static, Option<orien_net::keys::Wallet>> {
    // A caught panic while the lock was held must not wedge the wallet
    // forever: recover the guard from a poisoned mutex.
    STATE.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

// ---------------------------------------------------------------------------
// JNI plumbing
// ---------------------------------------------------------------------------

fn ok_json(fields: serde_json::Value) -> String {
    let mut map = serde_json::json!({ "ok": true });
    if let (Some(map), Some(extra)) = (map.as_object_mut(), fields.as_object()) {
        for (k, v) in extra {
            map.insert(k.clone(), v.clone());
        }
    }
    map.to_string()
}

fn err_json(message: &str) -> String {
    serde_json::json!({ "ok": false, "error": message }).to_string()
}

/// Run `body` (which produces the JSON reply text) inside panic
/// containment and hand the text to Kotlin as a jstring.
fn jni_json(mut env: JNIEnv, body: impl FnOnce(&mut JNIEnv) -> String) -> jstring {
    install_panic_hook();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let text = body(&mut env);
        match env.new_string(text) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// Run `body` inside panic containment and return its boolean.
fn jni_bool(body: impl FnOnce() -> bool) -> jboolean {
    install_panic_hook();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(body));
    match result {
        Ok(true) => 1,
        _ => 0,
    }
}

/// Read a Kotlin string argument into a Rust `String`. Secret arguments
/// (the migration password, the restore phrase) are wrapped in
/// `Zeroizing` by the callers.
fn input(env: &mut JNIEnv, value: &JString) -> Result<String, String> {
    let java = env
        .get_string(value)
        .map_err(|e| format!("bad string argument: {e}"))?;
    Ok(String::from(java))
}

fn dir_arg(env: &mut JNIEnv, value: &JString) -> Result<PathBuf, String> {
    let dir = PathBuf::from(input(env, value)?);
    // Every JNI entry that learns the app's files dir tells the read
    // paths where the followed-chain head may be cached (core::
    // followed_client, PROTOCOL.md §19). Public data only.
    core::note_wallet_dir(&dir);
    Ok(dir)
}

fn summary_json(wallet: &orien_net::keys::Wallet) -> String {
    let summary = core::summarize(wallet);
    ok_json(serde_json::json!({
        "address": summary.address,
        "account": summary.account,
        "nextSeq": summary.next_seq,
    }))
}

fn pending_order_json(order: &core::PendingOrder) -> serde_json::Value {
    serde_json::json!({
        "seq": order.seq,
        "to": order.to,
        "amountUnits": order.amount_units.to_string(),
        "feeUnits": order.fee_units.to_string(),
        "canFinish": order.can_finish,
    })
}

fn outcome_json(outcome: core::SendOutcome) -> String {
    use core::SendOutcome;
    match outcome {
        SendOutcome::Final { order, votes, confirmations, in_checkpoint, note } => {
            ok_json(serde_json::json!({
                "status": "final",
                "seq": order.seq,
                "to": order.to,
                "amountUnits": order.amount_units.to_string(),
                "feeUnits": order.fee_units.to_string(),
                "votes": votes,
                "confirmations": confirmations,
                "inCheckpoint": in_checkpoint,
                "note": note,
            }))
        }
        SendOutcome::Pending { order, error } => ok_json(serde_json::json!({
            "status": "pending",
            "seq": order.seq,
            "to": order.to,
            "amountUnits": order.amount_units.to_string(),
            "feeUnits": order.fee_units.to_string(),
            "error": error,
        })),
        SendOutcome::Blocked { order, locked } => ok_json(serde_json::json!({
            "status": "blocked",
            "locked": locked,
            "pending": pending_order_json(&order),
        })),
    }
}

// ---------------------------------------------------------------------------
// JNI exports — wallet lifecycle (no-lock design, §17)
// ---------------------------------------------------------------------------

/// Java_id_wiie_orienwallet_OrienBridge_nativeHasWallet
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeHasWallet(
    mut env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jboolean {
    jni_bool(|| {
        let dir = match dir_arg(&mut env, &dir) {
            Ok(d) => d,
            Err(_) => return false,
        };
        core::has_wallet(&dir)
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeIsSealed
/// Whether the stored wallet file is sealed with a password (only a
/// v0.2.0 wallet is). Routes the UI to the one-time migration.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeIsSealed(
    mut env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jboolean {
    jni_bool(|| {
        let dir = match dir_arg(&mut env, &dir) {
            Ok(d) => d,
            Err(_) => return false,
        };
        core::wallet_is_sealed(&dir)
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativePeekAddress
/// The wallet's (public) address, readable without opening the wallet;
/// "" fields on error.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativePeekAddress(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match core::peek_address(&dir) {
            Ok(address) => ok_json(serde_json::json!({ "address": address })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeCreateWallet
/// Creates a new UNSEALED wallet (owner-ordered no-lock design, §17).
/// On success the reply carries the recovery phrase — the ONE time it
/// crosses JNI, for the write-it-down screen — plus the address. The
/// wallet is left loaded.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeCreateWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match core::create_wallet(&dir) {
            Ok((wallet, phrase)) => {
                let summary = core::summarize(&wallet);
                *state() = Some(wallet);
                ok_json(serde_json::json!({
                    "phrase": phrase.as_str(),
                    "address": summary.address,
                    "account": summary.account,
                    "nextSeq": summary.next_seq,
                }))
            }
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeRestoreWallet
/// Restores from the user's phrase into a new UNSEALED wallet and
/// leaves it loaded. The phrase itself is never returned.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeRestoreWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    phrase: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let phrase = match input(env, &phrase) {
            Ok(p) => Zeroizing::new(p),
            Err(e) => return err_json(&e),
        };
        match core::restore_wallet(&dir, &phrase) {
            Ok(wallet) => {
                let reply = summary_json(&wallet);
                *state() = Some(wallet);
                reply
            }
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeLoadWallet
/// Loads the stored UNSEALED wallet into memory (cold start). A sealed
/// file fails with the stable error "wallet is sealed".
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeLoadWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match core::load_wallet(&dir) {
            Ok(wallet) => {
                let reply = summary_json(&wallet);
                *state() = Some(wallet);
                reply
            }
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeMigrateWallet
/// The one-time migration: opens the v0.2.0 sealed wallet with its
/// password (the last password this app ever asks for), rewrites it
/// unsealed, and leaves it loaded.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeMigrateWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    password: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let password = match input(env, &password) {
            Ok(p) => Zeroizing::new(p),
            Err(e) => return err_json(&e),
        };
        match core::migrate_wallet(&dir, &password) {
            Ok(wallet) => {
                let reply = summary_json(&wallet);
                *state() = Some(wallet);
                reply
            }
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeDeleteWallet
/// Deletes the wallet file (confirmed start-fresh / Settings path) and
/// drops any loaded wallet.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeDeleteWallet(
    mut env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jboolean {
    jni_bool(|| {
        let dir = match dir_arg(&mut env, &dir) {
            Ok(d) => d,
            Err(_) => return false,
        };
        let removed = core::delete_wallet(&dir);
        if removed {
            *state() = None;
        }
        removed
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeIsLoaded
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeIsLoaded(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    jni_bool(|| state().is_some())
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeShowPhrase
/// The loaded wallet's recovery phrase, for the FLAG_SECURE Settings
/// screen. No re-auth — the owner removed the lock (§17).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeShowPhrase(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::show_phrase(wallet) {
            Ok(phrase) => ok_json(serde_json::json!({ "phrase": phrase.as_str() })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativePhraseFor
/// The recovery phrase of the wallet in one directory (§22), for
/// the Settings → Wallets list's per-wallet "Show phrase". The
/// loaded wallet is untouched; the reply is for a FLAG_SECURE
/// screen only, exactly like nativeShowPhrase.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativePhraseFor(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match input(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match core::phrase_for_dir(std::path::Path::new(&dir)) {
            Ok(phrase) => ok_json(serde_json::json!({ "phrase": phrase.as_str() })),
            Err(e) => err_json(&e),
        }
    })
}

// ---------------------------------------------------------------------------
// JNI exports — balance, history, send
// ---------------------------------------------------------------------------

/// Java_id_wiie_orienwallet_OrienBridge_nativeGetBalance
/// Validator balances for the loaded wallet. Amounts are decimal
/// strings of billionths (i128 does not fit JSON numbers reliably).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeGetBalance(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::fetch_balance(wallet) {
            Ok(info) => ok_json(serde_json::json!({
                "address": info.address,
                "provenUnits": info.proven_units.to_string(),
                "spendableUnits": info.spendable_units.map(|v| v.to_string()),
                "seq": info.seq,
                "epoch": info.epoch,
                "validators": info.validators,
                "answered": info.answered,
            })),
            Err(e) => err_json(&e),
        }
    })
}

/// The history reply both JNI history reads share.
fn history_json(info: &core::HistoryInfo) -> String {
    let entries: Vec<serde_json::Value> = info
        .entries
        .iter()
        .map(|entry| {
            serde_json::json!({
                "epoch": entry.epoch,
                "time": entry.time,
                "kind": entry.kind,
                "incoming": entry.incoming,
                "amountUnits": entry.amount_units.to_string(),
                "counterparty": entry.counterparty,
                "payment": entry.order.as_ref().map(|(sender, number)| format!("{sender}:{number}")),
                "paymentSeq": entry.order.as_ref().map(|(_, number)| *number),
            })
        })
        .collect();
    ok_json(serde_json::json!({
        "epoch": info.epoch,
        "since": info.since,
        "entries": entries,
    }))
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeGetHistory
/// The account's activity from the validators (oldest first).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeGetHistory(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::fetch_history(wallet) {
            Ok(info) => history_json(&info),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeGetHistorySince
/// The account's activity from one epoch on (§22): the incremental
/// read behind the Activity screen's merge with its cache.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeGetHistorySince(
    env: JNIEnv,
    _class: JClass,
    from_epoch: jni::sys::jlong,
) -> jstring {
    jni_json(env, |_env| {
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::fetch_history_since(wallet, from_epoch.max(0) as u64) {
            Ok(info) => history_json(&info),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeValidateAddress
/// {"ok":true,"address":<canonical>} for a well-formed recipient.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeValidateAddress(
    env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    jni_json(env, |env| {
        let text = match input(env, &text) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        match core::parse_address(&text) {
            Ok(address) => ok_json(serde_json::json!({ "address": address.to_string() })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeQuoteSend
/// Validates recipient + amount locally (no network) and returns the
/// fee the signed order will accept, from the pinned genesis rule.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeQuoteSend(
    env: JNIEnv,
    _class: JClass,
    to: JString,
    amount_units: JString,
) -> jstring {
    jni_json(env, |env| {
        let to = match input(env, &to) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        let amount_text = match input(env, &amount_units) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        let address = match core::parse_address(&to) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let amount = match core::parse_amount_units(&amount_text) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        if amount == 0 {
            return err_json("amount must be more than zero");
        }
        let genesis = match pinned_genesis() {
            Ok(g) => g,
            Err(e) => return err_json(&e),
        };
        let fee = core::payment_fee(&genesis, amount);
        ok_json(serde_json::json!({
            "address": address.to_string(),
            "amountUnits": amount.to_string(),
            "feeUnits": fee.to_string(),
            "totalUnits": (amount as u128 + fee as u128).to_string(),
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeMaxSendable
/// The MAX shortcut: the largest amount sendable right now, and its fee.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeMaxSendable(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::max_sendable_now(wallet) {
            Ok((amount, fee)) => ok_json(serde_json::json!({
                "amountUnits": amount.to_string(),
                "feeUnits": fee.to_string(),
            })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSend
/// Signs (once, upstream) and submits a payment. The reply's "status"
/// is final | pending | blocked; ok:false means refused BEFORE
/// signing (safe to correct and retry). A "pending" payment must be
/// finished with nativeResume — never re-sent.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSend(
    env: JNIEnv,
    _class: JClass,
    to: JString,
    amount_units: JString,
) -> jstring {
    jni_json(env, |env| {
        let to = match input(env, &to) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        let amount_text = match input(env, &amount_units) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        let address = match core::parse_address(&to) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let amount = match core::parse_amount_units(&amount_text) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let genesis = match pinned_genesis() {
            Ok(g) => g,
            Err(e) => return err_json(&e),
        };
        let mut guard = state();
        let wallet = match guard.as_mut() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::send_payment_full(wallet, &genesis, address, amount) {
            Ok(outcome) => outcome_json(outcome),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativePending
/// The pending-payment state for the home banner.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativePending(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let mut guard = state();
        let wallet = match guard.as_mut() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        let info = core::pending_info(wallet);
        ok_json(serde_json::json!({
            "hasPending": info.has_pending,
            "pending": info.order.as_ref().map(pending_order_json),
            "settled": info.settled,
            "locked": info.locked,
            "network": info.network,
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeResume
/// Finishes the already-signed pending payment. Never signs anew.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeResume(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_json(env, |_env| {
        let mut guard = state();
        let wallet = match guard.as_mut() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match core::resume_payment(wallet) {
            Ok(outcome) => outcome_json(outcome),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativePaymentState
/// Where one payment stands, from validator reads alone (§18.6):
/// {"state": "waiting"|"final"|"gone"|"unknown", "canFinish": ...}.
/// Deliberately takes NO wallet lock and never touches the wallet
/// file, so the Sending screen can poll it while the send itself is
/// still running. `beforeUnits` is the spendable the screen knew
/// before the send ("" when unknown): with it, a used number is
/// only called final when the agreed balance actually dropped.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativePaymentState(
    env: JNIEnv,
    _class: JClass,
    address: JString,
    seq: jni::sys::jlong,
    amount_units: JString,
    before_units: JString,
) -> jstring {
    jni_json(env, |env| {
        let address = match input(env, &address).and_then(|text| core::parse_address(&text)) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let amount = match input(env, &amount_units).and_then(|t| core::parse_amount_units(&t)) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let before = match input(env, &before_units) {
            Ok(text) if !text.trim().is_empty() => match text.trim().parse::<i128>() {
                Ok(value) => Some(value),
                Err(_) => return err_json("a bad balance crossed the bridge"),
            },
            Ok(_) => None,
            Err(e) => return err_json(&e),
        };
        if seq < 0 {
            return err_json("a bad payment number crossed the bridge");
        }
        match core::payment_state(&address, seq as u64, amount, before) {
            core::PaymentState::Waiting { can_finish } => ok_json(serde_json::json!({
                "state": "waiting",
                "canFinish": can_finish,
            })),
            core::PaymentState::Final => ok_json(serde_json::json!({ "state": "final" })),
            core::PaymentState::Gone => ok_json(serde_json::json!({ "state": "gone" })),
            core::PaymentState::Unknown => ok_json(serde_json::json!({ "state": "unknown" })),
        }
    })
}

// ---------------------------------------------------------------------------
// Phase-2 spike surface (kept as a regression check)
// ---------------------------------------------------------------------------

/// Derive account 1's address from a fresh random master secret, exactly
/// as `orien_net::keys::Wallet::from_master` does (keys.rs):
/// seed = phrase::account_seed(master, 1);
/// address = ledger::address(commitment(prf(seed, WalletKey, 0)),
///                           root(KeyTree(prf(seed, WalletSpare, 0), SPARE_HEIGHT)))
fn fresh_test_address() -> Result<String, String> {
    // Root-of-trust check first: refuse to run against a broken pin.
    let _genesis = pinned_genesis()?;

    let master = Zeroizing::new(orien_net::keys::random_seed());
    let seed = Zeroizing::new(orien_net::phrase::account_seed(&master, 1));
    let key_seed = Zeroizing::new(orien_crypto::prf(&seed, orien_crypto::Kdf::WalletKey, 0));
    let spare_seed = Zeroizing::new(orien_crypto::prf(&seed, orien_crypto::Kdf::WalletSpare, 0));

    let mut first_key = orien_crypto::ots::SecretKey::from_seed(*key_seed);
    let commitment = first_key.commitment();
    let mut spares = orien_crypto::keytree::KeyTree::generate(*spare_seed, orien_ledger::SPARE_HEIGHT);
    let spare_root = spares.root();
    let address = orien_ledger::address(&commitment, &spare_root).to_string();

    // Zeroize the upstream secret holders: they have no wipe-on-drop, so
    // overwrite their storage with zero-derived values before they drop.
    // (`master`, `seed`, `key_seed`, `spare_seed` wipe themselves via
    // Zeroizing, including if a panic unwinds through here.)
    first_key = orien_crypto::ots::SecretKey::from_seed([0u8; 32]);
    spares = orien_crypto::keytree::KeyTree::generate([0u8; 32], orien_ledger::SPARE_HEIGHT);
    std::hint::black_box(&first_key);
    std::hint::black_box(&spares);

    Ok(address)
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeCreateTestAddress
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeCreateTestAddress(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    // Panic containment: nothing may unwind across the FFI boundary.
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let text = match fresh_test_address() {
            Ok(address) => address,
            Err(message) => format!("ERROR: {message}"),
        };
        match env.new_string(text) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }));
    result.unwrap_or(std::ptr::null_mut())
}

// ---------------------------------------------------------------------------
// Host-side tests (cargo test). These exercise the exact core functions
// the JNI exports call — no JVM involved. Nothing here prints a phrase
// or a secret; assertions compare values in-process only.
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::core;
    use std::path::PathBuf;

    fn temp_dir(tag: &str) -> PathBuf {
        let bytes = orien_net::keys::random_seed();
        let mut suffix = String::new();
        for b in &bytes[..6] {
            suffix.push_str(&format!("{b:02x}"));
        }
        let dir = std::env::temp_dir().join(format!("orien-bridge-test-{tag}-{suffix}"));
        std::fs::create_dir_all(&dir).expect("create temp dir");
        dir
    }

    fn hex_decode(text: &str) -> Vec<u8> {
        assert!(text.len() % 2 == 0, "hex must be even length");
        (0..text.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&text[i..i + 2], 16).expect("hex digit"))
            .collect()
    }

    /// The no-lock round trip (§17): create writes an UNSEALED wallet
    /// (the upstream default format), the app loads it with no
    /// password, the phrase shown from the loaded wallet is the phrase
    /// given at creation, and restore reproduces the address.
    #[test]
    fn create_unsealed_load_roundtrip() {
        let dir = temp_dir("roundtrip");
        assert!(!core::has_wallet(&dir));
        assert!(!core::wallet_is_sealed(&dir));

        let (wallet, phrase) = core::create_wallet(&dir).expect("create wallet");
        let address = wallet.address().to_string();
        assert_eq!(phrase.split_whitespace().count(), 24);
        assert!(core::has_wallet(&dir));
        assert!(!core::wallet_is_sealed(&dir), "new wallets are unsealed (§17)");
        drop(wallet);

        // The file on disk is the upstream unsealed format: seed and
        // master in the file, no sealed blob. (App-private storage is
        // the only protection — the owner's explicit choice, §17.)
        let path = core::wallet_path(&dir);
        let raw = std::fs::read_to_string(&path).expect("read wallet file");
        let json: serde_json::Value = serde_json::from_str(&raw).expect("wallet file is JSON");
        assert!(json.get("sealed").is_none(), "no seal in the no-lock design");
        assert!(
            json.get("seed").and_then(|s| s.as_str()).map(|s| !s.is_empty()).unwrap_or(false),
            "unsealed file holds its seed"
        );
        assert!(json.get("master").is_some(), "unsealed file holds its master");

        // Peek works and shows the same (public) address.
        assert_eq!(core::peek_address(&dir).expect("peek"), address);

        // Load with no password — the normal cold-start path.
        let loaded = core::load_wallet(&dir).expect("load unsealed wallet");
        assert_eq!(loaded.address().to_string(), address);

        // Show-phrase from the loaded wallet reproduces the phrase
        // given once at creation.
        let shown = core::show_phrase(&loaded).expect("show phrase");
        assert_eq!(shown.as_str(), phrase.as_str());
        drop(loaded);

        // Restore from the phrase, in a fresh directory, reproduces
        // the same address — unsealed too.
        let dir2 = temp_dir("roundtrip-restore");
        let restored = core::restore_wallet(&dir2, &phrase).expect("restore");
        assert_eq!(restored.address().to_string(), address);
        assert!(!core::wallet_is_sealed(&dir2));
        drop(restored);

        // A second wallet in an occupied directory is refused.
        let err = core::create_wallet(&dir).err().expect("must refuse overwrite");
        assert!(err.contains("already exists"), "got: {err}");

        let _ = std::fs::remove_dir_all(&dir);
        let _ = std::fs::remove_dir_all(&dir2);
    }

    #[test]
    fn bad_phrases_are_rejected() {
        let dir = temp_dir("badphrase");
        // A word that is not in the list at all.
        let nonsense = "notaword ".repeat(24);
        let err = core::restore_wallet(&dir, nonsense.trim()).err().expect("nonsense must fail");
        assert!(err.contains("invalid phrase"), "got: {err}");
        // Too few words.
        let err = core::restore_wallet(&dir, "abandon ability able").err().expect("short phrase must fail");
        assert!(err.contains("invalid phrase"), "got: {err}");
        // A real phrase with the last word swapped breaks the checksum:
        // try other words until one is refused (a wrong last word still
        // checks out with probability ~1/256, so scan a few).
        let master = [7u8; 32];
        let words = orien_net::phrase::to_words(&master);
        let mut refused = false;
        for candidate in orien_net::phrase::to_words(&[9u8; 32]) {
            if candidate == words[23] {
                continue;
            }
            let mut modified: Vec<&str> = words.clone();
            modified[23] = candidate;
            if orien_net::phrase::from_words(&modified.join(" ")).is_err() {
                refused = true;
                break;
            }
        }
        assert!(refused, "a swapped last word must break the phrase checksum");
        assert!(!core::has_wallet(&dir), "failed restores leave no wallet behind");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The phase-1 CLI test wallet is the ground truth: a wallet restored
    /// from its phrase (rebuilt here from the master recorded in its own
    /// unsealed file) must land on the very address the official CLI made.
    /// The phrase and master are used only inside this process and are
    /// never printed.
    #[test]
    fn restore_reproduces_phase1_test_wallet_address() {
        let root = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
        let cli_wallet_path = root.join("../test-wallet/home/.orien/wallet");
        assert!(
            cli_wallet_path.is_file(),
            "phase-1 test wallet missing at {}",
            cli_wallet_path.display()
        );
        // Expected address, straight from the official CLI's wallet.
        let cli_wallet = orien_net::keys::Wallet::load(&cli_wallet_path).expect("load CLI wallet");
        let expected = cli_wallet.address().to_string();
        drop(cli_wallet);

        // The master the CLI recorded in its (unsealed, test-only) file.
        let raw = std::fs::read_to_string(&cli_wallet_path).expect("read CLI wallet file");
        let json: serde_json::Value = serde_json::from_str(&raw).expect("CLI wallet is JSON");
        let master_hex = json
            .get("master")
            .and_then(|m| m.as_str())
            .expect("phase-1 test wallet records its master");
        let master_bytes = hex_decode(master_hex);
        assert_eq!(master_bytes.len(), 32);
        let mut master = [0u8; 32];
        master.copy_from_slice(&master_bytes);

        // Phrase from that master, then restore through the app path.
        let phrase = orien_net::phrase::to_words(&master).join(" ");
        assert_eq!(
            orien_net::phrase::from_words(&phrase).expect("phrase must validate"),
            master,
            "phrase must round-trip to the same master"
        );
        let dir = temp_dir("phase1-restore");
        let restored = core::restore_wallet(&dir, &phrase).expect("restore phase-1 wallet");
        assert_eq!(
            restored.address().to_string(),
            expected,
            "restored address must match the official CLI's address"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// SECURITY-REVIEW-2 F2, kept under the no-lock design: a temp
    /// orphaned by a process that died mid-write must be swept by the
    /// startup path. `has_wallet` is the first bridge call the app
    /// makes (MainActivity.onCreate), so the sweep wired into the core
    /// entry points runs before any wallet operation.
    #[test]
    fn stale_temp_files_are_swept_at_startup() {
        let dir = temp_dir("sweep");
        // Plant a fake leftover under the exact name the phase-3a
        // builder used (.{name}.tmp-<suffix>), with dummy content.
        let stale = dir.join(format!(".{}.tmp-0123456789abcdef", core::WALLET_FILE_NAME));
        std::fs::write(&stale, b"dummy unsealed wallet stand-in").expect("plant stale temp");
        assert!(stale.is_file());
        // An unrelated file in the same dir must survive the sweep.
        let keep = dir.join("unrelated.txt");
        std::fs::write(&keep, b"keep me").expect("plant unrelated file");

        assert!(!core::has_wallet(&dir), "no real wallet in this dir");
        assert!(!stale.exists(), "stale temp must be swept");
        assert!(keep.is_file(), "unrelated files are not touched");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The v0.2.0 migration (§17): a sealed wallet is detected, the
    /// normal no-password load refuses it, a wrong migration password
    /// changes nothing, and the right one rewrites the file unsealed —
    /// after which the wallet loads with no password at all.
    #[test]
    fn sealed_wallet_migrates_with_one_password() {
        const OLD_PASSWORD: &str = "v020-wallet-password";
        let dir = temp_dir("migrate");
        let path = core::wallet_path(&dir);
        // A genuine v0.2.0-style wallet: created unsealed by upstream,
        // then sealed with a password (exactly what 3a did).
        let mut wallet = orien_net::keys::Wallet::from_master(&path, [11u8; 32], 1)
            .expect("write wallet");
        let address = wallet.address().to_string();
        wallet.set_password(Some(OLD_PASSWORD)).expect("seal wallet");
        drop(wallet);
        assert!(core::wallet_is_sealed(&dir), "fixture must be sealed");

        // The no-lock load path refuses it, with the stable message
        // the UI routes on.
        let err = core::load_wallet(&dir).err().expect("sealed wallet must not load");
        assert_eq!(err, "wallet is sealed");

        // Wrong password: refused, and the file stays sealed.
        let err = core::migrate_wallet(&dir, "not the password")
            .err()
            .expect("wrong migration password must fail");
        assert_eq!(err, "wrong password");
        assert!(core::wallet_is_sealed(&dir), "failed migration changes nothing");

        // Right password: migrates, file now unsealed, same address.
        let migrated = core::migrate_wallet(&dir, OLD_PASSWORD).expect("migrate");
        assert_eq!(migrated.address().to_string(), address);
        drop(migrated);
        assert!(!core::wallet_is_sealed(&dir), "seal must be gone after migration");
        let raw = std::fs::read_to_string(&path).expect("read migrated file");
        let json: serde_json::Value = serde_json::from_str(&raw).expect("migrated file is JSON");
        assert!(json.get("sealed").is_none(), "no sealed blob after migration");

        // And the normal path now loads it with no password.
        let loaded = core::load_wallet(&dir).expect("load after migration");
        assert_eq!(loaded.address().to_string(), address);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The fee schedule the UI quotes must be the pinned genesis rule
    /// itself: 0.1% of the amount, min 0.000001 ORN, max 1 ORN.
    #[test]
    fn fee_schedule_edges() {
        let genesis = super::pinned_genesis().expect("pinned genesis parses");
        // The pinned mainnet genesis carries the protocol's default fee.
        assert_eq!(genesis.fee, orien_ledger::Fees::default());
        assert_eq!(genesis.fee.min, 1_000);
        assert_eq!(genesis.fee.rate, 1_000);
        assert_eq!(genesis.fee.max, 1_000_000_000);
        let fee = |amount: u64| core::payment_fee(&genesis, amount);
        // Below the percentage's reach, the minimum applies.
        assert_eq!(fee(1), 1_000);
        assert_eq!(fee(999_999), 1_000);
        assert_eq!(fee(1_000_000), 1_000);
        // The percentage in the middle: 0.1%.
        assert_eq!(fee(1_000_000_000), 1_000_000); // 1 ORN -> 0.001 ORN
        assert_eq!(fee(100_000_000_000), 100_000_000); // 100 ORN -> 0.1 ORN
        // The maximum caps it.
        assert_eq!(fee(1_000_000_000_000), 1_000_000_000); // 1000 ORN -> 1 ORN
        assert_eq!(fee(10_000_000_000_000), 1_000_000_000);
        // MAX: amount + its fee fits, and one unit more would not.
        for spendable in [0i128, 1_000, 2_000, 1_001_000_000, 2_000_000_000, 123_456_789_123] {
            let amount = core::max_sendable(&genesis, spendable);
            if spendable <= 1_000 {
                assert_eq!(amount, 0, "nothing sendable from {spendable}");
            } else {
                assert!(
                    amount as i128 + fee(amount) as i128 <= spendable,
                    "amount {amount} + fee must fit {spendable}"
                );
                assert!(
                    (amount as i128 + 1) + fee(amount + 1) as i128 > spendable,
                    "one more unit than {amount} must not fit {spendable}"
                );
            }
        }
    }

    /// Address + amount parsing at the JNI boundary.
    #[test]
    fn address_and_amount_validation() {
        let dir = temp_dir("validate");
        let (wallet, _phrase) = core::create_wallet(&dir).expect("create wallet");
        let address = wallet.address().to_string();
        drop(wallet);
        // A real address parses, and surrounding whitespace is fine.
        assert_eq!(
            core::parse_address(&address).expect("own address parses").to_string(),
            address
        );
        assert!(core::parse_address(&format!("  {address}\n")).is_ok());
        // Malformed addresses are refused.
        assert!(core::parse_address("").is_err());
        assert!(core::parse_address(&address[..63]).is_err(), "too short");
        assert!(core::parse_address(&format!("{address}0")).is_err(), "too long");
        assert!(core::parse_address(&"z".repeat(64)).is_err(), "not hex");
        assert!(core::parse_address(&address.replace('a', " ")).is_err(), "inner space");
        // Amounts: digits only, u64-bounded.
        assert_eq!(core::parse_amount_units("0").unwrap(), 0);
        assert_eq!(core::parse_amount_units("1").unwrap(), 1);
        assert_eq!(core::parse_amount_units("1000000000").unwrap(), 1_000_000_000);
        assert!(core::parse_amount_units("").is_err());
        assert!(core::parse_amount_units("-5").is_err());
        assert!(core::parse_amount_units("1.5").is_err());
        assert!(core::parse_amount_units("10 ORN").is_err());
        assert!(core::parse_amount_units("18446744073709551616").is_err(), "overflow");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// End-to-end send on a local devnet: four real validators on
    /// localhost sockets (upstream `Node`, the same harness shape as
    /// orien-net's own devnet tests), two wallets made through this
    /// bridge's core, one funded by the devnet genesis. The send must
    /// go through the exact `send_payment_full` the JNI export calls,
    /// land final, and move amount + fee.
    #[test]
    fn devnet_end_to_end_send() {
        use orien_ledger::{Allocation, Genesis, ValidatorInfo};
        use orien_net::client::Client;
        use orien_net::keys::ValidatorKey;
        use orien_net::node::{Node, NodeConfig};
        use std::net::TcpListener;

        let dir = temp_dir("devnet");
        let dir_a = dir.join("a");
        let dir_b = dir.join("b");
        std::fs::create_dir_all(&dir_a).expect("dir a");
        std::fs::create_dir_all(&dir_b).expect("dir b");
        let (wallet_a, _phrase) = core::create_wallet(&dir_a).expect("create A");
        let address_a = wallet_a.address();
        let (wallet_b, _phrase_b) = core::create_wallet(&dir_b).expect("create B");
        let address_b = wallet_b.address();
        drop(wallet_a);
        drop(wallet_b);

        // Devnet genesis: A starts with 10 ORN; the fee rule is the
        // protocol default so the send exercises the real fee path.
        let keys: Vec<ValidatorKey> =
            (0..4).map(|i| ValidatorKey { seed: [i as u8 + 1; 32], height: 9 }).collect();
        let listeners: Vec<TcpListener> =
            (0..4).map(|_| TcpListener::bind("127.0.0.1:0").expect("bind")).collect();
        let endpoints: Vec<String> =
            listeners.iter().map(|l| l.local_addr().unwrap().to_string()).collect();
        let genesis = Genesis {
            network: "bridge-devnet".into(),
            validators: keys
                .iter()
                .zip(&endpoints)
                .enumerate()
                .map(|(i, (key, address))| ValidatorInfo {
                    name: format!("v{}", i + 1),
                    root: orien_crypto::keytree::KeyTree::generate(key.seed, key.height).root(),
                    height: key.height,
                    stake: 1,
                    address: address.clone(),
                })
                .collect(),
            allocations: vec![Allocation { account: address_a, amount: 10_000_000_000 }],
            epoch_seconds: 3600,
            epoch_payments: 50_000,
            start_time: std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_secs(),
            min_stake: 10_000,
            max_validators: 33,
            unstake_epochs: 168,
            fee: orien_ledger::Fees::default(),
            cap: 0,
            shares_per_epoch: 1_000,
            first_target: u64::MAX,
            bitcoin: None,
            randomx: None,
            seat_addresses: None,
        };

        let mut nodes = Vec::new();
        for (i, listener) in listeners.into_iter().enumerate() {
            let mut config = NodeConfig::new(genesis.clone(), keys[i].clone(), dir.join(format!("data-{i}")));
            config.batch_window = std::time::Duration::from_millis(2);
            config.sync_interval = std::time::Duration::from_millis(100);
            config.durable = false;
            config.close_pace = std::time::Duration::from_millis(60);
            nodes.push(Node::start(config, Some(listener)).expect("start validator"));
        }

        // Load A through the app path and send 1 ORN to B.
        let mut loaded_a = core::load_wallet(&dir_a).expect("load A");
        let outcome = core::send_payment_full(&mut loaded_a, &genesis, address_b, 1_000_000_000)
            .expect("send must not be refused");
        match outcome {
            core::SendOutcome::Final { order, .. } => {
                assert_eq!(order.seq, 0);
                assert_eq!(order.amount_units, 1_000_000_000);
                assert_eq!(order.fee_units, 1_000_000, "0.1% of 1 ORN");
            }
            core::SendOutcome::Pending { error, .. } => panic!("send stayed pending: {error}"),
            core::SendOutcome::Blocked { .. } => panic!("send was blocked"),
        }
        assert!(loaded_a.pending().is_none(), "a final payment leaves nothing pending");
        assert_eq!(loaded_a.next_seq(), 1);

        // Balances as the validators report them now: B holds the
        // payment; A holds the rest minus amount + fee.
        let client = Client::new(&genesis);
        client.follow();
        let status_b = client.account(&address_b, 0);
        assert_eq!(status_b.spendable, Some(1_000_000_000), "B received 1 ORN");
        let status_a = client.account(&address_a, 1);
        assert_eq!(
            status_a.spendable,
            Some(10_000_000_000 - 1_000_000_000 - 1_000_000),
            "A paid amount + fee"
        );

        for node in nodes {
            node.stop();
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// §18.6: the Sending screen's parallel poll, against a local
    /// network: waiting before signing, waiting while signed but
    /// unsubmitted, and a proven final once the usual finish path
    /// lands the payment (number used + agreed balance down).
    #[test]
    fn devnet_payment_state_poll() {
        use orien_ledger::{Allocation, Genesis, Kind, ValidatorInfo};
        use orien_net::client::Client;
        use orien_net::keys::ValidatorKey;
        use orien_net::node::{Node, NodeConfig};
        use std::net::TcpListener;

        let dir = temp_dir("paystate");
        let dir_a = dir.join("a");
        let dir_b = dir.join("b");
        std::fs::create_dir_all(&dir_a).expect("dir a");
        std::fs::create_dir_all(&dir_b).expect("dir b");
        let (wallet_a, _phrase) = core::create_wallet(&dir_a).expect("create A");
        let address_a = wallet_a.address();
        let (wallet_b, _phrase_b) = core::create_wallet(&dir_b).expect("create B");
        let address_b = wallet_b.address();
        drop(wallet_a);
        drop(wallet_b);

        let keys: Vec<ValidatorKey> =
            (0..4).map(|i| ValidatorKey { seed: [i as u8 + 1; 32], height: 9 }).collect();
        let listeners: Vec<TcpListener> =
            (0..4).map(|_| TcpListener::bind("127.0.0.1:0").expect("bind")).collect();
        let endpoints: Vec<String> =
            listeners.iter().map(|l| l.local_addr().unwrap().to_string()).collect();
        let genesis = Genesis {
            network: "bridge-devnet".into(),
            validators: keys
                .iter()
                .zip(&endpoints)
                .enumerate()
                .map(|(i, (key, address))| ValidatorInfo {
                    name: format!("v{}", i + 1),
                    root: orien_crypto::keytree::KeyTree::generate(key.seed, key.height).root(),
                    height: key.height,
                    stake: 1,
                    address: address.clone(),
                })
                .collect(),
            allocations: vec![Allocation { account: address_a, amount: 10_000_000_000 }],
            epoch_seconds: 3600,
            epoch_payments: 50_000,
            start_time: std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_secs(),
            min_stake: 10_000,
            max_validators: 33,
            unstake_epochs: 168,
            fee: orien_ledger::Fees::default(),
            cap: 0,
            shares_per_epoch: 1_000,
            first_target: u64::MAX,
            bitcoin: None,
            randomx: None,
            seat_addresses: None,
        };
        let mut nodes = Vec::new();
        for (i, listener) in listeners.into_iter().enumerate() {
            let mut config =
                NodeConfig::new(genesis.clone(), keys[i].clone(), dir.join(format!("data-{i}")));
            config.batch_window = std::time::Duration::from_millis(2);
            config.sync_interval = std::time::Duration::from_millis(100);
            config.durable = false;
            config.close_pace = std::time::Duration::from_millis(60);
            nodes.push(Node::start(config, Some(listener)).expect("start validator"));
        }

        let before = Some(10_000_000_000i128);
        // Nothing signed yet: payment #0 is waiting on its number.
        assert_eq!(
            core::payment_state_on(&genesis, &address_a, 0, 1_000_000_000, before),
            core::PaymentState::Waiting { can_finish: None }
        );

        // Sign (upstream persists it) but do not submit: still
        // waiting, and the poll — which never sees the wallet —
        // cannot mistake it for anything else.
        let mut loaded_a = core::load_wallet(&dir_a).expect("load A");
        loaded_a.accept_fee(genesis.fee);
        let client = Client::new(&genesis);
        client.follow();
        let status = client.account(&address_a, loaded_a.next_seq());
        let signed = loaded_a
            .sign(
                Kind::Payment,
                0,
                address_b,
                1_000_000_000,
                status.signer.as_ref(),
                &genesis.id(),
            )
            .expect("sign");
        assert_eq!(
            core::payment_state_on(&genesis, &address_a, 0, 1_000_000_000, before),
            core::PaymentState::Waiting { can_finish: None }
        );

        // Finish through the usual path: now the poll proves final.
        match core::finish_payment(&client, &mut loaded_a, &signed) {
            core::SendOutcome::Final { .. } => {}
            core::SendOutcome::Pending { error, .. } => panic!("finish stayed pending: {error}"),
            core::SendOutcome::Blocked { .. } => panic!("finish was blocked"),
        }
        assert_eq!(
            core::payment_state_on(&genesis, &address_a, 0, 1_000_000_000, before),
            core::PaymentState::Final
        );

        for node in nodes {
            node.stop();
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
}
