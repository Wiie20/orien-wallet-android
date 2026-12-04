//! Built-in Solana account (PROTOCOL.md §30, v0.6.0; §39, v0.9.4).
//!
//! v0.9.4 UNIFIES the Solana account with the Orien wallet, on the
//! owner's order (1 Dec 2026 22:54 WIB: "Bikin SOL 1 paket sama
//! Orien. Jadi tambah/import phrase, dapet 2 address langsung
//! Orien & SOL."): the account is DERIVED from the wallet's own
//! Orien phrase, exactly as the official desktop wallet derives
//! it — `Wallet::solana_secret()` =
//! `blake3::derive_key("orien wallet solana 2026-11-16 ed25519",
//! seed)` over the account seed (`phrase::account_seed(master,
//! 1)`), the 32-byte result read as an Ed25519 secret. Creating
//! or restoring an Orien wallet therefore yields its Solana
//! address at the same moment, and the same phrase restores the
//! same Solana address here and on the desktop. There is no
//! second phrase, no link step, and nothing Solana-shaped is
//! stored: the key is re-derived from the loaded wallet per call
//! and zeroized on drop.
//!
//! This REPLACES the §30 model (a separate BIP39 phrase per
//! wallet in `solana.json`, SLIP-0010 m/44'/501'/0'/0'), which
//! the owner cancelled the same evening. The legacy store is
//! REMOVED, not migrated (owner's order, 22:57 WIB: "Hapus aja
//! sol yg lama. Ga ada isinya juga" — the one legacy account in
//! the field was empty): `solana.json` is never read, and every
//! status / build call deletes it from the wallet directory on
//! sight, so an upgraded phone drops the old account outright
//! and the derived account is the only Solana account.
//!
//! What lives here:
//! - the derived key + address (from the upstream `Wallet`,
//!   loaded per call through `core::load_wallet` — the same
//!   sanctioned read `core::phrase_for_dir` uses);
//! - Ed25519 signing (ed25519-dalek) and legacy Solana
//!   transaction construction for SOL transfers and USDC (SPL)
//!   transfers, including associated-token-account derivation
//!   (PDA) and the idempotent create-ATA instruction — all
//!   unchanged from §30.
//!
//! What does NOT live here: networking. Kotlin talks Solana
//! JSON-RPC over HTTPS itself (balances, blockhash, send) and
//! hands this module the public inputs (recipient, amount,
//! blockhash); the module builds and signs, and returns the
//! base64 transaction. The signing key never leaves this module.
//! No phrase crosses the JNI boundary in this module at all any
//! more: the Orien phrase stays on its own §17 paths.
//!
//! Storage posture is the owner's standing no-lock design (§17):
//! the wallet file is unsealed in the app-private wallet
//! directory, and the derived Solana key inherits exactly that
//! posture — one paper (the Orien phrase) now controls both
//! assets, which the create/restore warnings state plainly.
//!
//! Error strings from this module are stable CODES
//! ("no_wallet", "wallet_sealed", "wallet_error", "bad_address",
//! "bad_blockhash", "bad_amount") — Kotlin maps them to
//! localized text through the string tables.

use std::path::{Path, PathBuf};

use base64ct::{Base64, Encoding};
use curve25519_dalek::edwards::CompressedEdwardsY;
use ed25519_dalek::{Signer, SigningKey};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use orien_net::keys::Wallet;
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::core;
use crate::{dir_arg, err_json, input, jni_json, ok_json};

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

/// The LEGACY store file's name inside one wallet's directory
/// (§30's separate-phrase account). Never read since v0.9.4;
/// deleted on sight by [`remove_legacy_store`].
pub const LEGACY_FILE: &str = "solana.json";

/// USDC on Solana mainnet (Circle), 6 decimals.
pub const USDC_MINT: &str = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v";
pub const USDC_DECIMALS: u8 = 6;

const SYSTEM_PROGRAM: &str = "11111111111111111111111111111111";
const TOKEN_PROGRAM: &str = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
const ATA_PROGRAM: &str = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL";
/// Solana's Memo program (§43, v0.9.8): a mini app's note rides
/// with its SOL/USDC payment, as the desktop's app payments write
/// it (solana_send.rs's MEMO_PROGRAM), so the app's server can
/// match the payment to an order.
const MEMO_PROGRAM: &str = "MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr";

/// The network fee for a one-signature transaction.
pub const FEE_LAMPORTS: u64 = 5_000;
/// Rent-exempt minimum for a token account (165 bytes) — what the
/// sender pays when a send must create the recipient's USDC account.
pub const ATA_RENT_LAMPORTS: u64 = 2_039_280;

// ---------------------------------------------------------------------------
// The derived account: the wallet's own Solana key (desktop model)
// ---------------------------------------------------------------------------

/// The wallet's Solana secret, derived by the upstream library
/// exactly as the desktop derives it (`Wallet::solana_secret`).
/// Zeroized on drop by the callers that materialize a key.
pub fn derived_secret(wallet: &Wallet) -> Zeroizing<[u8; 32]> {
    Zeroizing::new(wallet.solana_secret())
}

/// The signing key of the wallet's derived Solana account.
pub fn derived_key(wallet: &Wallet) -> SigningKey {
    let secret = derived_secret(wallet);
    SigningKey::from_bytes(&secret)
}

fn address_of(key: &SigningKey) -> String {
    bs58::encode(key.verifying_key().to_bytes()).into_string()
}

/// The Solana address of the wallet's derived account — the same
/// address the desktop wallet shows for this Orien wallet.
pub fn derived_address(wallet: &Wallet) -> String {
    address_of(&derived_key(wallet))
}

/// Delete the legacy §30 store (`solana.json`) from a wallet
/// directory, best effort: the separate-phrase account is removed
/// on the owner's order, never read and never carried. A file
/// that cannot be removed must not wedge the wallet — the next
/// call tries again.
pub fn remove_legacy_store(dir: &Path) {
    let path: PathBuf = dir.join(LEGACY_FILE);
    if path.is_file() {
        let _ = std::fs::remove_file(path);
    }
}

/// Load the wallet stored in `dir` (the sanctioned upstream read)
/// and materialize its derived Solana signing key. Load failures
/// collapse to stable codes: a directory with no wallet file is
/// "no_wallet", a still-sealed v0.2.0 file is "wallet_sealed",
/// anything else is "wallet_error".
fn load_derived_key(dir: &Path) -> Result<SigningKey, String> {
    remove_legacy_store(dir);
    if !core::has_wallet(dir) {
        return Err("no_wallet".to_string());
    }
    let wallet = core::load_wallet(dir).map_err(|e| {
        if e.contains("sealed") {
            "wallet_sealed".to_string()
        } else if e.contains("no wallet") {
            "no_wallet".to_string()
        } else {
            "wallet_error".to_string()
        }
    })?;
    Ok(derived_key(&wallet))
}

/// (linked, address) for a wallet directory — public data only.
/// "linked" now means exactly "an Orien wallet lives here": its
/// derived Solana account exists from the wallet's first moment.
/// A directory with no wallet file is (false, None); a wallet
/// that cannot be opened is an error, never a silent "unlinked".
pub fn status(dir: &Path) -> Result<(bool, Option<String>), String> {
    remove_legacy_store(dir);
    if !core::has_wallet(dir) {
        return Ok((false, None));
    }
    let key = load_derived_key(dir)?;
    Ok((true, Some(address_of(&key))))
}

// ---------------------------------------------------------------------------
// Keys and addresses
// ---------------------------------------------------------------------------

/// Decode a base58 Solana public key; exactly 32 bytes or an error.
pub fn decode_pubkey(text: &str) -> Result<[u8; 32], String> {
    let bytes = bs58::decode(text.trim()).into_vec().map_err(|_| "bad_address".to_string())?;
    <[u8; 32]>::try_from(bytes.as_slice()).map_err(|_| "bad_address".to_string())
}

fn encode_pubkey(bytes: &[u8; 32]) -> String {
    bs58::encode(bytes).into_string()
}

// ---------------------------------------------------------------------------
// Program-derived addresses (the associated token account)
// ---------------------------------------------------------------------------

fn create_program_address(seeds: &[&[u8]], bump: u8, program: &[u8; 32]) -> Option<[u8; 32]> {
    let mut hasher = Sha256::new();
    for seed in seeds {
        hasher.update(seed);
    }
    hasher.update([bump]);
    hasher.update(program);
    hasher.update(b"ProgramDerivedAddress");
    let digest: [u8; 32] = hasher.finalize().into();
    // A PDA must NOT be a valid Ed25519 point (no private key exists).
    if CompressedEdwardsY(digest).decompress().is_some() {
        return None;
    }
    Some(digest)
}

fn find_program_address(seeds: &[&[u8]], program: &[u8; 32]) -> ([u8; 32], u8) {
    for bump in (0..=255u8).rev() {
        if let Some(address) = create_program_address(seeds, bump, program) {
            return (address, bump);
        }
    }
    unreachable!("no viable bump exists for well-formed seeds")
}

/// The USDC associated token account of `owner` (any wallet).
pub fn usdc_ata(owner: &[u8; 32]) -> [u8; 32] {
    let token = decode_pubkey(TOKEN_PROGRAM).expect("token program id");
    let ata_program = decode_pubkey(ATA_PROGRAM).expect("ata program id");
    let mint = decode_pubkey(USDC_MINT).expect("usdc mint");
    find_program_address(&[owner, &token, &mint], &ata_program).0
}

// ---------------------------------------------------------------------------
// Legacy transaction construction
// ---------------------------------------------------------------------------

#[derive(Clone, Copy, PartialEq)]
struct Meta {
    pubkey: [u8; 32],
    signer: bool,
    writable: bool,
}

struct Instruction {
    program: [u8; 32],
    accounts: Vec<Meta>,
    data: Vec<u8>,
}

fn shortvec(mut n: usize, out: &mut Vec<u8>) {
    loop {
        let mut byte = (n & 0x7f) as u8;
        n >>= 7;
        if n > 0 {
            byte |= 0x80;
        }
        out.push(byte);
        if n == 0 {
            break;
        }
    }
}

/// Compile a legacy message: fee payer first, then writable
/// signers, read-only signers, writable non-signers, read-only
/// non-signers; privileges merge by OR across instructions.
fn compile_message(
    payer: &[u8; 32],
    instructions: &[Instruction],
    blockhash: &[u8; 32],
) -> Vec<u8> {
    let mut metas: Vec<Meta> = vec![Meta { pubkey: *payer, signer: true, writable: true }];
    let mut add_meta = |meta: Meta| {
        if let Some(existing) = metas.iter_mut().find(|m| m.pubkey == meta.pubkey) {
            existing.signer |= meta.signer;
            existing.writable |= meta.writable;
        } else {
            metas.push(meta);
        }
    };
    for ix in instructions {
        for account in &ix.accounts {
            add_meta(*account);
        }
        add_meta(Meta { pubkey: ix.program, signer: false, writable: false });
    }
    let ordered: Vec<Meta> = {
        let mut v: Vec<Meta> = Vec::with_capacity(metas.len());
        v.extend(metas.iter().filter(|m| m.signer && m.writable));
        v.extend(metas.iter().filter(|m| m.signer && !m.writable));
        v.extend(metas.iter().filter(|m| !m.signer && m.writable));
        v.extend(metas.iter().filter(|m| !m.signer && !m.writable));
        v
    };
    let num_signers = ordered.iter().filter(|m| m.signer).count() as u8;
    let num_ro_signed = ordered.iter().filter(|m| m.signer && !m.writable).count() as u8;
    let num_ro_unsigned = ordered.iter().filter(|m| !m.signer && !m.writable).count() as u8;
    let index_of = |pubkey: &[u8; 32]| -> u8 {
        ordered.iter().position(|m| &m.pubkey == pubkey).expect("account in message") as u8
    };
    let mut msg = Vec::with_capacity(256);
    msg.extend_from_slice(&[num_signers, num_ro_signed, num_ro_unsigned]);
    shortvec(ordered.len(), &mut msg);
    for meta in &ordered {
        msg.extend_from_slice(&meta.pubkey);
    }
    msg.extend_from_slice(blockhash);
    shortvec(instructions.len(), &mut msg);
    for ix in instructions {
        msg.push(index_of(&ix.program));
        shortvec(ix.accounts.len(), &mut msg);
        for account in &ix.accounts {
            msg.push(index_of(&account.pubkey));
        }
        shortvec(ix.data.len(), &mut msg);
        msg.extend_from_slice(&ix.data);
    }
    msg
}

/// Sign a compiled message with the payer key; emit the wire
/// transaction (signature count + signatures + message).
fn sign_transaction(key: &SigningKey, message: &[u8]) -> Vec<u8> {
    let signature = key.sign(message);
    let mut tx = Vec::with_capacity(1 + 64 + message.len());
    shortvec(1, &mut tx);
    tx.extend_from_slice(&signature.to_bytes());
    tx.extend_from_slice(message);
    tx
}

/// The Memo instruction for a payment's note: no accounts, the
/// note itself as data (the desktop's shape, verbatim).
fn memo_instruction(memo: &str) -> Instruction {
    Instruction {
        program: decode_pubkey(MEMO_PROGRAM).expect("memo program id"),
        accounts: vec![],
        data: memo.as_bytes().to_vec(),
    }
}

fn build_sol_transfer(
    key: &SigningKey,
    to: &[u8; 32],
    lamports: u64,
    blockhash: &[u8; 32],
) -> Vec<u8> {
    build_sol_transfer_memo(key, to, lamports, blockhash, "")
}

/// A SOL transfer with the app's note appended (§43): the note
/// goes last, as the desktop's app_quote appends it to the plan.
fn build_sol_transfer_memo(
    key: &SigningKey,
    to: &[u8; 32],
    lamports: u64,
    blockhash: &[u8; 32],
    memo: &str,
) -> Vec<u8> {
    let payer = key.verifying_key().to_bytes();
    let system = decode_pubkey(SYSTEM_PROGRAM).expect("system program id");
    let mut data = Vec::with_capacity(12);
    data.extend_from_slice(&2u32.to_le_bytes()); // SystemInstruction::Transfer
    data.extend_from_slice(&lamports.to_le_bytes());
    let ix = Instruction {
        program: system,
        accounts: vec![
            Meta { pubkey: payer, signer: true, writable: true },
            Meta { pubkey: *to, signer: false, writable: true },
        ],
        data,
    };
    let mut instructions = vec![ix];
    if !memo.is_empty() {
        instructions.push(memo_instruction(memo));
    }
    let message = compile_message(&payer, &instructions, blockhash);
    sign_transaction(key, &message)
}

fn build_usdc_transfer(
    key: &SigningKey,
    to: &[u8; 32],
    dest_token_account: Option<&[u8; 32]>,
    create_ata: bool,
    amount_micro: u64,
    blockhash: &[u8; 32],
) -> Vec<u8> {
    build_usdc_transfer_memo(key, to, dest_token_account, create_ata, amount_micro, blockhash, "")
}

/// A USDC transfer with the app's note appended (§43), the note
/// last, as the desktop's app_quote appends it to the plan.
#[allow(clippy::too_many_arguments)]
fn build_usdc_transfer_memo(
    key: &SigningKey,
    to: &[u8; 32],
    dest_token_account: Option<&[u8; 32]>,
    create_ata: bool,
    amount_micro: u64,
    blockhash: &[u8; 32],
    memo: &str,
) -> Vec<u8> {
    let payer = key.verifying_key().to_bytes();
    let system = decode_pubkey(SYSTEM_PROGRAM).expect("system program id");
    let token = decode_pubkey(TOKEN_PROGRAM).expect("token program id");
    let ata_program = decode_pubkey(ATA_PROGRAM).expect("ata program id");
    let mint = decode_pubkey(USDC_MINT).expect("usdc mint");
    let source_ata = usdc_ata(&payer);
    let dest_ata = usdc_ata(to);
    let dest = dest_token_account.copied().unwrap_or(dest_ata);
    let mut instructions = Vec::with_capacity(2);
    if create_ata {
        // CreateAssociatedTokenAccountIdempotent (data = [1]): a
        // no-op if the account already exists, so a raced check on
        // the Kotlin side can never fail the whole send.
        instructions.push(Instruction {
            program: ata_program,
            accounts: vec![
                Meta { pubkey: payer, signer: true, writable: true },
                Meta { pubkey: dest_ata, signer: false, writable: true },
                Meta { pubkey: *to, signer: false, writable: false },
                Meta { pubkey: mint, signer: false, writable: false },
                Meta { pubkey: system, signer: false, writable: false },
                Meta { pubkey: token, signer: false, writable: false },
            ],
            data: vec![1],
        });
    }
    let mut data = Vec::with_capacity(10);
    data.push(12); // TokenInstruction::TransferChecked
    data.extend_from_slice(&amount_micro.to_le_bytes());
    data.push(USDC_DECIMALS);
    instructions.push(Instruction {
        program: token,
        accounts: vec![
            Meta { pubkey: source_ata, signer: false, writable: true },
            Meta { pubkey: mint, signer: false, writable: false },
            Meta { pubkey: dest, signer: false, writable: true },
            Meta { pubkey: payer, signer: true, writable: false },
        ],
        data,
    });
    if !memo.is_empty() {
        instructions.push(memo_instruction(memo));
    }
    let message = compile_message(&payer, &instructions, blockhash);
    sign_transaction(key, &message)
}

// ---------------------------------------------------------------------------
// JNI exports
// ---------------------------------------------------------------------------

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaStatus
/// {"ok":true,"linked":bool,"address"?} for the wallet directory.
/// Since v0.9.4 "linked" is true exactly when an Orien wallet
/// lives in the directory: its Solana account is the derived one.
/// Reading the status also deletes any legacy `solana.json`.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaStatus(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match status(&dir) {
            Ok((linked, address)) => {
                let mut fields = serde_json::json!({ "linked": linked });
                if let Some(address) = address {
                    fields["address"] = serde_json::Value::String(address);
                }
                ok_json(fields)
            }
            Err(e) => err_json(&e),
        }
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaUsdcAta
/// The USDC associated token account of any owner address (pure
/// derivation, no secrets): Kotlin uses it to check whether a
/// recipient already has a USDC account before a send.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaUsdcAta(
    env: JNIEnv,
    _class: JClass,
    owner: JString,
) -> jstring {
    jni_json(env, |env| {
        let owner = match input(env, &owner) {
            Ok(o) => o,
            Err(e) => return err_json(&e),
        };
        match decode_pubkey(&owner) {
            Ok(bytes) => ok_json(serde_json::json!({ "ata": encode_pubkey(&usdc_ata(&bytes)) })),
            Err(e) => err_json(&e),
        }
    })
}

fn parse_amount(text: &str) -> Result<u64, String> {
    let value: u64 = text.trim().parse().map_err(|_| "bad_amount".to_string())?;
    if value == 0 {
        return Err("bad_amount".into());
    }
    Ok(value)
}

fn parse_blockhash(text: &str) -> Result<[u8; 32], String> {
    bs58::decode(text.trim())
        .into_vec()
        .map_err(|_| "bad_blockhash".to_string())?
        .try_into()
        .map_err(|_| "bad_blockhash".to_string())
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildSolTx
/// Build + sign a SOL transfer with the wallet's DERIVED Solana
/// key. Kotlin supplies the fresh blockhash from its RPC read;
/// the reply carries the base64 wire transaction for its
/// sendTransaction call.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildSolTx(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    to: JString,
    lamports: JString,
    blockhash: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let (to, lamports, blockhash) = match (|| -> Result<_, String> {
            Ok((
                decode_pubkey(&input(env, &to)?)?,
                parse_amount(&input(env, &lamports)?)?,
                parse_blockhash(&input(env, &blockhash)?)?,
            ))
        })() {
            Ok(values) => values,
            Err(e) => return err_json(&e),
        };
        let key = match load_derived_key(&dir) {
            Ok(k) => k,
            Err(e) => return err_json(&e),
        };
        let tx = build_sol_transfer(&key, &to, lamports, &blockhash);
        ok_json(serde_json::json!({
            "txBase64": Base64::encode_string(&tx),
            "feeLamports": FEE_LAMPORTS.to_string(),
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildUsdcTx
/// Build + sign a USDC transfer with the wallet's DERIVED Solana
/// key. `destTokenAccount` is the recipient's existing USDC token
/// account when Kotlin's RPC read found one ("" otherwise);
/// `createAta` asks for the idempotent create instruction for
/// the recipient's ATA (the sender pays its rent), used when the
/// recipient has no USDC account yet.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildUsdcTx(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    to: JString,
    micro: JString,
    blockhash: JString,
    dest_token_account: JString,
    create_ata: jboolean,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let parsed = (|| -> Result<_, String> {
            let dest_text = input(env, &dest_token_account)?;
            let dest = if dest_text.trim().is_empty() {
                None
            } else {
                Some(decode_pubkey(&dest_text)?)
            };
            Ok((
                decode_pubkey(&input(env, &to)?)?,
                parse_amount(&input(env, &micro)?)?,
                parse_blockhash(&input(env, &blockhash)?)?,
                dest,
            ))
        })();
        let (to, micro, blockhash, dest) = match parsed {
            Ok(values) => values,
            Err(e) => return err_json(&e),
        };
        let create_ata = create_ata != 0;
        let key = match load_derived_key(&dir) {
            Ok(k) => k,
            Err(e) => return err_json(&e),
        };
        let tx = build_usdc_transfer(&key, &to, dest.as_ref(), create_ata, micro, &blockhash);
        ok_json(serde_json::json!({
            "txBase64": Base64::encode_string(&tx),
            "feeLamports": FEE_LAMPORTS.to_string(),
            "ataRentLamports": (if create_ata { ATA_RENT_LAMPORTS } else { 0 }).to_string(),
            "destAta": encode_pubkey(&usdc_ata(&to)),
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildSolTxMemo
/// A mini app's SOL payment (§43): the transfer plus the app's
/// note under the Memo program, the desktop's app payment shape.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildSolTxMemo(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    to: JString,
    lamports: JString,
    blockhash: JString,
    memo: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let parsed = (|| -> Result<_, String> {
            Ok((
                decode_pubkey(&input(env, &to)?)?,
                parse_amount(&input(env, &lamports)?)?,
                parse_blockhash(&input(env, &blockhash)?)?,
                input(env, &memo)?,
            ))
        })();
        let (to, lamports, blockhash, memo) = match parsed {
            Ok(values) => values,
            Err(e) => return err_json(&e),
        };
        let key = match load_derived_key(&dir) {
            Ok(k) => k,
            Err(e) => return err_json(&e),
        };
        let tx = build_sol_transfer_memo(&key, &to, lamports, &blockhash, &memo);
        ok_json(serde_json::json!({
            "txBase64": Base64::encode_string(&tx),
            "feeLamports": FEE_LAMPORTS.to_string(),
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildUsdcTxMemo
/// A mini app's USDC payment (§43): as the plain USDC builder,
/// plus the app's note under the Memo program.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaBuildUsdcTxMemo(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
    to: JString,
    micro: JString,
    blockhash: JString,
    dest_token_account: JString,
    create_ata: jboolean,
    memo: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        let parsed = (|| -> Result<_, String> {
            let dest_text = input(env, &dest_token_account)?;
            let dest = if dest_text.trim().is_empty() {
                None
            } else {
                Some(decode_pubkey(&dest_text)?)
            };
            Ok((
                decode_pubkey(&input(env, &to)?)?,
                parse_amount(&input(env, &micro)?)?,
                parse_blockhash(&input(env, &blockhash)?)?,
                dest,
                input(env, &memo)?,
            ))
        })();
        let (to, micro, blockhash, dest, memo) = match parsed {
            Ok(values) => values,
            Err(e) => return err_json(&e),
        };
        let create_ata = create_ata != 0;
        let key = match load_derived_key(&dir) {
            Ok(k) => k,
            Err(e) => return err_json(&e),
        };
        let tx = build_usdc_transfer_memo(&key, &to, dest.as_ref(), create_ata, micro, &blockhash, &memo);
        ok_json(serde_json::json!({
            "txBase64": Base64::encode_string(&tx),
            "feeLamports": FEE_LAMPORTS.to_string(),
            "ataRentLamports": (if create_ata { ATA_RENT_LAMPORTS } else { 0 }).to_string(),
            "destAta": encode_pubkey(&usdc_ata(&to)),
        }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaIsWallet
/// Whether an address is a wallet key — a point on the Ed25519
/// curve (the desktop's `is_solana_wallet`): an app may only be
/// paid at a wallet address, never a program's.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaIsWallet(
    env: JNIEnv,
    _class: JClass,
    address: JString,
) -> jstring {
    jni_json(env, |env| {
        let text = match input(env, &address) {
            Ok(t) => t,
            Err(e) => return err_json(&e),
        };
        let wallet = decode_pubkey(&text)
            .map(|bytes| CompressedEdwardsY(bytes).decompress().is_some())
            .unwrap_or(false);
        ok_json(serde_json::json!({ "wallet": wallet }))
    })
}

// ---------------------------------------------------------------------------
// Tests — the transaction shapes stay pinned against the §30
// INDEPENDENT reference (python-mnemonic + hand-rolled SLIP-0010 +
// PyNaCl, computed 30 Nov 2026); the derivation is pinned against
// verify-solana-derived.py, an independent pure-Python
// reimplementation of the DESKTOP chain (phrase → account seed →
// blake3 derive_key → RFC 8032 ed25519), computed 1 Dec 2026.
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    /// The §30 published test key (the SLIP-0010 key of the
    /// "abandon"×11 + "about" mnemonic at m/44'/501'/0'/0'),
    /// used here purely as a fixed Ed25519 secret for the
    /// transaction-shape pins.
    const TEST_KEY_HEX: &str = "37df573b3ac4ad5b522e064e25b63ea16bcbe79d449e81a0268d1047948bb445";
    /// PyNaCl address of that key.
    const TEST_ADDRESS: &str = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk";
    const TEST_ATA: &str = "5N3f1tj9v1vc5TUZ8S7mCAnVmjVKrfnzXWhxLaxyZAgt";

    /// The v0.9.4 derivation vector (verify-solana-derived.py):
    /// a throwaway Orien phrase (master = BLAKE3 of a labelled
    /// string), the secret the DESKTOP derivation makes from it,
    /// and the Solana address that secret controls.
    const DERIVED_TEST_PHRASE: &str = "swear face empty season isolate harbor smooth useless stumble actual industry swim screen dream sad borrow crunch swear hammer post off sorry web plastic";
    const DERIVED_TEST_SECRET_HEX: &str =
        "250c8334a49eaf3bc03a974ade1df9f9522e90f108723b2275bd64c9ac34ca2a";
    const DERIVED_TEST_ADDRESS: &str = "ELyWZJSoLe2mCgmxjRXxve2MfmjM1wKbP57wrT4hVQ7D";

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    fn test_key() -> SigningKey {
        let mut bytes = [0u8; 32];
        for i in 0..32 {
            bytes[i] = u8::from_str_radix(&TEST_KEY_HEX[2 * i..2 * i + 2], 16).unwrap();
        }
        SigningKey::from_bytes(&bytes)
    }

    fn temp_wallet_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "orien-bridge-solana-test-{tag}-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("temp dir");
        dir
    }

    #[test]
    fn ata_matches_reference() {
        let owner = decode_pubkey(TEST_ADDRESS).unwrap();
        assert_eq!(encode_pubkey(&usdc_ata(&owner)), TEST_ATA);
    }

    #[test]
    fn derivation_matches_desktop_reference() {
        // Restore the throwaway phrase into a fresh wallet, then
        // read the account back through the very paths the app
        // uses: the upstream secret itself, the desktop swap
        // crate's own keypair conversion, this module's address,
        // and the directory status.
        let dir = temp_wallet_dir("derived");
        let wallet = core::restore_wallet(&dir, DERIVED_TEST_PHRASE).expect("restore test wallet");
        let secret = derived_secret(&wallet);
        assert_eq!(hex(&secret[..]), DERIVED_TEST_SECRET_HEX);
        let desktop = orien_swap::solana::Keypair::from_secret(&wallet.solana_secret());
        assert_eq!(bs58::encode(desktop.pubkey()).into_string(), DERIVED_TEST_ADDRESS);
        assert_eq!(derived_address(&wallet), DERIVED_TEST_ADDRESS);
        let (linked, address) = status(&dir).expect("status");
        assert!(linked);
        assert_eq!(address.as_deref(), Some(DERIVED_TEST_ADDRESS));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn legacy_store_is_deleted_and_never_read() {
        // A wallet directory carrying a §30 solana.json (here:
        // junk naming the OLD test address) must report the
        // DERIVED account, and the file must be gone afterwards.
        let dir = temp_wallet_dir("legacy");
        let _wallet = core::restore_wallet(&dir, DERIVED_TEST_PHRASE).expect("restore test wallet");
        let legacy = dir.join(LEGACY_FILE);
        std::fs::write(
            &legacy,
            format!(r#"{{"phrase":"abandon","address":"{TEST_ADDRESS}"}}"#),
        )
        .expect("write legacy store");
        let (linked, address) = status(&dir).expect("status");
        assert!(linked);
        assert_eq!(address.as_deref(), Some(DERIVED_TEST_ADDRESS));
        assert!(!legacy.exists(), "the legacy store is deleted on sight");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn status_without_wallet_is_unlinked() {
        let dir = temp_wallet_dir("empty");
        let (linked, address) = status(&dir).expect("status");
        assert!(!linked);
        assert_eq!(address, None);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sol_transfer_serialization_matches_reference() {
        // Fixed inputs; expected bytes from the §30 Python
        // reference, which serialized and signed the same
        // transfer by hand.
        let key = test_key();
        let to = decode_pubkey("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM").unwrap();
        let blockhash = decode_pubkey("5kg4vwFxsgp9meWKpFd2iZwhgWBVY7KgWvnTXVSTJ7bH").unwrap();
        let tx = build_sol_transfer(&key, &to, 1_500_000, &blockhash);
        assert_eq!(
            Base64::encode_string(&tx),
            "AYlQWS3coT2HeHq/r+ct9IwzHOafPyLsc8LGn4agjwDA0qUUKF5XXF2hFbSF+bocO3zK+y6jB2W1aKwz6cp8ngYBAAED8DYnYkanW53jNJ7UKxXiMvZRj8IPX81PHWToH5vSWPd+jAiHYL/eHd3PMsF/IJuCQu5SqvEx+s2I0OosbQsG8gAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAARp7lhEae5YRGnuWERp7lhEae5YRGnuWERp7lhEae5YQBAgIAAQwCAAAAYOMWAAAAAAA="
        );
        // And the signature verifies against the message.
        use ed25519_dalek::Verifier;
        let sig = ed25519_dalek::Signature::from_bytes(
            <&[u8; 64]>::try_from(&tx[1..65]).unwrap(),
        );
        key.verifying_key().verify(&tx[65..], &sig).expect("signature verifies");
    }

    #[test]
    fn usdc_transfer_shape() {
        let key = test_key();
        let to = decode_pubkey("9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM").unwrap();
        let blockhash = decode_pubkey("5kg4vwFxsgp9meWKpFd2iZwhgWBVY7KgWvnTXVSTJ7bH").unwrap();
        // With ATA creation: two instructions, message contains the
        // ATA program and the recipient ATA; signature verifies.
        let tx = build_usdc_transfer(&key, &to, None, true, 2_500_000, &blockhash);
        use ed25519_dalek::Verifier;
        let sig = ed25519_dalek::Signature::from_bytes(<&[u8; 64]>::try_from(&tx[1..65]).unwrap());
        key.verifying_key().verify(&tx[65..], &sig).expect("signature verifies");
        let message = &tx[65..];
        assert_eq!(message[0], 1, "one required signature");
        let ata = usdc_ata(&to);
        assert!(
            message.windows(32).any(|w| w == ata),
            "message carries the recipient ATA"
        );
        // TransferChecked data tail: discriminator 12 + amount + 6.
        let tail = &message[message.len() - 10..];
        assert_eq!(tail[0], 12);
        assert_eq!(u64::from_le_bytes(tail[1..9].try_into().unwrap()), 2_500_000);
        assert_eq!(tail[9], USDC_DECIMALS);
    }
}
