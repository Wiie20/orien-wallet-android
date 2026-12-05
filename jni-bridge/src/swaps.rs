//! Phase A+B (PROTOCOL.md section 18): direct SOL swaps.
//!
//! Phase A is the Orien-side escrow surface: [BridgeOrien] implements
//! the upstream swap crate's `Orien` trait on this bridge's wallet,
//! and [send_order_full] generalises the frozen payment path to any
//! order kind (Lock and Claim included) with the same discipline —
//! persist before sign, exactly one order, an unknown outcome
//! resumes the SAME order, never a duplicate. `send_payment_full`
//! itself is untouched.
//!
//! Phase B is the swap itself plus the board: the upstream
//! `orien-swap` crate's `SolSwap` state machine (the same code the
//! official desktop wallet links) drives the HTLC flow; the Solana
//! leg goes through the crate's own `Solana` client (majority-of-
//! services reads, the orien-lock program); the board client mirrors
//! the desktop wallet's market API calls. A kept swap holds its
//! secret inside the `SolSwap` state, so `sol-swaps.json` lives in
//! the app's private storage, unsealed, exactly like the wallet file
//! under the owner's no-lock decision (section 17).

use std::cell::RefCell;
use std::path::Path;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use orien_crypto::Hash32;
use orien_ledger::{Genesis, Kind};
use orien_net::client::Client;
use orien_net::keys::Wallet;
use orien_net::store::write_replacing;
use orien_swap::sol::{SolOffer, SolReply, SolStage, SolSwap};
use orien_swap::solana::Solana;
use orien_swap::swap::{LockRef, LockState, Orien, Role, Waiting};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::core::{self, PendingOrder, SendOutcome};
use crate::{dir_arg, err_json, jni_json, ok_json, pinned_genesis, state};

/// The Solana cluster the real app swaps on. (The desktop wallet's
/// test copies use devnet; this app's swaps are mainnet, like its
/// wallet.)
pub const CLUSTER: &str = "mainnet";

fn unix_now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// Format billionths as an ORN amount with up to 9 decimals (the
/// bridge's display convention, mirrored here so the swap views read
/// like the rest of the app).
fn orn_text(units: u64) -> String {
    let whole = units / 1_000_000_000;
    let frac = units % 1_000_000_000;
    if frac == 0 {
        return whole.to_string();
    }
    let mut text = format!("{whole}.{frac:09}");
    while text.ends_with('0') {
        text.pop();
    }
    text
}

/// Format lamports as a SOL amount with up to 9 decimals (upstream's
/// `show_sol` convention).
fn sol_text(lamports: u64) -> String {
    orn_text(lamports)
}

// ---------------------------------------------------------------------------
// Phase A — the Orien side of a swap
// ---------------------------------------------------------------------------

/// Send any order kind under the frozen-send discipline: the desktop
/// wallet's `send_order_at`, rebuilt on this bridge's core helpers
/// (which mirror the official CLI). `at` pins the order to one
/// account number (a swap lock must be made under its reserved
/// number and no other). Refusals that happen BEFORE anything is
/// signed are `Err`; a signed-but-unfinished outcome is reported,
/// never re-signed.
pub(crate) fn send_order_full(
    wallet: &mut Wallet,
    genesis: &Genesis,
    kind: Kind,
    to: Hash32,
    amount: u64,
    at: Option<u64>,
) -> Result<SendOutcome, String> {
    send_order_round(wallet, genesis, kind, to, amount, at, 0)
}

fn send_order_round(
    wallet: &mut Wallet,
    genesis: &Genesis,
    kind: Kind,
    to: Hash32,
    amount: u64,
    at: Option<u64>,
    round: u8,
) -> Result<SendOutcome, String> {
    if round > 3 {
        return Err("the wallet kept finishing earlier orders; try again".into());
    }
    if [orien_ledger::MINT, orien_ledger::REWARDS, orien_ledger::FEES, orien_ledger::FORFEITED]
        .contains(&to)
    {
        return Err("that address belongs to the network itself, and nobody can pay it".into());
    }
    let claiming = matches!(kind, Kind::Claim { .. });
    wallet.accept_fee(genesis.fee);
    let network = genesis.id();
    let client = Client::new(genesis);
    client.follow();
    let status = core::read_account(&client, wallet)?;
    let seq = status.seq;
    core::drop_cancelled(wallet, &status);

    // An order this wallet signed in an earlier run may have gone
    // through since. If it is the very order asked for now, sending
    // it again would act twice.
    if let Some(earlier) = core::settle_earlier(wallet, &status) {
        if earlier.order.kind == kind && earlier.order.to == to && earlier.order.amount == amount {
            return Ok(SendOutcome::Final {
                order: core::pending_of(&earlier),
                votes: None,
                confirmations: None,
                in_checkpoint: None,
                note: Some(
                    "that order was already made final earlier; nothing more was signed"
                        .to_string(),
                ),
            });
        }
    }

    let waiting = core::unfinished_list(&client, wallet, &status);
    // The same one-time-key guard as the payment path: a vote no
    // validator can back with an order this wallet signed means the
    // key for this number may be in use elsewhere; never sign.
    if status.locks.iter().any(|lock| !waiting.iter().any(|p| p.digest == *lock)) {
        return Err(
            "validators have voted on an order with this number, but none of them could \
             show an order signed with this wallet's key. Signing now could reuse a \
             one-time key, so this wallet will not. Check the balance and try again."
                .to_string(),
        );
    }
    match waiting.as_slice() {
        [] => {
            if let Some(at) = at {
                if at != seq {
                    return Err(format!(
                        "order number {at} is not this account's next (#{seq}); \
                         the lock may already be made"
                    ));
                }
            }
            if !claiming {
                // A claim is paid out of the escrow itself, so it
                // needs no balance; locks and payments do.
                let fee = genesis.fee.on(&kind, amount);
                match status.spendable {
                    Some(balance) if balance < amount as i128 + fee as i128 => {
                        return Err(format!(
                            "insufficient funds: this order is {amount} billionths ORN \
                             with a {fee} billionth fee, and the balance the validators \
                             agree on is {balance} billionths"
                        ));
                    }
                    None => {
                        return Err(
                            "too few validators are caught up on this account; try again shortly"
                                .to_string(),
                        );
                    }
                    _ => {}
                }
            }
            // Sign ONCE. Upstream persists the signed order (and the
            // spent key record) to the wallet file before returning.
            let signed = wallet
                .sign(kind, seq, to, amount, status.signer.as_ref(), &network)
                .map_err(|e| format!("could not sign the order: {e}"))?;
            Ok(core::finish_payment(&client, wallet, &signed))
        }
        // The order asked for is already signed, by this wallet or
        // another copy of it. Finish that one: signing again is
        // neither needed nor safe.
        [one]
            if one.signed.order.kind == kind
                && one.signed.order.to == to
                && one.signed.order.amount == amount =>
        {
            if wallet.pending().is_none_or(|own| own.order != one.signed.order) {
                wallet
                    .adopt(&one.signed, &network)
                    .map_err(|e| format!("could not take over the signed order: {e}"))?;
            }
            let signed = one.signed.clone();
            Ok(core::finish_payment(&client, wallet, &signed))
        }
        // A different order of this wallet's is unfinished at the
        // current number and can still finish: finish it first, then
        // sign the requested one at the next number (the desktop
        // wallet's `earlier` round).
        [one] if client.can_still_finish(&waiting, one) => {
            if wallet.pending().is_none_or(|own| own.order != one.signed.order) {
                wallet
                    .adopt(&one.signed, &network)
                    .map_err(|e| format!("could not take over the signed order: {e}"))?;
            }
            let signed = one.signed.clone();
            match core::finish_payment(&client, wallet, &signed) {
                SendOutcome::Final { .. } => {
                    send_order_round(wallet, genesis, kind, to, amount, at, round + 1)
                }
                outcome => Ok(outcome),
            }
        }
        several => {
            let mut order = core::pending_of(&several[0].signed);
            order.can_finish = Some(client.can_still_finish(several, &several[0]));
            Ok(SendOutcome::Blocked { locked: core::is_locked(&client, several), order })
        }
    }
}

/// What a swap does with a blocked account, in words for the swap's
/// problem line.
fn blocked_text(order: &PendingOrder, locked: bool) -> String {
    if locked {
        format!(
            "payment #{} is locked in this wallet and cannot be finished from here; \
             the next hourly checkpoint cancels it and frees the account",
            order.seq
        )
    } else {
        format!(
            "payment #{} is signed but not final; finish it from the pending banner \
             on the home screen first",
            order.seq
        )
    }
}

/// The swap crate's view of this wallet — the desktop wallet's
/// `AppOrien`, rebuilt on the bridge's client-per-call pattern. The
/// wallet sits behind a RefCell because the trait's methods take
/// `&self` while signing needs `&mut`; every call happens on one
/// thread under the bridge's wallet lock, so this never contends.
pub struct BridgeOrien<'a> {
    wallet: RefCell<&'a mut Wallet>,
    genesis: &'a Genesis,
}

impl<'a> BridgeOrien<'a> {
    pub fn new(wallet: &'a mut Wallet, genesis: &'a Genesis) -> Self {
        BridgeOrien { wallet: RefCell::new(wallet), genesis }
    }

    fn client(&self) -> Client {
        // Reads only (epoch, account views, lock proofs): the
        // followed-client cache (§19) makes the swap driver's
        // polling cheap. Lock/claim submission goes through
        // send_order_full, which keeps its own fresh client.
        core::followed_client(self.genesis)
    }
}

impl Orien for BridgeOrien<'_> {
    fn network(&self) -> String {
        self.genesis.network.clone()
    }

    fn me(&self) -> Hash32 {
        self.wallet.borrow().address()
    }

    fn epoch(&self) -> anyhow::Result<u64> {
        Ok(self.client().epoch())
    }

    fn latest_epoch(&self) -> anyhow::Result<u64> {
        let client = self.client();
        let head = client.head();
        let passed = unix_now().saturating_sub(head.time) / self.genesis.epoch_seconds.max(1);
        Ok(head.epoch + passed)
    }

    fn epoch_seconds(&self) -> u64 {
        self.genesis.epoch_seconds
    }

    fn next_seq(&self) -> anyhow::Result<u64> {
        let wallet = self.wallet.borrow();
        let client = self.client();
        let status = core::read_account(&client, &wallet).map_err(anyhow::Error::msg)?;
        let mut seq = status.seq;
        // A signed-but-unfinished order already holds its number; a
        // new lock is reserved the number after it (and
        // `send_order_full` finishes the earlier one first).
        if let Some(pending) = wallet.pending() {
            if pending.order.seq >= seq {
                seq = pending.order.seq + 1;
            }
        }
        Ok(seq)
    }

    fn proven(&self, lock: &LockRef) -> anyhow::Result<LockState> {
        let proven = self
            .client()
            .proven_lock(&lock.from, lock.seq)
            .ok_or_else(|| anyhow::anyhow!("the lock isn't proven yet"))?;
        Ok(LockState {
            epoch: proven.epoch,
            waiting: proven.made.map(|escrow| Waiting {
                to: escrow.to,
                amount: escrow.amount,
                hash: escrow.hash,
                until: escrow.until,
            }),
            secret: proven.secret,
        })
    }

    fn lock(
        &self,
        seq: u64,
        to: &Hash32,
        amount: u64,
        hash: [u8; 32],
        until: u64,
    ) -> anyhow::Result<LockRef> {
        let me = self.me();
        let mut wallet = self.wallet.borrow_mut();
        let kind = Kind::Lock { hash, until };
        match send_order_full(&mut wallet, self.genesis, kind, *to, amount, Some(seq))
            .map_err(anyhow::Error::msg)?
        {
            SendOutcome::Final { order, .. } => Ok(LockRef { from: me, seq: order.seq }),
            SendOutcome::Pending { order, .. } => Err(anyhow::Error::msg(format!(
                "payment #{} is signed but not final yet; the swap picks it up again \
                 on the next check — it is never signed twice",
                order.seq
            ))),
            SendOutcome::Blocked { order, locked } => {
                Err(anyhow::Error::msg(blocked_text(&order, locked)))
            }
        }
    }

    fn claim(
        &self,
        lock: &LockRef,
        payee: &Hash32,
        amount: u64,
        secret: [u8; 32],
    ) -> anyhow::Result<()> {
        let mut wallet = self.wallet.borrow_mut();
        let kind = Kind::Claim { from: lock.from, seq: lock.seq, secret };
        match send_order_full(&mut wallet, self.genesis, kind, *payee, amount, None)
            .map_err(anyhow::Error::msg)?
        {
            SendOutcome::Final { .. } => Ok(()),
            SendOutcome::Pending { order, .. } => Err(anyhow::Error::msg(format!(
                "payment #{} is signed but not final yet; the swap picks it up again \
                 on the next check — it is never signed twice",
                order.seq
            ))),
            SendOutcome::Blocked { order, locked } => {
                Err(anyhow::Error::msg(blocked_text(&order, locked)))
            }
        }
    }

    fn still_waiting(&self, lock: &LockRef) -> anyhow::Result<Option<bool>> {
        let locked = self.client().locked(&lock.from, lock.seq, &[0; 32]);
        if locked.answered == 0 {
            return Err(anyhow::anyhow!("no validator could be reached"));
        }
        if locked.secret.is_some() {
            return Ok(Some(false));
        }
        if locked.agreed {
            return Ok(Some(locked.waiting.is_some()));
        }
        Ok(None)
    }
}

// ---------------------------------------------------------------------------
// The kept swaps: SolSwap state machines, saved after every step
// ---------------------------------------------------------------------------

const SWAPS_FILE: &str = "sol-swaps.json";

/// One swap as this phone keeps it. The `swap` inside holds the
/// swap's secret and one-time keys: this file is private storage,
/// written with the store's private write, never backed up
/// (allowBackup=false), exactly like the wallet file (section 18.4).
#[derive(Clone, Serialize, Deserialize)]
pub struct Kept {
    /// Hex of the swap's lock hash: its name everywhere.
    pub id: String,
    pub swap: SolSwap,
    /// The offer code, once the ORN are locked (the seller shares it
    /// with the buyer, or posts it to the board).
    #[serde(default)]
    pub offer: Option<String>,
    /// The buyer's reply code (shared with the seller, or posted).
    #[serde(default)]
    pub reply: Option<String>,
    /// The last problem a step met, for the screen to show.
    #[serde(default)]
    pub problem: Option<String>,
    /// Unix seconds this swap was made on this phone.
    pub created: u64,
    /// The board offer's number, when this swap runs one.
    #[serde(default)]
    pub board: Option<i64>,
    /// SOL arrived so far at the buyer's one-time pay address.
    #[serde(default)]
    pub arrived: u64,
}

impl Kept {
    fn new(swap: SolSwap) -> Kept {
        Kept {
            id: swap.hash.iter().map(|byte| format!("{byte:02x}")).collect(),
            swap,
            offer: None,
            reply: None,
            problem: None,
            created: unix_now(),
            board: None,
            arrived: 0,
        }
    }
}

pub fn swaps_load(dir: &Path) -> Vec<Kept> {
    std::fs::read(dir.join(SWAPS_FILE))
        .ok()
        .and_then(|bytes| serde_json::from_slice(&bytes).ok())
        .unwrap_or_default()
}

pub fn swaps_save(dir: &Path, kept: &[Kept]) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(kept).map_err(|e| e.to_string())?;
    write_replacing(&dir.join(SWAPS_FILE), &bytes, true).map_err(|e| e.to_string())
}

/// The stage key and the plain status sentence for a swap — the
/// desktop wallet's own words for the same stages.
fn stage_status(swap: &SolSwap) -> (&'static str, String) {
    let sol = sol_text(swap.lamports);
    match (&swap.role, &swap.stage) {
        (Role::Seller, SolStage::Preparing) => {
            ("locking", "Locking your ORN for the buyer.".to_string())
        }
        (Role::Seller, SolStage::WaitingForReply) => (
            "reply",
            "Accepted: your ORN are locked for the buyer. Waiting for them to pay.".to_string(),
        ),
        (Role::Seller, SolStage::WaitingForSol) => (
            "paying",
            "The buyer is paying. This app takes the SOL as soon as it's locked, \
             usually within a minute."
                .to_string(),
        ),
        (Role::Seller, SolStage::Claiming) => {
            ("claiming", format!("Paid: {sol} SOL is on its way to your SOL address."))
        }
        (Role::Seller, SolStage::Done) => {
            ("done", format!("Done: {sol} SOL is in your SOL wallet."))
        }
        (Role::Buyer, SolStage::WaitingForPayment) => (
            "pay",
            format!(
                "The seller accepted. Send exactly {} SOL from your SOL wallet to the \
                 address below. This app sees it by itself.",
                sol_text(swap.to_pay)
            ),
        ),
        (Role::Buyer, SolStage::Locking) => {
            ("locking", "Payment received. Locking it for the swap.".to_string())
        }
        (Role::Buyer, SolStage::WaitingForSecret) => (
            "confirming",
            "Your SOL is locked for the seller. Their wallet takes it and your ORN \
             arrive, usually within a minute."
                .to_string(),
        ),
        (Role::Buyer, SolStage::ClaimingOrn) => {
            ("claim", "The seller took the SOL. Claiming your ORN.".to_string())
        }
        (Role::Buyer, SolStage::Refunding) => (
            "refunding",
            "The seller didn't take the SOL in time. Sending it back to your SOL wallet."
                .to_string(),
        ),
        (Role::Buyer, SolStage::Done) if swap.orn_claimed => (
            "done",
            "Done: the ORN are in your wallet, and anything left over went back to \
             your SOL wallet."
                .to_string(),
        ),
        (Role::Buyer, SolStage::Done) => {
            ("done", "Done: your SOL went back to your SOL wallet.".to_string())
        }
        (_, SolStage::Cancelled { why }) => ("cancelled", format!("Stopped: {why}.")),
        // Any stage/role pairing without its own sentence above
        // (e.g. a buyer whose swap is still being prepared) used to
        // render an EMPTY status line (§22 fix) — say plainly that
        // the app is working on it instead.
        _ => (
            "locking",
            "Working on it — this app moves the swap forward by itself. \
                Check again in a moment."
                .to_string(),
        ),
    }
}

/// One swap as the screens show it: the desktop wallet's view keys,
/// plus the codes, the lock's name and the deadlines.
pub fn swap_view(kept: &Kept) -> Value {
    let swap = &kept.swap;
    let (stage, status) = stage_status(swap);
    let paying = swap.role == Role::Buyer && swap.stage == SolStage::WaitingForPayment;
    json!({
        "id": kept.id,
        "coin": "sol",
        "role": if swap.role == Role::Seller { "sell" } else { "buy" },
        "stage": stage,
        "status": status,
        "orn": orn_text(swap.orn),
        "orn_units": swap.orn.to_string(),
        "sol": sol_text(swap.lamports),
        "lamports": swap.lamports.to_string(),
        "pay_to": if paying { swap.pay_address().ok() } else { None },
        "pay_link": if paying { swap.pay_link().ok() } else { None },
        "pay_amount": if paying { Some(sol_text(swap.to_pay)) } else { None },
        "pay_amount_lamports": if paying { Some(swap.to_pay.to_string()) } else { None },
        "arrived": if paying && kept.arrived > 0 { Some(sol_text(kept.arrived)) } else { None },
        "arrived_lamports": if paying && kept.arrived > 0 { Some(kept.arrived.to_string()) } else { None },
        "payout": if swap.role == Role::Seller { Some(swap.payout.clone()) } else { None },
        "refund": if swap.role == Role::Buyer { Some(swap.refund.clone()) } else { None },
        "paid": swap.role == Role::Buyer && !paying
            && !matches!(swap.stage, SolStage::Cancelled { .. }),
        "orn_claimed": swap.orn_claimed,
        "offer_code": kept.offer,
        "reply_code": kept.reply,
        "problem": kept.problem,
        "created": kept.created,
        "board": kept.board.is_some(),
        "board_id": kept.board,
        "finished": swap.finished(),
        "lock_name": swap.lock.map(|lock| format!("{}:{}", lock.from, lock.seq)),
        "until_epoch": swap.until,
        "sol_deadline": swap.deadline,
    })
}

/// Move one kept swap as far as it goes now, over a given Solana
/// side (the real client in the app; a pretend one in the tests).
fn step_kept(kept: &mut Kept, wallet: &mut Wallet, genesis: &Genesis, sol: &dyn orien_swap::sol::Sol) {
    let orien = BridgeOrien::new(wallet, genesis);
    kept.problem = kept.swap.step(sol, &orien).err().map(|error| error.to_string());
    if kept.offer.is_none() {
        if let Ok(offer) = kept.swap.offer(genesis.network.clone()) {
            kept.offer = Some(offer.code());
        }
    }
    if kept.swap.role == Role::Buyer && kept.swap.stage == SolStage::WaitingForPayment {
        if let Ok(pay_address) = kept.swap.pay_address() {
            if let Ok(pubkey) = orien_swap::solana::address(&pay_address) {
                if let Ok(balance) = sol.balance(&pubkey) {
                    kept.arrived = balance;
                }
            }
        }
    }
}

/// Start selling ORN for SOL to a named buyer (the manual, code-based
/// flow). The swap — with its secret — is saved BEFORE the first
/// step signs the lock, mirroring the wallet's persist-before-sign.
pub fn swap_sell_new(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    buyer_text: &str,
    orn: u64,
    lamports: u64,
    payout: &str,
) -> Result<Value, String> {
    let buyer = core::parse_address(buyer_text)?;
    let fee_secret = wallet.solana_secret();
    let swap = {
        let orien = BridgeOrien::new(wallet, genesis);
        SolSwap::sell(&orien, CLUSTER, buyer, orn, lamports, payout, &fee_secret)
            .map_err(|error| error.to_string())?
    };
    let mut kept = Kept::new(swap);
    let mut all = swaps_load(dir);
    all.push(kept.clone());
    swaps_save(dir, &all)?;
    let sol = Solana::mainnet();
    step_kept(&mut kept, wallet, genesis, &sol);
    if let Some(saved) = all.iter_mut().find(|saved| saved.id == kept.id) {
        *saved = kept.clone();
    }
    swaps_save(dir, &all)?;
    Ok(swap_view(&kept))
}

/// Start buying from a seller's offer code (the manual flow). The
/// swap — with its one-time keys — is saved before anything else
/// happens; the reply code is in the returned view to share.
pub fn swap_buy_new(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    code: &str,
    refund: &str,
) -> Result<Value, String> {
    let offer = SolOffer::read(code.trim()).map_err(|error| error.to_string())?;
    let sol = Solana::mainnet();
    let (swap, reply) = {
        let orien = BridgeOrien::new(wallet, genesis);
        SolSwap::buy(&orien, &sol, CLUSTER, &offer, refund).map_err(|error| error.to_string())?
    };
    let mut kept = Kept::new(swap);
    kept.reply = Some(reply.code());
    let mut all = swaps_load(dir);
    all.push(kept.clone());
    swaps_save(dir, &all)?;
    Ok(swap_view(&kept))
}

/// Accept a buyer's reply code on a kept sale, then step once.
pub fn swap_accept(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    id: &str,
    code: &str,
) -> Result<Value, String> {
    let reply = SolReply::read(code.trim()).map_err(|error| error.to_string())?;
    let mut all = swaps_load(dir);
    let index = all
        .iter()
        .position(|kept| kept.id == id)
        .ok_or_else(|| "that swap is not on this phone".to_string())?;
    all[index]
        .swap
        .accept(&reply)
        .map_err(|error| error.to_string())?;
    swaps_save(dir, &all)?;
    let sol = Solana::mainnet();
    step_kept(&mut all[index], wallet, genesis, &sol);
    swaps_save(dir, &all)?;
    Ok(swap_view(&all[index]))
}

/// Move every unfinished swap along, saving after each (the desktop
/// wallet's step-all discipline).
pub fn swap_step_all(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
) -> Result<Vec<Value>, String> {
    let sol = Solana::mainnet();
    swap_step_all_with(dir, wallet, genesis, &sol)
}

pub(crate) fn swap_step_all_with(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    sol: &dyn orien_swap::sol::Sol,
) -> Result<Vec<Value>, String> {
    let mut all = swaps_load(dir);
    for index in 0..all.len() {
        if all[index].swap.finished() {
            continue;
        }
        step_kept(&mut all[index], wallet, genesis, sol);
        swaps_save(dir, &all)?;
    }
    Ok(all.iter().map(swap_view).collect())
}

/// Remove a finished swap's record (its secret goes with it).
pub fn swap_discard(dir: &Path, id: &str) -> Result<(), String> {
    let mut all = swaps_load(dir);
    let index = all
        .iter()
        .position(|kept| kept.id == id)
        .ok_or_else(|| "that swap is not on this phone".to_string())?;
    if !all[index].swap.finished() {
        return Err("only a finished swap can be removed".into());
    }
    all.remove(index);
    swaps_save(dir, &all)
}

// ---------------------------------------------------------------------------
// The swap board: the market API the desktop wallet uses. The board
// holds no coins for direct swaps — it is a bulletin board plus a
// postbox for offer/reply codes (SWAP-RESEARCH.md section 2).
// ---------------------------------------------------------------------------

const BOARD_BASE: &str = "https://orien.network";
const BOARD_COOKIE: &str = "orien_market";
const BOARD_FILE: &str = "board.json";

/// One of this app's board swaps, as the app remembers it.
#[derive(Clone, Serialize, Deserialize)]
pub struct BoardLink {
    /// The offer's number on the board.
    pub offer: i64,
    pub selling: bool,
    /// The seller's SOL payout address, or the buyer's refund address.
    pub sol_address: String,
    /// The swap this app runs for it, once there is one.
    #[serde(default)]
    pub swap: Option<String>,
    /// Marked finished on the board.
    #[serde(default)]
    pub finished: bool,
}

#[derive(Default, Serialize, Deserialize)]
struct BoardSaved {
    /// The session cookie's value; private, like the wallet.
    cookie: Option<String>,
    email: Option<String>,
    #[serde(default)]
    links: Vec<BoardLink>,
    /// This app's own name for itself on the board, made up once: of
    /// all the account's devices, only the one that claimed a taken
    /// offer runs it, so two can never lock the same ORN twice.
    #[serde(default)]
    device: Option<String>,
}

fn board_load(dir: &Path) -> BoardSaved {
    std::fs::read(dir.join(BOARD_FILE))
        .ok()
        .and_then(|bytes| serde_json::from_slice(&bytes).ok())
        .unwrap_or_default()
}

fn board_save(dir: &Path, saved: &BoardSaved) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(saved).map_err(|e| e.to_string())?;
    write_replacing(&dir.join(BOARD_FILE), &bytes, true).map_err(|e| e.to_string())
}

/// This app's device name, made up and saved the first time it's
/// wanted. (The desktop uses getrandom; on this platform reading
/// /dev/urandom is the same source.)
fn board_device(dir: &Path) -> Result<String, String> {
    let mut saved = board_load(dir);
    if let Some(device) = &saved.device {
        return Ok(device.clone());
    }
    use std::io::Read;
    let mut bytes = [0u8; 16];
    std::fs::File::open("/dev/urandom")
        .and_then(|mut file| file.read_exact(&mut bytes))
        .map_err(|e| format!("could not make this device's board name: {e}"))?;
    let device: String = bytes.iter().map(|byte| format!("{byte:02x}")).collect();
    saved.device = Some(device.clone());
    board_save(dir, &saved)?;
    Ok(device)
}

/// A board call that failed: the session is gone, or the board said
/// (or couldn't be asked) something.
pub(crate) enum BoardFail {
    SignIn,
    Said(String),
}

pub(crate) fn board_err(fail: BoardFail) -> String {
    match fail {
        BoardFail::SignIn => "signin: sign in to the swap board".into(),
        BoardFail::Said(text) => text,
    }
}

fn capital(text: &str) -> String {
    let mut chars = text.chars();
    let mut out: String = chars.next().map(|c| c.to_uppercase().collect()).unwrap_or_default();
    out.extend(chars);
    if !out.ends_with('.') {
        out.push('.');
    }
    out
}

/// Asks the board, sending the session cookie and keeping any
/// renewed one (the desktop wallet's `call`, verbatim in behaviour).
pub(crate) fn board_call(
    dir: &Path,
    method: &str,
    path: &str,
    body: Option<Value>,
) -> Result<Value, BoardFail> {
    let mut saved = board_load(dir);
    let agent = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(15))
        .user_agent("orien-wallet")
        .build();
    let mut request = agent.request(method, &format!("{BOARD_BASE}/api/market{path}"));
    if let Some(cookie) = &saved.cookie {
        request = request.set("Cookie", &format!("{BOARD_COOKIE}={cookie}"));
    }
    let answer = match body {
        Some(body) => request.send_json(body),
        None => request.call(),
    };
    let response = match answer {
        Ok(response) => response,
        // §35: the desktop's referrals special case — a board
        // that doesn't know the endpoint answers 404, and the
        // program simply reads as not open yet.
        Err(ureq::Error::Status(404, _)) if path == "/me/referrals" && method == "GET" => {
            return Ok(json!({ "active": false, "open": false }));
        }
        Err(ureq::Error::Status(401, _)) => {
            if saved.cookie.take().is_some() {
                let _ = board_save(dir, &saved);
            }
            return Err(BoardFail::SignIn);
        }
        Err(ureq::Error::Status(_, response)) => {
            let said = response
                .into_json::<Value>()
                .ok()
                .and_then(|value| value["error"].as_str().map(capital));
            return Err(BoardFail::Said(said.unwrap_or_else(|| {
                "Orien Network couldn't do that just now. Try again in a moment.".into()
            })));
        }
        Err(_) => {
            return Err(BoardFail::Said(
                "Orien Network can't be reached. Check your internet connection.".into(),
            ))
        }
    };
    let renewed = response.all("set-cookie").into_iter().find_map(|header| {
        let (pair, _) = header.split_once(';').unwrap_or((header, ""));
        let (name, value) = pair.trim().split_once('=')?;
        (name == BOARD_COOKIE).then(|| value.to_string())
    });
    if let Some(value) = renewed {
        saved.cookie = (!value.is_empty()).then_some(value);
        board_save(dir, &saved).map_err(BoardFail::Said)?;
    }
    response
        .into_json()
        .map_err(|_| BoardFail::Said("The swap board sent an answer this app can't read.".into()))
}

/// The open SOL offers (sell and buy), as the board answers them.
pub fn board_offers(dir: &Path) -> Result<Value, String> {
    let mut answer =
        board_call(dir, "GET", "/swaps?coins=sol&sides=sell,buy", None).map_err(board_err)?;
    answer["base"] = json!(BOARD_BASE);
    Ok(answer)
}

/// Completed swaps, with the prices they actually traded at.
pub fn board_history(dir: &Path) -> Result<Value, String> {
    board_call(dir, "GET", "/swaps/history", None).map_err(board_err)
}

/// Who is signed in on this device.
pub fn board_me(dir: &Path) -> Result<Value, String> {
    if board_load(dir).cookie.is_none() {
        return Ok(json!({ "signed_in": false }));
    }
    match board_call(dir, "GET", "/me", None) {
        Ok(me) => Ok(json!({
            "signed_in": true,
            "name": me["account"]["name"],
            "email": board_load(dir).email,
        })),
        Err(BoardFail::SignIn) => Ok(json!({ "signed_in": false })),
        Err(fail) => Err(board_err(fail)),
    }
}

/// Your rigs (§45, v0.9.10): the signed-in account's mining
/// machines, exactly as the board answers GET /rigs — the bridge
/// passes the payload through untouched apart from the signed_in
/// marker, and the UI derives every displayed figure from it.
/// DISPLAY ONLY: this surface reads the list and nothing else —
/// no pairing code is requested, no rig is renamed or removed,
/// and this app never reports itself as a rig (the desktop's
/// /rigs/code, PUT/DELETE /rigs/{id} and POST /rigs/app have no
/// counterpart here, by the owner's standing order: no mining
/// in the wallet).
pub fn board_rigs(dir: &Path) -> Result<Value, String> {
    if board_load(dir).cookie.is_none() {
        return Ok(json!({ "signed_in": false }));
    }
    match board_call(dir, "GET", "/rigs", None) {
        Ok(mut answer) => {
            answer["signed_in"] = json!(true);
            Ok(answer)
        }
        Err(BoardFail::SignIn) => Ok(json!({ "signed_in": false })),
        Err(fail) => Err(board_err(fail)),
    }
}

/// Asks the board to email a sign-in code.
pub fn board_email_start(dir: &Path, email: &str) -> Result<(), String> {
    board_call(dir, "POST", "/email/start", Some(json!({ "email": email.trim() })))
        .map_err(board_err)?;
    Ok(())
}

/// Signs in with the emailed code. `Ok(false)` means the email has
/// no account yet, and a name is wanted to make one.
pub fn board_email_finish(
    dir: &Path,
    email: &str,
    code: &str,
    name: Option<&str>,
) -> Result<bool, String> {
    let mut body = json!({ "email": email.trim(), "code": code.trim() });
    if let Some(name) = name {
        body["name"] = json!(name.trim());
    }
    let answer = board_call(dir, "POST", "/email/finish", Some(body)).map_err(board_err)?;
    if answer["needs_name"].as_bool() == Some(true) {
        return Ok(false);
    }
    let mut saved = board_load(dir);
    if saved.cookie.is_none() {
        return Err("The swap board did not sign this app in. Try again.".into());
    }
    saved.email = Some(email.trim().to_string());
    board_save(dir, &saved)?;
    Ok(true)
}

/// Signs this device out of the board (the account itself is kept).
pub fn board_sign_out(dir: &Path) -> Result<(), String> {
    let mut saved = board_load(dir);
    saved.cookie = None;
    saved.email = None;
    board_save(dir, &saved)
}

/// A SOL payout address must be an ordinary wallet's: a program or
/// special account can never be paid, and SOL sent to one is lost
/// (the desktop wallet's payout check). When Solana can't be asked,
/// the address is allowed — the check is a guard, not a gate.
fn check_payout(payout: &str) -> Result<(), String> {
    let address = orien_swap::solana::address(payout)
        .map_err(|_| "That doesn't look like a Solana address.".to_string())?;
    let sol = Solana::mainnet();
    if let Ok(None) = orien_swap::sol::payable(&sol, &address) {
        return Err(
            "That Solana address is a program or a special account that can never be \
             paid — the SOL would be lost. Use the address of an ordinary SOL wallet."
                .into(),
        );
    }
    Ok(())
}

/// A refund address must be payable for the same reason.
fn check_refund(refund: &str) -> Result<(), String> {
    let address = orien_swap::solana::address(refund)
        .map_err(|_| "That doesn't look like a Solana address.".to_string())?;
    let sol = Solana::mainnet();
    if let Ok(None) = orien_swap::sol::payable(&sol, &address) {
        return Err(
            "That Solana address can never be paid, so a refund could never reach it. \
             Use the address of an ordinary SOL wallet."
                .into(),
        );
    }
    Ok(())
}

/// Posts a sell offer: ORN offered for SOL, paid to `payout`.
pub fn board_post_sell(
    dir: &Path,
    wallet: &Wallet,
    orn: u64,
    lamports: u64,
    payout: &str,
) -> Result<Value, String> {
    check_payout(payout)?;
    let answer = board_call(
        dir,
        "POST",
        "/swaps",
        Some(json!({
            "coin": "sol",
            "orn": orn,
            "lamports": lamports,
            "payout": payout,
            "wallet": wallet.address().to_string(),
            "swap_version": 5,
        })),
    )
    .map_err(board_err)?;
    let id = answer["offer"]["id"]
        .as_i64()
        .ok_or_else(|| "the board's answer had no offer number".to_string())?;
    let mut saved = board_load(dir);
    saved.links.push(BoardLink {
        offer: id,
        selling: true,
        sol_address: payout.to_string(),
        swap: None,
        finished: false,
    });
    board_save(dir, &saved)?;
    Ok(json!({ "offer": id }))
}

/// Posts a buy offer: SOL offered for ORN; `refund` is where the SOL
/// goes back if the swap doesn't happen (kept on this phone only —
/// the board never sees it).
pub fn board_post_buy(
    dir: &Path,
    _wallet: &Wallet,
    orn: u64,
    lamports: u64,
    refund: &str,
) -> Result<Value, String> {
    check_refund(refund)?;
    let answer = board_call(
        dir,
        "POST",
        "/swaps",
        Some(json!({
            "side": "buy",
            "coin": "sol",
            "orn": orn,
            "lamports": lamports,
            "address": refund,
        })),
    )
    .map_err(board_err)?;
    let id = answer["offer"]["id"]
        .as_i64()
        .ok_or_else(|| "the board's answer had no offer number".to_string())?;
    let mut saved = board_load(dir);
    saved.links.push(BoardLink {
        offer: id,
        selling: false,
        sol_address: refund.to_string(),
        swap: None,
        finished: false,
    });
    board_save(dir, &saved)?;
    Ok(json!({ "offer": id }))
}

/// Takes a sell offer (this app buys), in whole or in part. The
/// board answers with the swap's own offer (a part gets its own).
pub fn board_take_sell(
    dir: &Path,
    offer_id: i64,
    orn: u64,
    refund: &str,
) -> Result<Value, String> {
    if refund.trim().is_empty() {
        return Err(
            "give the Solana address your SOL goes back to if the swap doesn't happen".into(),
        );
    }
    check_refund(refund)?;
    let answer = board_call(
        dir,
        "POST",
        &format!("/swaps/{offer_id}/take"),
        Some(json!({ "address": refund, "swap_version": 4, "orn": orn })),
    )
    .map_err(board_err)?;
    let swap_offer = answer["swap"]["offer"]["id"]
        .as_i64()
        .ok_or_else(|| "the board's answer had no swap".to_string())?;
    let swap_orn = answer["swap"]["offer"]["orn"].as_u64().unwrap_or(orn);
    let mut saved = board_load(dir);
    saved.links.push(BoardLink {
        offer: swap_offer,
        selling: false,
        sol_address: refund.to_string(),
        swap: None,
        finished: false,
    });
    board_save(dir, &saved)?;
    Ok(json!({ "offer": swap_offer, "orn": swap_orn }))
}

/// Takes a buy offer (this app sells): the board holds it for this
/// wallet, and the drive starts the swap.
pub fn board_take_buy(
    dir: &Path,
    wallet: &Wallet,
    offer_id: i64,
    payout: &str,
) -> Result<Value, String> {
    check_payout(payout)?;
    let answer = board_call(
        dir,
        "POST",
        &format!("/swaps/{offer_id}/take"),
        Some(json!({
            "payout": payout,
            "wallet": wallet.address().to_string(),
            "swap_version": 4,
        })),
    )
    .map_err(board_err)?;
    let swap_offer = answer["swap"]["offer"]["id"].as_i64().unwrap_or(offer_id);
    let mut saved = board_load(dir);
    saved.links.push(BoardLink {
        offer: swap_offer,
        selling: true,
        sol_address: payout.to_string(),
        swap: None,
        finished: false,
    });
    board_save(dir, &saved)?;
    Ok(json!({ "offer": swap_offer }))
}

/// Takes one of this app's offers down.
pub fn board_close(dir: &Path, offer_id: i64) -> Result<(), String> {
    board_call(dir, "POST", &format!("/swaps/{offer_id}/close"), Some(json!({})))
        .map_err(board_err)?;
    let mut saved = board_load(dir);
    if let Some(link) = saved.links.iter_mut().find(|link| link.offer == offer_id) {
        link.finished = true;
    }
    board_save(dir, &saved)
}

/// This account's swaps on the board, plus this app's links, for the
/// Swap screen to join together.
pub fn board_mine(dir: &Path) -> Result<Value, String> {
    let links: Vec<Value> = board_load(dir)
        .links
        .iter()
        .map(|link| {
            json!({
                "offer": link.offer,
                "selling": link.selling,
                "swap": link.swap,
                "finished": link.finished,
            })
        })
        .collect();
    if board_load(dir).cookie.is_none() {
        return Ok(json!({ "swaps": [], "links": links }));
    }
    match board_call(dir, "GET", "/swaps/mine", None) {
        Ok(mine) => Ok(json!({ "swaps": mine["swaps"], "links": links })),
        Err(BoardFail::SignIn) => Ok(json!({ "swaps": [], "links": links })),
        Err(fail) => Err(board_err(fail)),
    }
}

/// Whether this device runs offer `id`, asking the board to make it
/// the runner if no other device is.
fn board_runs(dir: &Path, id: i64, device: &str) -> bool {
    board_call(dir, "POST", &format!("/swaps/{id}/run"), Some(json!({ "device": device })))
        .is_ok_and(|answer| answer["run"].as_bool() == Some(true))
}

/// Reports a kept swap's end to the board, once.
fn board_finish(dir: &Path, saved: &mut BoardSaved, link_index: usize, id: i64, done: bool) {
    if saved.links[link_index].finished {
        return;
    }
    if board_call(dir, "POST", &format!("/swaps/{id}/finish"), Some(json!({ "done": done })))
        .is_ok()
    {
        saved.links[link_index].finished = true;
    }
}

/// Moves this wallet's board swaps along as far as the board allows
/// now (the desktop wallet's `drive_sol`, minus its password
/// machinery: this app has no lock, so it is always ready). Starting
/// a swap only saves it; the step-all that follows locks and claims.
fn board_drive(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    sol: &dyn orien_swap::sol::Sol,
) -> Result<(), String> {
    let mine = match board_call(dir, "GET", "/swaps/mine", None) {
        Ok(mine) => mine,
        Err(BoardFail::SignIn) => return Ok(()),
        Err(fail) => return Err(board_err(fail)),
    };
    let device = board_device(dir)?;
    let items = mine["swaps"].as_array().cloned().unwrap_or_default();
    let mut saved = board_load(dir);
    let mut kept_all = swaps_load(dir);
    let my_address = wallet.address().to_string();
    for item in &items {
        let offer = &item["offer"];
        if offer["coin"].as_str() != Some("sol") {
            continue;
        }
        let Some(id) = offer["id"].as_i64() else { continue };
        let state = offer["state"].as_str().unwrap_or_default();
        // A taken offer posted elsewhere (the website, say) that
        // names this wallet: this app can run it, if it gets there
        // first.
        if state == "held" && !saved.links.iter().any(|link| link.offer == id) {
            if item["wallet"].as_str() == Some(my_address.as_str()) {
                if let Some(payout) = item["payout"].as_str() {
                    saved.links.push(BoardLink {
                        offer: id,
                        selling: true,
                        sol_address: payout.to_string(),
                        swap: None,
                        finished: false,
                    });
                }
            }
        }
        let Some(link_index) = saved.links.iter().position(|link| link.offer == id) else {
            continue;
        };
        // The board says whether this side has reported the end.
        if item["finished"].as_bool() == Some(true) {
            saved.links[link_index].finished = true;
        }
        let kept_index = saved.links[link_index]
            .swap
            .as_ref()
            .and_then(|swap_id| kept_all.iter().position(|kept| &kept.id == swap_id));
        match (saved.links[link_index].selling, kept_index) {
            // Seller: someone took the offer. Start the swap (saved
            // with its secret; the steps lock the ORN). Only once the
            // board says this device runs it.
            (true, None) if state == "held" => {
                if !board_runs(dir, id, &device) {
                    continue;
                }
                let Ok(buyer) =
                    core::parse_address(item["taker_wallet"].as_str().unwrap_or_default())
                else {
                    continue;
                };
                let orn = offer["orn"].as_u64().unwrap_or(0);
                let lamports = offer["lamports"].as_u64().unwrap_or(0);
                let fee_secret = wallet.solana_secret();
                let started = {
                    let orien = BridgeOrien::new(wallet, genesis);
                    SolSwap::sell(
                        &orien,
                        CLUSTER,
                        buyer,
                        orn,
                        lamports,
                        &saved.links[link_index].sol_address.clone(),
                        &fee_secret,
                    )
                };
                match started {
                    Ok(swap) => {
                        let mut kept = Kept::new(swap);
                        kept.board = Some(id);
                        saved.links[link_index].swap = Some(kept.id.clone());
                        kept_all.push(kept);
                    }
                    Err(error) => {
                        // The wallet can't lock these ORN (they are
                        // gone): the offer comes off the board at
                        // once, so the buyer isn't kept waiting.
                        if error.to_string().to_lowercase().contains("insufficient funds") {
                            let _ = board_call(
                                dir,
                                "POST",
                                &format!("/swaps/{id}/close"),
                                Some(json!({ "short": true })),
                            );
                            saved.links[link_index].finished = true;
                        }
                    }
                }
            }
            (true, Some(ki)) => {
                // Post the offer code once the ORN are locked.
                if state == "held" && item["offer_code"].is_null() {
                    if let Some(code) = kept_all[ki].offer.clone() {
                        let _ = board_call(
                            dir,
                            "POST",
                            &format!("/swaps/{id}/offer"),
                            Some(json!({ "code": code, "device": device.clone() })),
                        );
                    }
                }
                // Take the buyer's reply in.
                if kept_all[ki].swap.stage == SolStage::WaitingForReply {
                    if let Some(code) = item["reply_code"].as_str() {
                        if let Ok(reply) = SolReply::read(code) {
                            let _ = kept_all[ki].swap.accept(&reply);
                        }
                    }
                }
                // The buyer went away.
                if matches!(
                    kept_all[ki].swap.stage,
                    SolStage::Preparing | SolStage::WaitingForReply
                ) {
                    if state == "open"
                        && kept_all[ki].swap.lock.is_none()
                        && item["offer_code"].is_null()
                    {
                        // Nothing was locked: forget the swap.
                        kept_all.remove(ki);
                        saved.links[link_index].swap = None;
                        continue;
                    }
                    if state == "held"
                        && item["taker_wallet"]
                            .as_str()
                            .is_some_and(|taker| taker != kept_all[ki].swap.buyer.to_string())
                    {
                        // The offer is held for someone else now:
                        // cancel ours (the ORN come back when the
                        // lock ends) and let the new take start.
                        kept_all[ki].swap.stage = SolStage::Cancelled {
                            why: "the buyer didn't go on with this swap; your ORN come \
                                  back when the lock ends"
                                .into(),
                        };
                        saved.links[link_index].swap = None;
                        continue;
                    }
                }
                if state == "swapping" {
                    match &kept_all[ki].swap.stage {
                        SolStage::Done => board_finish(dir, &mut saved, link_index, id, true),
                        SolStage::Cancelled { .. } => {
                            board_finish(dir, &mut saved, link_index, id, false)
                        }
                        _ => {}
                    }
                }
            }
            // Buyer: we took a sell offer; the seller's posted code
            // starts our side.
            (false, None) if state == "swapping" => {
                if let Some(code) = item["offer_code"].as_str() {
                    let refund = saved.links[link_index].sol_address.clone();
                    let started = SolOffer::read(code)
                        .map_err(|error| error.to_string())
                        .and_then(|offer| {
                            let orien = BridgeOrien::new(wallet, genesis);
                            SolSwap::buy(&orien, sol, CLUSTER, &offer, &refund)
                                .map_err(|error| error.to_string())
                        });
                    match started {
                        Ok((swap, reply)) => {
                            let mut kept = Kept::new(swap);
                            kept.board = Some(id);
                            kept.reply = Some(reply.code());
                            saved.links[link_index].swap = Some(kept.id.clone());
                            kept_all.push(kept);
                        }
                        Err(_) => board_finish(dir, &mut saved, link_index, id, false),
                    }
                }
            }
            (false, Some(ki)) => {
                // Post our reply code, once.
                if state == "swapping" && item["reply_code"].is_null() {
                    if let Some(code) = kept_all[ki].reply.clone() {
                        let _ = board_call(
                            dir,
                            "POST",
                            &format!("/swaps/{id}/reply"),
                            Some(json!({ "code": code })),
                        );
                    }
                }
                if state == "swapping" {
                    match &kept_all[ki].swap.stage {
                        SolStage::Done => board_finish(dir, &mut saved, link_index, id, true),
                        SolStage::Cancelled { .. } => {
                            board_finish(dir, &mut saved, link_index, id, false)
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }
    swaps_save(dir, &kept_all)?;
    board_save(dir, &saved)?;
    Ok(())
}

/// One board sync: drive the board swaps, step every swap, then
/// hand back the fresh views and the board's own list. A taken sell
/// offer whose ORN the wallet can no longer lock is taken down at
/// once (the desktop wallet's give-up), so its buyer isn't kept
/// waiting.
pub fn board_sync(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
) -> Result<Value, String> {
    let sol = Solana::mainnet();
    board_sync_with(dir, wallet, genesis, &sol)
}

pub(crate) fn board_sync_with(
    dir: &Path,
    wallet: &mut Wallet,
    genesis: &Genesis,
    sol: &dyn orien_swap::sol::Sol,
) -> Result<Value, String> {
    let signed_in = board_load(dir).cookie.is_some();
    let mut note: Option<String> = None;
    if signed_in {
        if let Err(error) = board_drive(dir, wallet, genesis, sol) {
            note = Some(error);
        }
    }
    let views = swap_step_all_with(dir, wallet, genesis, sol)?;
    if signed_in {
        // Give up, at once, on a sale that can't lock its ORN.
        let mut saved = board_load(dir);
        let kept_all = swaps_load(dir);
        let mut changed = false;
        for kept in &kept_all {
            let Some(offer_id) = kept.board else { continue };
            if kept.swap.role != Role::Seller || kept.swap.finished() {
                continue;
            }
            let short = kept
                .problem
                .as_ref()
                .is_some_and(|p| p.to_lowercase().contains("insufficient funds"));
            if !short {
                continue;
            }
            if let Some(link) = saved.links.iter_mut().find(|link| link.offer == offer_id) {
                if !link.finished {
                    let _ = board_call(
                        dir,
                        "POST",
                        &format!("/swaps/{offer_id}/close"),
                        Some(json!({ "short": true })),
                    );
                    link.finished = true;
                    changed = true;
                    note = Some(format!(
                        "Offer #{offer_id} came off the board: this wallet no longer \
                         holds the {} ORN it offered.",
                        orn_text(kept.swap.orn)
                    ));
                }
            }
        }
        if changed {
            board_save(dir, &saved)?;
        }
    }
    let mine = if signed_in {
        match board_call(dir, "GET", "/swaps/mine", None) {
            Ok(mine) => mine["swaps"].clone(),
            Err(_) => json!([]),
        }
    } else {
        json!([])
    };
    Ok(json!({
        "swaps": views,
        "mine": mine,
        "signed_in": signed_in,
        "note": note,
    }))
}

// ---------------------------------------------------------------------------
// JNI exports — swaps and board (all replies are JSON strings, like
// the rest of the bridge; amounts cross as decimal strings)
// ---------------------------------------------------------------------------

use crate::input;
use jni::sys::{jboolean, jlong};

/// Run `body` with the loaded wallet and the pinned genesis.
fn with_wallet<T>(
    body: impl FnOnce(&mut Wallet, &Genesis) -> Result<T, String>,
) -> Result<T, String> {
    let genesis = pinned_genesis()?;
    let mut guard = state();
    let wallet = guard
        .as_mut()
        .ok_or_else(|| "no wallet is loaded".to_string())?;
    body(wallet, &genesis)
}

fn swap_list_json(dir: &Path) -> String {
    let views: Vec<Value> = swaps_load(dir).iter().map(swap_view).collect();
    ok_json(json!({ "swaps": views }))
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapList
/// The kept swaps as the screens show them (no network: cached state).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapList(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        swap_list_json(&dir)
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapSell
/// Starts a manual sale: locks the ORN for the named buyer and
/// returns the swap (its offer code is in the view, once locked).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapSell(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    buyer: JString,
    orn_units: JString,
    lamports: JString,
    payout: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let buyer = match input(env, &buyer) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let orn = match input(env, &orn_units).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let lamports = match input(env, &lamports).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let payout = match input(env, &payout) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match with_wallet(|wallet, genesis| {
            swap_sell_new(&dir, wallet, genesis, &buyer, orn, lamports, &payout)
        }) {
            Ok(view) => ok_json(json!({ "swap": view })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapBuy
/// Starts a manual buy from a seller's offer code; the view carries
/// the reply code to send back to the seller.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapBuy(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    code: JString,
    refund: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let code = match input(env, &code) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let refund = match input(env, &refund) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match with_wallet(|wallet, genesis| swap_buy_new(&dir, wallet, genesis, &code, &refund)) {
            Ok(view) => ok_json(json!({ "swap": view })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapAccept
/// Accepts a buyer's reply code on a kept sale.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapAccept(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    id: JString,
    code: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let id = match input(env, &id) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let code = match input(env, &code) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match with_wallet(|wallet, genesis| swap_accept(&dir, wallet, genesis, &id, &code)) {
            Ok(view) => ok_json(json!({ "swap": view })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapStep
/// Steps every unfinished swap once and returns the fresh views.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapStep(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match with_wallet(|wallet, genesis| swap_step_all(&dir, wallet, genesis)) {
            Ok(views) => ok_json(json!({ "swaps": views })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapDiscard
/// Removes a finished swap's record.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapDiscard(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    id: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let id = match input(env, &id) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match swap_discard(&dir, &id) {
            Ok(()) => swap_list_json(&dir),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSwapSync
/// One board sync: drives board swaps, steps everything, returns
/// the fresh views plus the board's own list for this account.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSwapSync(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match with_wallet(|wallet, genesis| board_sync(&dir, wallet, genesis)) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardOffers
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardOffers(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_offers(&dir) {
            Ok(value) => ok_json(json!({ "board": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardHistory
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardHistory(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_history(&dir) {
            Ok(value) => ok_json(json!({ "history": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardMe
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardMe(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_me(&dir) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardRigs
/// §45: the board's rigs payload with "signed_in" merged in —
/// {"signed_in": false} alone when this device has no session.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardRigs(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_rigs(&dir) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardEmailStart
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardEmailStart(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    email: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let email = match input(env, &email) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match board_email_start(&dir, &email) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardEmailFinish
/// `needsName: true` in the reply means the board wants a name to
/// create the account; call again with one.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardEmailFinish(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    email: JString,
    code: JString,
    name: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let email = match input(env, &email) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let code = match input(env, &code) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let name = match input(env, &name) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let name = if name.trim().is_empty() { None } else { Some(name.as_str()) };
        match board_email_finish(&dir, &email, &code, name) {
            Ok(true) => ok_json(json!({ "signed_in": true })),
            Ok(false) => ok_json(json!({ "needs_name": true })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardSignOut
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardSignOut(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_sign_out(&dir) {
            Ok(()) => ok_json(json!({ "signed_in": false })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardPostSell
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardPostSell(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    orn_units: JString,
    lamports: JString,
    payout: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let orn = match input(env, &orn_units).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let lamports = match input(env, &lamports).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let payout = match input(env, &payout) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match board_post_sell(&dir, wallet, orn, lamports, &payout) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardPostBuy
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardPostBuy(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    orn_units: JString,
    lamports: JString,
    refund: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let orn = match input(env, &orn_units).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let lamports = match input(env, &lamports).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let refund = match input(env, &refund) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match board_post_buy(&dir, wallet, orn, lamports, &refund) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardTakeSell
/// Takes a sell offer (this app buys). `ornUnits` may be part of the
/// offer.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardTakeSell(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    offer_id: jlong,
    orn_units: JString,
    refund: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let orn = match input(env, &orn_units).and_then(|t| core::parse_amount_units(&t)) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let refund = match input(env, &refund) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        match board_take_sell(&dir, offer_id, orn, &refund) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardTakeBuy
/// Takes a buy offer (this app sells).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardTakeBuy(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    offer_id: jlong,
    payout: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let payout = match input(env, &payout) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        };
        let guard = state();
        let wallet = match guard.as_ref() {
            Some(w) => w,
            None => return err_json("no wallet is loaded"),
        };
        match board_take_buy(&dir, wallet, offer_id, &payout) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardClose
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardClose(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    offer_id: jlong,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_close(&dir, offer_id) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeBoardMine
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeBoardMine(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match board_mine(&dir) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

// ---------------------------------------------------------------------------
// Orien Network accounts (§35, v0.8.0 — desktop-parity phase 2):
// the signed-in account's own profile, its proven wallets (the
// desktop's profile_link.rs payment proof, ported), referrals,
// member profiles, blocks and reports. Everything goes through
// board_call, so the session cookie, its renewal and the
// "signin:" error convention are the board's own. There is NO
// mining anywhere here: referrals only read the state the
// server reports (the desktop shows mining controls on this
// screen; a phone never mines — the claim line says so, as the
// desktop's own phone view does).
// ---------------------------------------------------------------------------

/// The signed-in account as the Network screens show it: the
/// desktop board::me account fields, plus the saved email.
pub fn network_me_account(dir: &Path) -> Result<Value, String> {
    if board_load(dir).cookie.is_none() {
        return Ok(json!({ "signed_in": false }));
    }
    match board_call(dir, "GET", "/me", None) {
        Ok(me) => {
            let account = &me["account"];
            Ok(json!({
                "signed_in": true,
                "id": account["id"],
                "name": account["name"],
                "picture": account["picture"],
                "banner": account["banner"],
                "bio": account["bio"],
                "contact": account["contact"],
                "wallet": account["wallet"],
                "wallet_verified": account["wallet_verified"],
                "messages_from": if account["messages_from"].is_null() {
                    me["messages_from"].clone()
                } else {
                    account["messages_from"].clone()
                },
                "unread": me["unread"],
                "notices": me["notices"],
                "email": board_load(dir).email,
            }))
        }
        Err(BoardFail::SignIn) => Ok(json!({ "signed_in": false })),
        Err(fail) => Err(board_err(fail)),
    }
}

/// The desktop's check_account: the signed-in profile must
/// still be the one the screen was opened for.
fn network_check_account(dir: &Path, account: i64) -> Result<(), String> {
    let me = network_me_account(dir)?;
    if me["signed_in"].as_bool() != Some(true) || me["id"].as_i64() != Some(account) {
        return Err("The signed-in profile changed. Open the wallet card again.".into());
    }
    Ok(())
}

/// Saves the signed-in account's name, bio and public
/// usernames (the desktop's save_profile, field for field).
pub fn network_save_profile(
    dir: &Path,
    name: &str,
    bio: &str,
    telegram: &str,
    x: &str,
    discord: &str,
    messages_from: Option<&str>,
) -> Result<(), String> {
    let mut profile = json!({
        "name": name.trim(),
        "bio": bio.trim(),
        "contact": { "telegram": telegram.trim(), "x": x.trim(), "discord": discord.trim() },
    });
    // Who can start a conversation: "everyone", "talked" or "nobody".
    if let Some(from) = messages_from.filter(|f| ["everyone", "talked", "nobody"].contains(f)) {
        profile["messages_from"] = json!(from);
    }
    board_call(dir, "PUT", "/me", Some(profile)).map_err(board_err)?;
    Ok(())
}

/// Takes the profile's banner away (the desktop's remove_banner).
pub fn network_remove_banner(dir: &Path) -> Result<(), String> {
    board_call(dir, "DELETE", "/me/banner", None).map_err(board_err)?;
    Ok(())
}

/// Sends a new profile picture or banner: the raw bytes, as
/// the desktop's set_picture sends them (the server makes the
/// picture square and checks it). At most 10 MB, as there.
pub fn network_upload_image(dir: &Path, bytes: &[u8], banner: bool) -> Result<(), String> {
    if bytes.len() > 10 * 1024 * 1024 {
        return Err("That picture is too big. Pick one under 10 MB.".into());
    }
    let mut saved = board_load(dir);
    let agent = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(30))
        .user_agent("orien-wallet")
        .build();
    let mut request = agent.post(&format!(
        "{BOARD_BASE}/api/market/me/{}",
        if banner { "banner" } else { "picture" }
    ));
    if let Some(cookie) = &saved.cookie {
        request = request.set("Cookie", &format!("{BOARD_COOKIE}={cookie}"));
    }
    let response = match request.send_bytes(bytes) {
        Ok(response) => response,
        Err(ureq::Error::Status(401, _)) => {
            return Err("signin: sign in to the swap board".into())
        }
        Err(ureq::Error::Status(_, response)) => {
            let said = response
                .into_json::<Value>()
                .ok()
                .and_then(|v| v["error"].as_str().map(capital));
            return Err(said.unwrap_or_else(|| "That picture couldn't be used.".into()));
        }
        Err(_) => {
            return Err("Orien Network can't be reached. Check your internet connection.".into())
        }
    };
    // Keep a renewed session cookie, exactly as board_call does.
    let renewed = response.all("set-cookie").into_iter().find_map(|header| {
        let (pair, _) = header.split_once(';').unwrap_or((header, ""));
        let (name, value) = pair.trim().split_once('=')?;
        (name == BOARD_COOKIE).then(|| value.to_string())
    });
    if let Some(value) = renewed {
        saved.cookie = (!value.is_empty()).then_some(value);
        board_save(dir, &saved)?;
    }
    Ok(())
}

/// A profile picture by name, base64 for the UI, kept on disk
/// after the first fetch (the desktop's image(): picture names
/// are new for every new picture, so a kept one never goes
/// stale). Names are validated exactly as there.
pub fn network_image(dir: &Path, name: &str) -> Result<Value, String> {
    use base64ct::{Base64, Encoding};
    if name.is_empty()
        || name.len() > 100
        || !name.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_')
        || name.starts_with('.')
    {
        return Err("that is not a picture name".into());
    }
    let kept = dir.join("pictures");
    let file = kept.join(name);
    let bytes = match std::fs::read(&file) {
        Ok(bytes) => bytes,
        Err(_) => {
            let agent = ureq::AgentBuilder::new()
                .timeout(Duration::from_secs(15))
                .user_agent("orien-wallet")
                .build();
            let response = agent
                .get(&format!("{BOARD_BASE}/api/market/images/{name}"))
                .call()
                .map_err(|_| "the picture could not be fetched".to_string())?;
            let mut bytes = Vec::new();
            std::io::Read::read_to_end(
                &mut std::io::Read::take(response.into_reader(), 5 * 1024 * 1024),
                &mut bytes,
            )
            .map_err(|e| e.to_string())?;
            let _ = std::fs::create_dir_all(&kept);
            let _ = std::fs::write(&file, &bytes);
            bytes
        }
    };
    let kind = if bytes.starts_with(&[0x89, b'P', b'N', b'G']) {
        "image/png"
    } else if bytes.starts_with(b"RIFF") {
        "image/webp"
    } else {
        "image/jpeg"
    };
    Ok(json!({ "base64": Base64::encode_string(&bytes), "kind": kind }))
}

/// The account's wallets and where each stands: verified, or
/// waiting for its payment (the desktop's wallet_states).
pub fn network_wallet_states(dir: &Path) -> Result<Value, String> {
    Ok(board_call(dir, "GET", "/me/wallet", None).map_err(board_err)?["wallets"].clone())
}

/// What proving a wallet takes: send `orn` ORN from `address`
/// to `to` (the desktop's verify; the proof object itself).
fn network_verify(dir: &Path, address: &str) -> Result<Value, String> {
    Ok(board_call(
        dir,
        "POST",
        "/me/wallet/verify",
        Some(json!({ "address": address.trim().to_lowercase() })),
    )
    .map_err(board_err)?["proof"]
        .clone())
}

/// Makes `address` the wallet Market buyers pay (a verified
/// one, once the account has any) — the desktop's set_paid_wallet.
pub fn network_set_paid_wallet(dir: &Path, address: &str) -> Result<(), String> {
    board_call(
        dir,
        "POST",
        "/me/wallet",
        Some(json!({ "address": address.trim().to_lowercase(), "app": true })),
    )
    .map_err(board_err)?;
    Ok(())
}

/// The proof for `orn` out of the account's wallet states.
fn network_read_proof(dir: &Path, orn: &str) -> Result<Value, String> {
    let states = network_wallet_states(dir)?;
    states
        .as_array()
        .cloned()
        .unwrap_or_default()
        .into_iter()
        .find(|p| p["address"].as_str() == Some(orn))
        .ok_or_else(|| "The link request was removed.".to_string())
}

/// The link attempt/receipt files (the desktop's
/// profile-link-{account}-{orn}[.attempt], in this wallet's
/// own directory here: the board store is per-wallet too).
fn profile_link_file(dir: &Path, account: i64, orn: &str) -> std::path::PathBuf {
    dir.join(format!("profile-link-{account}-{orn}"))
}

/// Only construct receipt paths from a canonical Orien address.
fn clear_profile_link_attempt(dir: &Path, account: i64, orn: &str) {
    if core::parse_address(orn).is_err() {
        return;
    }
    let file = profile_link_file(dir, account, orn);
    let _ = std::fs::remove_file(file.with_extension("attempt"));
    let _ = std::fs::remove_file(file);
}

/// The desktop's proof fingerprint: base, destination, amount.
fn proof_fingerprint(proof: &Value) -> String {
    format!(
        "{} {} {}",
        BOARD_BASE,
        proof["to"].as_str().unwrap_or(""),
        proof["orn"].as_str().unwrap_or("")
    )
}

fn proof_submitted(dir: &Path, account: i64, proof: &Value) -> bool {
    std::fs::read_to_string(profile_link_file(
        dir,
        account,
        proof["address"].as_str().unwrap_or(""),
    ))
    .is_ok_and(|saved| saved == proof_fingerprint(proof))
}

/// Takes a wallet off the profile, verified or waiting, and
/// clears its link attempt (the desktop's remove + clear).
pub fn network_remove_wallet(dir: &Path, account: i64, address: &str) -> Result<(), String> {
    network_check_account(dir, account)?;
    board_call(
        dir,
        "POST",
        "/me/wallet/remove",
        Some(json!({ "address": address.trim().to_lowercase() })),
    )
    .map_err(board_err)?;
    clear_profile_link_attempt(dir, account, address);
    Ok(())
}

/// Parse an ORN amount the board states in decimal ("0.0004")
/// into billionths, exactly (at most 9 decimal places).
fn parse_orn_decimal(text: &str) -> Result<u64, String> {
    let text = text.trim();
    let (whole, frac) = match text.split_once('.') {
        Some((w, f)) => (w, f),
        None => (text, ""),
    };
    if whole.is_empty()
        || !whole.bytes().all(|b| b.is_ascii_digit())
        || frac.len() > 9
        || !frac.bytes().all(|b| b.is_ascii_digit())
    {
        return Err("the link amount is not a readable ORN amount".into());
    }
    let whole: u128 = whole.parse().map_err(|_| "the link amount is too large".to_string())?;
    let mut frac_text = frac.to_string();
    while frac_text.len() < 9 {
        frac_text.push('0');
    }
    let frac: u128 = frac_text.parse().map_err(|_| "the link amount is too large".to_string())?;
    u64::try_from(whole * 1_000_000_000 + frac)
        .map_err(|_| "the link amount is too large".to_string())
}

/// The link quote (the desktop's profile_link_quote, minus the
/// password/biometric fields this app's no-lock design never
/// has): where the proof payment goes, what it is — or null
/// when none is owed — and whether the link is already whole.
pub fn network_link_quote(dir: &Path, account: i64, orn: &str) -> Result<Value, String> {
    network_check_account(dir, account)?;
    let proof = network_verify(dir, orn)?;
    if proof["address"].as_str() != Some(orn) {
        return Err("The wallet changed.".into());
    }
    let paid = proof["verified"].as_bool() == Some(true) || proof_submitted(dir, account, &proof);
    Ok(json!({
        "to": proof["to"],
        "payment": if paid { Value::Null } else { proof["orn"].clone() },
        "linked": !proof["solana_devnet"].is_null(),
    }))
}

/// The proof payment itself (the desktop's send_proof): the
/// amount is the board's own, under 0.001 ORN with its fee,
/// never to the wallet itself; the order number is reserved
/// in the attempt file BEFORE signing, so a crash or an
/// ambiguous answer can never turn a retry into a second
/// payment. A signed-but-unfinished outcome is an error here,
/// never a receipt: the attempt stays, and confirming again
/// resumes the SAME order through send_order_full.
fn network_send_proof(
    dir: &Path,
    account: i64,
    proof: &Value,
    wallet: &mut Wallet,
    genesis: &Genesis,
) -> Result<(), String> {
    let amount = parse_orn_decimal(proof["orn"].as_str().unwrap_or(""))?;
    let recipient = core::parse_address(proof["to"].as_str().unwrap_or(""))?;
    if recipient == wallet.address() || amount == 0 || amount >= 1_000_000 {
        return Err("Invalid wallet-link payment.".into());
    }
    let fee = genesis.fee.on(&Kind::Payment, amount);
    if amount.saturating_add(fee) >= 1_000_000 {
        return Err("The total exceeds the approved wallet-link limit.".into());
    }
    let client = Client::new(genesis);
    client.follow();
    let status = client.account(&wallet.address(), wallet.next_seq());
    if status.views.iter().all(Option::is_none) {
        return Err("No validator could be reached.".into());
    }
    let file = profile_link_file(dir, account, proof["address"].as_str().unwrap_or(""));
    let attempt = file.with_extension("attempt");
    let fingerprint = proof_fingerprint(proof);
    let saved = match std::fs::read_to_string(&attempt) {
        Ok(saved) => Some(saved),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
        Err(e) => return Err(e.to_string()),
    };
    let seq = if let Some(previous) = saved
        .as_deref()
        .and_then(|s| s.split_once('\n'))
        .filter(|(f, _)| *f == fingerprint)
    {
        previous.1.parse::<u64>().map_err(|e| e.to_string())?
    } else {
        write_replacing(&attempt, format!("{fingerprint}\n{}", status.seq).as_bytes(), true)
            .map_err(|e| e.to_string())?;
        status.seq
    };
    if seq < status.seq {
        let cert = client.certificate(&wallet.address(), seq).ok_or(
            "Waiting for Network to recognize the previous link attempt. Check the wallet card again shortly.",
        )?;
        if cert.order.kind != Kind::Payment || cert.order.to != recipient || cert.order.amount != amount {
            let _ = std::fs::remove_file(&attempt);
            return Err("Another payment used this order number. Review the link request again.".into());
        }
        // A matching certificate: the payment is in; wait for
        // the profile to catch up (the caller's poll does).
    } else {
        match send_order_full(wallet, genesis, Kind::Payment, recipient, amount, Some(seq))? {
            crate::core::SendOutcome::Final { .. } => {}
            crate::core::SendOutcome::Pending { error, .. } => return Err(error),
            crate::core::SendOutcome::Blocked { order, locked } => {
                return Err(blocked_text(&order, locked))
            }
        }
    }
    write_replacing(&file, fingerprint.as_bytes(), true)
        .map_err(|_| "Payment sent. Wait for ORN confirmation before trying again.".to_string())?;
    Ok(())
}

fn hex_encode(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn hex_decode_32(text: &str) -> Option<[u8; 32]> {
    if text.len() != 64 {
        return None;
    }
    let mut out = [0u8; 32];
    for i in 0..32 {
        out[i] = u8::from_str_radix(&text[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(out)
}

/// The devnet half of the link (the desktop's
/// finish_devnet_link): the server challenges, the wallet's
/// OWN derived devnet key signs the locally built statement
/// (orien-swap's profile::sign — the statement is constructed
/// inside that function, never by the server), the server
/// confirms. No coins move here; the signature is the proof.
fn network_finish_devnet_link(
    dir: &Path,
    account: i64,
    orn: &str,
    key: &orien_swap::solana::Keypair,
) -> Result<(), String> {
    use orien_swap::solana;
    let mut link = json!({
        "account": account,
        "orn": orn,
        "sol": solana::text(&key.pubkey()),
    });
    let challenge = board_call(dir, "POST", "/me/wallet/sol-devnet/challenge", Some(link.clone()))
        .map_err(board_err)?;
    let nonce = hex_decode_32(challenge["nonce"].as_str().unwrap_or(""))
        .ok_or("Invalid wallet-link challenge.")?;
    let signature = solana::profile::sign(key, BOARD_BASE, account, orn, &nonce);
    link["signature"] = json!(hex_encode(&signature));
    board_call(dir, "POST", "/me/wallet/sol-devnet/confirm", Some(link)).map_err(board_err)?;
    Ok(())
}

/// Confirm a wallet link (the desktop's profile_link_confirm):
/// pay the proof if one is owed — only the exact quote the UI
/// showed and the user approved (`to` + `payment` must match
/// the fresh proof, or nothing is signed) — then wait for the
/// board to see the payment and finish the devnet link. The
/// wallet lock is released before the wait, as there.
pub fn network_link_confirm(
    dir: &Path,
    account: i64,
    orn: &str,
    to: &str,
    payment: Option<&str>,
) -> Result<Value, String> {
    network_check_account(dir, account)?;
    let proof = network_read_proof(dir, orn)?;
    if !proof["solana_devnet"].is_null() {
        return Ok(json!({ "linked": true }));
    }
    let fingerprint = proof_fingerprint(&proof);
    let (key, mut ready) = {
        let genesis = pinned_genesis()?;
        let mut guard = state();
        let wallet = guard
            .as_mut()
            .ok_or_else(|| "no wallet is loaded".to_string())?;
        if wallet.address().to_string() != orn {
            return Err("The wallet changed.".into());
        }
        let key = orien_swap::solana::Keypair::from_secret(&wallet.solana_devnet_secret());
        let ready = proof["verified"].as_bool() == Some(true);
        if !ready && !proof_submitted(dir, account, &proof) {
            if to != proof["to"].as_str().unwrap_or("") || payment != proof["orn"].as_str() {
                return Err("Review the updated link request.".into());
            }
            network_send_proof(dir, account, &proof, wallet, &genesis)?;
        }
        (key, ready)
    };
    // Release the signer before waiting for the Network, as
    // the desktop does: up to 36 × 5 s for the board to see
    // the payment, resumable at any point by confirming again
    // (no second payment — the attempt file guards it).
    for _ in 0..36 {
        if ready {
            break;
        }
        std::thread::sleep(Duration::from_secs(5));
        network_check_account(dir, account)?;
        let p = network_read_proof(dir, orn)?;
        if proof_fingerprint(&p) != fingerprint {
            return Err("The link request changed.".into());
        }
        if !p["solana_devnet"].is_null() {
            return Ok(json!({ "linked": true }));
        }
        ready = p["verified"].as_bool() == Some(true);
    }
    if !ready {
        return Err(
            "Your ORN payment is awaiting confirmation. Finish linking from this card later."
                .into(),
        );
    }
    network_finish_devnet_link(dir, account, orn, &key)?;
    clear_profile_link_attempt(dir, account, orn);
    Ok(json!({ "linked": true }))
}

/// The referral program's state for this account (the
/// desktop's GET /me/referrals; board_call carries its 404
/// rule: an unknown endpoint reads as a program not open).
pub fn network_referrals(dir: &Path) -> Result<Value, String> {
    board_call(dir, "GET", "/me/referrals", None).map_err(board_err)
}

/// Apply a friend's referral code; the answer is the fresh
/// referral state, as the desktop's POST returns it.
pub fn network_apply_referral(dir: &Path, code: &str) -> Result<Value, String> {
    board_call(dir, "POST", "/me/referrals", Some(json!({ "code": code.trim() })))
        .map_err(board_err)
}

/// A member's public profile: account, verified wallets,
/// whether this account has blocked them (the desktop's
/// market profile read).
pub fn network_profile(dir: &Path, id: i64) -> Result<Value, String> {
    board_call(dir, "GET", &format!("/profiles/{id}"), None).map_err(board_err)
}

fn percent_encode(text: &str) -> String {
    let mut out = String::new();
    for byte in text.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

/// Profiles whose name matches `text`, with their verified
/// wallets (the desktop's search): the profiles array.
pub fn network_search(dir: &Path, text: &str) -> Result<Value, String> {
    let answer = board_call(
        dir,
        "GET",
        &format!("/profiles?q={}", percent_encode(text.trim())),
        None,
    )
    .map_err(board_err)?;
    Ok(answer["profiles"].clone())
}

/// Marketplace profiles for wallet addresses (the desktop's
/// lookup): names and pictures keyed by address.
pub fn network_lookup(dir: &Path, addresses: &[String]) -> Result<Value, String> {
    board_call(dir, "POST", "/wallets/lookup", Some(json!({ "addresses": addresses })))
        .map_err(board_err)
}

/// Block or unblock a member (the desktop's profile action).
pub fn network_block(dir: &Path, id: i64, block: bool) -> Result<(), String> {
    board_call(dir, "POST", &format!("/accounts/{id}/block"), Some(json!({ "block": block })))
        .map_err(board_err)?;
    Ok(())
}

/// The people this account has blocked ({blocked: [{id, name}]}).
pub fn network_blocked(dir: &Path) -> Result<Value, String> {
    board_call(dir, "GET", "/me/blocked", None).map_err(board_err)
}

/// Report a member's account (the desktop's report: kind
/// "account", their id, the reason as typed).
pub fn network_report(dir: &Path, id: i64, reason: &str) -> Result<(), String> {
    board_call(
        dir,
        "POST",
        "/reports",
        Some(json!({ "kind": "account", "id": id, "reason": reason.trim() })),
    )
    .map_err(board_err)?;
    Ok(())
}

/// Deletes the signed-in account for good; `confirm` is the
/// account's name, typed to be sure (the desktop's
/// delete_account). Signed out locally afterwards.
pub fn network_delete_account(dir: &Path, confirm: &str) -> Result<(), String> {
    board_call(dir, "POST", "/me/delete", Some(json!({ "confirm": confirm.trim() })))
        .map_err(board_err)?;
    let mut saved = board_load(dir);
    saved.cookie = None;
    saved.email = None;
    board_save(dir, &saved)
}

/// Signs this device out of the Network account (the
/// desktop's sign_out: the server is told, then the local
/// session goes). The account itself is kept.
pub fn network_sign_out(dir: &Path) -> Result<(), String> {
    let _ = board_call(dir, "POST", "/signout", Some(json!({})));
    let mut saved = board_load(dir);
    saved.cookie = None;
    saved.email = None;
    board_save(dir, &saved)
}

// ---------------------------------------------------------------------------
// JNI exports — Orien Network (§35). All replies are JSON
// strings like the rest of the bridge. The link confirm is
// the ONLY export in this section that can move coins, and
// it moves them only with the exact quote (`to` + `payment`)
// the UI showed the user and the user approved.
// ---------------------------------------------------------------------------

/// Read a dir argument for a Network export.
macro_rules! net_dir {
    ($env:expr, $dir:expr) => {
        match dir_arg($env, $dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        }
    };
}

/// Read a string argument for a Network export.
macro_rules! net_input {
    ($env:expr, $value:expr) => {
        match input($env, $value) {
            Ok(v) => v,
            Err(e) => return err_json(&e),
        }
    };
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkMe
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkMe(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_me_account(&dir) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSaveProfile
/// An empty messagesFrom leaves the stored choice untouched.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSaveProfile(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    name: JString,
    bio: JString,
    telegram: JString,
    x: JString,
    discord: JString,
    messages_from: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let name = net_input!(env, &name);
        let bio = net_input!(env, &bio);
        let telegram = net_input!(env, &telegram);
        let x = net_input!(env, &x);
        let discord = net_input!(env, &discord);
        let messages_from = net_input!(env, &messages_from);
        let from = if messages_from.is_empty() { None } else { Some(messages_from.as_str()) };
        match network_save_profile(&dir, &name, &bio, &telegram, &x, &discord, from) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkRemoveBanner
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkRemoveBanner(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_remove_banner(&dir) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkUploadImage
/// The picked picture's raw bytes (the UI caps the pick at
/// 10 MB too; the bridge enforces it again).
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkUploadImage(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    bytes: jni::objects::JByteArray,
    banner: jboolean,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let bytes = match env.convert_byte_array(&bytes) {
            Ok(b) => b,
            Err(e) => return err_json(&format!("bad picture bytes: {e}")),
        };
        match network_upload_image(&dir, &bytes, banner != 0) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkImage
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkImage(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    name: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let name = net_input!(env, &name);
        match network_image(&dir, &name) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkWalletStates
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkWalletStates(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_wallet_states(&dir) {
            Ok(value) => ok_json(json!({ "wallets": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkVerifyQuote
/// The quote only: it ASKS what a proof would cost; it sends
/// nothing. The UI shows it and the user decides.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkVerifyQuote(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    account: jlong,
    orn: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let orn = net_input!(env, &orn);
        match network_link_quote(&dir, account, &orn) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkLinkConfirm
/// THE link confirm: pays the proof payment — only the exact
/// `to` + `payment` the quote returned and the user approved
/// on the confirm screen (an empty payment means the quote
/// owed none: an already-paid or already-verified link being
/// finished). The bridge re-reads the fresh proof and refuses
/// if it no longer matches the approved quote.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkLinkConfirm(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    account: jlong,
    orn: JString,
    to: JString,
    payment: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let orn = net_input!(env, &orn);
        let to = net_input!(env, &to);
        let payment = net_input!(env, &payment);
        let payment = if payment.is_empty() { None } else { Some(payment.as_str()) };
        match network_link_confirm(&dir, account, &orn, &to, payment) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSetPaidWallet
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSetPaidWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    address: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let address = net_input!(env, &address);
        match network_set_paid_wallet(&dir, &address) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkRemoveWallet
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkRemoveWallet(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    account: jlong,
    address: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let address = net_input!(env, &address);
        match network_remove_wallet(&dir, account, &address) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkReferrals
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkReferrals(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_referrals(&dir) {
            Ok(value) => ok_json(json!({ "referrals": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkApplyReferral
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkApplyReferral(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    code: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let code = net_input!(env, &code);
        match network_apply_referral(&dir, &code) {
            Ok(value) => ok_json(json!({ "referrals": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkProfile
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkProfile(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    id: jlong,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_profile(&dir, id) {
            Ok(value) => ok_json(json!({ "profile": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSearch
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSearch(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    text: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let text = net_input!(env, &text);
        match network_search(&dir, &text) {
            Ok(value) => ok_json(json!({ "profiles": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkLookup
/// Addresses travel comma-joined (an address never holds a
/// comma); the reply is the board's own lookup object.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkLookup(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    addresses: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let addresses = net_input!(env, &addresses);
        let list: Vec<String> = addresses
            .split(',')
            .map(|a| a.trim().to_string())
            .filter(|a| !a.is_empty())
            .collect();
        match network_lookup(&dir, &list) {
            Ok(value) => ok_json(json!({ "lookup": value })),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkBlock
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkBlock(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    id: jlong,
    block: jboolean,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_block(&dir, id, block != 0) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkBlocked
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkBlocked(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_blocked(&dir) {
            Ok(value) => ok_json(value),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkReport
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkReport(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    id: jlong,
    reason: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let reason = net_input!(env, &reason);
        match network_report(&dir, id, &reason) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkDeleteAccount
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkDeleteAccount(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    confirm: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        let confirm = net_input!(env, &confirm);
        match network_delete_account(&dir, &confirm) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSignOut
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeNetworkSignOut(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = net_dir!(env, &dir);
        match network_sign_out(&dir) {
            Ok(()) => ok_json(json!({})),
            Err(e) => err_json(&e),
        }
    })
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use orien_ledger::{Allocation, ValidatorInfo};
    use orien_net::keys::ValidatorKey;
    use orien_net::node::{Node, NodeConfig};
    use orien_swap::sol::Sol;
    use orien_swap::solana::{self, Keypair, Landed};
    use std::collections::{HashMap, HashSet};
    use std::net::TcpListener;
    use std::path::PathBuf;
    use std::time::Instant;

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "orien-bridge-swaps-{tag}-{}-{}",
            std::process::id(),
            unix_now()
        ));
        std::fs::create_dir_all(&dir).expect("temp dir");
        dir
    }

    fn wait_until(what: &str, seconds: u64, mut check: impl FnMut() -> bool) {
        let start = Instant::now();
        while start.elapsed() < Duration::from_secs(seconds) {
            if check() {
                return;
            }
            std::thread::sleep(Duration::from_millis(250));
        }
        panic!("timed out waiting for {what}");
    }

    // -- a local validator network ------------------------------------

    struct Devnet {
        genesis: Genesis,
        nodes: Vec<Node>,
    }

    impl Devnet {
        fn spendable(&self, address: &Hash32, next_seq: u64) -> Option<i128> {
            let client = Client::new(&self.genesis);
            client.follow();
            client.account(address, next_seq).spendable
        }
    }

    impl Drop for Devnet {
        fn drop(&mut self) {
            for node in self.nodes.drain(..) {
                node.stop();
            }
        }
    }

    fn start_devnet(
        dir: &Path,
        epoch_seconds: u64,
        allocations: Vec<Allocation>,
    ) -> Devnet {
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
            allocations,
            epoch_seconds,
            epoch_payments: 50_000,
            start_time: unix_now(),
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
            config.batch_window = Duration::from_millis(2);
            config.sync_interval = Duration::from_millis(100);
            config.durable = false;
            config.close_pace = Duration::from_millis(60);
            nodes.push(Node::start(config, Some(listener)).expect("start validator"));
        }
        Devnet { genesis, nodes }
    }

    fn make_wallet(dir: &Path) -> (Wallet, Hash32) {
        std::fs::create_dir_all(dir).expect("wallet dir");
        let (wallet, _phrase) = core::create_wallet(dir).expect("create wallet");
        let address = wallet.address();
        drop(wallet);
        (core::load_wallet(dir).expect("load wallet"), address)
    }

    // -- Phase A: locks and claims on a real (local) network ----------

    #[test]
    fn devnet_lock_claim_and_wrong_secret() {
        let dir = temp_dir("lockclaim");
        let (mut wallet_a, address_a) = make_wallet(&dir.join("a"));
        let (mut wallet_b, address_b) = make_wallet(&dir.join("b"));
        let (mut wallet_c, _address_c) = make_wallet(&dir.join("c"));
        let devnet = start_devnet(
            &dir,
            3600,
            vec![Allocation { account: address_a, amount: 10_000_000_000 }],
        );
        let genesis = &devnet.genesis;

        let secret = [7u8; 32];
        let hash = orien_ledger::lock_hash(&secret);
        let lock = {
            let orien = BridgeOrien::new(&mut wallet_a, genesis);
            let seq = orien.next_seq().expect("next seq");
            assert_eq!(seq, 0);
            let epoch = orien.epoch().expect("epoch");
            orien
                .lock(seq, &address_b, 1_000_000_000, hash, epoch + 4)
                .expect("lock must be made")
        };
        assert_eq!(lock.from, address_a);
        assert_eq!(lock.seq, 0);

        // The lock is proven, with the terms the buyer checks.
        {
            let orien = BridgeOrien::new(&mut wallet_b, genesis);
            let proven = orien.proven(&lock).expect("lock proven");
            let waiting = proven.waiting.expect("escrow waiting");
            assert_eq!(waiting.to, address_b);
            assert_eq!(waiting.amount, 1_000_000_000);
            assert_eq!(waiting.hash, hash);
            assert_eq!(proven.secret, None);
            assert_eq!(orien.still_waiting(&lock).expect("still waiting"), Some(true));
        }

        // A claim with the wrong secret is refused by the network.
        {
            let orien = BridgeOrien::new(&mut wallet_c, genesis);
            let refused = orien.claim(&lock, &address_b, 1_000_000_000, [9u8; 32]);
            assert!(refused.is_err(), "a wrong-secret claim must not go through");
        }

        // The right secret claims it: the payee gets the escrow minus
        // the claim's minimum fee, paid out of the escrow itself.
        // (The live proof is `locked()`'s quorum state — the revealed
        // secret and the empty escrow; `proven_lock`'s secret only
        // appears once a checkpoint records the reveal, exactly as
        // with the desktop wallet's AppOrien.)
        {
            let orien = BridgeOrien::new(&mut wallet_b, genesis);
            orien.claim(&lock, &address_b, 1_000_000_000, secret).expect("claim");
            assert_eq!(orien.still_waiting(&lock).expect("still waiting"), Some(false));
        }
        assert_eq!(
            devnet.spendable(&address_b, 1),
            Some(1_000_000_000 - 1_000),
            "B holds the escrow minus the 0.000001 ORN claim fee"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn devnet_lock_refunds_itself_after_the_deadline() {
        let dir = temp_dir("refund");
        let (mut wallet_a, address_a) = make_wallet(&dir.join("a"));
        let (_wallet_b, address_b) = make_wallet(&dir.join("b"));
        // Two-second epochs, so the deadline actually arrives.
        let devnet = start_devnet(
            &dir,
            2,
            vec![Allocation { account: address_a, amount: 10_000_000_000 }],
        );
        let genesis = &devnet.genesis;
        let secret = [11u8; 32];
        let hash = orien_ledger::lock_hash(&secret);
        let lock = {
            let orien = BridgeOrien::new(&mut wallet_a, genesis);
            let seq = orien.next_seq().expect("next seq");
            let epoch = orien.epoch().expect("epoch");
            orien
                .lock(seq, &address_b, 500_000_000, hash, epoch + 3)
                .expect("lock must be made")
        };
        wait_until("the lock to be proven", 60, || {
            let orien = BridgeOrien::new(&mut wallet_a, genesis);
            orien.proven(&lock).is_ok_and(|proven| proven.waiting.is_some())
        });
        // Nobody claims: at the checkpoint closing epoch until-1 the
        // escrow returns on its own. A keeps only the lock's fee
        // (0.1% of 0.5 ORN) spent.
        let want = 10_000_000_000i128 - 500_000;
        wait_until("the escrow to refund itself", 150, || {
            devnet.spendable(&address_a, 1) == Some(want)
        });
        let orien = BridgeOrien::new(&mut wallet_a, genesis);
        assert_eq!(
            orien.still_waiting(&lock).expect("still waiting after refund"),
            Some(false),
            "nothing waits after the refund"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    // -- a pretend Solana ----------------------------------------------

    const FAKE_PROGRAM: solana::Pubkey = [9u8; 32];

    #[derive(Clone)]
    struct FakeAccount {
        lamports: u64,
        owner: solana::Pubkey,
        data: Vec<u8>,
    }

    /// A pretend Solana that parses the real transactions, checks
    /// their ed25519 signatures, and applies the System Program and
    /// the orien-lock program's rules — the same rehearsal double
    /// the upstream crate's own suite uses, kept leaner: that suite
    /// covers the instruction builders exhaustively, this one proves
    /// the whole swap against the bridge's real Orien side.
    struct FakeSol {
        accounts: RefCell<HashMap<solana::Pubkey, FakeAccount>>,
        secrets: RefCell<HashMap<solana::Pubkey, [u8; 32]>>,
        sent: RefCell<HashSet<String>>,
        time: std::cell::Cell<i64>,
    }

    impl FakeSol {
        fn new() -> FakeSol {
            FakeSol {
                accounts: RefCell::new(HashMap::new()),
                secrets: RefCell::new(HashMap::new()),
                sent: RefCell::new(HashSet::new()),
                time: std::cell::Cell::new(1_800_000_000),
            }
        }

        fn fund(&self, who: solana::Pubkey, lamports: u64) {
            self.accounts.borrow_mut().insert(
                who,
                FakeAccount { lamports, owner: solana::SYSTEM_PROGRAM, data: Vec::new() },
            );
        }

        fn balance_of(&self, who: &solana::Pubkey) -> u64 {
            self.accounts.borrow().get(who).map_or(0, |account| account.lamports)
        }

        fn apply(&self, wire: &[u8]) -> anyhow::Result<()> {
            fn compact(bytes: &[u8], at: &mut usize) -> usize {
                let mut value = 0usize;
                let mut shift = 0;
                loop {
                    let byte = bytes[*at];
                    *at += 1;
                    value |= ((byte & 0x7f) as usize) << shift;
                    if byte & 0x80 == 0 {
                        return value;
                    }
                    shift += 7;
                }
            }
            let mut at = 0;
            let signatures = compact(wire, &mut at);
            let sig_bytes: Vec<[u8; 64]> = (0..signatures)
                .map(|i| wire[at + 64 * i..at + 64 * (i + 1)].try_into().unwrap())
                .collect();
            let message = &wire[at + 64 * signatures..];
            let mut m = 3;
            let count = compact(message, &mut m);
            let mut keys = Vec::new();
            for _ in 0..count {
                keys.push(message[m..m + 32].try_into().unwrap());
                m += 32;
            }
            for (i, signature) in sig_bytes.iter().enumerate() {
                use ed25519_dalek::Verifier;
                let key = ed25519_dalek::VerifyingKey::from_bytes(&keys[i])
                    .map_err(|e| anyhow::anyhow!("bad key: {e}"))?;
                let signature = ed25519_dalek::Signature::from_bytes(signature);
                key.verify(message, &signature)
                    .map_err(|_| anyhow::anyhow!("a signature doesn't check out"))?;
            }
            m += 32; // blockhash
            let instructions = compact(message, &mut m);
            for _ in 0..instructions {
                let program = keys[message[m] as usize];
                m += 1;
                let n_accounts = compact(message, &mut m);
                let accounts: Vec<solana::Pubkey> = (0..n_accounts)
                    .map(|_| {
                        let key = keys[message[m] as usize];
                        m += 1;
                        key
                    })
                    .collect();
                let n_data = compact(message, &mut m);
                let data = &message[m..m + n_data];
                m += n_data;
                self.apply_instruction(&program, &accounts, data)?;
            }
            // Solana takes its fee from the payer (the first key):
            // 5,000 lamports a signature in every transaction these
            // flows send. The swap budgets for it explicitly.
            if let Some(payer) = keys.first() {
                let mut all = self.accounts.borrow_mut();
                if let Some(account) = all.get_mut(payer) {
                    account.lamports = account.lamports.saturating_sub(5_000);
                }
            }
            Ok(())
        }

        fn apply_instruction(
            &self,
            program: &solana::Pubkey,
            accounts: &[solana::Pubkey],
            data: &[u8],
        ) -> anyhow::Result<()> {
            let mut all = self.accounts.borrow_mut();
            if *program == solana::SYSTEM_PROGRAM {
                let disc = u32::from_le_bytes(data[0..4].try_into().unwrap());
                match disc {
                    // CreateAccount
                    0 => {
                        let lamports = u64::from_le_bytes(data[4..12].try_into().unwrap());
                        let space = u64::from_le_bytes(data[12..20].try_into().unwrap());
                        let owner: solana::Pubkey = data[20..52].try_into().unwrap();
                        let payer = all.get_mut(&accounts[0]).ok_or_else(|| anyhow::anyhow!("payer missing"))?;
                        if payer.lamports < lamports {
                            anyhow::bail!("not enough lamports to create the account");
                        }
                        payer.lamports -= lamports;
                        all.insert(
                            accounts[1],
                            FakeAccount { lamports, owner, data: vec![0; space as usize] },
                        );
                    }
                    // Transfer
                    2 => {
                        let lamports = u64::from_le_bytes(data[4..12].try_into().unwrap());
                        let from = all.get_mut(&accounts[0]).ok_or_else(|| anyhow::anyhow!("sender missing"))?;
                        if from.lamports < lamports {
                            anyhow::bail!("not enough lamports to transfer");
                        }
                        from.lamports -= lamports;
                        let to = all.entry(accounts[1]).or_insert(FakeAccount {
                            lamports: 0,
                            owner: solana::SYSTEM_PROGRAM,
                            data: Vec::new(),
                        });
                        to.lamports += lamports;
                    }
                    // Assign
                    1 => {
                        let owner: solana::Pubkey = data[4..36].try_into().unwrap();
                        let account = all.get_mut(&accounts[0]).ok_or_else(|| anyhow::anyhow!("account missing"))?;
                        account.owner = owner;
                    }
                    // Allocate
                    8 => {
                        let space = u64::from_le_bytes(data[4..12].try_into().unwrap());
                        let account = all.get_mut(&accounts[0]).ok_or_else(|| anyhow::anyhow!("account missing"))?;
                        account.data = vec![0; space as usize];
                    }
                    other => anyhow::bail!("system instruction {other} not rehearsed"),
                }
                return Ok(());
            }
            if *program == FAKE_PROGRAM {
                let at = accounts[0];
                match data[0] {
                    // Lock: the account keeps the lamports its
                    // creation funded it with; its data is the terms.
                    0 => {
                        let account = all.get_mut(&at).ok_or_else(|| anyhow::anyhow!("lock account missing"))?;
                        let mut stored = data.to_vec();
                        stored[0] = 1;
                        account.data = stored;
                        account.owner = FAKE_PROGRAM;
                    }
                    // Claim: pay the seller the locked amount and
                    // remember the revealed secret.
                    1 => {
                        let terms = {
                            let account = all.get(&at).ok_or_else(|| anyhow::anyhow!("lock account missing"))?;
                            solana::Lock::read(
                                &solana::Account {
                                    lamports: account.lamports,
                                    data: account.data.clone(),
                                    owner: account.owner,
                                    executable: false,
                                },
                                &FAKE_PROGRAM,
                            )
                            .ok_or_else(|| anyhow::anyhow!("not a lock"))?
                        };
                        let secret: [u8; 32] = data[1..33].try_into().unwrap();
                        if orien_ledger::lock_hash(&secret) != terms.hash {
                            anyhow::bail!("the secret doesn't open the lock");
                        }
                        let account = all.get_mut(&at).unwrap();
                        account.lamports -= terms.amount;
                        account.data[0] = 0;
                        let seller = all.entry(terms.seller).or_insert(FakeAccount {
                            lamports: 0,
                            owner: solana::SYSTEM_PROGRAM,
                            data: Vec::new(),
                        });
                        seller.lamports += terms.amount;
                        self.secrets.borrow_mut().insert(at, secret);
                    }
                    // Refund: everything back to the buyer, after the
                    // deadline.
                    2 => {
                        let terms = {
                            let account = all.get(&at).ok_or_else(|| anyhow::anyhow!("lock account missing"))?;
                            solana::Lock::read(
                                &solana::Account {
                                    lamports: account.lamports,
                                    data: account.data.clone(),
                                    owner: account.owner,
                                    executable: false,
                                },
                                &FAKE_PROGRAM,
                            )
                            .ok_or_else(|| anyhow::anyhow!("not a lock"))?
                        };
                        if self.time.get() <= terms.deadline {
                            anyhow::bail!("the lock's deadline hasn't passed");
                        }
                        let held = {
                            let account = all.get_mut(&at).unwrap();
                            let held = account.lamports;
                            account.lamports = 0;
                            account.data[0] = 0;
                            held
                        };
                        let buyer = all.entry(terms.buyer).or_insert(FakeAccount {
                            lamports: 0,
                            owner: solana::SYSTEM_PROGRAM,
                            data: Vec::new(),
                        });
                        buyer.lamports += held;
                    }
                    other => anyhow::bail!("lock instruction {other} not rehearsed"),
                }
                return Ok(());
            }
            anyhow::bail!("a program this rehearsal doesn't know")
        }
    }

    impl Sol for FakeSol {
        fn lock_program(&self) -> Option<solana::Pubkey> {
            Some(FAKE_PROGRAM)
        }

        fn balance(&self, who: &solana::Pubkey) -> anyhow::Result<u64> {
            Ok(self.balance_of(who))
        }

        fn account(&self, who: &solana::Pubkey) -> anyhow::Result<Option<solana::Account>> {
            Ok(self.accounts.borrow().get(who).map(|account| solana::Account {
                lamports: account.lamports,
                data: account.data.clone(),
                owner: account.owner,
                executable: false,
            }))
        }

        fn lock(&self, at: &solana::Pubkey) -> anyhow::Result<Option<solana::Lock>> {
            let Some(account) = self.account(at)? else { return Ok(None) };
            Ok(solana::Lock::read(&account, &FAKE_PROGRAM))
        }

        fn time(&self) -> anyhow::Result<i64> {
            Ok(self.time.get())
        }

        fn rent(&self, len: u64) -> anyhow::Result<u64> {
            Ok((len + 128) * 6960)
        }

        fn blockhash(&self) -> anyhow::Result<[u8; 32]> {
            Ok([7u8; 32])
        }

        fn send(&self, transaction: &[u8]) -> anyhow::Result<String> {
            self.apply(transaction)?;
            let signature = solana::signature_of(transaction);
            self.sent.borrow_mut().insert(signature.clone());
            Ok(signature)
        }

        fn landed(&self, signature: &str) -> anyhow::Result<Option<Landed>> {
            Ok(self.sent.borrow().contains(signature).then_some(Landed::Finalized))
        }

        fn secret(
            &self,
            lock: &solana::Pubkey,
            hash: &[u8; 32],
        ) -> anyhow::Result<Option<[u8; 32]>> {
            let secrets = self.secrets.borrow();
            Ok(secrets
                .get(lock)
                .copied()
                .filter(|secret| orien_ledger::lock_hash(secret) == *hash))
        }
    }

    fn step_until(
        kept: &mut Kept,
        wallet: &mut Wallet,
        genesis: &Genesis,
        sol: &FakeSol,
        want: &str,
        reached: impl Fn(&SolSwap) -> bool,
    ) {
        for _ in 0..40 {
            if reached(&kept.swap) {
                return;
            }
            step_kept(kept, wallet, genesis, sol);
            std::thread::sleep(Duration::from_millis(200));
        }
        panic!(
            "the swap never reached {want}: stage {:?}, problem {:?}",
            kept.swap.stage, kept.problem
        );
    }

    // -- Phase B: the whole swap, both legs ----------------------------

    #[test]
    fn devnet_full_swap_with_fake_sol() {
        let dir = temp_dir("fullswap");
        let (mut wallet_a, address_a) = make_wallet(&dir.join("a"));
        let (mut wallet_b, address_b) = make_wallet(&dir.join("b"));
        let devnet = start_devnet(
            &dir,
            3600,
            vec![Allocation { account: address_a, amount: 10_000_000_000 }],
        );
        let genesis = &devnet.genesis;
        let sol = FakeSol::new();

        // The two external SOL wallets: the seller's payout and the
        // buyer's own wallet (which pays, and takes refunds).
        let payout_key = Keypair::random();
        let payout = solana::text(&payout_key.pubkey());
        let buyer_key = Keypair::random();
        let refund = solana::text(&buyer_key.pubkey());
        sol.fund(buyer_key.pubkey(), 1_000_000_000);

        const ORN: u64 = 2_000_000_000;
        const PRICE: u64 = 20_000_000; // 0.02 SOL

        // The seller starts, and the swap is saved before its first
        // step signs anything (persist-before-sign).
        let mut seller = {
            let fee_secret = wallet_a.solana_secret();
            let orien = BridgeOrien::new(&mut wallet_a, genesis);
            let swap = SolSwap::sell(&orien, "devnet", address_b, ORN, PRICE, &payout, &fee_secret)
                .expect("sell starts");
            Kept::new(swap)
        };
        swaps_save(&dir, &[seller.clone()]).expect("save seller");
        step_until(&mut seller, &mut wallet_a, genesis, &sol, "reply", |swap| {
            swap.stage == SolStage::WaitingForReply
        });
        assert!(seller.offer.is_some(), "a locked sale has an offer code");
        // A restart here loses nothing: the state step-all saved is
        // the state the app reopens with.
        swaps_save(&dir, &[seller.clone()]).expect("save stepped seller");
        seller = swaps_load(&dir).into_iter().next().expect("reload seller");
        assert_eq!(seller.swap.stage, SolStage::WaitingForReply);

        // The buyer takes the offer.
        let offer = SolOffer::read(seller.offer.as_deref().unwrap()).expect("offer reads");
        let (buyer_swap, reply) = {
            let orien = BridgeOrien::new(&mut wallet_b, genesis);
            SolSwap::buy(&orien, &sol, "devnet", &offer, &refund).expect("buy starts")
        };
        let mut buyer = Kept::new(buyer_swap);
        buyer.reply = Some(reply.code());
        assert_eq!(buyer.swap.stage, SolStage::WaitingForPayment);

        // The reply goes back to the seller (by hand here; on the
        // board, the drive passes it through the postbox).
        seller.swap.accept(&reply).expect("seller accepts the reply");

        // The buyer pays the one-time address from their own wallet,
        // exactly what the pay screen asks.
        let pay_to = solana::address(&buyer.swap.pay_address().expect("pay address"))
            .expect("pay address parses");
        let wire = solana::transaction(
            &buyer_key,
            &[],
            &[solana::transfer(&buyer_key.pubkey(), &pay_to, buyer.swap.to_pay)],
            sol.blockhash().unwrap(),
        )
        .expect("payment transaction");
        sol.send(&wire).expect("payment lands");
        let after_pay = sol.balance_of(&buyer_key.pubkey());

        // The buyer locks the SOL; the seller takes it (revealing
        // the secret); time passes; the seller delivers the ORN.
        step_until(&mut buyer, &mut wallet_b, genesis, &sol, "secret", |swap| {
            swap.stage == SolStage::WaitingForSecret
        });
        step_until(&mut seller, &mut wallet_a, genesis, &sol, "claiming", |swap| {
            matches!(swap.stage, SolStage::Claiming | SolStage::Done)
        });
        assert_eq!(sol.balance_of(&payout_key.pubkey()), PRICE, "the seller was paid");
        sol.time.set(sol.time.get() + 400);
        step_until(&mut seller, &mut wallet_a, genesis, &sol, "done", |swap| {
            swap.stage == SolStage::Done
        });
        step_until(&mut buyer, &mut wallet_b, genesis, &sol, "done", |swap| {
            swap.stage == SolStage::Done
        });
        assert!(buyer.swap.orn_claimed, "the buyer has the ORN");

        // Both legs settled exactly once.
        assert_eq!(
            devnet.spendable(&address_b, 1),
            Some((ORN - 1_000) as i128),
            "B holds the ORN minus the claim's minimum fee"
        );
        assert_eq!(
            devnet.spendable(&address_a, 1),
            Some((10_000_000_000 - ORN - 2_000_000) as i128),
            "A paid the ORN and the lock's 0.1% fee"
        );
        assert_eq!(sol.balance_of(&pay_to), 0, "the one-time address was swept");
        assert!(
            sol.balance_of(&buyer_key.pubkey()) > after_pay,
            "the leftovers came back to the buyer's wallet"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    // -- the store, without a network -----------------------------------

    struct StubOrien {
        made: RefCell<Option<(LockRef, Hash32, u64, [u8; 32], u64)>>,
    }

    impl Orien for StubOrien {
        fn network(&self) -> String {
            "stubnet".into()
        }

        fn me(&self) -> Hash32 {
            Hash32([3u8; 32])
        }

        fn epoch(&self) -> anyhow::Result<u64> {
            Ok(10)
        }

        fn latest_epoch(&self) -> anyhow::Result<u64> {
            Ok(10)
        }

        fn epoch_seconds(&self) -> u64 {
            3600
        }

        fn next_seq(&self) -> anyhow::Result<u64> {
            Ok(0)
        }

        fn proven(&self, lock: &LockRef) -> anyhow::Result<LockState> {
            match &*self.made.borrow() {
                Some((made, to, amount, hash, until)) if made == lock => Ok(LockState {
                    epoch: 10,
                    waiting: Some(Waiting {
                        to: *to,
                        amount: *amount,
                        hash: *hash,
                        until: *until,
                    }),
                    secret: None,
                }),
                _ => Err(anyhow::anyhow!("the lock isn't proven yet")),
            }
        }

        fn lock(
            &self,
            seq: u64,
            to: &Hash32,
            amount: u64,
            hash: [u8; 32],
            until: u64,
        ) -> anyhow::Result<LockRef> {
            let reference = LockRef { from: self.me(), seq };
            *self.made.borrow_mut() = Some((reference, *to, amount, hash, until));
            Ok(reference)
        }

        fn claim(
            &self,
            _lock: &LockRef,
            _payee: &Hash32,
            _amount: u64,
            _secret: [u8; 32],
        ) -> anyhow::Result<()> {
            Ok(())
        }

        fn still_waiting(&self, _lock: &LockRef) -> anyhow::Result<Option<bool>> {
            Ok(Some(true))
        }
    }

    #[test]
    fn swap_store_roundtrip_views_and_codes() {
        let dir = temp_dir("store");
        let stub = StubOrien { made: RefCell::new(None) };
        let payout = solana::text(&Keypair::random().pubkey());
        let mut swap = SolSwap::sell(
            &stub,
            "devnet",
            Hash32([4u8; 32]),
            1_000_000_000,
            10_000_000,
            &payout,
            &[5u8; 32],
        )
        .expect("sell starts");
        let mut kept = Kept::new(swap.clone());
        let view = swap_view(&kept);
        assert_eq!(view["role"], "sell");
        assert_eq!(view["stage"], "locking");
        assert_eq!(view["orn"], "1");
        assert_eq!(view["finished"], false);

        // One step against the stub locks and proves: the offer code
        // appears and round-trips.
        let sol = FakeSol::new();
        swap.step(&sol, &stub).expect("step");
        assert_eq!(swap.stage, SolStage::WaitingForReply);
        let offer = swap.offer("stubnet".into()).expect("offer");
        let read = SolOffer::read(&offer.code()).expect("offer code reads");
        assert_eq!(read.network, "stubnet");
        assert_eq!(read.orn, 1_000_000_000);
        assert_eq!(read.lamports, 10_000_000);
        assert_eq!(read.buyer, Hash32([4u8; 32]));

        // The saved file is the swap: secret, stage and all.
        kept.swap = swap;
        swaps_save(&dir, &[kept.clone()]).expect("save");
        let loaded = swaps_load(&dir);
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].id, kept.id);
        assert_eq!(loaded[0].swap.stage, SolStage::WaitingForReply);
        assert_eq!(loaded[0].swap.secret, kept.swap.secret);
        assert!(loaded[0].swap.secret.is_some(), "the secret is in the saved swap");

        // Only a finished swap can be discarded (a seller is
        // finished when its ORN are delivered, not merely Done).
        assert!(swap_discard(&dir, &kept.id).is_err());
        kept.swap.stage = SolStage::Done;
        kept.swap.orn_delivered = true;
        swaps_save(&dir, &[kept.clone()]).expect("save done");
        swap_discard(&dir, &kept.id).expect("discard finished");
        assert!(swaps_load(&dir).is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The board's public reads, against the live board. Ignored by
    /// default (it needs the network); run with `-- --ignored` when
    /// checking the board client by hand. It only reads.
    #[test]
    #[ignore]
    fn live_board_public_reads() {
        let dir = temp_dir("board");
        let offers = board_offers(&dir).expect("offers");
        assert!(offers["offers"].is_array(), "the board answers with offers");
        let history = board_history(&dir).expect("history");
        assert!(history.is_array() || history["swaps"].is_array());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
