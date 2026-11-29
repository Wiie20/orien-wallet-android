//! Built-in Solana account (PROTOCOL.md §30, v0.6.0).
//!
//! Each Orien wallet directory may hold ONE linked Solana account,
//! stored in `solana.json` in that directory. The account has its
//! OWN BIP39 phrase — 24 words with a real BIP39 checksum — and its
//! key is the SLIP-0010 Ed25519 key at m/44'/501'/0'/0', the
//! Phantom/Solflare standard path. This is deliberately NOT the
//! desktop wallet's model (a Solana key derived from the Orien
//! phrase via `Wallet::solana_secret()`): the owner's Android
//! wallet keeps the two phrases separate schemes, and nothing here
//! ever derives one chain's key from the other chain's phrase. The
//! Orien phrase is not BIP39 (it borrows the wordlist only); this
//! module's phrase IS BIP39, seed and all.
//!
//! What lives here:
//! - BIP39 generate / validate (the wordlist is the upstream
//!   `words.txt`, verified byte-identical to the official BIP39
//!   English list — see the tests and §30);
//! - the seed (PBKDF2-HMAC-SHA512, hand-rolled over `sha2`) and
//!   SLIP-0010 hardened derivation;
//! - Ed25519 signing (ed25519-dalek) and legacy Solana transaction
//!   construction for SOL transfers and USDC (SPL) transfers,
//!   including associated-token-account derivation (PDA) and the
//!   idempotent create-ATA instruction;
//! - the `solana.json` store (written with the same
//!   `write_replacing` the swap store uses: atomic, mode 0600).
//!
//! What does NOT live here: networking. Kotlin talks Solana
//! JSON-RPC over HTTPS itself (balances, blockhash, send) and hands
//! this module the public inputs (recipient, amount, blockhash);
//! the module builds and signs, and returns the base64 transaction.
//! The signing key never leaves this module: it is re-derived from
//! the stored phrase per call and zeroized on drop. The phrase
//! crosses the JNI boundary only on the create / show-phrase paths,
//! for FLAG_SECURE screens, exactly like the Orien phrase.
//!
//! Storage posture is the owner's standing no-lock design (§17):
//! `solana.json` is unsealed in the app-private wallet directory.
//! The v0.6.0 PIN is a UI gate only and changes nothing here.
//!
//! Error strings from this module are stable CODES ("invalid_phrase",
//! "bad_checksum", "already_linked", "not_linked", "bad_address",
//! "bad_blockhash", "bad_amount", "store_error", "rng_error") —
//! Kotlin maps them to localized text through the string tables.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use base64ct::{Base64, Encoding};
use curve25519_dalek::edwards::CompressedEdwardsY;
use ed25519_dalek::{Signer, SigningKey};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use orien_net::store::write_replacing;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256, Sha512};
use zeroize::Zeroizing;

use crate::{dir_arg, err_json, input, jni_json, ok_json};

// ---------------------------------------------------------------------------
// Constants
// ---------------------------------------------------------------------------

/// The store file's name inside one wallet's directory.
pub const SOLANA_FILE: &str = "solana.json";

/// The derivation path's account chain: m/44'/501'/0'/0'.
pub const DERIVATION_PATH: [u32; 4] = [44, 501, 0, 0];

/// USDC on Solana mainnet (Circle), 6 decimals.
pub const USDC_MINT: &str = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v";
pub const USDC_DECIMALS: u8 = 6;

const SYSTEM_PROGRAM: &str = "11111111111111111111111111111111";
const TOKEN_PROGRAM: &str = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";
const ATA_PROGRAM: &str = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL";

/// The network fee for a one-signature transaction.
pub const FEE_LAMPORTS: u64 = 5_000;
/// Rent-exempt minimum for a token account (165 bytes) — what the
/// sender pays when a send must create the recipient's USDC account.
pub const ATA_RENT_LAMPORTS: u64 = 2_039_280;

// ---------------------------------------------------------------------------
// BIP39 (wordlist = the upstream words.txt, verified = BIP39 English)
// ---------------------------------------------------------------------------

static WORDLIST_TEXT: &str = include_str!("../../orien-src/crates/net/src/words.txt");

fn wordlist() -> &'static Vec<&'static str> {
    static LIST: OnceLock<Vec<&'static str>> = OnceLock::new();
    LIST.get_or_init(|| WORDLIST_TEXT.lines().map(|w| w.trim()).filter(|w| !w.is_empty()).collect())
}

fn word_index() -> &'static HashMap<&'static str, u16> {
    static MAP: OnceLock<HashMap<&'static str, u16>> = OnceLock::new();
    MAP.get_or_init(|| wordlist().iter().enumerate().map(|(i, w)| (*w, i as u16)).collect())
}

/// Mnemonic sentence for 16..=32 bytes of entropy (steps of 4).
pub fn mnemonic_from_entropy(entropy: &[u8]) -> Result<String, String> {
    if entropy.len() < 16 || entropy.len() > 32 || entropy.len() % 4 != 0 {
        return Err("bad_entropy".into());
    }
    let checksum_bits = entropy.len() / 4; // ENT/32
    let hash = Sha256::digest(entropy);
    // Bit stream: entropy bytes, then the first checksum_bits of the hash.
    let mut bits: Vec<bool> = Vec::with_capacity(entropy.len() * 8 + checksum_bits);
    for byte in entropy {
        for i in (0..8).rev() {
            bits.push((byte >> i) & 1 == 1);
        }
    }
    for i in 0..checksum_bits {
        bits.push((hash[i / 8] >> (7 - (i % 8))) & 1 == 1);
    }
    let words = wordlist();
    let mut out = Vec::with_capacity(bits.len() / 11);
    for chunk in bits.chunks(11) {
        let mut idx: u16 = 0;
        for bit in chunk {
            idx = (idx << 1) | u16::from(*bit);
        }
        out.push(words[idx as usize]);
    }
    Ok(out.join(" "))
}

/// The entropy a phrase encodes, with its checksum VERIFIED. Word
/// count must be 12/15/18/21/24; every word must be in the list.
pub fn entropy_from_mnemonic(phrase: &str) -> Result<Zeroizing<Vec<u8>>, String> {
    let words: Vec<&str> = phrase.split_whitespace().collect();
    if !matches!(words.len(), 12 | 15 | 18 | 21 | 24) {
        return Err("invalid_phrase".into());
    }
    let index = word_index();
    let mut bits: Vec<bool> = Vec::with_capacity(words.len() * 11);
    for word in &words {
        let Some(&idx) = index.get(word.to_lowercase().as_str()) else {
            return Err("invalid_phrase".into());
        };
        for i in (0..11).rev() {
            bits.push((idx >> i) & 1 == 1);
        }
    }
    let total = bits.len();
    let checksum_bits = total / 33;
    let entropy_bits = total - checksum_bits;
    let mut entropy = Zeroizing::new(vec![0u8; entropy_bits / 8]);
    for (i, bit) in bits[..entropy_bits].iter().enumerate() {
        if *bit {
            entropy[i / 8] |= 1 << (7 - (i % 8));
        }
    }
    let hash = Sha256::digest(&entropy[..]);
    for i in 0..checksum_bits {
        let expected = (hash[i / 8] >> (7 - (i % 8))) & 1 == 1;
        if bits[entropy_bits + i] != expected {
            return Err("bad_checksum".into());
        }
    }
    Ok(entropy)
}

/// Normalize a user-typed phrase to the canonical sentence form
/// (lowercase, single spaces) the seed derivation consumes.
fn normalize_phrase(phrase: &str) -> String {
    phrase.split_whitespace().map(|w| w.to_lowercase()).collect::<Vec<_>>().join(" ")
}

// ---------------------------------------------------------------------------
// HMAC-SHA512 + PBKDF2 (hand-rolled over sha2; both are textbook)
// ---------------------------------------------------------------------------

fn hmac_sha512(key: &[u8], data: &[u8]) -> [u8; 64] {
    const BLOCK: usize = 128;
    let mut key_block = [0u8; BLOCK];
    if key.len() > BLOCK {
        let hashed = Sha512::digest(key);
        key_block[..64].copy_from_slice(&hashed);
    } else {
        key_block[..key.len()].copy_from_slice(key);
    }
    let mut inner = Sha512::new();
    inner.update(key_block.iter().map(|b| b ^ 0x36).collect::<Vec<u8>>());
    inner.update(data);
    let inner_hash = inner.finalize();
    let mut outer = Sha512::new();
    outer.update(key_block.iter().map(|b| b ^ 0x5c).collect::<Vec<u8>>());
    outer.update(inner_hash);
    let mut out = [0u8; 64];
    out.copy_from_slice(&outer.finalize());
    out
}

fn pbkdf2_hmac_sha512(password: &[u8], salt: &[u8], iterations: u32, out: &mut [u8]) {
    let mut block_index: u32 = 1;
    let mut written = 0;
    while written < out.len() {
        let mut first = salt.to_vec();
        first.extend_from_slice(&block_index.to_be_bytes());
        let mut u = hmac_sha512(password, &first);
        let mut t = u;
        for _ in 1..iterations {
            u = hmac_sha512(password, &u);
            for i in 0..64 {
                t[i] ^= u[i];
            }
        }
        let take = (out.len() - written).min(64);
        out[written..written + take].copy_from_slice(&t[..take]);
        written += take;
        block_index += 1;
    }
}

/// The BIP39 seed: PBKDF2-HMAC-SHA512, 2048 rounds, salt
/// "mnemonic" + passphrase (this wallet always uses "").
pub fn seed_from_mnemonic(phrase: &str) -> Zeroizing<[u8; 64]> {
    let normalized = normalize_phrase(phrase);
    let mut seed = Zeroizing::new([0u8; 64]);
    pbkdf2_hmac_sha512(normalized.as_bytes(), b"mnemonic", 2048, &mut seed[..]);
    seed
}

// ---------------------------------------------------------------------------
// SLIP-0010 Ed25519 derivation (hardened only — Ed25519 has no other kind)
// ---------------------------------------------------------------------------

fn slip10_master(seed: &[u8]) -> ([u8; 32], [u8; 32]) {
    let i = hmac_sha512(b"ed25519 seed", seed);
    let mut k = [0u8; 32];
    let mut c = [0u8; 32];
    k.copy_from_slice(&i[..32]);
    c.copy_from_slice(&i[32..]);
    (k, c)
}

fn slip10_child(k: &[u8; 32], c: &[u8; 32], index: u32) -> ([u8; 32], [u8; 32]) {
    let mut data = Vec::with_capacity(37);
    data.push(0u8);
    data.extend_from_slice(k);
    data.extend_from_slice(&(index | 0x8000_0000).to_be_bytes());
    let i = hmac_sha512(c, &data);
    let mut nk = [0u8; 32];
    let mut nc = [0u8; 32];
    nk.copy_from_slice(&i[..32]);
    nc.copy_from_slice(&i[32..]);
    (nk, nc)
}

/// The account key at m/44'/501'/0'/0' for a BIP39 seed.
pub fn derive_account_key(seed: &[u8]) -> Zeroizing<[u8; 32]> {
    let (mut k, mut c) = slip10_master(seed);
    for index in DERIVATION_PATH {
        let (nk, nc) = slip10_child(&k, &c, index);
        k = nk;
        c = nc;
    }
    Zeroizing::new(k)
}

// ---------------------------------------------------------------------------
// Keys and addresses
// ---------------------------------------------------------------------------

fn signing_key_for_phrase(phrase: &str) -> Result<SigningKey, String> {
    // Validate first: a stored phrase that no longer parses must
    // fail loudly here, never derive a different account quietly.
    entropy_from_mnemonic(phrase)?;
    let seed = seed_from_mnemonic(phrase);
    let key = derive_account_key(&seed[..]);
    Ok(SigningKey::from_bytes(&key))
}

fn address_of(key: &SigningKey) -> String {
    bs58::encode(key.verifying_key().to_bytes()).into_string()
}

/// Generate a fresh 24-word BIP39 phrase (256 bits of OS entropy).
pub fn generate_phrase() -> Result<Zeroizing<String>, String> {
    let mut entropy = [0u8; 32];
    getrandom::getrandom(&mut entropy).map_err(|_| "rng_error".to_string())?;
    Ok(Zeroizing::new(mnemonic_from_entropy(&entropy)?))
}

/// The Solana address a phrase controls (validates the phrase).
pub fn address_for_phrase(phrase: &str) -> Result<String, String> {
    Ok(address_of(&signing_key_for_phrase(phrase)?))
}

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

fn build_sol_transfer(
    key: &SigningKey,
    to: &[u8; 32],
    lamports: u64,
    blockhash: &[u8; 32],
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
    let message = compile_message(&payer, &[ix], blockhash);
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
    let message = compile_message(&payer, &instructions, blockhash);
    sign_transaction(key, &message)
}

// ---------------------------------------------------------------------------
// The store: one linked account per wallet directory
// ---------------------------------------------------------------------------

#[derive(Serialize, Deserialize)]
struct StoredSolana {
    phrase: String,
    address: String,
}

fn store_path(dir: &Path) -> PathBuf {
    dir.join(SOLANA_FILE)
}

fn load_store(dir: &Path) -> Option<StoredSolana> {
    let bytes = std::fs::read(store_path(dir)).ok()?;
    serde_json::from_slice(&bytes).ok()
}

fn save_store(dir: &Path, stored: &StoredSolana) -> Result<(), String> {
    let bytes = serde_json::to_vec(stored).map_err(|_| "store_error".to_string())?;
    write_replacing(&store_path(dir), &bytes, true).map_err(|_| "store_error".to_string())
}

/// (linked, address) for a wallet directory — public data only.
pub fn status(dir: &Path) -> (bool, Option<String>) {
    match load_store(dir) {
        Some(stored) => (true, Some(stored.address)),
        None => (false, None),
    }
}

fn stored_key(dir: &Path) -> Result<(StoredSolana, SigningKey), String> {
    let stored = load_store(dir).ok_or_else(|| "not_linked".to_string())?;
    let key = signing_key_for_phrase(&stored.phrase)?;
    Ok((stored, key))
}

// ---------------------------------------------------------------------------
// JNI exports
// ---------------------------------------------------------------------------

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaStatus
/// {"ok":true,"linked":bool,"address"?} for the wallet directory.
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
        let (linked, address) = status(&dir);
        let mut fields = serde_json::json!({ "linked": linked });
        if let Some(address) = address {
            fields["address"] = serde_json::Value::String(address);
        }
        ok_json(fields)
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaCreate
/// Generate a fresh BIP39 phrase, store the linked account, and
/// return the phrase ONCE for the FLAG_SECURE create screen (the
/// show-phrase path can read it back, like the Orien phrase).
/// Refuses to overwrite an existing linked account.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaCreate(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        if load_store(&dir).is_some() {
            return err_json("already_linked");
        }
        let phrase = match generate_phrase() {
            Ok(p) => p,
            Err(e) => return err_json(&e),
        };
        let address = match address_for_phrase(&phrase) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let stored = StoredSolana { phrase: phrase.to_string(), address: address.clone() };
        if let Err(e) = save_store(&dir, &stored) {
            return err_json(&e);
        }
        ok_json(serde_json::json!({ "phrase": phrase.as_str(), "address": address }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaRestore
/// Validate a 12/24-word BIP39 phrase (words + checksum), store
/// the linked account it controls, return its address. Refuses to
/// overwrite an existing linked account.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaRestore(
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
        if load_store(&dir).is_some() {
            return err_json("already_linked");
        }
        let phrase = match input(env, &phrase) {
            Ok(p) => Zeroizing::new(p),
            Err(e) => return err_json(&e),
        };
        let normalized = normalize_phrase(&phrase);
        let address = match address_for_phrase(&normalized) {
            Ok(a) => a,
            Err(e) => return err_json(&e),
        };
        let stored = StoredSolana { phrase: normalized, address: address.clone() };
        if let Err(e) = save_store(&dir, &stored) {
            return err_json(&e);
        }
        ok_json(serde_json::json!({ "address": address }))
    })
}

/// Java_id_wiie_orienwallet_OrienBridge_nativeSolanaPhrase
/// The linked account's phrase, for the FLAG_SECURE screen only.
#[no_mangle]
pub extern "C" fn Java_id_wiie_orienwallet_OrienBridge_nativeSolanaPhrase(
    env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    jni_json(env, |env| {
        let dir = match dir_arg(env, &dir) {
            Ok(d) => d,
            Err(e) => return err_json(&e),
        };
        match load_store(&dir) {
            Some(stored) => ok_json(serde_json::json!({ "phrase": stored.phrase })),
            None => err_json("not_linked"),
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
/// Build + sign a SOL transfer. Kotlin supplies the fresh
/// blockhash from its RPC read; the reply carries the base64 wire
/// transaction for its sendTransaction call.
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
        let (_stored, key) = match stored_key(&dir) {
            Ok(v) => v,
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
/// Build + sign a USDC transfer. `destTokenAccount` is the
/// recipient's existing USDC token account when Kotlin's RPC read
/// found one ("" otherwise); `createAta` asks for the idempotent
/// create instruction for the recipient's ATA (the sender pays
/// its rent), used when the recipient has no USDC account yet.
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
        let (_stored, key) = match stored_key(&dir) {
            Ok(v) => v,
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

// ---------------------------------------------------------------------------
// Tests — pinned against an INDEPENDENT reference (python-mnemonic +
// hand-rolled SLIP-0010 + PyNaCl), computed 30 Nov 2026; see §30.
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    const TEST_PHRASE: &str =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";
    /// python-mnemonic to_seed(TEST_PHRASE, "") — also the widely
    /// published empty-passphrase seed for this mnemonic.
    const TEST_SEED_HEX: &str = "5eb00bbddcf069084889a8ab9155568165f5c453ccb85e70811aaed6f6da5fc19a5ac40b389cd370d086206dec8aa6c43daea6690f20ad3d8d48b2d2ce9e38e4";
    /// PyNaCl address of the SLIP-0010 key at m/44'/501'/0'/0'.
    const TEST_ADDRESS: &str = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk";
    const TEST_ATA: &str = "5N3f1tj9v1vc5TUZ8S7mCAnVmjVKrfnzXWhxLaxyZAgt";

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn wordlist_is_the_bip39_english_list() {
        assert_eq!(wordlist().len(), 2048);
        assert_eq!(wordlist()[0], "abandon");
        assert_eq!(wordlist()[2047], "zoo");
    }

    #[test]
    fn bip39_seed_matches_reference() {
        let seed = seed_from_mnemonic(TEST_PHRASE);
        assert_eq!(hex(&seed[..]), TEST_SEED_HEX);
    }

    #[test]
    fn slip10_official_vector_1() {
        // SLIP-0010 test vector 1 (seed 000102…0f), values via the
        // independent Python reference (hmac/hashlib).
        let seed: Vec<u8> = (0u8..16).collect();
        let (k, c) = slip10_master(&seed);
        assert_eq!(hex(&k), "2b4be7f19ee27bbf30c667b642d5f4aa69fd169872f8fc3059c08ebae2eb19e7");
        assert_eq!(hex(&c), "90046a93de5380a72b5e45010748567d5ea02bbf6522f979e05c0d8d8ca9fffb");
        let (k, _c) = slip10_child(&k, &c, 0);
        assert_eq!(hex(&k), "68e0fe46dfb67e368c75379acec591dad19df3cde26e63b93a8e704f1dade7a3");
    }

    #[test]
    fn derivation_matches_reference() {
        let entropy = entropy_from_mnemonic(TEST_PHRASE).expect("test phrase parses");
        assert_eq!(hex(&entropy), "00000000000000000000000000000000");
        assert_eq!(address_for_phrase(TEST_PHRASE).unwrap(), TEST_ADDRESS);
    }

    #[test]
    fn mnemonic_roundtrip_and_checksum() {
        let entropy = [7u8; 32];
        let phrase = mnemonic_from_entropy(&entropy).unwrap();
        assert_eq!(phrase.split_whitespace().count(), 24);
        let back = entropy_from_mnemonic(&phrase).unwrap();
        assert_eq!(&back[..], &entropy[..]);
        // One word swapped for another valid word breaks the checksum.
        let mut words: Vec<&str> = phrase.split_whitespace().collect();
        words[23] = if words[23] == "zoo" { "zone" } else { "zoo" };
        let err = entropy_from_mnemonic(&words.join(" ")).unwrap_err();
        assert_eq!(err, "bad_checksum");
        // A non-word is a format error, not a checksum error.
        let mut words: Vec<&str> = phrase.split_whitespace().collect();
        words[3] = "notaword";
        assert_eq!(entropy_from_mnemonic(&words.join(" ")).unwrap_err(), "invalid_phrase");
        // 12 words are accepted too (entropy 16 bytes).
        let phrase12 = mnemonic_from_entropy(&[3u8; 16]).unwrap();
        assert_eq!(phrase12.split_whitespace().count(), 12);
        assert!(entropy_from_mnemonic(&phrase12).is_ok());
    }

    #[test]
    fn ata_matches_reference() {
        let owner = decode_pubkey(TEST_ADDRESS).unwrap();
        assert_eq!(encode_pubkey(&usdc_ata(&owner)), TEST_ATA);
    }

    #[test]
    fn sol_transfer_serialization_matches_reference() {
        // Fixed inputs; expected bytes from the Python reference,
        // which serialized and signed the same transfer by hand.
        let key = signing_key_for_phrase(TEST_PHRASE).unwrap();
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
        let key = signing_key_for_phrase(TEST_PHRASE).unwrap();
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
