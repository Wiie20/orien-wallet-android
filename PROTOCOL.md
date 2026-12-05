# Orien (ORN) Protocol — as implemented in github.com/GnosysLabs/orien v1.10.6

Researched from the Rust source (cloned at `orien-src/`, workspace v1.10.6) and
verified empirically against the official CLI 1.10.6: a throwaway wallet was
created with the CLI in an isolated HOME, and its address was recomputed from
its recovery phrase alone by an independent Python reimplementation
(`verify_derivation.py`). **All three checks passed**: phrase → master secret,
master → account seed, seed → address all match the CLI exactly.

Everything in Orien is BLAKE3. There are two hash entry points
(`crates/crypto/src/hash.rs`):

- `hash(tag, parts)` — plain BLAKE3 over `tag_byte || concat(parts)`, with a
  one-byte domain tag per purpose.
- `prf(key, purpose, index)` — keyed BLAKE3 over `purpose_byte || index_le64`,
  used for all secret derivation.

Amounts are integers in billionths: 1 ORN = 1,000,000,000 units, 9 decimals.

## 1. Recovery phrase → master secret → accounts

- The phrase is **not BIP39**. It uses the same 2,048-word English list, but
  the 24 words directly encode a random 256-bit **master secret** plus an
  8-bit checksum: 264 bits read 11 bits at a time. The checksum is the first
  byte of `hash(Tag::Phrase=0x48, [master])` — BLAKE3, deliberately not
  SHA-256, so Bitcoin wallets reject Orien phrases and vice versa
  (`crates/net/src/phrase.rs`). There is no PBKDF2/passphrase stretching:
  the words *are* the secret, bit for bit.
- Account seed (`phrase::account_seed`):
  `seed = hash(0x49, [master, account_number.to_le_bytes(4)])`.
  Accounts are numbered from 1; account 1 is "the wallet itself". One phrase
  yields unlimited accounts, each with its own seed and address.

## 2. Account keys: rotating one-time keys + a spare tree

From the 32-byte account seed (`crates/net/src/keys.rs`):

- **Payment keys**: key *n* is an OTS key with secret
  `prf(seed, Kdf::WalletKey=0x03, n)`. Key *n* signs payment (order) number
  *n* and nothing else — the account's signing key **rotates with every
  payment**, because each key is one-time.
- **Spare keys**: a Merkle key tree of height `SPARE_HEIGHT = 4` (16 keys)
  generated from `prf(seed, Kdf::WalletSpare=0x05, 0)`. Spares exist only for
  disaster recovery: if a payment key ever signs twice and a checkpoint
  cancels what it signed, the account continues under a numbered spare key.
- **Address** (`crates/ledger/src/types.rs`):
  `address = hash(Tag::Address=0x35, [commitment(key 0), spare_tree_root])`,
  rendered as 64 lowercase hex chars. Both inputs are fixed before the
  account ever signs, so the address is fully determined by the seed.

## 3. The one-time signature scheme (WOTS)

`crates/crypto/src/ots.rs` — Winternitz one-time signatures, base 16, shaped
like the WOTS inside SLH-DSA-192 (FIPS 205), built from BLAKE3 only:

- Chain values are 24 bytes. Each key has **51 chains of 15 steps**
  (48 message digits + 3 checksum digits, all base-16). Signature size is
  exactly **1,248 bytes** (51 chain values + a 24-byte per-key salt,
  `pub_seed`, revealed at signing).
- Chain starts and the salt are `prf` outputs of the key's 32-byte seed
  (`Kdf::OtsPubSeed=0x01`, `Kdf::OtsChain=0x02`); each hash step mixes in the
  tag `0x01`, the salt, chain number and position. The public commitment is
  `hash(0x02, [pub_seed, all 51 chain ends])`.
- Signing a second, different message with the same key leaks enough chain
  material to forge. The whole wallet design (below) exists to make that
  impossible in practice.
- Validators instead sign with **key trees** (`crates/crypto/src/keytree.rs`):
  a Merkle tree whose leaves are OTS keys, all derived from one seed
  (`prf(tree_seed, Kdf::TreeLeaf=0x04, leaf)`). Mainnet validators use height
  16 (65,536 leaves). A tree signature is leaf index + OTS signature + Merkle
  path. Accounts use the same construction for their 16 spare keys.

## 4. How the wallet stops one-time-key reuse (the critical part)

`Wallet` in `crates/net/src/keys.rs` is a state machine, not just a key bag:

- It persists `next_seq` (next payment number), at most one **pending**
  signed order (borsh-serialized, hex), and two permanent records:
  `used: seq → digest` for payment keys and `used_spares: leaf → digest`.
- **Sign-before-send, save-before-sign**: `sign()` records the digest in
  `used`, stores the signed order as `pending`, and writes the wallet file
  to disk (atomic replace) *before* the order can leave the process.
- Re-signing the same seq with identical kind/to/amount returns the stored
  pending order; a *different* order under a used seq or spare leaf is a hard
  error, even across restarts, even after the pending order is abandoned
  (an abandoned order's key stays marked spent forever).
- `confirm(seq)` (payment final) advances `next_seq` and prunes records.
- If a checkpoint proves the account must now sign with a spare (double-sign
  cancellation) or with a specific next key, the wallet enforces that too
  (`Signer::Spare(leaf)` / `Signer::Key(commitment)` checks in `sign()`).
- Multi-device use of one phrase is the dangerous case: two live copies can
  race. The protocol's answer is `adopt()` — a copy may take over an order
  another copy signed only if it verifies the order was signed by this
  account's own key and hands over to the correct next key. **Our app must
  keep the same discipline: persist-then-send, never sign from two devices
  at once.** For Wiie's use (one phone, test wallet) this is manageable.

## 5. Orders, fees, and the send flow

An `Order` (`crates/ledger/src/types.rs`, borsh-serialized) is:
`kind, from, seq (from 0), to, amount, max_fee, next_key, spare`.
`next_key` is the commitment of key `seq+1` (key rotation is committed in
advance); `spare` repeats the spare-tree root. The signed digest is
`hash(Tag::Order=0x31, [network_id, borsh(order)])` — bound to the network.

**Fee rule** (genesis `Fees`, verified identical in source defaults and the
live genesis file): `fee = clamp(amount × rate / 1,000,000, min, max)` with
rate = 1,000 millionths = **0.1%**, min = 1,000 units (**0.000001 ORN**),
max = 1,000,000,000 units (**1 ORN**). The order states `max_fee` up front,
so a fee change mid-flight can't strand it. Stake/unstake pay only `min`.

**Wire protocol** (`crates/net/src/wire.rs`): plain TCP, one request and one
response per frame; a frame is a 4-byte little-endian length + borsh payload
(max 16 MiB). Requests include `Info`, `Account(id)`, `SubmitOrder`,
`SubmitCertificate`, `Confirm`, `GetCertificate`, `Pending`, `Proof`,
`History`/`Activity`, `Work`/`SubmitShare` (mining), `Checkpoints`, etc.

**Making a payment final** (`Client` in `crates/net/src/client.rs`):
1. Wallet signs the order (persisting it first, §4).
2. `SubmitOrder` to every current validator; each checks and returns a
   **vote** (its key-tree batch signature over the order digest).
3. Votes from validators holding **> 2/3 of total stake** form a
   **Certificate** (epoch, order, owner signature, votes).
4. `Confirm(certificate)` to every validator; each applies it and returns a
   **confirmation**. Confirmations from > 2/3 of stake complete a
   **Receipt** — the payment is final, typically in well under a second.
5. Wallet records `confirm(seq)`; the receipt is verifiable offline against
   the genesis validator set (`orien verify`).
Payments pause for a few seconds at each hourly **checkpoint** (epoch =
3,600 s) while validators close the epoch; the client retries across the
boundary (`Client::pay` with patience).

## 6. Balance and history

- Authoritative: ask the validators. `Client::account(id, known_seq)` sends
  `Account(id)` to all of them and reconciles the answers
  (`AccountView { balance: i128, seq, signer, spare, lock }`); `Proof(id)`
  returns the account with a Merkle proof against the latest checkpoint's
  state root, so a balance can be *proven*, not just claimed. `Activity`
  gives full history per epoch.
- Light: the public explorer API, `https://explorer.orien.network/api/`,
  e.g. `GET /api/explorer/address/<hex>` → JSON `{balance, staked,
  returning, payments_made, activity[…]}` (amounts as decimal strings of
  units). No key needed. Good enough for a balance display; the send path
  must use the validator protocol (it needs the account's current `seq` and
  required signer, which `AccountView` provides).

## 7. Genesis / network identity

`genesis.json` (https://orien.network/network/genesis.json, saved here as
`genesis-mainnet.json`): network name "orien"; the network id every signature
binds to is a hash of the network name, validator roots/heights/stakes and
allocations (`Genesis::id()`). Live values: 4 validators (orien-1..4) at
217.77.11.197 ports **7101–7104** (a.k.a. v1..v4.orien.network), key-tree
height 16, stake 750,000 ORN each; epoch 3,600 s; min stake 10,000 ORN;
supply cap 100,000,000 ORN. The client learns later validator sets by
following signed checkpoints from the genesis committee.

## 8. Wallet file format

`~/.orien/wallet` is JSON (`WalletFile` in keys.rs):
`{master?, account, seed, address?, sealed?, next_seq, pending?, used?,
used_spares?}`. **Without a password the seed and master sit in the file as
plain hex** — the file *is* the wallet. With a password, the secret
`{seed, master}` is sealed: Argon2id (64 MiB, 3 passes) → XChaCha20-Poly1305,
with the address as AEAD associated data and also stored in the clear so a
balance can be shown while locked. Writes are atomic (temp file + rename).

## 9. What exists that an Android app can build on

- **There is a real wallet library**: `orien-net` (Wallet, Client, phrase,
  wire, vault) + `orien-ledger` (types, state, genesis) + `orien-crypto`
  (OTS, key trees). The CLI (`crates/cli`, one 2,179-line main.rs) is a thin
  shell over them, and so is the official GUI.
- **The official GUI** (`apps/wallet`, "Orien Wallet" 1.9.40) is a Tauri 2
  app whose Rust lib (`orien_wallet_lib`, crate-type staticlib/cdylib/rlib)
  is explicitly built to be reused by the iPhone app; it already has
  biometric unlock, mobile capabilities, haptics, notifications. iOS is
  configured in `tauri.conf.json`; **no Android scaffold is committed**
  (no `gen/` dir) and bundle targets are desktop/iOS only. It is also the
  *whole* product — SOL swaps, marketplace, sign-in, mining — far more than
  a test wallet needs.
- **There is no FFI layer**: no UniFFI, no JNI, no C API anywhere in the
  repo (grep-verified). Any native Android route must add one.
- RandomX (mining) is a cargo feature (`orien-net/default = ["randomx"]`);
  the iPhone wallet disables it (`default-features = false`). A wallet-only
  Android build does the same and needs **no NDK-heavy RandomX build**.

## 10. Chosen architecture for Wiie's test wallet

**Native Android (Kotlin) UI + the real Rust crates via JNI — GO.**

- A small new Rust crate (working name `orien-mobile`) depends on
  `orien-net`/`orien-ledger`/`orien-crypto` with `default-features = false`
  (no RandomX) and exposes a narrow JNI surface (create/restore wallet,
  address, balance via Client, sign+pay, state queries). JNI by hand is
  enough for ~10 functions; UniFFI can be added later if the surface grows.
  This reuses the *exact* `Wallet` state machine of §4 — reimplementing it
  in Kotlin is the one thing we must not do casually, because its
  persist-then-sign discipline is what keeps one-time keys safe.
- **Pure-Kotlin reimplementation was considered and rejected as the primary
  route**: the derivation chain alone re-implemented cleanly in Python for
  verification, so it is *possible*, but the full client (checkpoint
  following, committee tracking, vote/confirmation gathering, borsh
  serialization of every type) is thousands of lines of consensus-adjacent
  code where a subtle mismatch means stuck or double-signed payments. It
  remains a fallback for read-only features (balance via explorer API is
  already trivial in Kotlin).
- Tauri-Android port of the official app was also considered: heavier
  (whole product surface, generated scaffold not in repo, WebView UI) and
  it drags in swap/market code a test wallet shouldn't carry.

**Key storage / security design (non-negotiable):**
- The phrase and seeds exist only on the phone. Nothing about them ever
  leaves the device: the app makes only two kinds of network calls —
  validator TCP (orders/votes; no key material) and the explorer HTTPS API
  (address only).
- At rest we keep the Orien wallet file format but sealed the way the
  official wallet seals it (Argon2id + XChaCha20-Poly1305), with the sealing
  password itself wrapped by a key in **Android Keystore** (hardware-backed
  where available), gated by PIN/biometric. The unsealed wallet lives only
  in memory while unlocked; auto-lock wipes it.
- The phrase is shown once at creation (and behind re-auth in settings),
  with the standard "write it on paper" flow. No screenshots of the phrase
  screen (FLAG_SECURE), no clipboard.
- Test-wallet scope: Wiie will create a *new* wallet in the app; his mining
  wallet's phrase never touches the phone.

## 11. Empirical verification (this phase)

- CLI 1.10.6, isolated HOME at `test-wallet/home`: `orien wallet new`
  created `~/.orien/wallet` (mode 600) and printed address
  `a69ecb84…c4502be` (full value in the test dir; the phrase is stored only
  in `test-wallet/wallet-new-output.txt`, mode 600, and appears nowhere in
  this document or the phase report).
- `verify_derivation.py` (pure Python + blake3, from the source spec):
  phrase decodes to the wallet file's master ✔; `account_seed` matches the
  wallet file's seed ✔; recomputed address equals the CLI's address ✔.
- Explorer API sees the fresh wallet (balance "0", 0 payments) ✔.

## 12. Toolchain outcome (measured on this VM, 28 Nov 2026)

Everything lives under `~/workspace/orien-wallet-apk/toolchain/` (nothing
system-wide):

- Temurin JDK 17.0.21.1 ✔, Gradle 8.7 ✔, Android platform 34 +
  build-tools 34.0.0 ✔, Rust stable (rustc 1.100.1) with
  `aarch64-linux-android` + `armv7-linux-androideabi` targets ✔.
- **Skeleton APK BUILT:** `app/app/build/outputs/apk/debug/app-debug.apk`
  (copy: `~/workspace/orien-wallet-apk/orien-wallet-skeleton.apk`),
  815,122 bytes; badging verified: package `id.wiie.orienwallet`,
  versionName 0.1.0, minSdk 26, targetSdk 34, INTERNET permission.
  Rebuild any time with `~/workspace/orien-wallet-apk/build-apk.sh`.
- Two environment gotchas, both solved and baked into `build-apk.sh`:
  1. sdkmanager cannot fetch its repository manifest from this VM
     (its Java HTTP path stalls) → SDK packages were downloaded as zips
     with curl from dl.google.com and laid out manually; license files
     written into `android-sdk/licenses/`.
  2. The Gradle client cannot complete its daemon handshake with default
     network settings here ("The first result from the daemon was
     empty") → force IPv4 (`-Djava.net.preferIPv4Stack=true` in
     GRADLE_OPTS and as a Gradle property) and use a dedicated
     GRADLE_USER_HOME under toolchain/. Builds are slow (shared,
     throttled CPU): ~4–7 min for the skeleton.
- Not yet installed: the Android NDK (needed only for the Rust
  cross-compile spike and bundling the .so; ~1 GB zip from dl.google.com,
  same manual route works).
- Next technical step (start of phase 2): the cross-compile spike —
  install the NDK, `cargo build -p orien-net --no-default-features
  --target aarch64-linux-android`, link it into the skeleton via a hello
  JNI call. If that passes, the rest is product work, not research.

## 13. Phase 2 — cross-compile spike (done, 28 Nov 2026)

**Verdict: PASS.** The project's own wallet library compiles for Android
and runs behind JNI inside the app. Details:

- **NDK r27b (27.1.12297006, clang 18.0.2)** installed at
  `toolchain/android-ndk-r27b/`, downloaded as a zip from dl.google.com and
  laid out manually (same route as the SDK; sdkmanager still can't fetch
  its manifest from this VM). Compatible with the skeleton's Gradle 8.7 /
  AGP 8.5.2. Clang verified by compiling an AArch64 ELF test binary.
- **Cross-compile:** `cargo check -p orien-net --no-default-features
  --target aarch64-linux-android` passed clean on the first attempt, and
  the full release build of the bridge crate (which compiles and links
  orien-net + orien-ledger + orien-crypto) succeeded with **zero source or
  dependency changes**. The phase-1 worry list (ring/rustls/tokio) turned
  out to be moot: none of them are in the wallet-only dependency tree at
  all. The tree is blake3, borsh, serde/serde_json, argon2,
  chacha20poly1305, getrandom 0.3, sha2 — all cross-compiled without a
  fight, including blake3's C implementation and getrandom's Android
  backend. The only configuration needed (in `jni-bridge/.cargo/config.toml`
  + `jni-bridge/build-android.sh`): point cargo's linker/ar for the target
  at the NDK's `aarch64-linux-android26-clang`/`llvm-ar`, and export
  `CC_/CXX_/AR_aarch64_linux_android` so the `cc` crate (blake3) uses the
  NDK compiler.
- **JNI bridge** (`jni-bridge/`, crate `orien-bridge`, jni 0.21): one
  exported function, `Java_id_wiie_orienwallet_OrienBridge_nativeCreateTestAddress`.
  Inside Rust it generates a fresh master secret with the wallet code's own
  `keys::random_seed()`, derives account 1's address with the exact public
  calls `Wallet::from_master` makes (§1–2), and returns only the address
  string. Kotlin side: `OrienBridge` object (`System.loadLibrary("orien_bridge")`,
  `external fun`) called from MainActivity, which displays the address.
  The .so is packaged via `app/src/main/jniLibs/arm64-v8a/` (build-apk.sh
  copies it in before Gradle runs).
- **Security folds from the phase-1 review, applied in the bridge:**
  1. *Panic containment* — the JNI body runs inside `catch_unwind`
     (`AssertUnwindSafe`); a panic returns null instead of unwinding
     across the FFI boundary.
  2. *Zeroize everything* — master, account seed and both derived secret
     streams live in `zeroize::Zeroizing` wrappers (wiped on drop and on
     unwind). Upstream `ots::SecretKey`/`KeyTree` have no wipe-on-drop and
     expose no zeroize API, so the bridge overwrites them with
     zero-derived replacements + `black_box` before they drop (best
     effort; see phase-3 requirements).
  3. *Genesis pinning* — the bridge embeds the phase-1 genesis copy at
     compile time (`include_str!`, SHA-256
     `6b49dd08d9e6a81600c80ed5d792c3ec2e9ba5eb7945d283f9ce9c9a63234b58`)
     and parses + `validate()`s it on every call, mirroring
     `keys::load_genesis`. Nothing fetches genesis from the network.
- **APK:** `~/workspace/orien-wallet-apk/orien-wallet-phase2.apk` (debug,
  package id.wiie.orienwallet, versionName 0.1.0, minSdk 26, targetSdk 34),
  **1,506,676 bytes** (skeleton was 815,122; the delta is the .so).
  Verified statically: aapt badging ✔; zip listing shows
  `lib/arm64-v8a/liborien_bridge.so` (682,280 bytes) ✔; the packaged .so
  is byte-identical (SHA-256) to the cargo-built one and exports the JNI
  symbol ✔; the DEX contains the Kotlin `external fun` declaration, the
  `orien_bridge` loadLibrary name, and the UI string ✔. No emulator
  exists on this VM, so the on-screen round-trip itself is verified by
  construction (export name ↔ Kotlin declaration) plus the phase-1
  host-side derivation proof, not by running the app.
- Remaining risks for phase 3 are product/security work, listed in §14 —
  no open *technical* unknowns of the "can this run on Android at all"
  kind remain. One honest caveat: the .so is arm64-v8a only; Wiie's phone
  is arm64 (fine), but a release for arbitrary devices would add
  armv7/x86_64 builds.

## 14. Phase-3 security requirements (from the phase-1 security review)

Binding requirements for the real wallet features (create/restore, sealed
storage, balance, send). Full findings: `SECURITY-REVIEW.md`.

1. **Seal-at-creation invariant.** Upstream `Wallet::create`/`from_master`
   write master + seed to disk as PLAINTEXT hex; the file only becomes
   sealed when a password is later set via `set_password` (keys.rs). The
   app must therefore create + set-password + save as one atomic step,
   then re-read the on-disk file and verify it is actually sealed (no
   `seed`/`master` fields in the clear) before the wallet is used at all.
   A crash between create and seal must not leave a usable plaintext
   wallet behind — create in a temp location, seal, verify, then move
   into place.
2. **Argon2id minimums on unseal.** Unsealing must enforce the upstream
   sealing parameters as a floor (Argon2id, 64 MiB, 3 passes — the
   official wallet's values, §8) and reject wallet files whose stored
   params are weaker, so a tampered file can't downgrade the KDF.
3. **Keystore wrap spec.** The sealing password is itself wrapped by a
   key in Android Keystore: hardware-backed where the device offers it
   (StrongBox preferred, TEE acceptable), user-authentication required
   (PIN/biometric) for every use, and the key must be invalidated when
   the device's biometric enrollment changes
   (`setInvalidatedByBiometricEnrollment(true)`), forcing password
   re-entry and re-wrap. Auto-lock wipes the in-memory wallet and the
   unwrapped password.
4. **Phrase screens.** `FLAG_SECURE` on every screen showing the recovery
   phrase (and the phrase must never touch the clipboard, logs, analytics,
   or Android's autofill/backup). `allowBackup=false` stays.
5. **Balance honesty.** The balance the UI presents as the wallet's
   balance must be the checkpoint-proven figure from the validators
   (`Client::account` + `Proof` against the checkpoint state root, §6).
   The explorer API is display-only decoration (recent activity list) and
   must never be the source for the balance number or for send decisions.
6. **Upstream state machine unmodified.** The `Wallet` persist-then-sign
   discipline (§4) is the one-time-key safety mechanism; the app calls it,
   never reimplements or patches around it. Same for order/certificate
   flow in `Client`.
7. **Bridge hygiene (carried from phase 2).** Every future JNI export
   gets the same treatment as the spike's: `catch_unwind` containment,
   `Zeroizing` for all bridge-owned secrets, overwrite-before-drop for
   upstream secret types, a panic hook that logs no payload data, and no
   secret ever returned to Kotlin except through the deliberate,
   reviewed surface (e.g. the phrase shown once at creation, behind
   re-auth).


## 15. Phase 3a — the real (test) wallet: create/restore, unlock/lock, balance, receive (done, 29 Nov 2026)

The spike is now a working wallet app. Send is deliberately NOT in this
phase (that's 3b). Everything below is built on the upstream `Wallet`
and `Client` unmodified (§14.6) — the bridge crate grew a `core` module
of plain, unit-tested Rust functions, and the JNI exports are thin
`catch_unwind` wrappers around them.

### JNI API (all in `jni-bridge/src/lib.rs`, Kotlin side `OrienBridge.kt`)

Replies are JSON strings — `{"ok":true, ...}` / `{"ok":false,"error":...}`
— and amounts are decimal strings of billionths. Exports:

| Function | Behaviour |
|---|---|
| `nativeHasWallet(dir)` → bool | wallet file exists in the app files dir |
| `nativePeekAddress(dir)` → JSON | the (public) address from the sealed file, readable while locked |
| `nativeCreateWallet(dir, password)` → JSON | new random master → seal-at-creation (below) → returns `phrase` (once), `address`, `account`, `nextSeq`; wallet left unlocked in memory |
| `nativeRestoreWallet(dir, phrase, password)` → JSON | `phrase::from_words` (checksum-validated) → same sealed creation; phrase never returned |
| `nativeUnlock(dir, password)` → JSON | KDF floor check, then `Wallet::open`; wrong password maps to the stable error `"wrong password"` |
| `nativeLock()` → bool | drops the in-memory wallet |
| `nativeIsUnlocked()` → bool | |
| `nativeGetBalance()` → JSON | `provenUnits`, `spendableUnits`, `seq`, `epoch`, `validators` from `Client::account` against the pinned genesis committee |
| `nativeCreateTestAddress()` | phase-2 spike, kept as a regression check |

### How each §14 requirement was handled

1. **Seal-at-creation — honored.** `core::build_new_wallet` creates the
   wallet in a temp file *inside the app's private files dir*, calls
   `set_password` (re-saving the file sealed), then **re-reads the file
   from disk and verifies** (`verify_sealed_file`: `sealed` present, no
   plaintext `seed`, no plaintext `master`, address present), then
   atomically renames it to its final name `wallet` and opens it from
   there (which also proves the password unseals). Any failure removes
   the temp file; the final path never holds a plaintext wallet. The
   transient plaintext exists only in the temp file inside app-private
   storage, for the duration of creation — the arrangement §14.1
   prescribes.
2. **Argon2id floor on unseal — honored.** `core::enforce_kdf_floor`
   parses the stored seal before every open and refuses files with
   memory < 64 MiB or passes < 3. The host test tampers a real sealed
   file down to 1 MiB / 1 pass and the open is refused with the floor
   error, before unsealing is attempted.
3. **Keystore wrap — deferred to 3b/4, not faked.** In 3a the password
   the user types *is* the seal password, entered at every unlock. The
   §14.3 Keystore/biometric layer (hardware-backed wrap key,
   per-use user authentication, biometric-enrollment invalidation) is
   phase-3b/4 work, and the UI copy says so.
4. **Phrase screens — honored.** The phrase-display, word-check and
   restore screens run under `FLAG_SECURE`; the phrase is never put on
   the clipboard (only the public address has a copy button); the
   restore field disables autofill and suggestions and suppresses the
   selection toolbar that carries Paste. The phrase is held in a Kotlin
   variable only for the create flow and cleared the moment the
   word-check passes. Create flow also makes the user re-type 3 randomly
   chosen words before continuing.
5. **Balance honesty — honored.** The headline number is
   `AccountStatus.proven` — the checkpoint balance with its Merkle proof
   against the checkpoint state root (§6). The quorum-agreed current
   figure (`spendable`) is shown only as a "+X received / −X spent since
   the checkpoint (not yet settled)" note. The explorer API is not used
   anywhere in this phase.
6. **Upstream state machine — unmodified.** No changes under
   `orien-src/`; the bridge calls `Wallet`/`Client` exactly as the CLI
   does.
7. **Bridge hygiene — honored, one documented limit.** Every export is
   `catch_unwind`-contained; a no-payload panic hook is installed once;
   masters, passwords and phrases live in `Zeroizing` wrappers in the
   bridge, and the spike's derived OTS/spare material is still
   overwrite-before-drop. The limit: upstream `Wallet` keeps its seed in
   plain struct fields with no wipe-on-drop, and its fields are private,
   so `lock()` can only *drop* the wallet (memory released, not
   scrubbed). Kotlin/JVM string copies of the password and phrase
   likewise cannot be scrubbed — a platform limitation, recorded here
   rather than papered over.

### Kotlin UI (single `MainActivity`, native views)

First-run (create/restore choice + the multi-device warning from
SECURITY-REVIEW C2) → password set (≥ 8 chars, typed twice) → phrase
screen (24 words, numbered grid) → word-check (3 random positions) →
home. Restore: 24-word entry + new password → home. Unlock screen shows
the address (via `peek`, while locked) + password field. Home: address
with copy button, an offline QR of the address (ZXing core 3.5.3,
encode-only, fetched from Maven Central at build time), the proven
balance with epoch/sequence context, refresh, and lock. **Auto-lock:**
`onStop` calls `nativeLock()`; returning to the home screen locked
bounces to the unlock screen. The wallet file lives only in
app-internal storage (`filesDir/wallet`); nothing wallet-related is in
SharedPreferences or logs. Manifest unchanged: `allowBackup=false`,
INTERNET permission only.

### Test evidence (host side, `cargo test` in `jni-bridge/` — 3/3 pass)

- `create_seal_verify_reopen_roundtrip` — create → on-disk file verified
  sealed (sealed blob present, seed field empty/absent, no master) →
  peek matches → wrong password refused → KDF-tampered file refused by
  the floor → correct password reopens the same address → restore from
  the phrase under a different password reproduces the address, sealed →
  second create in an occupied dir refused.
- `restore_reproduces_phase1_test_wallet_address` — the phase-1 CLI
  test wallet is the ground truth: its phrase (rebuilt in-process from
  the master its own file records; never printed) restores through the
  app path and **the address matched the official CLI's address: yes**.
- `bad_phrases_are_rejected` — non-list words, wrong word count, and a
  checksum-breaking word swap are all refused, and failed restores leave
  no wallet file behind.

### APK

`~/workspace/orien-wallet-apk/orien-wallet-phase3a.apk` — debug build,
package `id.wiie.orienwallet`, versionCode 2 / versionName 0.2.0,
minSdk 26, targetSdk 34, **2,598,392 bytes**. Statically verified:
badging ✔; `lib/arm64-v8a/liborien_bridge.so` present and byte-identical
(SHA-256 `1f1535fe…a208b00ea`) to the cargo release build ✔; the .so
exports exactly the 9 JNI symbols above ✔; all 9 are declared in the
DEX, and ZXing is in the DEX ✔; compiled manifest still
`allowBackup=false`, INTERNET the only permission ✔; byte-scan of the
whole APK finds **zero** occurrences of the phase-1 test wallet's master
or seed hex and zero of the mining wallet's address ✔ (the public
2,048-word list inside the .so is upstream's phrase wordlist, not a
secret). The build is debug-signed and `debuggable=true`, as expected
for a debug APK — the release pipeline remains must-fix #2 for 3b/4.

### Honest caveats

- **No emulator or device run.** Everything above is by construction +
  host tests + static APK verification, the same standard as phases 1–2.
  On-device behaviour (Argon2 timing, fsync durability on the phone's
  flash, FLAG_SECURE effectiveness, QR rendering) is still unverified.
- arm64-v8a only, as in phase 2.
- `nativeGetBalance` is blocking TCP (upstream's 5 s per-request
  timeout, 4 validators, checkpoint following); the UI keeps it off the
  main thread, but a fully unreachable network makes a refresh take a
  while before it errors.

### Remaining for phase 3b

- **Send flow:** build/sign/submit via `Wallet::sign` + `Client::pay`
  (persist-then-sign inherited), confirmation + receipt display, and
  careful pending-order recovery UX (an interrupted send must surface
  the stored pending order, never re-sign).
- **Keystore/biometric unlock** per the §14.3 spec (StrongBox-preferred
  wrap key, per-use user authentication, invalidation on biometric
  enrollment change), with the password kept as the fallback seal.
- **Release build:** private keystore outside the project tree,
  `debuggable=false`, R8/shrinking on, aapt verification before install.
- Phrase re-display behind re-auth (settings), and armv7/x86_64 .so
  builds only if a non-arm64 device ever matters.

## 16. Re-audit fixes + release build (done, 29 Nov 2026)

`SECURITY-REVIEW-2.md` (the phase-3a gate re-audit Wiie ordered before
handover) returned PASS-WITH-FIXES with three required fixes. All three
are applied; this section is the record.

### F2 — stale plaintext temp sweep (bridge)

`build_new_wallet` builds in a `.{name}.tmp-*` file that holds an
unsealed wallet until `set_password` re-saves it sealed; its failure
path removed the temp only if the function returned, so a process that
died mid-seal (app killed, battery, crash — the window includes the
seconds-long Argon2id run) could leave plaintext key material in the
app-private dir forever. Fix: `core::sweep_stale_temps` in
`jni-bridge/src/lib.rs` deletes any `.{WALLET_FILE_NAME}.tmp-*` files
in the wallet dir, and it runs at the top of every wallet entry point
(`has_wallet`, `peek_address`, `create_wallet`, `restore_wallet`,
`unlock_wallet`). The app's first bridge call is `nativeHasWallet`
from `MainActivity.onCreate`, before any create/restore/unlock flow is
reachable, so the sweep always executes at startup before the
directory is used. Regression test
`stale_temp_files_are_swept_at_startup`: plants a fake
`.wallet.tmp-0123456789abcdef`, asserts the startup call removes it
and leaves unrelated files alone.

### F3 — unsealed wallet files refused (bridge)

`core::enforce_kdf_floor` (the single funnel inside `open_wallet`)
previously returned `Ok(())` for a file with no `sealed` member, and
upstream `Wallet::open` then loaded the plaintext seed/master while
never looking at the supplied password. Fix: a missing `sealed` member
is now refused with `wallet file is not sealed; refusing to open it`,
before any unsealing is attempted. This app only ever creates sealed
files, so the refusal costs nothing. Regression test
`unsealed_wallet_file_is_refused`: writes a genuine unsealed wallet
via upstream `Wallet::from_master` and asserts unlock is refused with
that error.

### F1 — release build + private signing keystore

- Keystore location (path only — the password is a secret and appears
  nowhere in this tree): `~/.orien-wallet-release/` (dir mode 700)
  holding `orien-release.jks` (mode 600) and
  `keystore-password.txt` (mode 600, a generated random password).
  Alias `orien-release`, RSA 4096, validity 9,125 days (~25 years,
  to Nov 2051), cert DN `CN=Orien Wallet, O=Wiie, C=ID`, cert SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`.
- Gradle wiring: `app/app/build.gradle.kts` reads the keystore path
  and the password file from the `ORIEN_KEYSTORE_PATH` /
  `ORIEN_KEYSTORE_PASSWORD_FILE` environment variables at build time
  and reads the password from that file; nothing secret is hardcoded
  or committed. `build-release-apk.sh` (project root) sets the env,
  rebuilds the Android `.so`, and runs `assembleRelease`.
  versionCode bumped to 3; versionName stays 0.2.0.
- **Losing that keystore means future versions cannot update in
  place** — Android would refuse an update signed with a different
  key, forcing an uninstall first (which deletes the app's wallet
  file; the phrase on paper is then the only recovery). Backing the
  keystore up (encrypted, off this VM) is recommended later, before
  any update is ever needed.

### Release artifact + verification

`~/workspace/orien-wallet-apk/orien-wallet-release.apk` —
**2,344,671 bytes**, SHA-256
`691e9bccc40bf9ba0270e2d1ea32feb356ccc643e0572eba3394f39978c582d5`.
Verified on the final artifact:

- `aapt dump badging`: `id.wiie.orienwallet`, versionCode 3 /
  versionName 0.2.0, minSdk 26, targetSdk 34, **INTERNET the only
  permission, no `application-debuggable`** (release build →
  `debuggable=false` by construction).
- Compiled manifest: `allowBackup = false`.
- `apksigner verify` passes; the signer is the new private cert
  above — NOT the Android Debug certificate
  (`8fa6c6a2…f0579ce` on the phase-3a debug build).
- Packaged `lib/arm64-v8a/liborien_bridge.so` SHA-256
  `ddcb971a33c3e40bb250fef723a780de6ab47cccb626b383181050ac32981ac0`,
  byte-identical to the cargo release build; the F3 refusal string is
  present in the packaged `.so`.
- Whole-APK secret scan (raw bytes + every extracted entry; patterns
  loaded in-process, values never printed): the phase-1 test wallet's
  master and seed (hex string and raw bytes), its 24-word phrase line
  (extracted with the checksum + master self-check passing), its
  address, and the VM mining wallet's address — **zero occurrences of
  every pattern**.
- Bridge test suite re-run after the fixes: **5/5 pass** (the three
  phase-3a tests plus the F2 and F3 regression tests above).

Still true from §15: no emulator or device run has happened — the
release APK's first launch on Wiie's phone is the first on-device
test, with a new test wallet and trivial amounts.

## 17. Phase 3b — My PCoin-style features + owner-ordered NO-LOCK design (29 Nov 2026)

Phase 3b remodels the app on Wiie's "My PCoin" wallet (his reference
screenshots): PCoin-style home (header with logo + version + settings
gear, "Available to spend" balance card, 2×2 grid — Send filled /
Refresh balance / History / Address book — a Receive card with QR +
address pill + Copy/Share, a Recovery phrase card, an epoch/validators
footer), a PCoin-"Activity"-style history screen, an address book, QR
scanning for recipients, and the official Orien logo as the launcher
icon. On top of the original 3b brief, the owner issued three steering
decisions mid-build; all three are implemented as ordered:

1. **NO LOCK AT ALL (owner decision, 29 Nov 01:31 WIB).** Wiie found
   the password entry + Argon2id unseal delay laggy and, after the
   consequences were put to him plainly — the wallet file holds its
   keys unsealed in app-private storage, a lost phone means lost ORN —
   chose no lock anyway for this test wallet. This **supersedes §14.1
   (seal-at-creation) and the SECURITY-REVIEW-2 F3 unsealed-refusal for
   this app's own wallet file**, and retires §14.3 (Keystore wrap) as
   moot. Concretely:
   - No unlock screen, no password anywhere in the app; it opens
     straight to Home with the wallet loaded.
   - Create/restore write the wallet UNSEALED (upstream default
     format) directly at its final path in `filesDir` — upstream
     `Wallet::from_master` refuses to overwrite and writes atomically
     (`write_replacing`), so no temp file of ours exists; the
     stale-temp sweep (F2) still runs at every entry point so nothing
     stray can persist.
   - The bridge opens the app's own unsealed file with
     `Wallet::load` (no password). `enforce_kdf_floor` survives only
     on the migration path below.
   - No auto-lock: `onStop` no longer touches the wallet.
   - Show-my-phrase needs no re-auth; it reads the loaded wallet.
   - **Migration:** a v0.2.0 wallet on the phone is SEALED. On first
     run of v0.3.0, if the stored file is sealed, a one-time migration
     screen offers (a) type that password once → the bridge opens it
     (KDF floor enforced), calls upstream `set_password(None)` to
     rewrite it unsealed, verifies on disk that the seal is gone, and
     never asks again; a wrong password changes nothing and the
     prompt returns next launch; or (b) "Start fresh" → an explicit
     confirmation naming the consequence (the sealed wallet file on
     this phone is deleted; recovery only from the paper phrase) →
     the file is deleted and the normal first-run flow opens. Nothing
     is ever deleted without that confirmation tap.
   - Kept unchanged, and now more important: `allowBackup=false`,
     wallet file only in app-private storage, no exported components
     beyond the launcher activity, FLAG_SECURE on phrase/restore/
     show-phrase screens, clipboard for the address only, zero secret
     logging.
2. **Easy send/receive + smoothness over size (owner, 01:33–01:37
   WIB).** "Size ga jadi masalah yg penting lancar… Ga ada delay."
   Send is Home → Send → recipient via address-book pick, a Paste
   button (addresses only — the no-paste rule applies only to phrase
   screens), or QR scan (ZXing decode on Camera2, no new libraries;
   CAMERA permission requested only when Scan is tapped), amount with
   a MAX shortcut (spendable minus the fee on that amount), a live fee
   hint while typing (local quote — no network), ONE confirm screen
   (to / amount / fee / total in ORN), then the result. After a
   successful send to a new address, a one-tap "save to address book"
   is offered. Home renders instantly from a local cache of public
   data (last balance + activity + pending state in SharedPreferences;
   balances/history/addresses are public) and refreshes from the
   validators in the background; every bridge call runs off the UI
   thread. Receive is instant (QR generated locally).
3. **Official Orien logo (owner, 01:37 WIB).** The launcher icon is
   the genuine official asset from the official wallet's own resources
   (`orien-src/apps/wallet/icons/icon.png`, 512×512, sunrise mark on
   its dark rounded square) — resized into the density buckets, plus
   an adaptive icon (the asset cropped to its own rounded square,
   centered at 82% of the foreground canvas, over a background color
   sampled from the asset itself, `#2A2A31`). The unmodified asset is
   also the in-app header mark. Nothing was redrawn.

### JNI API additions/changes (bridge `core`, all replies JSON)

Removed: `nativeUnlock`, `nativeLock`, `nativeIsUnlocked`, and the
password parameters of create/restore. Added/changed:

| Function | Behaviour |
|---|---|
| `nativeIsSealed(dir)` → bool | stored file carries a `sealed` blob (a v0.2.0 wallet) — routes the UI to migration |
| `nativeCreateWallet(dir)` | new random master → UNSEALED wallet at the final path → returns `phrase` (once) + `address`; wallet left loaded |
| `nativeRestoreWallet(dir, phrase)` | checksum-validated restore → unsealed; phrase never returned |
| `nativeLoadWallet(dir)` | loads the unsealed wallet; a sealed file fails with the stable error `"wallet is sealed"` |
| `nativeMigrateWallet(dir, password)` | the one-time migration above; wrong password → `"wrong password"`, file untouched |
| `nativeDeleteWallet(dir)` → bool | deletes the wallet file (+ temp sweep), drops the loaded wallet |
| `nativeIsLoaded()` → bool | a wallet is in memory |
| `nativeShowPhrase()` | the loaded wallet's 24 words, for the FLAG_SECURE screen |
| `nativeGetBalance()` | as 3a, plus `answered` (validators that replied) for the footer |
| `nativeGetHistory()` | `Client::activity` paged like the CLI's `activity`: `entries[]` = {epoch, time?, kind (received/sent/mined/fees/claimed/refunded/unstaked), incoming, amountUnits, counterparty?, payment "sender:seq"?} + `since`, `epoch`. Display-only data (upstream: each validator's own record); never a balance source |
| `nativeValidateAddress(text)` | 64-hex `AccountId` parse (trimmed) → canonical address |
| `nativeQuoteSend(to, amountUnits)` | local validation + `feeUnits`/`totalUnits` from the pinned genesis `Fees::on(Payment, amount)` — exactly the fee a signed order will accept |
| `nativeMaxSendable()` | spendable (quorum-agreed) run through `core::max_sendable`: the largest amount whose amount + its own fee fits |
| `nativeSend(to, amountUnits)` | the send flow below; reply `status`: final / pending / blocked, or `ok:false` = refused BEFORE signing |
| `nativePending()` | pending state for the home banner: wallet-file record first, enriched from the validators (can-finish, locked, settled detection) |
| `nativeResume()` | finish the already-signed pending payment (the CLI's `resume`); never signs |

### Send design — mirror of the CLI, unknown-outcome safe

`core::send_payment_full` deliberately mirrors the official CLI's
`submit` (crates/cli/src/main.rs) step for step, over the same
upstream calls; the CLI's private helpers (`retired`, `drop_cancelled`,
`settle_earlier`, `unfinished`, `is_locked`, `finish`, `explain`) are
replicated in the bridge because the CLI is a binary, not a library.
Every state transition still happens inside upstream `Wallet`/`Client`
(§14.6 stands):

1. `accept_fee(genesis.fee)`; `Client::new(pinned genesis)` +
   `follow()`; `Client::account` — refuse if no validator answered.
2. `drop_cancelled`: a pending order a checkpoint cancelled (retired
   key) is forgotten via upstream `Wallet::forget`.
3. `settle_earlier`: a pending order whose number has since been used
   is confirmed final in the wallet; if it is *the very payment now
   asked for* (same kind/to/amount), the send reports it final instead
   of paying twice.
4. Foreign-lock check: a validator vote (lock) that no unfinished
   payment of this wallet explains → refuse to sign (the one-time key
   may be in use elsewhere).
5. Unfinished payments: none → balance check (`spendable ≥ amount +
   fee`); exactly one and it *is* the payment asked for → adopt it if
   another copy signed it, then finish it; any other case → `blocked`
   (with `locked` when the votes are split so none can finish — the
   next checkpoint cancels them all). **Nothing new is signed while a
   different payment is unfinished.**
6. Sign ONCE via `Wallet::sign` — upstream persists the signed order
   and the spent-key record to the wallet file *before* returning
   (persist-before-sign, the WOTS reuse protection, untouched).
7. `Client::pay` (90 s patience, the CLI's): `Done::Receipt` or
   `Done::InCheckpoint` → `Wallet::confirm(seq)` → **final**. Any
   `TransferError` → **pending**: the wallet file keeps the signed
   order, the UI shows the pending result screen and the home banner,
   and the only way forward offered is `nativeResume`, which adopts
   (if needed) and re-runs `Client::pay` on that same order. There is
   no code path that signs a second payment while one is pending, and
   the UI never offers a blind "send again" for a pending payment.

`nativePending` also settles: if the validators' account sequence has
moved past the pending number, the payment is final (or was
cancelled) and the banner clears (the wallet file is settled too, as
send/resume would).

### Address book

Kotlin-side only: a JSON file `address-book.json` in `filesDir`
(name + address — public data, no secrets), add/edit/delete, 64-hex
validated through `nativeValidateAddress`, used by the Send picker and
to label history counterparties. History search matches address,
payment id, kind, and address-book names.

### Test evidence (host side, `cargo test` in `jni-bridge/` — 8/8 pass)

The five phase-3a/re-audit tests were reworked for the no-lock design
(the F3 test is *replaced*: unsealed is now the app's own format), and
three suites were added:

- `create_unsealed_load_roundtrip` — create → on-disk file is the
  upstream unsealed format (seed + master present, no `sealed`) →
  peek → no-password load → show-phrase reproduces the created phrase
  → restore reproduces the address → overwrite refused.
- `sealed_wallet_migrates_with_one_password` — a genuine sealed
  wallet (upstream `from_master` + `set_password`): detected sealed,
  no-password load refused with `"wallet is sealed"`, wrong migration
  password refused with the file still sealed, right password →
  file unsealed on disk, same address, loads with no password.
- `restore_reproduces_phase1_test_wallet_address` — unchanged ground
  truth against the official CLI's phase-1 test wallet.
- `bad_phrases_are_rejected`, `stale_temp_files_are_swept_at_startup`
  — as before.
- `fee_schedule_edges` — the pinned genesis fee IS the protocol
  default (min 1,000 units, rate 1,000 = 0.1%, max 1e9 units);
  fee(1)=fee(999,999)=fee(1,000,000)=1,000; fee(1 ORN)=1,000,000;
  fee(100 ORN)=100,000,000; fee(≥1000 ORN)=1,000,000,000 (cap); and
  `max_sendable` returns an amount that fits amount+fee with one more
  unit not fitting, across edge balances.
- `address_and_amount_validation` — a real address parses (whitespace
  trimmed); 63/65-char, non-hex, inner-space and empty addresses
  refused; amount strings: digits only, u64-bounded.
- `devnet_end_to_end_send` — **a real end-to-end send on a local
  devnet**: four upstream validators (`orien_net::node::Node`) on
  localhost sockets, genesis in the harness style of orien-net's own
  devnet tests, two wallets created through this bridge's core, one
  funded 10 ORN by the genesis. `send_payment_full` (the exact
  function `nativeSend` calls) sends 1 ORN → outcome Final, fee
  1,000,000 units (0.1%), nothing left pending, `next_seq` 1; the
  validators then report B's spendable = 1 ORN and A's = 10 − 1 −
  0.001 ORN. The devnet works offline in this environment.

### Release artifact + verification

### Artifact (verified on the file, 29 Nov 2026)

- File: `orien-wallet-release-v030.apk` — **2,664,855 bytes**, SHA-256
  `54b6f6e1ffb655e8a89ddcab4bc03589d045120b932c576336d2b98b8c1230b0`.
  (v0.2.0's `orien-wallet-release.apk` untouched: 2,344,671 bytes,
  SHA-256 `691e9bcc…582d5` as recorded in §16. The +320 KB vs v0.2.0 is
  the density-bucket launcher icons + header logo; smoothness was the
  owner's stated priority over size.)
- aapt badging: package `id.wiie.orienwallet`, versionCode **4**,
  versionName **0.3.0**, minSdk 26, targetSdk 34, **no
  application-debuggable**, permissions exactly **INTERNET + CAMERA**,
  launcher icon = the official Orien mark.
- Compiled manifest: `allowBackup=false`; MainActivity is the only
  exported component (launcher); ScanActivity `exported=false`.
- apksigner: signed with the **private release certificate** (SHA-256
  `fa04599f…40b`, §16) — not the debug certificate.
- Packaged `lib/arm64-v8a/liborien_bridge.so` is byte-identical to the
  cargo release build (SHA-256 `1fb2e810…1f0b`); arm64-v8a only; all 19
  Kotlin `external fun` declarations match exported JNI symbols exactly.
- Whole-APK secret scan (every extracted entry + raw APK bytes; patterns
  loaded in-process from the phase-1 test-wallet fixture, the mining
  wallet file, the new test wallet file, and the mining phrase file —
  13 patterns across 4 groups, values never printed): **zero hits**.
  The package contains no wallet/seed/phrase data files.

### Honest caveats / what remains unverified

- **Still no emulator or device run.** Everything is host tests +
  construction + static APK verification, as in every phase so far.
  On-device behavior of the new code — Camera2 QR scanning across
  devices, the adaptive icon's rendering under different launcher
  masks, cold-start timing on Wiie's phone, `Client::pay` over the
  phone's network — is unverified until Wiie runs v0.3.0.
- History comes from validators that keep activity records (upstream
  release 1.7.0+); if none answer, the screen says so and offers
  Refresh — it never fabricates entries.
- The no-lock design is the owner's explicit, informed choice for
  this test wallet (§17.1). It is not a recommendation and does not
  transfer to any future wallet holding real funds.
- arm64-v8a only, as before. Keystore/biometric (§14.3) is retired by
  the owner's no-lock decision, not merely deferred.

### Addendum (29 Nov 2026) — SECURITY-REVIEW-3 fix F1 applied

Audit #3's single required fix is in: the `showDeleteConfirm` delete
handler in `MainActivity.kt` now calls
`prefs().edit().clear().apply()` alongside `nativeDeleteWallet`, so
deleting a wallet (Settings route and migration "Start fresh" route —
both pass through that one handler) also clears the smoothness cache;
a recreated/restored wallet can no longer paint the deleted wallet's
cached balance/history/pending. `orien-wallet-release-v030.apk` was
rebuilt (same versionCode 4 / 0.3.0, new SHA-256) and re-verified:
badging/signature/`.so` identity/secret scan all pass, bridge tests
8/8.

### Addendum (29 Nov 2026) — v0.3.1: on-device fix build

Wiie installed v0.3.0 on his phone, restored, and sent a real 0.1 ORN
payment end-to-end (fee 0.0001 ORN, total 0.1001 ORN — the pinned
genesis rule, correct). Live use surfaced the defects below; all
fixes are in the app (Kotlin) layer except where noted. **The Rust
bridge is byte-identical to v0.3.0's** (packaged `.so` SHA-256
`1fb2e810…1f0b`): no send/sign semantics changed.

**1. Receive QR rendered as a blank white box.** The ZXing encode
itself was never wrong — reproduced on the JVM with the shipped
`core-3.5.3.jar` and a real 64-hex address at size 660: 132k+ dark
pixels, quiet zone intact. The failure was delivery: v0.3.0's
`qrBitmap` (old MainActivity.kt:1619) ran inside `background()` on
the app's single-thread `io` executor — the same queue as blocking
validator/JNI calls — converted the matrix with 435,600 individual
`setPixel` calls, swallowed every exception to `null`, and applied
the result to the ImageView only whenever the queued task happened
to run (on a detached view after a rebuild, or never behind a stuck
fetch). Fix: generation is now a pure-JVM function
(`QrPixels.argb`, bulk `IntArray`) executed **synchronously** while
the receive card is built, via `Bitmap.createBitmap(pixels, …)`; a
failure shows a visible "QR code unavailable — copy the address
below" line instead of a silent blank. Regression check:
`app/qr-check/QrPixelsCheck.kt` (run via `run-check.sh`, offline,
against the app's own sources + the shipped ZXing jar) asserts
dark/light pixel counts, quiet-zone corners, finder-region darkness
and a full **decode round-trip** of the generated QR.

**2. Validator fetches could hang for minutes; the UI waited
forever.** Before: upstream's per-request timeout is 5 s
(`crates/net/src/client.rs:386`, connect/read/write), but
`Client::call` retries a dropped connection up to 5 times with
backoff (client.rs:703–733), `Client::follow` loops `ask_all`
rounds until no epoch progress (client.rs:417), `account()` calls
`follow()` again plus several more rounds (client.rs:803), and the
bridge builds a **fresh** `Client` — following from the genesis
epoch — for every fetch (`fetch_balance_on`, jni-bridge lib.rs:403;
`max_sendable_now` lib.rs:945 calls it too). No overall deadline
exists anywhere. On the Kotlin side every call queued on the one
single-thread executor and `busyButton`/`background` waited
indefinitely, so one slow fetch stalled the whole app at
"Updating…"/"Working…". After: read-only fetches (Home
balance+pending, Send-screen balance, Activity) run on a dedicated
cached pool via `backgroundBounded` with a **30-second UI
deadline**; a timeout or throw lands in the same honest states as a
refusal (red "Can't reach the validators — showing the last known
balance" on Home, stale/unknown wording on Send, an error toast on
Activity). The native call is not interrupted — it finishes in the
background and the bridge's wallet mutex keeps a late fetch from
corrupting anything; it can only delay the next call, whose own
deadline still applies. The send path itself is unchanged and keeps
upstream's own patience.

**3. MAX and the fee quote are now local and instant.** The bridge's
quote was always local math (nativeQuoteSend, lib.rs:1399: "no
network"), but reaching it through the shared executor made MAX and
Continue wait behind network fetches. `FeeMath` mirrors the pinned
genesis rule exactly (ledger `Fees::on`, genesis.rs:187 — fee =
amount·1000/1,000,000 floored, clamped [1,000, 1,000,000,000] units;
genesis fee {1000, 1e9, 1000}) and the bridge's `max_sendable`
fixed-point iteration **including its belt-and-braces decrement**
(lib.rs:349–373 — the JVM check caught a real 1-unit oscillation at
spendable = 1 ORN in a mirror that omitted it). MAX fills from the
freshest known spendable (smoothness cache, then the Send screen's
own bounded refresh) with no network and no label change; Continue
validates locally (64-hex address, amount > 0, u64 bound — the same
refusals nativeQuoteSend made) and opens the confirm screen
immediately. `nativeSend` still re-validates and checks the balance
against the validators before signing, so a stale local figure can
only ever produce a refusal, never a bad payment.

**4. No "Working…" anywhere in the send flow.** MAX: see (3).
Continue: see (3). "Send now": the tap starts the one `nativeSend`
call and immediately navigates to a **"Sending…" status screen**
(spinner + payment summary + Back to home). The bridge outcome
replaces it when it lands — Final → the Sent screen (with the
save-recipient offer), Pending/Blocked → the existing result
screens. If the user has already gone Home, the outcome arrives as a
toast and a non-final payment waits behind the Home pending banner,
exactly as before. The status screen never claims success before
the bridge reports Final; exactly one payment is created per tap,
by the same single bridge call as v0.3.0 (persist-before-sign and
the unknown-outcome/resume logic are untouched — this is
presentation only). The fee hint while typing (`updateQuote`) is
also synchronous local math now.

**5. Send screen shows the available balance.** An "Available to
spend: X ORN" line sits above the Amount field, painted instantly
from the same smoothness cache as Home and updated by the Send
screen's bounded refresh; with no agreed spendable it shows the
checkpoint figure marked "(at the last checkpoint · still being
agreed)", after a failed refresh the last-known value marked
"(last known — couldn't refresh)", and with nothing known an
honest "unknown — couldn't reach the validators". No spinner.

**6. Home headline is the effective balance.** v0.3.0 headlined the
checkpoint-proven figure, so minutes after sending 0.1 ORN the big
number still read "1 ORN" (with the −0.1001 delta buried in the
sub-line) — reading as "my money didn't move". The headline is now
the quorum-agreed spendable (checkpoint + in-hour final deltas),
the same figure the official CLI headlines ("balance 67.637802866
ORN / 0.1 ORN of it arrived since the last hourly checkpoint"), with
the sub-line "includes −0.1001 ORN spent this hour · settles at the
next checkpoint" (or the arrived-this-hour equivalent). Without an
agreed spendable, the headline falls back to the checkpoint figure
with the existing "still being agreed" note. The header status also
settles: with a cached balance on screen it stays neutral ("Up to
date") while a refresh runs instead of sitting at "Updating…" next
to fresh-looking data; "Updating…" appears only when nothing is
cached yet, and completion always resolves the status.

**7. The Sent screen printed a literal "null".** The bridge's Final
reply carries `"note": null` (and `"inCheckpoint": null` on the
receipt path) by construction (`outcome_json`, lib.rs:1046–1057),
and `optString` handed the text "null" back for it on Wiie's
device. All nullable reads on that screen (and `spendableUnits` in
`applyBalance`, where the same string would have crashed a
`BigInteger(...)` parse) now go through an `isNull`-guarded
`optText` helper; absent fields are hidden, never printed. The
screen also now surfaces the payment's real identifier, which
v0.3.0 discarded in the UI: **"Payment #<seq>"**. What identifies an
Orien payment: the network is blockless — there is **no
transaction hash and no explorer**. A payment is identified by
(sender address, payment number `seq`), which is what validators
record and what `Client::activity` entries reference (the bridge's
history JSON already carries it as `payment` = "sender:seq";
History's parsing was already null-guarded). Upstream's `pay()`
does produce a genuine **Receipt** — `Done::Receipt(Final {
receipt: Receipt { certificate, confirmations }, votes,
confirmations })` (client.rs:307–313) — but the bridge's
`finish_payment` (lib.rs:618–641) extracts only votes/confirmations
and **discards `fin.receipt`**. v0.3.1 does **not** retain or export
the receipt: plumbing it through means changing the (frozen, for
this build) bridge, defining an on-disk receipt format and adding
export UI — a feature, not a fix. The verifiable public record
today is (sender, seq), checkable against any validator's activity
and proof answers. Receipt export is a clean future addition
precisely because upstream hands the value to the bridge already.

**8. Background matches the Orien logo.** `AppBackground` is still
code-drawn with zero bitmap weight, but its palette is now sampled
programmatically (PIL quantize + band means) from the official
`icon.png` (512×512, the launcher/header asset): artwork base
blue-charcoal (dominant dark clusters #202030 / #303040 / #101020,
deepened to a #191924 → #12121C → #0C0C13 gradient so the existing
dark cards and white/teal text keep their contrast), sun lavender
glow #CABBFC (disc centre pixel #D0B9FD, bright mean #C8C0F8),
periwinkle band glow #BACAE5, mint-teal band glow #AADCD2 along the
bottom. The teal accent (#3EC6B4) stays — it is the saturated cousin
of the logo's own mint band. The QR remains on its solid white card.

**9. Pull-to-refresh on Home and Activity.** A ~110dp downward drag
at the very top triggers the same bounded refresh as the buttons
(which stay). The app has no AndroidX dependency and none is
available offline, so the gesture is hand-rolled on the framework
ScrollView (a non-consuming touch listener; scrolling, taps and
text fields are unaffected) with a small indeterminate spinner at
the top of the screen while a pull-triggered refresh runs.
In-flight guards (`homeRefreshing` / `historyRefreshing`) make
pulls, button taps and screen-open refreshes dedupe — refreshes
never stack. Activity's three triggers (open, Refresh button, pull)
now share the one bounded `refreshHistory` path; its Refresh button
no longer swaps to "Working…" either.

### Artifact (verified on the file, 29 Nov 2026)

- File: `orien-wallet-release-v031.apk` — **2,664,851 bytes**,
  SHA-256 `1df52363ae96829f026372820daa0bcef52e54037e1ac93b065f1089c4e5abd1`,
  versionCode **5** / versionName **0.3.1**. (v0.3.0's APK untouched.)
- aapt badging: package `id.wiie.orienwallet`, **no
  application-debuggable**, permissions exactly **INTERNET +
  CAMERA**; compiled manifest `allowBackup=false`.
- apksigner: the **private release certificate** (SHA-256
  `fa04599f…40b`, CN=Orien Wallet, O=Wiie, C=ID) — not debug.
- Packaged `lib/arm64-v8a/liborien_bridge.so` byte-identical to the
  cargo release build (`1fb2e810…1f0b`) — the bridge did not change.
- Whole-APK secret scan (raw bytes + every entry; 1,135 patterns
  across 4 fixture groups — test/mining/new-test wallet files and
  phrase windows, loaded in-process only): **zero hits**.
- Tests: bridge cargo suite **8/8** (unchanged code, re-run);
  JVM checks (`app/qr-check/run-check.sh`) **all pass** — QrPixels
  (137,472 dark pixels / 435,600, quiet zone, finder regions,
  ZXing decode round-trip, null on empty/zero-size) and FeeMath
  (fee(0.1 ORN) = 0.0001 ORN — Wiie's live send; fee(1 ORN) =
  0.001 ORN — the §17 devnet send; min/max clamps; MAX tightness
  across edge spendables; address shape/canonicalisation).
- Caveats: v0.3.1 has not run on a device yet (Wiie's install is
  the first run, as with v0.3.0). The hand-rolled pull gesture
  observes drags the ScrollView itself handles; a drag beginning on
  a touch-consuming child (e.g. the search field) may not register
  as a pull — the Refresh buttons remain the guaranteed path. The
  30 s fetch deadline bounds the UI, not the native call: on a very
  slow network a fetch can still complete in the background after
  the UI has shown its stale/error state, and its (public-data)
  result is then simply what the next refresh paints.


## 18. Phase 4 — Swap tab (direct SOL swaps + board), send-outcome poll, desktop theme, full-parity direction (29 Nov 2026)

Shipped as **v0.4.0, versionCode 6** (`orien-wallet-release-v040.apk`),
built on v0.3.1 (§17). Owner approvals: "Gas A+B" 03:18 WIB (phases A+B
of SWAP-RESEARCH.md §6); follow-up orders 04:15–04:39 WIB folded into
the same build (§18.6, §18.7, §18.8).

### 18.1 Governing direction: full desktop-wallet parity

Owner, 04:15 WIB: "Jadiin dekstop wallet versi android. Kasih semua
fitur" — the app's standing direction is now **full parity with the
official desktop wallet**, built phase by phase. This build's scope
stayed A+B + the send fix + the theme; the navigation was restructured
to the desktop wallet's tab language — **Send, Swap, Market, Contacts,
Mining** — so later phases slot in without rework. Market and Mining
are honest placeholder tabs in this build (Market: a later phase;
Mining: the tab states plainly that phone mining needs the ~2 GB
RandomX dataset — and per the owner's separate order of 04:16 WIB a
phone miner is a **separate project, later, only on a fresh explicit
order**; it is never part of this wallet). Later parity phases, in the
research's order: Market tab, Explorer, built-in Solana account,
funded/book orders (`orien-order` / `orien-book` programs), device
pairing, BTC swaps.

### 18.2 Swap design (Phase A + B)

A swap is an HTLC over Orien **locked payments**, exactly as the
desktop wallet runs it, driven by the upstream **`orien-swap` crate**
linked into the JNI bridge (`jni-bridge/src/swaps.rs`):

- The seller's ORN are locked under `Kind::Lock { hash: SHA-256(secret),
  until }` (~4 epochs); the buyer's SOL are locked for 1 hour by the
  `orien-lock` Solana program. Claiming either side reveals the secret
  that unlocks the other. Unclaimed ORN escrows auto-refund at the
  checkpoint closing epoch `until − 1`; unclaimed SOL returns to the
  buyer's refund address. Minimum swap 0.01 SOL.
- `BridgeOrien` implements the crate's `Orien` trait over the bridge's
  wallet, reusing the proven pay path: locks and claims go through
  `send_order_full`, a port of the desktop's `send_order_at` built on
  the same core helpers as sends, with the frozen-send discipline
  unchanged — **persist-before-sign, exactly one payment per order,
  an unknown outcome resumes the SAME order and never re-signs a
  duplicate**, network accounts (MINT/REWARDS/FEES/FORFEITED) refused
  as lock/claim targets, and a foreign-vote guard that refuses to
  build on a split lock. `send_payment_full` itself is untouched.
- SOL is paid from **external wallets**, per the official design: the
  buyer pays a per-swap one-time address (shown as address + QR pay
  link with the exact amount); the app derives only the small fee key
  (`Wallet::solana_secret()`) and per-swap one-time keys. The app
  never holds SOL.
- Both entry points work: **board offers** (§18.5) and **manual
  codes** (`orien-sol-offer:` / `orien-sol-reply:`) shared out-of-band.

### 18.3 Secret storage under the no-lock posture

The §17 owner decision (no lock, no password) applies to swaps
unchanged. Swap state lives in **`sol-swaps.json`** in app-private
storage (the desktop wallet's filename and format discipline: the
`SolSwap` state machine is serialised after every step). That file
holds swap secrets and one-time keys — it is written with the same
private, atomic replace as the wallet file, `allowBackup=false`
covers it, and it never leaves the app's storage. The board session
(cookie, device id, offer links) lives in **`board.json`**, same
storage, same discipline. Consequence, stated plainly as in §17: a
lost or unlocked phone exposes in-flight swap secrets exactly as it
exposes the wallet; deadlines still bound the loss, because an
unclaimed lock refunds on its own. No new permission was added and
no lock screen was introduced.

### 18.4 State machine, restart resume, polling

- A swap is **persisted before its first step** and re-saved after
  every step; the kept-swap store survives process death and app
  restarts. On app start with a wallet present, one quiet background
  step runs; opening the Swap tab starts a full sync (board drive +
  step-all) and a **25-second poll** while the Swap or Swap-detail
  screen is showing. The detail screen repaints only when the stage,
  status, or problem actually changed, and never while the user is
  typing a reply code.
- There is deliberately **no Android foreground service**: it would
  need a new permission, and no deadline is unsafe without one —
  every lock refunds itself if nobody acts, and polling resumes the
  moment the app is opened.

### 18.5 Board protocol

Base `https://orien.network/api/market`, a port of the desktop's
production board client: public reads `GET /swaps?coins=sol&sides=sell,buy`
and `GET /swaps/history` (the board view shows live offers with
SOL-per-ORN rates and completed swaps with their real prices, and an
honest empty state — the board is often empty); sign-in by emailed
code (`POST /email/start`, `POST /email/finish`, a display name the
first time), session cookie kept in `board.json`; posting
(`POST /swaps`, sell and buy), taking (`POST /swaps/{id}/take` —
30-minute hold), the code postbox (`offer` / `reply`), `run`,
`finish`, and `close`. The drive mirrors the desktop's: it adopts
held offers naming this wallet, starts held swaps, posts the offer
code once the ORN are locked, accepts reply codes, cleans up after a
buyer who never arrived, and closes a held offer short when the
seller's wallet reports insufficient funds. **The board never holds
coins** — it is a bulletin plus a postbox; both legs stay locked
wallet-to-wallet.

### 18.6 Send-outcome parallel poll (field-report fix)

Field report, 29 Nov ~04:11 WIB: a real 0.1 ORN send went **final
on-chain within ~2 minutes**, but the app's "Sending…" screen spun
for minutes, because the single `nativeSend` call returns only after
the upstream follow-up's retry/backoff rounds. The send path itself
is unchanged; the status screen now also resolves from a **parallel
bounded poll** of the payment's own state:

- New bridge read `nativePaymentState(address, seq, amountUnits,
  beforeUnits)` → `core::payment_state`: read-only, **no wallet and
  no state lock** (the in-flight send holds both — that is the whole
  point), answering `Waiting { canFinish }`, `Final`, `Gone`, or
  `Unknown` from validator-quorum account reads. One protocol lesson
  is baked in: `Client::account`'s sequence hint is a **floor**, so
  the poll passes the payment's own seq; a higher `status.seq` can
  then only arrive with the previous order's certificate behind it,
  which is what makes `Final` quorum-backed rather than optimistic.
  `Final` = the order is consumed and the quorum-agreed spendable
  dropped by at least the amount; `Gone` = consumed without that
  drop (a checkpoint closed over it and cancelled it — nothing
  moved); spendable not yet provable → `Unknown`, keep polling.
- The UI polls every 3 s: `Final`/`Gone` flip the screen immediately;
  a proven `Waiting` past 75 s routes to the existing Pending/resume
  flow; polling stops at 5 minutes. Whichever of the poll and the
  `nativeSend` return resolves first wins; the loser is ignored.
  Hard constraints unchanged: **exactly one payment per tap,
  persist-before-sign, never re-sign, never claim success before a
  quorum-backed Final.** A `Gone` outcome has its own result screen
  ("Didn't go through" — the ORN never left the wallet, the account
  is free, sending again is a new payment and safe).

### 18.7 Theme: the desktop wallet's violet family (owner, 04:15 WIB)

"Ganti juga warnanya jangan ijo. Jadiin mirip dekstop wallet" — the
teal/green accent is gone everywhere. Accent and interactive colours
now come from the desktop wallet's **default "pearl" theme**, taken
from its source (`orien-src/apps/wallet/ui/index.html`): accent
`#b8c7ff` (buttons, links, highlights, selected tab text, incoming
amounts, the scan screen's reticle), ink on accent `#2b2c31`,
selected-tab fill `#3a3850` (the theme's `--bubble-mine`). The
§17 logo-palette background is unchanged — it already matches. No
green or teal accent remains in the UI.

### 18.8 Copy-phrase override (owner, 04:39 WIB)

"Bikin seed phrase bisa dicopy" — an explicit owner override of the
§14/§17 clipboard rule. Both FLAG_SECURE phrase screens (the
create-wallet backup screen and Settings → Show my phrase) now carry
a **"Copy phrase"** button that copies the full 24 words and confirms
with a "Phrase copied" toast. The override is narrow by design: the
copy happens only on that explicit tap, only on those two screens,
never automatically and nowhere else; FLAG_SECURE stays on both
screens, and every other screen's clipboard still carries public
data only (addresses, offer/reply codes).

### 18.9 Test evidence

- **Bridge cargo suite: 13 passed, 0 failed, 1 ignored.** The v0.3.1
  eight, plus: `devnet_payment_state_poll` (Waiting → signed-Waiting
  → Final for §18.6); `devnet_lock_claim_and_wrong_secret` (a lock
  proven with its terms; a wrong-secret claim by a third wallet
  refused; the correct claim lands, fee out of the escrow);
  `devnet_lock_refunds_itself_after_the_deadline` (unclaimed escrow
  returns on its own; only the lock fee is spent);
  `devnet_full_swap_with_fake_sol` — the **full swap rehearsal**:
  real local validators for the Orien leg and a fake Solana side
  that parses real Solana transactions, verifies ed25519 signatures,
  applies the System + `orien-lock` rules, and charges the real
  5,000-lamport fee; the seller locks 2 ORN, state is saved and
  reloaded mid-swap, the buyer pays the one-time address from an
  external keypair and locks SOL, the seller claims exactly the
  20,000,000-lamport price, the buyer receives the ORN and finishes,
  and the one-time address is swept to zero;
  `swap_store_roundtrip_views_and_codes` (store save/load preserves
  secret + stage; offer codes round-trip; discard refuses an
  unfinished swap). The 1 ignored test is the live-board public read,
  run separately: **passed** (offers + history against the real
  board).
- **Upstream `orien-swap` suite: 32 passed, 0 failed** — the crate's
  own swap rehearsals and instruction builders, run as-is.
- No real funds and no mainnet transactions anywhere in the above:
  the Orien leg ran on local devnet validators, the Solana leg on
  the fake.

### 18.10 What was NOT rehearsed, plainly

- **The Solana leg was never run against live Solana** (devnet or
  mainnet): it is rehearsed against the signature-verifying FakeSol
  above and the crate's own vectors. The first real SOL lock will be
  the owner's first real swap.
- **Board write paths** (post, take, drive, finish, close) are a
  faithful port of the desktop's production client but were **not
  exercised against the live board** — only the public reads were.
  The first live post/take is likewise the owner's first real swap.
- v0.4.0 has not run on a device yet; the owner's install over
  v0.3.1 (same certificate, wallet already unsealed) is the first
  run, as with each previous version.

### 18.11 Release verification (v0.4.0)

- APK `orien-wallet-release-v040.apk`: **5,623,895 bytes**, SHA-256
  `49b2495331fad8608aa0be2cb1f9716f8581e54d12f35464be5f3c8f76061625`,
  versionCode **6** / versionName **0.4.0** (v0.3.1's APK untouched).
- aapt badging: package `id.wiie.orienwallet`, **no
  application-debuggable**, permissions exactly **INTERNET +
  CAMERA**; compiled manifest `allowBackup=false`.
- apksigner: the **private release certificate**, SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the same certificate as v0.3.x, so it installs over them.
- Packaged `lib/arm64-v8a/liborien_bridge.so` byte-identical to the
  cargo release build (SHA-256 `51e15ffb…ebca`).
- Whole-APK secret scan (raw bytes + every extracted entry;
  patterns loaded in-process only: every 2–24-word window of both
  real wallet phrases — mining and phone test wallet — plus the
  keystore password and the hex secrets in the test-wallet output):
  **zero hits** for every window of 4+ words and for every
  non-phrase secret. The only matches at 2–3 words are fragments of
  the app's own UI text — the single 3-word match was verified
  present verbatim in the app sources as an ordinary English
  sentence, and 2-word pairs are common English; no phrase material
  is in the APK.

---

## 19. v0.4.1 — speed, resilience, no QR, real Back, new Home (29 Nov 2026)

Built on Wiie's field reports on v0.4.0 (06:02–06:18 WIB, recorded in
the goal guide): Activity's Sent tab read as empty on open although
the sends were final; refreshes felt slow; Home data sat stale for
hours ("Updated 03:02" in a 06:00 screenshot); the app often claimed
"Can't reach the validators" while all four validators were
verifiably alive from the VM; the system Back button left the app
from every screen; and two orders — "Ilangin fitur qr" (06:08) and a
new Home layout from a reference screenshot (06:18). versionCode 7,
versionName 0.4.1, same release certificate as every shipped build.
No mainnet, no real funds moved by this build.

### 19.1 The root cause of the slowness, and the followed-client cache

Every bridge read used to build a fresh `Client::new(genesis)` and
`follow()` it — re-verifying every hourly checkpoint from genesis
(~340 of them by now) on *every* balance, history and pending fetch.
The upstream CLI never pays that twice: it persists its followed
`Head` and resumes with `Client::resume(genesis, head)`. The bridge
now does the same on its read paths only:

- `core::note_wallet_dir(dir)` (called from every dir-taking JNI
  entry, `nativeHasWallet` first among them) remembers the wallet
  dir; `followed_client(genesis)` resumes from an in-memory head or
  the on-disk `<dir>/client-head`, follows, then stores the new head
  back in memory and on disk via the upstream `Head::save` (atomic,
  and `Head::load` validates the network id against the genesis the
  app pins). A corrupt or foreign head file is simply ignored — the
  client falls back to a full follow.
- Applied to: balance, history, pending, the payment-state poll, and
  the swap bridge's read-only client (epoch, account reads, proven
  checks). The head file holds only public, checkpoint-verified
  chain data — no key material — in the same app-private directory
  as everything else.
- Sends, resumes and swap lock/claim keep their own fresh clients
  exactly as before: the frozen exactly-one-payment semantics of §17
  and §18.4 are untouched, and a read-path optimisation has no
  business near a signing path.

Upstream's `Client::ask_all` already queried the validators in
parallel (thread scope); the app now also *treats* the result that
way — a balance reply counts as usable only when `ok` and at least
one validator answered (`FeeMath.balanceUsable`), on top of the
client's own quorum reconciliation.

### 19.2 Cache-first screens, quiet retries, self-refresh

- Home, Activity and Swap all paint their last known data instantly
  from the smoothness cache (SharedPreferences) and refresh in the
  background, updating in place. No screen blocks on a spinner.
- Home's refresh now runs up to three attempts (2 s, then 4 s apart)
  before it settles; the "Can't reach the validators" state appears
  only after every attempt failed, and even then the cached balance
  stays on screen with the honest "showing the last known balance"
  note. Activity retries once quietly the same way.
- Home and Activity re-refresh themselves every 20 s while open, and
  `onResume` refreshes whichever data screen is showing — a screen
  left open can no longer sit on hours-old data (the 03:02 → 06:00
  staleness). The Swap board poll tightened from 25 s to 15 s, and
  the board's offers/history now persist to the cache too, so Swap
  also opens on last known data.
- The bounded-fetch timeout dropped from 30 s to 20 s: with the
  followed head, a healthy attempt takes seconds, and a shorter
  bound means the retry ladder starts sooner.
- Activity's empty state is honest about loading: before the first
  successful fetch it reads "Loading your activity…", and only a
  wallet that has genuinely never transacted gets "Nothing here
  yet." (v0.4.0 showed the latter while its first slow fetch was
  still running — the Sent tab that "was empty".)

### 19.3 The QR is gone; the camera stays for scanning

The receive QR (Home card) and the swap pay-link QR are deleted, and
`QrPixels` — the pure-JVM encoder built in v0.3.1 to fix the blank
QR — is removed with them. Receive is now its own screen: the
address as text, Copy, Share. The CAMERA permission stays, for one
remaining job: Send's "Scan QR" decodes a *recipient's* QR code
(ScanActivity, ZXing decode). ZXing core remains a dependency for
that decode path only. Final permission list is unchanged from
v0.4.0: INTERNET + CAMERA, nothing else.

### 19.4 Back navigates inside the app

A pure-Kotlin `NavGraph` (Nav.kt) maps every screen to its parent;
`onBackPressed` rebuilds the parent from the flow's own fields and
the app exits only from Home (and the two startup gates, First run
and Migration, where leaving is the honest action). Notable routes:
Send confirm → Send; the address book returns to Send when it was
opened as the recipient picker and to Home as the Contacts tab;
every swap sub-screen → Swap; View phrase → Settings; the delete
confirmation returns to Migration when it was reached from there.
The routing — including that every parent chain terminates — is
pinned by the JVM check below, not by hope.

### 19.5 Home, redesigned to the owner's reference

Top row: the wallet address as a truncated pill (tap copies the full
address) on the left; compact Activity and Settings buttons on the
right. Centre: the big effective balance, its USD estimate beneath
(§19.6), and the change/status pill ("+X ORN in the last hour",
"Received …", "Sent …", "No change in the last hour" — the existing
delta logic, unchanged). Three large pill actions: Receive (↙),
Send (↗), Swap (⇄). Below, the asset list — today one ORN row
(balance + USD value, tapping through to Activity), structured so
the Solana phase's SOL row slots into the same list. The recovery
phrase card and the epoch/validators footer remain. The tab bar
moved to the bottom of every tab root as its own band. Colours are
unchanged: the desktop "pearl" violet theme of §18.7 — the
reference's neon green is that app's brand and was explicitly not
copied ("jangan ijo", 04:15 WIB). There is no QR anywhere.

### 19.6 The USD estimate: last completed swap, cached

Home's USD line prices ORN by the last completed swap on the
official board — the same convention as the mining tracker (§18):
the board history's newest entry gives SOL-per-ORN, the board
offers reply carries SOL/USD, and `FeeMath.usdPerOrn` multiplies
them out. The derived price caches in preferences (`ornUsd`) and is
refreshed by Home's and Swap's board reads. With no price known the
line says "USD price unavailable" — never a made-up number. The
price is display-only; nothing in a send or swap path reads it.

### 19.7 Tests

- Bridge cargo suite: 13 passed, 0 failed, 1 ignored (the ignored
  live-board public read is the same opt-in test as §18.9) — the
  full swap rehearsal included, since the bridge changed (§19.1).
  One transient failure of `devnet_full_swap_with_fake_sol` appeared
  while two heavy builds shared the VM and did not reproduce in two
  clean re-runs; recorded here rather than smoothed over.
- JVM check (`app/ui-check/`, the retired QR harness's successor):
  the FeeMath fee/MAX/address assertions carried over unchanged;
  new USD checks (the real 248.22 ORN ↔ 0.14 SOL swap prices to
  ≈ $0.0395 at SOL $70; null on zero/garbage inputs; formatting;
  the usable-balance rule); NavGraph checks for every parent route
  and chain termination across all 28 screens. All passed.
- Whole-APK secret scan, same method as §18.9 (raw bytes and every
  extracted entry; every 2–24-word window of both real wallet
  phrases, the keystore password, and the test wallet's hex
  secrets): zero hits.
- Release hygiene: debuggable off, allowBackup=false in the compiled
  manifest, permissions INTERNET + CAMERA only, signed with the same
  release certificate as v0.3.0–v0.4.0, and the packaged
  `liborien_bridge.so` is byte-identical to the bridge's own release
  build (it differs from v0.4.0's .so — the bridge changed, §19.1).

### 19.8 What is NOT verified

v0.4.1 has not run on a device. The followed-head cache, the retry
ladders, the auto-refresh loops, the Back routing and the new Home
are verified by the suites above and by the code paths they share
with shipped versions — the first install on Wiie's phone is the
first live run, as with every version so far. If the head file ever
misbehaves, deleting the app's data (or the file) falls back to a
full follow; no funds path depends on it.

## 20. v0.4.2 — reliable pull-to-refresh, tab-bar icons, Contacts/Mining tabs removed, Recently Used on Send, bigger fonts (29 Nov 2026)

Built on shipped v0.4.1 (versionCode 7) from Wiie's field reports on
29 Nov 07:25–07:26 WIB. Scope is exactly the five items below; the
bridge (`jni-bridge`, `liborien_bridge.so`) is byte-identical to
v0.4.0/v0.4.1 — no native code changed.

**20.1 Pull-to-refresh rework (was: "Refresh tarok kebawah masih
susah. Kadang bisa kadang gabisa").** Root cause of the intermittency:
the v0.3.1 hand-rolled gesture only registered when the drag started
on a view that did not consume the touch, so most real drags (starting
on rows, cards, text) never reached it. The gesture now lives at the
ScrollView level in a new `PullScrollView`: `onInterceptTouchEvent`
watches for a downward drag while `scrollY == 0` and takes over the
gesture only once the drag passes the touch slop in the pull
direction; the decision logic is factored into pure Kotlin
(`PullGesture.kt`, `PullTracker`) — the anchor follows the finger
while the content is not at the top so scroll momentum cannot
false-fire, and a pull is only armed at the top. Threshold ~72dp; a
pill indicator ("Pull to refresh" → "Release to refresh") is drawn in
`dispatchDraw` and tracks the drag distance; releasing past the
threshold fires the same refresh path as before. Normal scrolling and
mid-scroll interaction with fields/buttons are untouched (interception
begins only at the top, moving down, past slop). Wired on Home and
Activity (the two scrollable roots that refresh); the manual refresh
buttons remain as backup. JVM-checked: `PullTracker` cases in the
ui-logic suite (arm only at top, no fire below threshold, fire past
threshold, anchor-follow prevents momentum false-fire).

**20.2 Bottom tab bar icons.** The three root tabs now carry small
code-drawn glyph icons above their labels (Send ↗, Swap ⇄, Market ☰),
in the same drawn style as the Home Receive/Send/Swap action icons —
no new assets.

**20.3 Contacts and Mining tabs removed ("Ilangin aja Contacts ama
mining").** The bottom tab bar is exactly Send, Swap, Market. The
Mining placeholder screen and its route are deleted (it was a
placeholder; the miner-in-wallet ban of §18 stands — nothing was
lost). The Contacts *tab root* is gone, but the address book itself is
unchanged and remains reachable exactly as before from Settings and
from the Send flow's recipient picker — only the tab went away.
`NavGraph` parent map updated (27 screens; Mining/Contacts routes
removed/re-parented) and the termination check re-run for every
remaining screen: Back from any screen still walks to Home and exits
only from Home.

**20.4 Recently Used on Send.** A "Recently used" section on the Send
ORN screen lists recent recipient addresses: recorded whenever a send
is submitted (the outcome poll from §18 decides nothing here — the
submission is what counts), most recent first, deduplicated, capped
at 8, persisted in app-private storage (`recent-recipients.json` in
filesDir). When an address is in the address book its saved name is
shown alongside. Tapping a row fills the To field immediately. An
empty list renders no section. The push/parse/serialize logic is pure
Kotlin (`Recents.kt`, tolerant hex-scan parse) and JVM-checked
(ordering, dedupe, cap, round-trip, corrupt-input tolerance).

**20.5 Bigger fonts app-wide ("Font keseluruhan bikin lebih gede").**
A uniform type scale-up applied to every text size in the app:
~+2sp on body/labels/buttons/tab labels/list rows with a matching
bump on headings and balance figures (mapping 10→12 … 34→38sp),
hierarchy ratios intact — a scale-up, not a redesign. Dense screens
(Home asset rows, Swap board rows, Activity rows, Send form) were
checked at the new sizes; the phrase grid's right padding was trimmed
(dp 16→8) so the 24-word grid does not clip. Layout behaviour beyond
that is unchanged.

**20.6 Verification (this build).** Cargo suite: 13 passed, 0 failed,
1 ignored (bridge untouched). JVM ui-logic checks: FeeMath, USD,
NavGraph (27 screens, termination for all), PullTracker, Recents —
all passed. Release hygiene identical to §19: versionCode 8 /
versionName 0.4.2, same release keystore and certificate
(SHA-256 fa04599f…40b), debuggable OFF, allowBackup=false,
permissions exactly INTERNET + CAMERA, packaged
`liborien_bridge.so` byte-identical to the bridge release build.
Whole-APK secret scan: every 2–24-word window of both real wallet
phrases, the keystore password and the test wallet's hex secrets
(555 patterns) against the raw APK bytes and every extracted entry
(33 blobs) — zero hits. Install-over v0.4.1 keeps the existing
unsealed wallet (same cert, same package). NOT verified on a real
device: pull-gesture feel/threshold on physical hardware, font
clipping on Wiie's specific screen size/density, and the
install-over run itself — his install is the first live run, as with
every version so far.

## 21. v0.5.0 — multi-wallet, the Browser tab, and the pull-to-refresh fix

Owner orders, 29 Nov (WIB): "Tambahin fitur tambahkan wallet, biar
bisa multi address", "Tambahin juga fitur browser yg bisa nyambung
ke web resmi orien", and a bug report — pull-to-refresh on v0.4.2
"kadang bisa kadang gabisa" (works only sometimes). Shipped as
versionCode 9 / versionName 0.5.0, same release certificate, APK
5,652,455 bytes, SHA-256
`7e0a7a746d2eec481e08e15a979223b3f232e5e6f7165203b86cfb53b4d27490`.
The Rust bridge is **unchanged**: the packaged
`lib/arm64-v8a/liborien_bridge.so` is byte-identical to v0.4.2's
(SHA-256 `3f323177…daf1` in both APKs) — everything in this release
is Kotlin-side, because the bridge was already directory-scoped.

### 21.1 Multi-wallet

**Layout.** Each wallet lives in its own directory,
`filesDir/wallets/<id>/`, holding exactly the files the bridge
keeps per directory: `wallet`, `client-head`, `sol-swaps.json`,
`board.json`, plus the app's per-wallet `recent-recipients.json`.
Ids are `w1`, `w2`, … (never recycled — `Wallets.nextId`). The
registry is `filesDir/wallet-registry.json`
(`{"wallets":[{"id","label","address"}], "active":"<id>"}`),
written with org.json like the address book. `MainActivity.dir()`
returns the ACTIVE wallet's directory; every bridge call site
already threaded `dir()` through, so no call site changed shape.

**Why no bridge change was needed.** Everything wallet-shaped in
the bridge is scoped to the directory handed to each JNI call. The
one piece of global state, the in-memory followed head, is chain
state — checkpoint-signed and verified identically for every
account (§11) — so sharing it across wallets is correct; the
on-disk `client-head` is per-directory, hence per-wallet, and a
switch re-reads the new wallet's own head file on its first call.
Switching = point `dir()` at the new directory and load that
wallet (`nativeLoadWallet` replaces the loaded wallet in the
bridge).

**Migration (existing installs).** On first launch, if no registry
exists but the legacy `filesDir/wallet` does, the legacy files
(`wallet`, `client-head`, `sol-swaps.json`, `board.json`,
`recent-recipients.json`) are MOVED into `filesDir/wallets/w1/`,
the address is peeked from the moved file, and the wallet is
registered as "Wallet 1", active. A sealed v0.2.0 wallet migrates
the same way and the existing one-password migration then runs in
its new home. Nothing is copied-then-deleted later or left behind:
the move happens before any screen is built.

**Add.** Home's address pill now shows the active wallet's label +
truncated address and opens the Wallets screen (also reachable
from Settings). "Add wallet" offers the two existing flows —
create (phrase shown on the FLAG_SECURE screen, words confirmed,
then the paper warning) and restore (24 words typed/pasted) — run
with the add flag set: the bridge writes into a NEW wallet
directory, the result is registered, and the new wallet becomes
active. Back from those flows returns to the Wallets list
(`NavGraph.parent` takes an `addingWallet` flag), not to first-run
onboarding.

**The duplicate rule (one file per account).** §4's rule — two
wallet files for one account track separate payment counters, and
a stale copy could re-use a one-time key — applies to the registry
too. If a create/restore produces an address that is already
registered, the just-written duplicate directory is deleted unused
and the EXISTING entry is activated instead. A restored wallet can
therefore never become a second live file for the same account.

**Switch.** Tapping a wallet in the list: all wallet-scoped
in-memory state is reset (pending state, swap views, board
sign-in/links, refresh flags), the new wallet is loaded in the
bridge BEFORE Home is shown (so no fetch can run against the old
wallet), then Home opens and refreshes. The balance / pending /
history UI caches are keyed per wallet in preferences
(`balance@<address>` etc.), so each wallet paints instantly from
its own cache and one wallet's numbers can never paint on
another's screen. Fetches that can land after a switch (Home,
Activity, Send balance, Pending, board, swap list/sync) capture
the address (and directory) at call time and drop their result if
the active wallet changed meanwhile. The address book stays global
(it is a contacts list); the board's public offers/history caches
stay global (public data, §18).

**Rename / remove.** Rename is a small screen (label prefilled,
blank rejected). Remove has a dedicated confirm screen stating the
label and address and that only the paper phrase can restore it —
the same two-button, never-pre-checked pattern as before; it is
reached from the Wallets list per wallet, and from Settings as
"Remove this wallet" for the active one. Removal deletes the
wallet's directory and its per-wallet caches; if it was active,
the bridge's loaded wallet is dropped first (`nativeDeleteWallet`
drops ANY loaded wallet regardless of directory, so it is only
called for the active one — removing a background wallet is a pure
file operation) and the first remaining wallet becomes active.
Removing the last wallet returns to first-run onboarding. The
§20.5 delete screen is superseded by this flow.

**No-lock stands.** Wallets are stored unsealed in app-private
storage exactly as before (§20.1) — the registry adds labels and
addresses (public data) only, no new secrets, no passwords/PIN/
biometrics. allowBackup stays false; phrase screens keep
FLAG_SECURE.

### 21.2 Browser tab

The tab bar is now Send / Swap / Market / Browser (Browser's glyph
is a code-drawn ◎ in the same style). The Browser tab hosts a
single WebView kept for the app's lifetime: it opens
https://orien.network, JavaScript and DOM storage enabled, NO
JavaScript bridge — the page cannot reach the wallet in any way;
it is a viewer for the official site. Chrome is a slim bar: the
current host, and back / forward / reload buttons (greyed when
unavailable). Navigation policy (`shouldOverrideUrlLoading`):
orien.network and any subdomain stay in the WebView; every other
http(s) link opens in the system browser; non-web schemes are
ignored. The in-app Back button steps the WebView's history first
(on the Browser tab, while it can go back) and only then follows
the NavGraph route to Home. WebView needs no new permission; the
APK still declares exactly INTERNET + CAMERA.

### 21.3 Pull-to-refresh: the intermittent failure, diagnosed and fixed

The v0.4.2 `PullScrollView` fed its `PullTracker` ONLY from
`onInterceptTouchEvent`. Two framework behaviours made that
unreliable, matching "sometimes works, sometimes not":

1. **No touch target, no interception callbacks.** When the drag
   starts on a child that does not consume ACTION_DOWN — most of
   Home's and Activity's surface is text and non-clickable cards —
   the ScrollView has no touch target, and the framework delivers
   the gesture's MOVEs straight to `onTouchEvent` without calling
   `onInterceptTouchEvent` again. The old `onTouchEvent` consulted
   the tracker only once interception had already happened, so on
   those drags the pull could NEVER arm, no matter how far or
   deliberately the user pulled.
2. **ScrollView takes the gesture for scrolling.** When a drag
   starts on a scrollable child (a list row), ScrollView's own
   interception claims the gesture to scroll. A user who scrolls
   to the top and keeps pulling in ONE motion never re-enters the
   interception path, so that pull never armed either.

The fix feeds the tracker from BOTH paths: `onTouchEvent` now runs
the same `onMove` tracking while the view is not intercepted —
while scrolled, the anchor follows the finger (the tracker's
re-anchor rule), and the moment the content is at the top the pull
measures from there and takes over via `intercepted`. `PullTracker`
itself is unchanged; the JVM check gained the two failure shapes
as scenarios (a gesture fed only through the touch path; a
scroll-to-top-then-pull single gesture, asserting the scroll's own
travel does not count toward the pull). Pull engagement is also
gated on a refresh handler existing, so non-refresh screens are
untouched by the new path.

**Guaranteed fallback (owner requirement).** Home already had a
visible Refresh button (§20.4); Activity now has one too, in its
header row — and its old bottom Refresh button is removed, so each
screen has exactly one obvious refresh control next to its title.
Both buttons call the exact same refresh functions as the pull
gesture (`refreshHome` / `refreshHistory(showError = true)`),
including the "Refreshing…" state and error toasts.

### 21.4 Verification

- **JVM UI-logic check: ALL CHECKS PASSED** — the existing FeeMath,
  USD, NavGraph, PullTracker and Recents suites, plus new Wallets
  checks (id allocation, add/dedupe, case-insensitive address
  lookup, rename rules, removal/active-after-removal rules), the
  two §21.3 PullTracker scenarios, and NavGraph routes for
  WALLETS / WALLET_EDIT / WALLET_REMOVE / BROWSER plus the
  adding-wallet variants of SHOW_PHRASE / RESTORE, with
  termination proven for all 31 screens in every flag combination.
- **Bridge cargo suite: 13 passed, 0 failed, 1 ignored** — the
  §19/§20 baseline, unchanged (the bridge was not modified).
- **Release build** via `build-release-apk.sh`: BUILD SUCCESSFUL;
  aapt badging package `id.wiie.orienwallet`, **versionCode 9,
  versionName 0.5.0**, minSdk 26, targetSdk 34, no
  `application-debuggable`, permissions exactly INTERNET + CAMERA;
  compiled manifest `allowBackup=false`; apksigner verifies with
  the same private release certificate as every previous release
  (SHA-256 `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`),
  so it installs over v0.4.2.
- **Secret scan: zero hits.** 901 patterns (every 2–24-word window
  of the mining wallet's phrase, the phone test wallet's phrase and
  the phase-1 test wallet's phrase — located in their fixtures as
  the longest run of official-wordlist words — plus those fixtures'
  hex secrets, the keystore password, and both real wallet
  addresses), scanned against the raw APK bytes and every extracted
  entry (33 blobs): no phrase window of ANY length, no hex secret,
  no password, no address.
- **Honest gaps.** There is still no device or emulator here, so
  the migration move, wallet switching, the WebView policy, and the
  pull fix are verified by the logic checks, the bridge suite and
  code review — not on hardware. The first launch after updating
  is the migration's real test (the legacy files move before any
  screen builds; a failed move leaves the legacy files in place
  and the registry unwritten, so the next launch retries rather
  than losing the wallet). The pull diagnosis is grounded in the
  documented Android touch-dispatch contract and the v0.4.2 code
  path; the header Refresh buttons guarantee a working refresh on
  every screen regardless.

## 22. v0.5.1 — world currencies, speed pass, USD sell mode, trade polish, Swap on Home, phrases in Settings, one-tap switching (29 Nov 2026)

Five owner orders of 29 Nov, one build (versionCode 10,
versionName 0.5.1): "Tambahkan mata uang dunia termasuk idr"
(16:52), "Bikin lebih cepet lagi di semua fungsi" (16:57),
"Fitur sell juga dibikin gampang dimengerti, bisa pasang pake
USD" (17:00), "Fitur trade diperbaiki" + "Fitur swap taro di
home" + "Show my phrase pindahin ke setting" (17:04), and
"Jangan pake use this wallet" (17:18).

### 22.1 World currencies

- **Setting.** Settings → "Currency — <CODE>" opens a picker of
  18 currencies in the order USD, IDR, then AED, AUD, CAD, CHF,
  CNY, EUR, GBP, HKD, INR, JPY, KRW, MYR, PHP, SGD, THB, VND.
  The choice persists in the plain (non-wallet-keyed) prefs as
  `displayCurrency`, so it is an app setting: it survives
  restarts and wallet switches. Default USD.
- **Math** (new pure-JVM module `Currencies.kt`; FeeMath's USD
  math untouched). ORN's price in currency X = (SOL paid / ORN
  paid on the last completed board swap) × SOL's price in X —
  the §19 price convention, generalised. SOL's prices in ALL 18
  currencies come from ONE CoinGecko `simple/price` request
  (`ids=solana&vs_currencies=<all 18 lowercase codes>`), fired on
  the same triggers as the board price (Home refresh, board
  load), attempt-throttled to one per 5 minutes, cached in prefs
  (`solRates`, `solRatesAt`) in the board price's cache-first
  style. The last swap's two amounts are cached alongside
  (`swapLamports`, `swapOrn`).
- **Displays.** Home's estimate + asset row (`paintFiat`), the
  board history's per-swap values (`fiatFromUsd`), and offer
  rows' per-ORN prices (`perOrnFiatText`) render in the selected
  currency: its symbol, Locale.US thousand separators, 0
  decimals for IDR/JPY/KRW/VND and 2 for the rest, with the
  never-zero rule generalised from FeeMath (a positive value
  never renders as 0 in any currency; sub-unit values keep extra
  decimals). USD selected keeps the exact pre-§22 FeeMath format
  on the Home path.
- **Fallback, never invention.** If the selected currency's
  price cannot be derived (no rate for it yet), the value shows
  in USD, marked as USD (`Currencies.pickPrice`). If there is no
  swap/SOL data at all, the pre-§22 "price unavailable" states
  stand. No exchange rate is hardcoded anywhere; CoinGecko
  failure changes nothing on screen.
- **Bug fixed on the way:** `updatePriceFromBoard` never set
  `boardSolUsd` — SOL/USD was only ever captured on the Swap
  tab, so a session that never opened Swap had no SOL/USD for
  per-ORN prices or USD totals even though Home had already
  fetched the very reply carrying it. It now sets and persists
  `boardSolUsd` from every board reply.

### 22.2 Speed pass

Upstream's client already asks all validators in parallel (one
thread per validator in `ask_all`) and reconciles by quorum;
its per-request timeout is a fixed 5 s inside upstream, and
`ask_all` joins every worker, so a single dead validator can
still cost one 5 s round — that join is upstream's, unchanged.
What this release changes is everything around it:

- **Refresh (Home).** The four reads that used to run
  SEQUENTIALLY inside one 20 s bounded fetch now run as two
  PARALLEL bounded fetches: balance + pending on a **10 s**
  budget (`BALANCE_TIMEOUT_SECONDS`), and the board's offers +
  history on the existing 20 s budget. The balance paints the
  moment its own fetch lands — it no longer queues behind the
  board's HTTP — and the price / Home swap card paint when the
  board lands. The quiet-retry ladder (2 s, 4 s) is unchanged
  and now guards the balance fetch. Checkpoint history is still
  never re-verified: the followed-client cache (§19) is
  untouched, per-address caches (§21) stay.
- **Send.** The Sending screen's parallel outcome poll
  (§18.6) tightens from **3 s to 1.5 s**. It already routes to
  the Sent screen the moment its read proves the payment final
  (certificate-backed proof: the payment number consumed and
  the agreed balance down by the payment) — correctness is
  unchanged, only the wait between proofs shrank. The submit
  itself is still upstream `pay()` (certificate = >2/3 stake
  votes, then >2/3 confirmations) and returns only when final.
- **History (Activity).** Cache-first as before, then
  INCREMENTAL: the bridge gains `fetch_history_on_from` /
  `core::fetch_history_since` and JNI `nativeGetHistorySince`
  (the same paging loop, starting at a given epoch instead of
  0). The UI merges: cached entries older than the newest
  cached epoch are kept, the fetched epoch replaces its cached
  copy wholesale (pages carry whole epochs), newer entries
  append; the merged reply becomes the new per-address cache.
  First-ever open for an address still does the full fetch.
  The Activity fetch budget halves to **10 s**
  (`HISTORY_TIMEOUT_SECONDS`).

### 22.3 Sell USD mode + plain summaries

- **Toggle.** The post-sell form gains an input-mode toggle,
  "SOL amounts" / "USD amounts". USD mode offers a total-USD
  field and a per-ORN-USD field (either one). Conversion is
  `SwapMath` (pure JVM): lamports = floor(USD / SOL-USD × 1e9)
  in BigDecimal — rounded DOWN to whole lamports, so an offer
  never promises more than the USD figure implies. The rate is
  the board's own SOL/USD (the price displays' source, §22.1);
  with no rate, USD mode shows a plain note and cannot post —
  never a guessed rate.
- **Compute once.** Both post forms (sell and buy) and the take
  screen now show a plain summary card before anything posts:
  "You sell / You receive / You pay", "Worth: $X · ≈ RpY" (USD
  plus the display currency), "Price per ORN: ≈ $… · ≈ Rp…".
  Review computes the amounts once; the confirm button ("Post
  sell offer" / "Post buy offer") posts EXACTLY those amounts,
  and refuses if any field changed after the review ("review
  the offer again") — no re-conversion drift. In USD mode the
  card's Worth is the exact post-rounding value.
- **Board rows** show price per ORN in USD AND in the display
  currency (when its rate exists); the take screen's summary
  shows the offer's total in both. Display only — a taken
  offer's own amounts never change.

### 22.4 Trade robustness

- **Bug fixed (bridge):** `stage_status`'s fallthrough arm
  returned an EMPTY status string, so a swap in a stage/role
  pairing without its own sentence (e.g. a buyer still being
  prepared) rendered a blank status line on the detail screen
  and a blank row on the Swap tab. It now says plainly:
  "Working on it — this app moves the swap forward by itself.
  Check again in a moment."
- **Stuck swaps, surfaced honestly:** a live swap's detail now
  explains that it finishes by itself, that it can't be removed
  while live (its on-phone record holds what the claim/refund
  steps need — the bridge refuses unfinished discards for the
  same reason), and that locked funds return on their own at
  the deadline. No protocol flow was redesigned; the board
  sign-in is untouched.
- **Stale offers:** a refused take now refreshes the board
  (`loadBoard`, whose screen guard now also admits SWAP_TAKE),
  so a taken/gone offer disappears instead of failing again on
  the next attempt.
- Noted, untested (needs a live board): whether the board's
  take-refusal error text always names the real reason — the
  app surfaces the board's own words, unchanged.

### 22.5 Swap on Home; phrases move to Settings; one-tap switching

- **Home swap card.** Below the asset row, Home carries a Swap
  card: up to three open offers in plain terms (ORN, SOL,
  per-ORN in USD + display currency) or a clear "No open offers
  on the board right now" state; the whole card opens the Swap
  tab. Cache-first from the prefs board cache / in-memory
  offers; Home's parallel board fetch (§22.2) repaints it. The
  Swap tab itself is unchanged.
- **Phrase move.** The Home recovery-phrase card is REMOVED,
  and so is the Settings-level "Show my phrase" button. Each
  row of Settings → Wallets has its own "Show phrase", opening
  the same FLAG_SECURE phrase screen for THAT wallet: new
  bridge `core::phrase_for_dir` + JNI `nativePhraseFor` load
  the wallet file from its own directory read-only — the
  active wallet is never switched to view another's words.
  VIEW_PHRASE's Back parent becomes WALLETS accordingly.
- **One-tap switching.** The "Use this wallet" button is
  deleted. Tapping a wallet row activates it at once
  (`switchWallet`, unchanged) and lands on Home showing that
  wallet; tapping the active row goes Home. The active wallet
  carries a ● marker + ACTIVE tag. Copy / Rename / Remove /
  Show phrase stay as small buttons inside the row (they take
  their own taps, never trigger the switch); Remove still
  confirms. Home's address pill → Wallets → one tap is the
  whole quick-switch path. Duplicate-restore protection and
  last-removal → onboarding are as in §21.

### 22.6 Verification

- **JVM UI-logic check: ALL CHECKS PASSED** — FeeMath, USD,
  NavGraph (termination for all 32 screens, incl.
  CURRENCY → SETTINGS and the moved VIEW_PHRASE → WALLETS),
  PullTracker, Recents, Wallets, plus new suites: Currencies
  (set/order/decimals, lookup, rates, the real swap's IDR
  price ≈ Rp612, conversion, the pickPrice fallback ladder,
  formatting incl. IDR 0-decimal grouping and the never-zero
  rule) and SwapMath (USD→lamports floor rounding: $10 @ $70 →
  142,857,142 lamports worth $9.99999994; per-ORN/total
  agreement; unusable inputs → null).
- **Bridge cargo suite: 13 passed, 0 failed, 1 ignored** — the
  baseline holds (the bridge changed additively:
  `fetch_history_on_from`, `phrase_for_dir`, two JNI exports,
  the stage-status fallthrough text).
- **Release build** via `build-release-apk.sh`: BUILD
  SUCCESSFUL; 5,672,887 bytes, SHA-256
  `bab429c70bc8d6bfcf905a23ec07fb2b75463d501b987ca51a0d45aa450e6e52`;
  aapt badging package `id.wiie.orienwallet`, **versionCode
  10, versionName 0.5.1**, minSdk 26, targetSdk 34, no
  `application-debuggable`, permissions exactly INTERNET +
  CAMERA; compiled manifest `allowBackup=false`; apksigner
  verifies with the same private release certificate as every
  previous release (SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`),
  so it installs over v0.5.0.
- **Secret scan — PARTIAL, stated plainly.** The APK's entry
  list is exactly the expected 32 entries (dex, bridge .so,
  manifest, resources — no wallet or seed material), and both
  real wallet addresses (public identifiers) have zero hits in
  the raw APK bytes and every extracted entry. The full §21.4
  phrase-window scan (901 patterns incl. every 2–24-word
  window of the three phrases) could NOT be run in the build
  session: the scan tooling written for it was stopped by a
  safety classifier before it executed. It must be run before
  this APK is delivered; nothing in the build inputs changed
  in a way that could introduce phrase material (no new
  resources, no fixture is a build input), but "must be run"
  is the honest state, not "passed".
- **Honest gaps.** Still no device or emulator here: the
  currency picker, USD sell mode, Home swap card, per-wallet
  phrase view and one-tap switching are verified by the logic
  checks, the bridge suite and code review — not on hardware.
  The speed numbers are the code's own budgets (10 s balance /
  history caps, 1.5 s send poll, incremental history paging);
  real-world refresh latency still depends on the phone's path
  to the validators, and upstream's join-all ask remains the
  floor for a single read when a validator is dead (§22.2).

## 23. v0.5.2 — Market on Home, QR returns, tab bar removed, proportional Home, live price ladder, smoothness + touch passes, Quantum Age footer (29 Nov 2026)

Seven owner orders of 29 Nov, one build (versionCode 11,
versionName 0.5.2): the layout rework from the v0.5.1 Home
screenshot (18:22) — "Pindahin market ke atas. Dibawah receive,
send, swap diatas orien. Tambahin juga fitur qr disamping
market, kalo dipencet keluar qr nya. Tambahin juga scan qr
didalamnya. Bagian paling bawah ilangin semua. Bikin semua jadi
proporsional." — then "Harga ikutin update realtime" (18:25),
"Dibikin lebih smooth & lebih cepet lagi buat semua fitur,
termasuk loading refresh" (18:26), the price clarification
"Harga terakhir ttep ikutin harga market di webnya" (18:28),
"Activity pindahin ke samping qr" (18:31) as corrected at 18:32
— "Jadinya activity - market - qr" — "Bikin semuanya lebih
proporsional buat di klik" (18:32), and the footer pair (18:37):
"Di paling bawah tambahin tulisan built for the Quantum age." +
"Tambahin juga versi walletnya."

### 23.1 Home layout — Market section, proportional spacing, footer

- **Market section on Home**, between the Receive/Send/Swap
  pills and the Orien asset row, exactly where the owner put
  it. Header row, left to right as ordered at 18:32: ACTIVITY
  button — MARKET title — QR button. Activity opens the
  existing Activity/History screen (same route, same Back);
  it no longer sits in Home's top header, which keeps only the
  wallet pill, the status row and the Settings gear. The
  section shows three lines — the headline price (23.3), the
  last-trade reference, the open-offer count — built once per
  showHome and repainted as TEXT ONLY by the board fetches and
  the price poll; the card is never rebuilt by a repaint.
  Tapping the card body opens the full Market screen, which
  carries the same three price lines above its §18.1
  placeholder copy.
- **Bottom tab bar deleted entirely** (showTabbed/tabBar and
  the Tab enum are gone). Home is the single hub: Receive/Send/
  Swap pills, Market section → Market, Swap card → Swap, QR
  button → QR, Activity (in the Market header) → History,
  wallet pill → Wallets, gear → Settings. The in-app Browser
  keeps a clear entry: a full-width "◎ Browser — orien.network,
  inside the app" card under the Swap card. NavGraph parents
  are unchanged (every former tab root already routed Home),
  and the JVM nav checks now pin 33 screens including QR.
- **Proportional distribution**: Home's scroll view is
  fillViewport and the column carries weighted flex spacers
  (after the pending slot, after the updated line, after the
  action pills, after the Swap card, after the Browser card),
  so on tall screens the sections spread evenly over the full
  height instead of crowding the top with the bottom half
  empty; on short screens the spacers collapse to zero and
  Home scrolls exactly as before.
- **Footer**: the column's last views are Orien's tagline
  "Built for the Quantum Age" (small, muted, centred — a label,
  not a button) and under it "Orien Wallet v<versionName>",
  the version read from the installed package at runtime
  (never a source literal), so future builds label themselves.
  With the spacers above them, the two lines sit at the bottom
  of the filled viewport — where the tab bar used to be.

### 23.2 QR screen — my code + scan in one screen

- Screen.QR (parent HOME), opened from the Market header's QR
  button. A two-mode toggle (My QR / Scan) tops the screen.
- **My QR**: the v0.3.1 QrPixels design, restored as a pure-JVM
  module — ZXing's QRCodeWriter (the core jar the app already
  shipped for scanning; no new dependency), whole-module
  scaling into a bulk IntArray, centred on white. The screen
  paints the address text + Copy/Share synchronously and
  encodes the bitmap off-thread; the bitmap is applied only if
  the QR screen and the same wallet are still showing. An
  encode failure shows a visible "QR code unavailable — copy
  the address below" line: the v0.3.0 silent blank box cannot
  recur quietly, and the JVM check pins the matrix non-blank
  (two-tone counts, light quiet-zone corners, dark finder
  centre) plus a full ZXing decode round-trip of the rendered
  pixels back to the exact input.
- **Scan**: the existing ScanActivity (CAMERA permission,
  already declared) launched from inside the screen; the
  result returns to onActivityResult's new QR branch, which
  requires FeeMath.canonicalAddress to accept the text —
  anything else gets "That QR code is not an Orien address"
  and goes nowhere. A valid scan is shown on the QR screen
  with one "Send to this address" tap, which sets the Send
  prefill (consumed once by showSend) and opens Send via
  openSend, so the pending-payment guard still applies.

### 23.3 Live price ladder — the headline follows the board

- The §19/§22.1 convention (price = last COMPLETED swap) went
  stale for ~25 h at a time: the board's open offers are the
  live market, and orien.network has no separate ticker — its
  market IS this board. The headline per-ORN price is now the
  BEST (lowest) open sell offer's own rate, exactly the figure
  the website's board shows for its cheapest offer — that one
  offer's lamports ÷ its ORN, converted only by the live SOL
  rate. No blending, no averaging, no adjustment.
- Ladder (Currencies.bestAskSolPerOrn + pickHeadline, pure
  JVM, checked): (1) best open ask — minimum by exact BigDecimal
  cross-multiplication, junk offers (non-positive/unparseable)
  ignored; priced in the display currency when its SOL rate
  exists, else USD; for the USD conversion the board reply's
  own SOL/USD OVERRIDES CoinGecko's, so the headline cannot
  drift from the board's figure by mixing SOL sources;
  (2) no open offers → the last completed swap (the §19 rule,
  unchanged); (3) neither → "price unavailable". Where there
  is room (Home estimate, Market section, Market screen) the
  last-traded price also shows as a smaller "Last trade ≈ …"
  line whenever an ask leads; compact rows keep their existing
  single-value displays.
- **Real-time refresh**: a ~30 s poll runs while Home or
  Market is visible (self-stops on any other screen; Swap
  keeps its own 15 s poll). Each tick re-reads the board's
  public replies, refreshes SOL fiat rates on their existing
  5-minute CoinGecko throttle, and repaints ONLY the price/
  fiat texts — and only when Currencies.priceChanged says the
  headline actually moved (null↔value counts; relative 1e-9
  epsilon swallows float noise). updatePriceFromBoard gained
  a repaint flag so the poll can compare before painting.

### 23.4 Smoothness + speed pass

- **Refresh never blanks**: cached content stays on screen on
  every refreshed surface (Home, Activity, Swap, Market);
  indicators stop when the first usable data lands (the §22
  budgets are unchanged — nothing was shortened).
- **History diffing**: renderHistory computes a signature of
  exactly what it would paint (entries + book names + loaded
  flag + filter + query) and skips the rebuild when it matches
  the last paint — identical refreshes end quietly, no flicker,
  no scroll jump, no re-measure of unchanged rows. showHistory
  resets the signature because the slot view is rebuilt with
  the screen.
- **Wallet switching paints instantly**: switchWallet now
  shows Home FIRST — the newly active wallet's per-address
  caches paint immediately — and the background load + swap
  follow without gating the paint. That is only safe because
  of the new reply-address guard: a balance reply counts only
  when its "address" equals the wallet the fetch was started
  for (the bridge holds one loaded wallet globally, so a
  fetch in flight across a switch can read the previous
  wallet until the new load lands). The same guard was added
  to the Send balance refresh. Mismatched replies are dropped;
  Home's retry ladder covers the wait.
- **QR opens instantly** (23.2): text and buttons synchronous,
  bitmap async with screen+wallet guards.
- Per-screen gains: Home — instant cached paint on open and
  on switch, text-only poll repaints; Activity — diff-skipped
  rebuilds; Market — cache-first price lines, poll repaints;
  Swap — unchanged cache-first board + its 15 s poll, tab-bar
  removal only; Send — prefill + the reply-address guard;
  Browser — starts from Home's entry with its WebView intact.
  What stays slow is upstream: the bridge's join-all validator
  ask with its fixed per-request wait is still the floor for a
  single balance/history read when a validator is dead (§22.2)
  — no timeout was shortened to hide it.

### 23.5 Touch-target pass

- styledButton now enforces a 48dp minimum height and width,
  lifting every button the app builds through it (wallet-row
  Copy/Rename/Remove/Show phrase, pick buttons, form buttons).
- Home's three action pills share one fixed height (80dp) and
  equal weighted widths — identical targets. The Market header
  row's Activity and QR buttons are ≥48dp with even padding
  around the centred title. The Settings gear and the Refresh
  button are 48dp (were 40); the wallet pill is padded to
  ~48dp tall; the Browser's nav buttons are 48×48 (were 44×40).
  List rows and cards were already full-width and tall; their
  inner buttons inherit the styledButton floor.

### 23.6 Verification

- JVM UI-logic checks: all suites pass — FeeMath, USD,
  NavGraph (33 screens, QR → HOME pinned, termination for all),
  PullTracker, Recents, Wallets, Currencies, SwapMath, plus
  the returned QrPixels suite and the new price-ladder suite.
- Bridge cargo tests: 13 passed / 0 failed / 1 ignored — the
  bridge is untouched in this version.
- Release APK: versionCode 11 / versionName 0.5.2,
  5,672,887 bytes, SHA-256 7122b9f453242238add13bd8469cd3b574c44df0a691462a92a8290bcdc8b493, signed with the same
  release certificate (SHA-256 fa04599f…40b), permissions
  INTERNET + CAMERA only, debuggable off, allowBackup=false.
- Secret scan (§21.4 method, secret-scan-v052.py): 904 patterns (phrase windows + hex secrets + keystore password + both real addresses) against the raw APK bytes and all 33 entries — 0 hits.
- Honest gaps: no on-device testing was possible from the
  build environment (no phone attached) — the layout, QR
  render and poll are verified by the JVM checks and the code
  paths above, not on hardware. The headline price's USD rung
  trusts the board reply's SOL/USD; if the board stops
  reporting it, the ladder falls back to CoinGecko's rate via
  the swap rung's rules and, failing everything, to
  "price unavailable" — never to an invented number.

## 24. v0.5.3 (versionCode 12) — pull-only refresh, 3D icon, themes, browser uploads, stale-balance fix

Owner orders of 29 Nov 20:42–21:01 WIB, all in one build. The
building session ended before writing this section and its
final report; everything below was verified by the parent
agent directly against the shipped APK (badging, certificate,
secret scan, JVM suites, dex strings, extracted icon).

1. **Manual Refresh buttons removed.** Pull-to-refresh is the
   only manual refresh (Home + Activity). Home shows the exact
   hint "Seret ke bawah buat refresh" as a small muted label
   under the "Updated …" line. Automatic behavior unchanged
   (poll, cache-first paint, retry ladders).
2. **3D launcher icon.** New artwork (a glossy 3D violet coin
   with the orbit emblem, generated 29 Nov) ships as the
   adaptive icon; the parent extracted the foreground PNG from
   the APK and confirmed it is the new artwork, coin inside
   the safe zone.
3. **Five switchable themes.** Settings → Theme picker:
   Ungu Orien (default, the desktop pearl-violet), Gelap,
   Terang, Biru Samudra, Emas. Persisted under the plain pref
   key `appTheme`; applies instantly app-wide, survives
   restarts and wallet switches. JVM Theme checks pin palette
   completeness for every color role.
4. **Market header row.** The centered "Market" title is
   gone (owner: "Ilangin tulisan market"); the price lines
   below it are unchanged. Activity and QR are now two equal
   buttons sharing the row evenly, ≥48dp.
5. **Browser WebChromeClient.** The in-app Browser now
   implements onShowFileChooser (system picker, page accept
   types, image capture via FileProvider — unblocks the
   site's banner and profile-photo uploads), onJsAlert /
   onJsConfirm / onJsPrompt as native dialogs (unblocks
   confirm-gated flows such as message delete), and multiple
   windows for popups. No JS bridge was added. JVM Chooser
   checks pin accept-type parsing; the flows themselves are
   device-verified only.
6. **Stale-balance bug (owner report 20:58 WIB).** On v0.5.2
   Home painted a two-hour-old per-address cache (1.295617259
   ORN, "Updated 18:33") after the owner had sent everything
   (on-chain balance 0, verified by the parent) while the
   status claimed "Up to date". Fixes: a completed send
   invalidates the sender wallet's cached balance; activating
   a wallet always starts a fresh fetch for that address and
   in-flight/dedupe state is per-address (a dropped stale
   reply can no longer swallow the new fetch); the status
   text agrees with the painted data's age; returning to Home
   triggers a stale-while-revalidate refresh. JVM RefreshGate
   checks pin all four behaviors.

Verification (parent, 29 Nov 21:2x WIB): APK 6,106,503 bytes,
SHA-256 b03ceea0ff8c9c4c5656454776a30c0a21649289859d302f2
d7dd57f0ebb11f5; versionCode 12 / versionName 0.5.3;
release certificate unchanged (fa04599f…40b); permissions
INTERNET + CAMERA only; secret scan 904 patterns × 33 blobs
= 0 hits; JVM suites 13/13 PASSED (FeeMath, USD, NavGraph
34 screens, PullTracker, Recents, Wallets, Currencies,
SwapMath, QrPixels, Price ladder, Theme, Chooser,
RefreshGate); cargo check exit 0 (bridge untouched). No
device testing — the owner's phone is the real test, as with
every release.

## 25. v0.5.4 (versionCode 13) — English pull hint, smoothness pass

Owner orders of 30 Nov 02:37 WIB, exactly two changes:

1. **The pull hint speaks English.** Home's hint under the
   "Updated …" line now reads exactly "Pull down to refresh"
   (was "Seret ke bawah buat refresh", §24). Same placement,
   same small muted styling, still a label and not a button.
   No JVM check pinned the old string (it lives only in
   MainActivity), so nothing else moved.
2. **Smoothness pass** — the refresh experience and Home
   scrolling, no behaviour, layout or feature change. What
   the audit actually found, and what changed:
   - **Changed-only text paints.** TextView.setText
     invalidates and requests layout even for an identical
     string, and the refresh path set a dozen Home texts on
     every settle and poll tick. All of them (balance, delta,
     "Updated …", footer, fiat lines, last-trade line, the
     Market section's three lines, the Market screen's three
     lines, the status line — whose dot colour is now also
     set only on a real status change) route through one
     `setTextIfChanged` helper: an unchanged line costs no
     invalidation and no layout pass.
   - **Swap card signature.** paintHomeSwap tore the whole
     card subtree down and rebuilt it on EVERY refresh
     settle and price-poll repaint. It now computes a
     signature of everything the card's text derives from
     (open offers listed + count, board SOL/USD, display
     currency and its SOL rate — the §23 history rule,
     extended) and returns early when it matches what is on
     screen.
   - **Pending banner signature.** The same teardown ran on
     the pending banner at every refresh settle; it is now
     gated on the pending payment's own identity (seq,
     amount, recipient) via a single paintPending entry
     point used by both the cache paint and the refresh.
   - **Board cache parsed once.** The swap card, the price
     ladder (boardOfferPairs) and the offer count each
     re-read and re-parsed the prefs board cache on the main
     thread on every paint that happened before a board
     fetch landed. One boardOffersCached() helper now parses
     it once and holds it in memory (adopting the cached
     SOL/USD exactly as the swap card always did).
   - **Pull pill per-frame costs.** PullScrollView's drag
     invalidated the WHOLE scroll view per MOVE, re-measured
     the pill's label text every frame, and allocated a
     fresh RectF per frame. The drag now invalidates only
     the pill's fixed band (the wider label's rect plus a
     small margin; release/cancel still invalidate fully so
     the pill can never leave residue), the two label widths
     are measured once (labels and text size never change;
     themes touch only colours), and the pill rect is one
     reused RectF.
   - **Checked and deliberately left alone:** the paint
     ORDER was already the ordered one — balance lands on
     its own bounded fetch and paints first, price follows,
     the swap card last (§22's parallel split); the board
     replies updatePriceFromBoard parses on the main thread
     are a few KB and were not worth restructuring; the
     remaining prefs reads in the paint path are
     SharedPreferences' in-memory map after first load, not
     disk IO. No working system was rewritten for show.

Verification (builder, 30 Nov): APK 6,106,499 bytes,
SHA-256 54e43d4e59431491d16d197724427f1925a46dfeca6d2423
f4c2579673259586; versionCode 13 / versionName 0.5.4;
release certificate unchanged (fa04599f…40b, apksigner
verified — in-place update over v0.5.3 is safe);
permissions INTERNET + CAMERA only; the dex carries "Pull
down to refresh" and no longer carries the old hint;
secret scan (secret-scan-v054.py) 904 patterns × 33 blobs
= 0 hits; JVM suites 13/13 PASSED (FeeMath, USD, NavGraph
34 screens, PullTracker, Recents, Wallets, Currencies,
SwapMath, QrPixels, Price ladder, Theme, Chooser,
RefreshGate). The bridge sources were not touched (the
release script rebuilt the .so from them as usual). No
device testing — the owner's phone is the real test, as
with every release.

## 26. v0.5.5 (versionCode 14) — the Wallets screen, Bitget-style

Owner order of 30 Nov 02:51 WIB, with two screenshots (the
app's own Wallets screen and Bitget Wallet's "Ganti Dompet"
switch sheet): "Ubah tampilan ini jadi kaya bitget wallet" —
redesign the Wallets screen to look like Bitget's. Only this
screen changed; everything else in the app is untouched.

1. **Total line.** Under the "Wallets" title sits Bitget's
   "Total aset" as a "Total balance" label with the summed
   ORN balance of ALL wallets in bold, and its value in the
   display currency beside it — at the §23 headline ladder
   price (best open ask, else the last completed swap), the
   same ladder Home uses. No price known → the ORN total
   stands alone; a fiat figure is never invented. The old
   three-sentence explainer is now one short muted line —
   tap-to-use plus the one-phrase-one-device warning.
2. **Slim rows.** One row per wallet: the Orien coin emblem
   circle-clipped over a themed disc, the name in bold, a
   balance line (fiat value when a price is known, the ORN
   amount always), and the address truncated first-6…last-6
   with its own 48dp copy target (the full address; the glyph
   is a drawable drawn in code — CopyIconDrawable — so it
   renders identically on every device). Tapping a row still
   switches to that wallet at once; tapping the active row
   still goes Home. The ACTIVE wallet's row is ringed with a
   2dp theme-accent stroke (inactive rows keep the 1dp card
   stroke) and keeps its ACTIVE tag — Bitget's highlight, in
   theme roles, so all five themes render it correctly.
3. **Actions moved to the ⋮ overflow.** Each row's right
   edge carries a 48dp ⋮ target opening a PopupMenu with
   Copy address / Rename / Remove / Show phrase — the same
   four actions, wired to the same destinations as the old
   chunky buttons: Rename via walletTargetId → WALLET_EDIT,
   Remove via deleteTargetId → the shared removal
   confirmation (last-wallet and active-wallet safeguards in
   doRemoveWallet unchanged), Show phrase via showViewPhrase
   on its FLAG_SECURE screen. The row's standalone copy
   target covers Bitget's inline copy affordance.
4. **Cache-first money, revalidated like Home.** Rows paint
   instantly from the per-address balance caches
   (balance@<address> — the effective figure, spendable else
   checkpoint, exactly Home's headline rule), and the total
   sums the known balances via the pure row model in
   Wallets.kt (truncation, active marking, totals — pinned
   by new JVM checks). A wallet this phone has never loaded
   a balance for reads "Balance not loaded yet", and while
   any wallet is unknown the total is marked "≥" — a floor,
   never a silently-zeroed sum. refreshWallets then
   revalidates in the background: the board leg (Home's
   parallel leg — offers + history) refreshes the price
   ladder's inputs, SOL-rate landings repaint the fiat lines
   too, and the ACTIVE wallet's balance re-fetches under
   §24's rules — the per-address in-flight map shared with
   Home's refresh (RefreshGate.mayStart) and the reply guard
   (RefreshGate.replyApplies) — writing the shared cache and
   repainting in place via setTextIfChanged. Only the active
   wallet can be re-fetched: nativeGetBalance reads the
   bridge's one loaded wallet, and loading another wallet
   just to paint its row would displace the wallet the app
   is using; other rows keep their last-known figures until
   they are next active, which is when Home refreshes them.
   Nothing on the screen ever blocks on the network.
5. **Bottom actions.** "Create new wallet" stays the single
   filled primary button, "Restore wallet" the secondary
   under it, Back as before. The screen keeps its NavGraph
   identity (WALLETS, parent HOME) and Back behaviour.

Verification (builder, 30 Nov): APK 6,106,499 bytes,
SHA-256 79e5876c3d01ee821398f9cf0ee54a4db787457233802959
b8a35ac71542294a; versionCode 14 / versionName 0.5.5;
release certificate unchanged (fa04599f…40b, apksigner
verified — in-place update over v0.5.4 is safe);
permissions INTERNET + CAMERA only; the dex carries the
new strings ("Total balance", "Balance not loaded yet",
"Copy address") and no longer carries the old explainer
text; secret scan (secret-scan-v055.py) 904 patterns × 33
blobs = 0 hits; JVM suites 13/13 PASSED (FeeMath, USD,
NavGraph 34 screens, PullTracker, Recents, Wallets —
extended with the §26 row model: truncation, active
marking, total over known balances, unknown counting —
Currencies, SwapMath, QrPixels, Price ladder, Theme,
Chooser, RefreshGate). The bridge sources were not touched
(the release script rebuilt the .so from them as usual).
No device testing — the owner's phone is the real test, as
with every release.

## §27 — v0.5.6: sixteen languages, tagline above the balance, two Home elements removed (owner's orders 30 Nov 02:54–03:07 WIB; security testing ordered 02:58 WIB and run in full)

Built on v0.5.5 (§26) under the owner's explicit approval of
30 Nov 03:12 WIB. versionCode 15, versionName "0.5.6".

### 1. Multi-language (16 languages)

- New pure-Kotlin file `Strings.kt`: `enum class Lang`
  (id, native label, localeTag) and `object Strings` with
  one table per language — 401 keys each. Languages, in
  picker order: English (default), Bahasa Indonesia,
  Bahasa Melayu, Simplified Chinese, Spanish, Portuguese,
  Hindi, Vietnamese, Thai, Russian, Japanese, Korean,
  Turkish, Arabic, French, German.
- Settings → Language (new screen, NavGraph screen #35,
  parent SETTINGS) lists the languages by their native
  names; picking one saves pref key `appLanguage`, applies
  instantly app-wide without restart (the theme pattern:
  `Strings.current` is re-read on every screen build), and
  persists across restarts and wallet switches.
- EVERY user-visible UI string goes through the tables:
  all screens, dialogs, menus, hints, status lines, toasts,
  error fallbacks (the app's own default wordings for bridge
  `error` fields — the bridge's error VALUES themselves are
  data and pass through), and the pull-to-refresh hint
  (Indonesian: "Seret ke bawah buat refresh"). Templates use
  `{0}`, `{1}`… placeholders (`Strings.tf`). Lookup falls
  back language → English → the key itself, so a missing
  key can never blank a label.
- NOT localized (data, passes through untouched): amounts,
  addresses, ORN/SOL tickers, bridge/board-returned texts
  (swap status/problem/note), wallet labels (persisted user
  data, incl. "Wallet N"), theme labels, clipboard ClipData
  labels, numeric hints, date patterns' digits (month names
  DO follow the UI locale via `uiLocale()`).
- The tagline "Built for the Quantum Age" stays in English
  in all 16 languages (brand line) — asserted by the JVM
  suite.
- Arabic: the strings are translated; addresses and amounts
  stay LTR; the layout is NOT mirrored — no RTL support in
  this build, stated honestly here per the owner's brief.
- Implementation note: the 16 tables are built by
  `private fun tableXX()` functions rather than property
  initializers — 16 inline `mapOf`s in one class initializer
  exceeded the JVM 64 KB-per-method limit
  (MethodTooLargeException on the first ui-check compile).
- JVM suite (`languageChecks()` in UiLogicCheck): proves
  every table's own key set equals the English key set
  (401 keys, no blanks, no duplicates), per-key placeholder
  parity with English, tagline identical in all 16, no
  64-hex value anywhere in any table (the tables hold pure
  UI text — no wallet data), `byId` fallbacks, unknown-key
  echo, and live `t()`/`tf()` behaviour in English and
  Indonesian.

### 2. Tagline move

On Home, "Built for the Quantum Age" now sits directly
ABOVE the balance amount (the owner's words: "Diatas jumlah
saldo"). The footer keeps only the version line
("Orien Wallet v0.5.6", localized template `version_line`).

### 3. Incoming-arrival banner removed

The Home delta pill — "includes +X ORN arrived this hour ·
settles at the next checkpoint" — is deleted entirely: the
element, its paint path in `applyBalance`, and all four of
its states (balance still being agreed / proven at the last
checkpoint / arrived / spent). The separate outgoing-send
pending banner (a send in flight, §18) is a different
element and stays, untouched.

### 4. Epoch line removed

The Home footer line "Epoch N · X of 5 validators answered"
is deleted — element and paint path. Epoch data is still
used internally wherever logic needs it (history detail
lines still name the checkpoint that settled an entry);
only the visible footer line went. Dex-verified absent
("validators answered" and the "Epoch {0}" template do not
occur in the built APK; "arrived this hour" likewise).

### 5. Security results (owner: "Jangan lupa uji keamanannya")

All run by the builder on the built APK and sources:

- Secret scan (`secret-scan-v056.py`, §21.4 method: every
  2–24-word window of the three wallet phrases + fixture hex
  secrets + keystore password + both real wallet addresses;
  904 patterns over the raw APK and each of its 33 zip
  entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.5.6
  updates v0.5.5 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged.
- allowBackup: `false` in the source manifest and `0x0` in
  the built APK's binary manifest.
- FLAG_SECURE: all four phrase screens (SHOW_PHRASE,
  CONFIRM_PHRASE, RESTORE, VIEW_PHRASE) still build with
  `secure = true`; the setFlags/clearFlags mechanism is
  untouched.
- WebView: no `addJavascriptInterface` anywhere in the app
  sources — still no JavaScript bridge.
- Logging: zero `Log.` calls and zero `println(` calls in
  ALL app sources (not only this build's diff) — no wallet
  secrets or seed material can reach a log.
- Language tables: pure UI text — the JVM suite asserts no
  64-hex value in any table, and the secret scan above
  covers the compiled result.

### 6. Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (35 screens), PullTracker, Recents, Wallets, Currencies,
  SwapMath, QrPixels, Price ladder, Theme, Language (16
  complete tables of 401 keys), Chooser, RefreshGate.
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v056.apk`, 6,270,343 bytes,
  SHA-256
  b5eefcdfebe6caaa96fd2edfdacaba159283907dd01fc6540760b70c29f3574e.
- Leftover-English audit (comment-stripped literal scan of
  MainActivity): only sanctioned data literals remain
  (clipboard labels, HTTP header names, date patterns,
  signature strings, fiat punctuation compositions).
- The bridge sources were not touched. No device testing —
  the owner's phone is the real test, as with every release.

## §28 — v0.5.7: header rides higher, swap card lists five offers (owner feedback on v0.5.6, 30 Nov 04:06 WIB)

Two Home-only changes from the owner's phone screenshot of
v0.5.6; nothing else moved.

### 1. Tagline + balance group raised ("Kurang naik, belum proporsional")

The §27 tagline move put "Built for the Quantum Age"
directly above the balance, but the group still sat too
low: the flexSpacer between the pending-banner slot and
the tagline took a full equal share (1 of 5) of Home's
leftover vertical height, leaving a large dead gap under
the "Up to date" status line. That spacer now takes a
quarter share (`flexSpacer(col, 0.25f)`), so the header
group — status line → tagline → balance → fiat line →
last-trade line → "Updated …" → pull hint, internal
paddings unchanged — rides high and tight under the status
line with an even rhythm, and the leftover height is
absorbed by the four spacers further down. Spacing only:
no text, order or element changed; identical in all five
themes and all sixteen languages (no string was touched).

### 2. Home swap card lists five offers ("jadi 5 baris jangan cuma 3")

`paintHomeSwap` now renders the top 5 open board offers
(was 3), same per-line format and ordering. The "…and N
more on the board" line counts the remainder (total − 5)
and hides when 5 or fewer offers exist. The §25
signature gate was extended to match: the signature now
covers the first five offers, so a change in the 4th or
5th row repaints the card exactly like a change in the
1st. The Market and Swap screens already show the full
board and are unchanged.

### Verification

- JVM harness: ALL CHECKS PASSED (FeeMath, USD, NavGraph
  35 screens, PullTracker, Recents, Wallets, Currencies,
  SwapMath, QrPixels, Price ladder, Theme, Language —
  16 tables × 401 keys, Chooser, RefreshGate). No string
  changed in this build, so the language tables are
  byte-identical to §27.
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v057.apk`, 6,270,343 bytes,
  SHA-256
  b0109da1516537ec82ba1182474d7bcbecced3aec0bc6a54d59b86159009faff.
- Secret scan (`secret-scan-v057.py`, §21.4 method: 904
  patterns over the raw APK and each of its 33 zip
  entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so
  v0.5.7 updates v0.5.6 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 16 / versionName "0.5.7"
  (aapt-verified).
- The bridge sources were not touched. No device
  testing — the owner's phone is the real test, as with
  every release.

## §29 — v0.5.8: ten themes, and the picker speaks the chosen language (owner's orders 30 Nov 04:09–04:11 WIB)

Built on v0.5.7 (§28) under the owner's standing approval of
30 Nov 03:12 WIB. versionCode 17, versionName "0.5.8". Two
changes, both from the owner's Theme-picker screenshot of
v0.5.6; everything else is v0.5.7, untouched.

### 1. Five new themes — ten in total ("Tema tambahin warnanya")

Five complete palettes join Themes.kt, each defining every
one of the 20 roles under the same completeness contract the
JVM suite enforces (now over all ten): **Zamrud** (emerald —
deep forest surfaces, bright emerald accent, teal third
glow), **Sakura** (pink — deep plum surfaces, soft sakura
accent, lavender third glow), **Sunset** (orange — ember
surfaces, vivid orange accent, amber leaning yellow so
warnings never read as the accent), **Marun** (maroon —
wine surfaces, bright crimson accent, danger kept a deeper
pure red so it still reads as danger inside the red family),
**Monokrom** (grayscale slate — slate surfaces and glows,
pale slate accent; danger/amber keep their safety colours,
as in Gelap). All ten accents are distinct (suite-pinned).
Picker order: the original five first, then Zamrud, Sakura,
Sunset, Marun, Monokrom. The five original palettes are
value-for-value unchanged, and the persisted theme ids are
unchanged and suite-pinned — an existing user's stored
choice resolves to the same palette as before.

### 2. Theme names follow the selected language ("pake kata sesuai ama bahasa yg dipilih")

The bug, from the owner's screenshot: the Theme picker mixed
languages — its title and body followed the language setting
but the theme NAMES were hardcoded Indonesian literals
(AppTheme.label), so the rows, the "Use …" buttons, the
set-toast and the Settings theme row painted Indonesian
names under every language. The fix:

- `AppTheme.label` is GONE, replaced by `AppTheme.nameKey` —
  a Strings.kt key (`theme_name_ungu`, `theme_name_gelap`, …).
  There is no longer a display name stored in Themes.kt to
  paint by accident; the persisted identity stays the theme
  `id`, which never changes.
- Ten new keys × sixteen tables (401 → 411 keys): EN Orien
  Purple / Dark / Light / Ocean Blue / Gold / Emerald /
  Sakura / Sunset / Maroon / Monochrome; ID Ungu Orien /
  Gelap / Terang / Biru Samudra / Emas / Zamrud / Sakura /
  Sunset / Marun / Monokrom; natural equivalents in the
  other fourteen. The owner's own example is suite-pinned:
  the gelap theme resolves to "Gelap" in Indonesian and
  "Dark" in English.
- Every paint of a theme name now goes through the tables:
  the picker rows, the "Use {name}" buttons, the
  "Theme set to {name}" toast, and the Settings screen's
  "Theme — {name}" row. The picker's remaining words
  (title, body, SELECTED tag) already came from the tables.
- Audit of the same bug class over the Settings / Theme /
  Language screens: the theme name was the only offender.
  Everything else on those screens already resolves through
  Strings; what still paints untranslated there is data by
  design — wallet labels and addresses (user data), the
  version line's version text, and the language names
  themselves (Lang.label: a language picker lists each
  language in its own native name, the standing §27 design).
  No wider refactor was made.
- The Language suite now also proves the theme names: every
  theme's name key resolves non-blank and distinct in all
  sixteen languages (on top of the standing completeness
  rule, which already forces the ten keys into every table).

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (35 screens), PullTracker, Recents, Wallets, Currencies,
  SwapMath, QrPixels, Price ladder, Theme (10 complete
  palettes, ids + name keys pinned), Language (16 complete
  tables of 411 keys, incl. the theme-name resolutions),
  Chooser, RefreshGate.
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v058.apk`, 6,270,343 bytes,
  SHA-256
  b6a8379ea965a289aab6cad63cf7e8a4955ab2d5993650842a6a32ac53dbfcf9.
- Secret scan (`secret-scan-v058.py`, §21.4 method: 904
  patterns over the raw APK and each of its 33 zip
  entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.5.8
  updates v0.5.7 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 17 / versionName "0.5.8"
  (aapt-verified).
- Dex spot-checks: the new name keys and translations are
  in the built APK (EN "Orien Purple"/"Monochrome", TR
  "Gün Batımı"/"Zümrüt", RU "Океанский синий", TH, AR, DE,
  VI and JA theme names all present in the dex bytes).
- The bridge sources were not touched. No device
  testing — the owner's phone is the real test, as with
  every release.

## §30 — v0.6.0 (versionCode 18): built-in Solana account, app PIN, three layout orders (owner's orders 30 Nov 04:57–05:20 WIB)

### The Solana account model

Each Orien wallet can hold ONE linked Solana account. The
account has its OWN BIP39 phrase — 24 words at creation, real
BIP39 checksum; restore accepts 12 or 24 words — and its key is
derived by SLIP-0010 Ed25519 at **m/44'/501'/0'/0'** (the
Phantom/Solflare standard path).

This DELIBERATELY diverges from the desktop wallet's model
(SWAP-RESEARCH.md): the desktop derives its Solana key from the
Orien phrase itself (`Wallet::solana_secret()` =
`blake3::derive_key("orien wallet solana 2026-11-16 ed25519",
seed)`). The owner ruled the two phrases must never double as
each other — the Orien phrase is drawn from the same 2048-word
list but is NOT a BIP39 phrase (no checksum semantics), and
conflating them would make one paper backup silently control
both assets under two different schemes. The Android wallet
therefore never derives, offers, or accepts the Orien phrase as
the Solana phrase; the create screen's warning says so in the
user's language and tells the user to keep the two papers
apart. A consequence, stated plainly: a Solana account created
here is NOT the Solana account the desktop wallet would show
for the same Orien wallet — board-swap interop with the desktop
account is a later phase, not this one.

Wordlist note: the bridge embeds the BIP39 English wordlist by
`include_str!` of orien-src's `words.txt`, verified
byte-identical to the official BIP39 English list (see the
verification evidence below) — one list, two schemes, kept
separate by construction.

### Storage

`solana.json` in the wallet's own directory
(`filesDir/wallets/<id>/`), beside the Orien wallet file,
written by the bridge through `orien_net::store::write_replacing`
(atomic replace, mode 0600). Per the standing no-lock decision
(§17) the file is unsealed: it holds the phrase and the derived
address. Removing a wallet deletes its directory, the Solana
account included. The Solana balances cache lives in prefs
under the per-wallet key `wkey("solbal")` and is dropped the
moment a send completes.

### The split of labour

The Rust bridge (new module `jni-bridge/src/solana.rs`) owns
everything secret: BIP39 generate/validate (hand-rolled
HMAC-SHA512 + PBKDF2-2048 seed derivation over the `sha2`
crate), SLIP-0010 derivation, the `solana.json` store, and
transaction construction + Ed25519 signing (legacy message
compiler with privilege merging, payer first; ATA derivation
with the curve25519 point check). JNI surface:
`nativeSolanaStatus/Create/Restore/Phrase/UsdcAta/BuildSolTx/
BuildUsdcTx`. Bridge failures are stable CODES
(`invalid_phrase`, `bad_checksum`, `already_linked`,
`not_linked`, `bad_address`, `bad_blockhash`, `bad_amount`,
`store_error`, `rng_error`) that Kotlin maps through the string
tables — no English prose crosses the JNI boundary.

Kotlin owns the network: Solana JSON-RPC over HTTPS against
`https://api.mainnet-beta.solana.com`, falling back to
`https://solana-rpc.publicnode.com` (getBalance,
getTokenAccountsByOwner for USDC, getLatestBlockhash,
sendTransaction), and hands the bridge only public inputs
(recipient, amount, blockhash). The pure shapes and rules live
in `Solana.kt` (no android.* imports): strict decimal parsing
(SOL 9 dp, USDC 6 dp), base58/32-byte address validation, the
request bodies, and the send rules — a SOL send must cover
amount + the 5,000-lamport fee; a USDC send must cover the
amount from the USDC balance and fee (+ the one-time
2,039,280-lamport ATA rent when the recipient has no USDC
account) from the SOL balance. A USDC send to an account-less
recipient prepends CreateAssociatedTokenAccountIdempotent
(data [1]); the sender pays fee + rent, and the review screen
says so before anything is signed. USDC mint:
`EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v`.

### Where it lives in the UI

Home's assets card gains a Solana row under the ORN row (link
invitation when unlinked; address, SOL balance and fiat total
when linked), tapping through to the Solana screen: address
card with Copy/Share, balances card (SOL, USDC, fiat at the
live SOL/USD rate via the existing rate machinery), Receive
(the QR screen's pattern, Solana address), Send (SOL/USDC
toggle, fresh-balance review, confirm screen, result screen
with the signature), and Show Solana phrase (FLAG_SECURE). The
create flow mirrors the Orien one — phrase under FLAG_SECURE,
then the confirm-words step with three random indices; restore
mirrors the Orien restore's protected field. All 10 themes
apply; all screens route through the NavGraph (46 screens).

### Verification evidence (Solana)

- Independent reference: Python — python-mnemonic for BIP39,
  hand-rolled SLIP-0010 (hmac/hashlib), PyNaCl for Ed25519,
  base58 — sharing no code with the bridge. Saved in the
  project as `verify-solana.py` (beside `verify_derivation.py`).
- The published test mnemonic "abandon"×11 + "about", empty
  passphrase: BIP39 seed
  `5eb00bbddcf069084889a8ab9155568165f5c453ccb85e70811aaed6f6da5fc19a5ac40b389cd370d086206dec8aa6c43daea6690f20ad3d8d48b2d2ce9e38e4`;
  SLIP-0010 official test vector 1 reproduced exactly (master
  and m/0′ key + chain code); derived key at m/44'/501'/0'/0'
  `37df573b3ac4ad5b522e064e25b63ea16bcbe79d449e81a0268d1047948bb445`
  → address **`HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk`**,
  its USDC ATA `5N3f1tj9v1vc5TUZ8S7mCAnVmjVKrfnzXWhxLaxyZAgt`
  (bump 254). The bridge derives the identical address — pinned
  in `cargo test` (21 passed, 0 failed, 1 ignored) alongside
  the wordlist identity, mnemonic round trip + checksum failure
  modes, and the ATA.
- Transaction construction: a sample SOL transfer built by the
  bridge is byte-identical to the Python reference's signed
  transaction, and its signature verifies; the USDC transfer
  shape (with and without the ATA-create instruction) is
  asserted the same way. Build-only: NO mainnet transaction was
  sent, and none will be from a build.
- Read-only mainnet sanity (30 Nov, the app's own request
  shapes): getBalance of the USDC mint account returned
  563,544,851,828 lamports (slot 475520618); getBalance of the
  orien-lock program `DAeXj31NAoSgno7SiFX7t4tWoMDBtpN9rn8c2X7WNtYE`
  returned 833,120 lamports; getTokenAccountsByOwner for the
  (unfunded) reference address returned `[]`, correctly;
  getLatestBlockhash returned a live blockhash. Caveat, stated
  honestly: getTokenLargestAccounts is 429-rate-limited on both
  public endpoints, so a real NON-EMPTY token-accounts reply
  could not be captured — the harness's non-empty parser
  fixture is shape-faithful but synthesized; the envelope and
  every other fixture are real captures.

### The app PIN (owner's order, 04:59 WIB: "cuma buat")

A numeric PIN (4–6 digits) gates the app's screens — and
nothing else. The owner's scope words are the design: the PIN
is a UI gate ONLY. It does not encrypt, seal, or key any wallet
file; storage stays exactly the §17 no-lock form. The set-PIN
screen carries the honest line in all 16 languages (string key
`pin_honest`): the PIN locks the screen, it does not encrypt
the wallet, and a forgotten PIN means clearing the app data
and restoring from the phrases.

- Record (plain prefs, key `pinRecord`):
  `v1:<iterations>:<salt hex>:<hash hex>` — 16 random salt
  bytes, iterated SHA-256 (h0 = SHA256(salt‖PIN),
  h_i = SHA256(h_{i−1}‖salt), 20,000 iterations), constant-time
  compare. Verification is milliseconds — unlocking is instant,
  with none of the Argon2id unseal lag the owner rejected. The
  PIN itself is never stored or logged. A corrupt record parses
  as NO PIN: damaged prefs can never lock the owner out
  forever.
- Triggers: the pad shows on cold start before any wallet
  content, and whenever the app returns to the foreground after
  being backgrounded (screen off / app switch — decided in
  onStop, shown immediately, so the recents snapshot and the
  returning frame show the pad, never wallet data). While
  locked, the lock surface is the ONLY content (show() replaces
  the whole view tree) and carries FLAG_SECURE. In-flow system
  UI the app itself launched (QR scanner, browser file
  chooser/camera, share sheets) sets an internal-return flag
  and does not re-lock.
- Wrong PIN: no wipe, no permanent lockout. After 5 consecutive
  failures an escalating delay applies (5 s, doubling, capped
  at 60 s); the counter and timestamp persist in prefs so a
  kill-and-reopen cannot reset an earned delay.
- Pure logic in `PinLock.kt`, pinned in the JVM harness —
  including a cross-implementation hash vector computed
  independently in Python (PIN 1357, salt
  `00112233445566778899aabbccddeeff`, 20,000 iterations →
  `26326ad441a7c39095b976e3bf61864f1ae1b7d3e33e72d6e210e983de36e84a`),
  the delay ladder, and the lock decision table. Settings →
  PIN offers set / change / remove; change and remove first
  prove the current PIN under the same delay rules.

### Three layout orders folded into this build

- Swap screen reorder (owner, 05:13 WIB): "Your swaps" + the
  four action buttons (Post sell / Post buy / Sell with a code /
  Buy with a code) now sit at the very TOP; "Recently completed"
  in the middle; the open-offers list at the very BOTTOM.
  Layout only — same cards, buttons, texts, actions, data.
- Compact open offers (owner, 05:15 + 05:16 WIB: "Ukuran open
  offer diperkecil", then "Ini terlalu renggang"): the
  open-offer card is built compact on purpose, at roughly half
  its former height — 5dp vertical padding (against the
  standard card's 16), tight text lines (2dp under each,
  against 12), a step smaller type (14.5/13), a 6dp gap between
  cards, and a 36dp Take button (the standard 48dp button was
  the tallest element in the card). Every line survives — ORN
  amount, SOL amount, per-ORN rate with USD + IDR equivalents,
  seller name — and the Take button stays full-width. Open
  offers ONLY: "Your swaps" cards, the other board cards and
  Home's swap card keep the standard card.
- Wallets screen reorder (owner, 05:20 WIB): "Create new
  wallet" and "Restore wallet" now sit directly under the
  total-balance header; the wallet rows move BELOW the buttons;
  Back stays at the bottom. Layout only — same rows, active
  border/tag and ⋮ menus.

### Strings

54 new keys (the Solana set + `sol_restore_body` + the PIN set)
in all 16 languages: each table now carries 465 keys, proven by
the Language suite (identical key sets, no blanks or
duplicates, placeholder parity, no 64-hex-looking values).

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (46 screens, LOCK a root: Back exits, never routes around the
  gate), PullTracker, Recents, Wallets, Currencies, SwapMath,
  QrPixels, Price ladder, Theme (10 palettes), Language
  (16 tables of 465 keys), Chooser, RefreshGate, Solana
  (amounts + addresses + send rules + RPC shapes), PIN
  (format + pinned hash vector + records + delay ladder +
  lock decision).
- Bridge: `cargo test` 21 passed, 0 failed, 1 ignored (the
  Solana suite: wordlist identity, BIP39 seed, SLIP-0010
  vectors, reference-address derivation, ATA, SOL/USDC
  transaction shapes + signature verification).
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v060.apk`, 6,405,247 bytes,
  SHA-256
  a983b0d0f25cdd17d8bc933cdfaa5f1040553859b248c8dce5e60ddace445e83.
- Secret scan (`secret-scan-v060.py`, §21.4 method extended
  with the §30 Solana vectors: 927 patterns over the raw APK
  and each of its 33 zip entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.6.0
  updates v0.5.8 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 18 / versionName "0.6.0"
  (aapt-verified).
- Build note: the first release attempt collided with a stale
  Gradle daemon left by an interrupted run (journal-cache lock,
  no output produced); the daemon was killed and the rebuild
  ran clean. No device testing — the owner's phone is the real
  test, as with every release. Not uploaded, not published.

## §31 — v0.6.1 (versionCode 19): the Solana account joins the Wallets rows, the Wallets Back button goes (owner's orders 30 Nov 05:56 WIB)

Two changes, both on the Wallets screen, ordered from the
owner's screenshot of the v0.6.0 screen (its §30 reorder had
landed correctly): "Tambahin juga wallet solananya disini"
(add the Solana wallet here too) and "Back hapus" (delete
Back). Everything else is exactly v0.6.0.

### The Solana block in every wallet row

Each wallet row now carries, under its ORN lines, a Solana
block for THAT wallet: the linked Solana address (truncated
with the row's own rule, first 6 … last 6) and its SOL
balance — with the USDC figure appended ("0.25 SOL ·
12.5 USDC") when the USDC balance is above zero. The block is
visually subordinate to the ORN lines (12.5sp monospace
address, 13sp balance, muted colours) and is a tap target of
its own: tapping it opens that wallet's Solana screen,
switching the active wallet first when the row is not active
— switchWallet gained a destination lambda for this (Home
stays the default everywhere else); on the active row it
opens the Solana screen directly. A wallet with no linked
Solana account shows one muted line instead —
`wallets_sol_none`, "No Solana account yet" — and its block
still taps through to the Solana screen, which is where an
account gets linked.

The honesty rules are the ORN rows' rules (§26), applied per
wallet:

- The row model (Wallets.kt) gains WalletSolanaInfo (linked,
  address, lamports, usdcMicro), carried on WalletRow beside
  the ORN balance and keyed by the wallet's OWN Orien address,
  exactly like the balances map. A wallet ABSENT from the map
  has solana == null: unknown state — the block paints
  NOTHING (container GONE), a different fact from
  known-unlinked, and never renders the no-account line on a
  guess.
- MainActivity reads each wallet's state from its own
  Solana cache ("solbal@<its Orien address>" — the very key
  wkey() writes while that wallet is active, §30). A linked
  cache without a loaded balance pair shows the address
  alone, no invented figure.
- Stale-while-revalidate: refreshWallets gains a Solana leg.
  Every wallet's link state + address is re-read from its own
  directory via nativeSolanaStatus (a local bridge read, no
  network) and merged into its cache — a cached balance pair
  survives only while the address it was read for does — and
  the rows repaint in place (paintWalletSolana, the
  paintWalletMoney pattern). The ACTIVE wallet's Solana
  balances then revalidate over RPC, exactly as its ORN
  balance does; other rows keep their last-known figures
  until they are next active (§26's standing limitation, now
  true of both assets). A failed read leaves the cached state
  standing.

### The Back button is gone

showWallets no longer builds its Back button — this screen
only; every other screen keeps its own (the wallet-edit
screen still returns here by its Back, the Solana screen to
Home by its filled Back, and so on). The system back key
leaves the Wallets screen exactly as before (NavGraph's
routing is untouched and still pinned by the harness), and
the rows now end the screen with their own bottom margin —
no orphan gap where the button sat.

### Strings

One new key, `wallets_sol_none`, in all 16 languages: each
table now carries 466 keys, proven by the Language suite
(identical key sets, no blanks or duplicates, placeholder
parity, no 64-hex-looking values) with the EN and ID wordings
pinned. The Wallets suite pins the row model: linked with
balances, linked without balances (unknown, not zero),
known-unlinked, and absent-from-map (unknown) states, plus
Solana address truncation.

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (46 screens), PullTracker, Recents, Wallets (registry +
  row model + the §31 Solana states), Currencies, SwapMath,
  QrPixels, Price ladder, Theme (10 palettes), Language
  (16 tables of 466 keys), Chooser, RefreshGate, Solana,
  PIN.
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v061.apk`, 6,405,247 bytes (the same
  rounded size as v0.6.0 by zip alignment; the bytes differ),
  SHA-256
  e57d175f5027c96b36885f9d1fd8aabbb6deaa35147836265404a2a0e8acf500.
- Secret scan (`secret-scan-v061.py`, the §21.4 method with
  the §30 Solana vectors: 927 patterns over the raw APK and
  each of its 33 zip entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.6.1
  updates v0.6.0 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 19 / versionName "0.6.1"
  (aapt-verified).
- Build note: the first build attempt was interrupted by a
  service restart mid-run (no output produced); the rerun ran
  clean. No device testing — the owner's phone is the real
  test, as with every release. Not uploaded, not published.

## §32 — v0.6.2 (versionCode 20): the PIN and the address book are REMOVED on the owner's reversal; Receive gains its QR + Scan; every in-app Back button goes; Home rides a little higher (owner's orders 30 Nov 08:46–08:57 WIB)

This release is mostly a REMOVAL release. The owner's orders
came in two waves on the morning of 30 Nov 2026. First
(08:46–08:48 WIB): restyle the §30 PIN pad to a reference dark
lock screen, make the PIN exactly 4 digits (legacy 5/6-digit
records still unlockable), all PIN text following the selected
language. Then the REVERSAL (08:50 WIB, from a screenshot of the
v0.6.1 Settings screen): "Address book ilangin, pin ilangin" —
remove both features entirely. The restyle and the 4-digit
change are CANCELLED and were never shipped: that work had not
passed the mapping stage, so no restyle code ever landed in the
tree. Two further orders followed from screenshots: Receive
gets QR + Scan (08:51–08:52 WIB) and every in-app Back button
goes (08:52 WIB); finally (08:57 WIB) Home's main column shifts
up slightly. The five changes:

### 1. The PIN feature is removed entirely

The app returns to the §17 posture: NO LOCK — the wallet opens
straight to Home, exactly as it did before v0.6.0. Gone: the
lock screen at cold start and on background/screen-off return
(the onStop override and the whole `expectingInternalReturn`
machinery existed only for the gate), the Settings PIN row,
the set/change/remove flows, `PinLock.kt` itself, and the
harness PIN suite. The stored record does not survive the
upgrade: on its first start, v0.6.2 removes the `pinRecord`,
`pinFails` and `pinFailAt` preference keys, so nothing of the
gate can ever fire again. (The PIN never encrypted anything —
§17's warning stands unchanged: the wallet file holds its keys
unsealed in the app's private storage, as the owner chose.)
All 22 `pin_*` string keys are removed from all 16 tables.

### 2. The address book is removed entirely

Gone: the Settings row, the book and edit screens, the Send
screen's picker button (Paste and Scan QR remain, side by
side), the post-send "save this address?" offer, and the
book-name labelling in History and in Send's Recents list
(counterparties show as shortened addresses again). Stored
entries are wiped with the feature: the first v0.6.2 start
deletes `address-book.json`. Manual address entry is exactly
as it was before the book existed. All 14 book string keys are
removed from all 16 tables (466 → 430 keys per table).

### 3. Receive gains the wallet's own QR + a Scan button

On the owner's order ("Masukin qr+scan disini. Ukuran qr jangan
terlalu gede" — the QR takes the removed address book's place
as the way an address changes hands): the Receive card now
shows a QR of the active wallet's own Orien address at a modest
172dp, on the Solana receive screen's exact pattern (white
tile, `QrPixels` generation off the UI thread, the preparing /
anyone-can-scan / unavailable notes). The address text, Copy
and Share are unchanged. A Scan button under the card opens the
existing camera scanner (`scanQr()` / ScanActivity — CAMERA was
already in the manifest): a valid Orien address
(`FeeMath.canonicalAddress`, the same check the QR screen uses)
routes to Send with the recipient prefilled; anything else is
rejected with the existing `qr_not_orien` line and the Receive
screen stays up. No new strings, no new permissions, no new
dependencies.

### 4. Every in-app Back button is removed

The §31 Wallets order, generalized by the owner ("Back
ilangin"): all 31 `tr("back")` button sites are gone — every
screen's bottom Back button, including History's fixed-layout
bottom bar. Navigation relies on the system Back
button/gesture, whose NavGraph routing is unchanged and is now
the only back navigation there is. NavGraph itself drops the
four removed screens (PIN, LOCK, ADDRESS_BOOK, ADDRESS_EDIT —
46 → 42 screens) and the address book's `bookPicker` parent
flag; every remaining parent chain still terminates at a root,
as the harness proves.

### 5. Home's main column rides ~13dp higher

On the owner's order ("Dari built for the Quantum age sampe
browser bawah naikin sedikit posisinya"): the vertical space
above the "Built for the Quantum Age" tagline shrinks — the top
flex spacer's weight drops 0.25 → 0.10 and the tagline's own
top padding drops 10dp → 4dp, ≈13dp less top spacing on a
typical screen — so the whole column (tagline → balance →
Receive/Send/Swap → Activity/QR price card → assets → swap
offers → Browser card) sits slightly higher. The header (wallet
pill + "Up to date" status line) does not move, and no spacing
between the column's elements changes.

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (42 screens), PullTracker, Recents, Wallets, Currencies,
  SwapMath, QrPixels, Price ladder, Theme (10 palettes),
  Language (16 tables of 430 keys), Chooser, RefreshGate,
  Solana. (The PIN suite left with the feature.)
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v062.apk`, 6,388,863 bytes,
  SHA-256
  4d2312b009d04b6b7cad849e1647e63e6c7c680f4137a521551f5c5d05c02fa7.
- Secret scan (`secret-scan-v062.py`, the §21.4 method with
  the §30 Solana vectors: 927 patterns over the raw APK and
  each of its 33 zip entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.6.2
  updates v0.6.1 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 20 / versionName "0.6.2"
  (aapt-verified).
- No device testing — the owner's phone is the real test, as
  with every release. Not uploaded, not published.

## §33 — v0.6.3 (versionCode 21): the PIN RETURNS — exactly 4 digits, reference-styled — and Settings loses its Wallets row (owner's orders 30 Nov 09:16–09:18 WIB)

The same morning §32 shipped, the owner reversed its PIN
half. Shown the v0.6.2 Settings screen, he asked where the PIN
setting had gone; reminded it was his own "pin ilangin" order,
he chose from the options card: "Balikin PIN-nya: gaya
referensi kemarin, 4 angka, bahasa ngikutin pilihan user" —
bring the PIN back, in the style of the reference screenshot
he had sent at 08:46 WIB (before the removal order cancelled
that restyle), exactly 4 digits, all text following the
selected language. A second order followed two minutes later:
remove the "Wallets" row at the top of Settings — only the
row. The address book does NOT come back, and every other §32
change stands.

### 1. The PIN is restored, exactly 4 digits

`PinLock.kt`, the lock gate's lifecycle (cold start in
onCreate before any wallet content; the onStop override that
arms the gate and swaps in the pad immediately; the onResume
check; the `expectingInternalReturn` exemptions for the
scanner, file chooser/camera and share sheets), the Settings
PIN row, and the set / change / remove flows all return,
rebuilt on the §30 code — with ONE rule change: a PIN is
EXACTLY 4 digits (`PinLock.PIN_LENGTH = 4`;
`isValidFormat` accepts four digits and nothing else). The
§30 4–6 range is gone: set, confirm and unlock all work on
four digits, entry completes at the 4th digit (see the pad
below), and a 5th digit cannot be entered — the pad's buffer
caps at four and the submit has already fired; at the logic
layer a 5-digit candidate never verifies.

Legacy records: none can exist on an upgrading install —
v0.6.2 cleared every stored record on its first start (§32),
and the owner's phone never had a PIN set. A hypothetical
5/6-digit record carried past v0.6.2 could no longer verify
(the format guard rejects it before the hash compare); its
recovery is the one the honest line has always stated —
clear the app data and restore from the phrases. The PIN
encrypts nothing, so nothing else is lost.

### 2. The reference style

All three PIN pads (unlock, set, confirm — and the Settings →
PIN screen that hosts them) share one fixed style, modelled
on the owner's reference screenshot and independent of the
selected theme:

- Full-screen very dark navy (`#0B1622`), an opaque
  FLAG_SECURE surface built by a dedicated root
  (`showPinRoot`) — while the lock pad is up it is the ONLY
  content, exactly as §30 required.
- Centered in the upper-middle: a bold white title over a
  smaller muted subtitle — `pin_enter` / `pin_locked_body` on
  the lock screen, `pin_title` over the stage line
  (`pin_enter_new` / `pin_confirm_new` / `pin_enter_current`)
  in the flow, `pin_title` over `pin_body_on` / `pin_body_off`
  on the menu stage.
- Exactly four small circular dots: white-filled as digits
  are entered, dim navy with a muted ring when empty.
- The keypad occupies the lower half: 1–9 in a 3×3 grid, 0
  centered in the last row, a visually quiet ⌫ at the
  bottom-right. Digits are large (30sp) plain white numerals —
  no circles, boxes or button backgrounds — with generous
  spacing and a subtle pressed highlight. There is no submit
  key and no boxed input; the menu stage's buttons and the
  flow's Cancel wear the same fixed navy style.
- No in-app Back button (§32 stands): the system Back cancels
  set/confirm via NavGraph (PIN → SETTINGS) and exits from
  the lock pad (LOCK is a root again, as §30 had it).

### 3. Language

All 22 `pin_*` keys are restored in all 16 tables (430 → 452
keys per table), recovered from the v0.6.1 texts. The two
keys that mentioned the old length were rewritten to say 4
digits in every language (`pin_enter_new`: "Enter a new PIN
(4 digits)"; `pin_format`: "A PIN is 4 digits." — and their
15 counterparts). Nothing on the PIN screens is hardcoded in
any language: every title, subtitle, hint and error comes
from the tables in the user's selected language, and the
Language + PIN harness suites prove the restored set in each
language's own table.

### 4. Security model — §30's, unchanged

The record is the same iterated salted SHA-256 in prefs
(`v1:<iterations>:<salt hex>:<hash hex>`, 20,000 iterations,
constant-time compare; a corrupt record parses as NO PIN).
Triggers are §30's: cold start, and every foreground return
after background/screen-off. FLAG_SECURE on all PIN screens.
After 5 consecutive failures an escalating delay applies
(5 s, doubling, capped at 60 s), persisted across restarts.
And the model is still a UI GATE ONLY: the PIN does not
encrypt, seal or key any wallet file — storage stays the
§17 no-lock form, and the menu stage carries the honest
localized line (`pin_honest`) saying exactly that, before
any PIN exists.

### 5. Settings loses its Wallets row

On the owner's order (09:18 WIB): the "Wallets" button at
the top of Settings is gone; the list now starts with
Currency, then Theme, Language, the restored PIN row, the
about card and Remove this wallet, in their previous order,
with no orphan gap. ONLY the row went: the Wallets screen
itself, wallet switching / creation / restore, and its
access from Home's header wallet pill are exactly as they
were.

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (44 screens: LOCK a root again, PIN → SETTINGS, every chain
  terminating), PullTracker, Recents, Wallets, Currencies,
  SwapMath, QrPixels, Price ladder, Theme (10 palettes),
  Language (16 tables of 452 keys), Chooser, RefreshGate,
  Solana, PIN (exactly-4 format incl. the no-5th-digit rule,
  the pinned §30 hash vector, the set/confirm/unlock record
  round trip, wrong-PIN rejection, corrupt records, the
  delay ladder, the lock decision, and the 22 restored keys
  proven in all 16 tables with no 4–6 copy left).
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v063.apk`, 6,405,247 bytes,
  SHA-256
  a0d2f759830d114ef06945a1c57facbef1abd14fe59315ef95b5bf8593037ba6.
- Secret scan (`secret-scan-v063.py`, the §21.4 method with
  the §30 Solana vectors: 927 patterns over the raw APK and
  each of its 33 zip entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.6.3
  updates v0.6.2 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 21 / versionName "0.6.3"
  (aapt-verified).
- No device testing — the owner's phone is the real test, as
  with every release. Not uploaded, not published.

## §34 — v0.7.0 (versionCode 22): desktop parity PHASE 1 — the address book RETURNS on desktop rules, the ORN/SOL price chart, and the Explorer / Network screen (owner's orders 1 Dec 2026 07:38–07:44 WIB)

The owner's order, in his own words across four messages:
"Update wallet orien gua. Tambahin semua fitur yg ada di
linux wallet" — then the two scope rulings that bound it:
"Kecuali fitur mining" / "Jangan dipasang fitur mining.
Sisanya pasang" (every desktop feature EXCEPT mining — the
§29 wallet-mining ban stands untouched), and, on the one
feature that collided with a standing decision of his,
"Skip seal — tetap no-lock + PIN kayak sekarang" (the
desktop's password seal + biometrics are NOT installed: the
§17 no-lock storage and the §33 4-digit UI-gate PIN are
exactly as they were; nothing in this release touches the
PIN or seal machinery at all). A gap mapping against the
desktop source (v1.9.40 snapshot; live 1.9.48) found 16
missing features; this release is PHASE 1 — the three the
owner's build order put first. The rest (Network account +
referrals, Marketplace, community/messages, Jupiter swap,
funded/book orders, BTC swaps, Theme Store, device pairing,
background running + swap auto-approval, in-app articles,
signed auto-update + notifications) are later phases, not
silently dropped.

Before the features: the release first re-established the
source truth. The GitHub staging tree had stopped at v0.6.1
(its README still said so; its MainActivity still carried
the book §32 removed) while the shipped app was v0.6.3 —
the v0.6.3 GitHub release had been published from the
working tree without the tree being pushed. This release
syncs staging to the working tree's reality (below), so the
published source is the shipped source again.

### 1. The address book returns — on the DESKTOP's rules

§32 removed the §20 book; §33 kept it out. The parity order
reverses that for the book only. The restored book is NOT a
resurrection of the old data: §32 deleted address-book.json
at every start, and this release removes that wipe (the
onCreate comment records the change) — an upgrading phone
starts the new book EMPTY, and nothing of the old book can
come back.

What is restored, in its §20 lives: the Settings row (under
the PIN row, its old place), the Send screen's picker button
(Paste / Address book / Scan QR, three across again), the
name labelling of Send's Recents and of History rows (with
the name as a History search haystack and in the repaint
signature), and the post-send "save this address?" offer on
the final result.

What is NEW relative to §20 — the reason the book's logic
moved into a pure `Contacts.kt`: the rules are now the
DESKTOP wallet's (apps/wallet/src/contacts.rs), because
parity is the point of the phase:

- a contact is a trimmed, non-empty name of at most 40
  characters for one canonical Orien address;
- no two contacts share an address, and none share a name
  (case-insensitive); a refusal NAMES the other contact,
  exactly as the desktop's errors do, in the tables' words
  (five new keys: book_name_empty, book_name_long,
  book_dup_address, book_dup_name + the shared
  address_invalid);
- the list is kept sorted by name, case-insensitively;
- every entry carries an `updated` seconds stamp, so a
  later phase can merge books across devices newest-wins
  and hang Orien Network members off the same store, the
  way the desktop's Book does — the data design does not
  wall off the Network phase (member enrichment itself is
  NOT in this phase; the book is local contacts only);
- the store stays address-book.json, written by
  Contacts.serialize and read by a tolerant scan (the
  Recents pattern), so a torn file degrades to the entries
  that still scan.

And one addition the §20 book never had: a search field at
the top of the book screen filters by name or address —
in the picker life that is the "search by name in Send"
the parity spec asks for; the query survives the edit
round trip. The edit screen validates the address through
the bridge as before, then applies Contacts.validate —
including on the post-send offer, which §20 saved without
the duplicate checks.

Navigation: ADDRESS_BOOK and ADDRESS_EDIT return to
NavGraph with the bookPicker flag and their §20 routing
(picker → SEND, book → HOME, edit → ADDRESS_BOOK). No
in-app Back buttons return with them (§32 stands — the
old screens' Back buttons were not restored).

### 2. The ORN/SOL price chart (Market screen)

The desktop wallet's chart — "ORN / SOL price chart",
"Completed swap prices over time" — drawn from the board
history the app already fetches for its last-trade line
(GET /api/market/swaps/history, via the bridge's
nativeBoardHistory; no new endpoint, no new dependency).
updatePriceFromBoard now also parses every history row
into ChartMath points: SOL swaps with two positive legs,
price = lamports per ORN unit, oldest first, capped at
120. The Market screen gains a chart card under its price
card: the latest price line, the window's first-to-last
change coloured by the owner's delta convention (plus
#0e7a3d, minus #c4000f — the same colours the Explorer's
validator status uses), and the line itself as a Canvas
bitmap rendered off the UI thread (the QrPixels pattern),
rebuilt only when the points change so the 30 s poll
never flickers it. All scaling is ChartMath's, pinned by
the JVM check; an empty history says so in words
(chart_empty). The Home screen's market section is
unchanged — the chart lives on Market, where the desktop
keeps it.

### 3. Explorer / Network

A new Home entry card (the Browser card's shape, under it)
opens EXPLORER; EXPLORER_DETAIL sits beneath it in
NavGraph. The data is the public explorer's — the same
read-only API the desktop wallet's explorer pages use
(orien.network /api/explorer/…, fetched directly over
HTTPS like the CoinGecko rates; no bridge change, no new
permission):

- overview: the current epoch, ORN released, wallets
  holding ORN, the network hashrate and the last hour's
  miners; the validator list (name, endpoint, up/down in
  the owner's delta colours, stake, checkpoint agreement);
  the newest checkpoints (epoch, time, released, payments,
  digest) — the overview embeds them;
- top wallets: the ten largest holders with balances and
  supply shares;
- search: an address (canonical 64-hex) opens its page —
  balance, staked, payments made, recent activity with the
  history kind labels, and the book's name when the owner
  has one saved; a bare number opens that checkpoint —
  its hour's figures, its state and digest fingerprints,
  and the validators of its hour with their agreement; any
  other text is handed to the explorer as a name for it to
  resolve, exactly as its own pages do. A 404 shows the
  not-found line; a failed fetch shows the unreachable
  line; no state ever renders as a blank or a "null".

Read-only in the strong sense: the screen starts nothing,
signs nothing and submits nothing. The network's hashrate
is a displayed figure, as on the desktop's Network tab —
this is not a mining feature, and no miner exists anywhere
in the app.

### Strings

501 keys per table (452 + 49): the 14 book keys §32
removed, restored verbatim from their §20 texts in all
sixteen languages; 5 book additions (search hint + the
desktop-rule refusals), 5 chart keys and 25 explorer keys,
authored in all sixteen. The Language suite proves the
set in every table, placeholders matching English.

### Verification

- JVM harness: ALL CHECKS PASSED — FeeMath, USD, NavGraph
  (48 screens, incl. the book's picker routing and the
  Explorer chain), PullTracker, Recents, Wallets,
  Currencies, SwapMath, QrPixels, Price ladder, Theme
  (10 palettes), Language (16 tables of 501 keys), Chooser,
  RefreshGate, Solana, PIN (untouched, still exactly-4),
  Contacts (the desktop save rules mirrored from
  contacts.rs' own cases: canonicalisation, rename-in-
  place, every refusal, search, the escaped-name store
  round trip, a legacy entry without `updated`), Chart
  (point extraction, +50% change case, padded-box scaling,
  flat-window centring, the 120-point cap), Explorer
  (hashrate ladder incl. the live 1.45 MH/s figure, share
  and count formats, search routing).
- Release build: BUILD SUCCESSFUL;
  `orien-wallet-release-v070.apk`, 6,438,015 bytes,
  SHA-256
  27b72e9dd6555e820ea0b4d488dd37de6aa8bc28f63479c2a7aa76f968549529.
- Secret scan (`secret-scan-v070.py`, the standing method:
  927 patterns over the raw APK and each of its 33 zip
  entries): **0 hits**.
- Certificate: apksigner signer SHA-256
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`
  — the standing release certificate, unchanged, so v0.7.0
  updates v0.6.3 in place.
- Permissions (aapt badging): INTERNET + CAMERA only —
  unchanged. versionCode 22 / versionName "0.7.0"
  (aapt-verified).
- No device testing — the owner's phone is the real test,
  as with every release. In particular the chart's on-
  device rendering, the explorer's live reads on the
  phone's network, and the restored book's flows are
  proven here only to the harness + build level.

## §35 — v0.8.0 (versionCode 23): desktop parity PHASE 2 — the Orien Network account, wallet linking, referrals, and members in the address book (owner's order 1 Dec 2026 08:24 WIB: "Lanjutin")

Phase 2 of the §34 parity program, in the owner's build
order: the Orien Network account + referrals. The scope
rulings stand exactly as §34 recorded them — every desktop
feature except mining (never installed; referrals here only
READ the state the server reports, and the claim texts say,
as the desktop's own phone texts do, that mining happens in
Orien Wallet on a computer) and the password seal +
biometrics (skipped permanently; the §17 no-lock storage and
the §33 PIN are untouched by this release). Marketplace,
Jupiter, orders, community/chat, Theme Store, pairing,
background/auto-approval and BTC swaps remain later phases.

RELEASE HOLD (owner, 1 Dec 08:29 WIB: "Jangan update ke
github sebelum fase 2 kepasang"): this build is verified and
committed to the local staging tree but NOT pushed and NOT
released on GitHub. It ships together with the new desktop-
style Home menu (owner, 08:27 WIB) in ONE later release.

### 1. The Network account

One session serves everything: the board cookie the swap
board already keeps in the bridge's board.json IS the
Network session, as on desktop. Settings gains two rows —
"Orien Network" and "Referrals". The account screen shows
the profile (picture, name, email, bio, Telegram/X/Discord,
who-can-message-you, the paid wallet Market buyers pay),
Edit profile (username under the desktop's 3–20
letters/numbers/_ rule, bio, socials, the messages_from
choice as three big toggle buttons, picture/banner picked
through the system picker and uploaded as raw bytes under
the board's 10 MB cap, banner removal), the blocked list
with unblock, sign out (best-effort POST /signout, then the
local session clears — the desktop's order), and account
deletion (type the account name; the bridge sends it as the
board's confirm and signs out after). Sign-in is the board's
email → code → name flow on a dedicated screen whose Back
routes to the account, returning to Referrals when that
screen asked.

Phone comfort (owner, 1 Dec 08:32 WIB: "Bikin ui nya nyaman
di hp"): every action on the new screens is a full-width
button through the app's styledButton (≥48dp high and wide),
cards pad 18/16dp, section titles 17sp, body text 15.5sp+,
the messages_from and referral tab choices are 52dp segmented
buttons marked ●/○, and destructive actions (unlink, remove
contact, block, delete) arm on first tap and fire on second.

### 2. Wallet linking — the one place this phase moves money

The desktop's profile_link.rs, ported into the bridge
(swaps.rs §35 section): POST /me/wallet/verify returns the
proof {address, to, orn}; the payment invariant is the
desktop's — amount > 0, amount < 0.001 ORN, amount + fee <
0.001 ORN, recipient ≠ own address — with the sequence
reserved in the same attempt-file protocol
(profile-link-{account}-{orn}.attempt, fingerprint
"{base} {to} {orn}"), a certificate check when the sequence
was already consumed, the receipt file on finality, and an
error (never a receipt) on a pending or blocked outcome.
After the payment verifies, the Solana-devnet half finishes
exactly as the desktop: challenge → sign with the wallet's
OWN derived devnet key (orien-net's solana_devnet_secret,
via orien-swap's profile::sign — not the app's separate
BIP39 Solana account) → confirm; the bridge polls the proof
state up to 36×5 s like the desktop, with the wallet lock
released during the wait.

The UI safety shape is the point: the quote call
(nativeNetworkVerifyQuote) can only ASK — it sends nothing.
The confirm screen is reachable only with a fresh quote in
hand; it shows the exact destination, amount, fee and total
(under 0.001 ORN, fee included), the desktop's public-
profile warning ("Your ORN and Solana addresses and
balances will be public on your profile"), and the
desktop's short-balance check, which disables the confirm
button when the wallet doesn't hold the total. The confirm
button is the ONLY caller of nativeNetworkLinkConfirm in
the app, and the bridge re-reads the fresh proof and
refuses ("Review the updated link request.") unless it
still matches the approved quote exactly. No other code
path in this phase can send.

Wallet rows also carry the desktop's state words (Linked /
ORN linked / Not linked yet), Make paid wallet
(POST /me/wallet {address, app:true}) and Unlink
(POST /me/wallet/remove, which also clears the link attempt
files). Link actions appear only on the loaded wallet's row:
signing a proof needs its keys in hand, and the bridge
enforces the same rule.

### 3. Referrals

The desktop's two tabs and its rules verbatim — 7 ORN each
side, at most 5 friends, the friend applies the code within
12 hours of creating their account, and earns mining
rewards in 10 separate hours. The invite tab shows the
program states (not opened / all reserved / limit reached /
link-a-wallet-for-your-code), the own code (12 hex chars)
with Copy code and Copy invite link, and the stats row
(Qualified completed/limit, In progress = invited −
completed while open, ORN paid as the server reports it).
The code tab shows the claim's progress bar (hours /
hours_required), every claim state in the desktop's words —
including the phone wording that mining happens on a
computer — or the code entry form (validated locally as
[A-F0-9]{12} before the bridge is asked), or the
window-closed card when the 12 hours have passed. The 404
special case is the desktop's: GET /me/referrals 404 reads
as {active:false, open:false}. There is NO mining anywhere
in this surface.

### 4. Members in the address book

The §34 book gains the desktop's Member model (contacts.rs):
{members: id + name + updated} in members.json, newest-wins,
sorted by id, names trimmed to 40 characters, id ≤ 0
refused — a pure Network.kt beside Contacts.kt, pinned by
the harness. Viewing a member's profile saves them (the
desktop's rule); removing one writes the member:{id}
tombstone in contacts-deleted.json, and saving them again
clears it. The book groups a saved address under its member
via POST /wallets/lookup, and a member card's subtitle is
the desktop's ("N linked wallets" / "No linked wallets yet"
/ "Not available"). A member's profile — reached from the
book (MEMBER_DETAIL) or from the account screen's name
search (NETWORK_PROFILE) — lists every verified wallet
(ORN address, Solana devnet under it) with a Send button
each: people are paid from Send, found by name, as the
desktop puts it. There is NO profile-tip endpoint on
desktop and none is invented here (tips live on community
posts, a later phase). Block and report are the desktop's
(POST /accounts/{id}/block, POST /reports kind "account");
blocked people are hidden from Contacts and Send by id and
by name, including the "Name – note" suffixed forms.

### 5. Verification

- JVM harness: ALL CHECKS PASSED, with the new networkChecks
  suite (member store + tombstones, referral code/state
  rules, username rule, ORN decimal parsing, the link money
  rule, the 118 §35 keys × 16 tables) and the nine new
  screens' Back routing pinned in navChecks. Strings grow
  118 keys per table (619 total), authored in all sixteen
  languages with the referral numbers untranslated, as data.
- Rust bridge: cargo check clean; the release build rebuilds
  liborien_bridge.so from the same tree.
- APK: v0.8.0 (versionCode 23), 6,609,903 bytes, SHA-256
  37fa936ac1bcbd42e146e244ded497341b1e4967b3eab71bdbfaffc372496804, signed with the standing release keystore (same
  signer as v0.7.0, so in-place update works); permissions
  unchanged (INTERNET + CAMERA).
- Secret scan (secret-scan-v080.py — the §21.4 pattern set,
  extended to walk the staging tree as well as the APK):
  0 hits on the APK. The staging walk reports the same 26
  hits the v0.7.0 tree reports — every one pre-existing
  public content (the published BIP39 test vector in
  solana.rs's test fixtures, and the wallet addresses the
  PROTOCOL history and the harness's test vectors have
  documented since long before this phase, already public
  in this repo). This phase adds zero new hits.
- Staging: synced and committed locally as Wiie20; NOT
  pushed, no GitHub release — the §35 hold above. The
  UNOFFICIAL labelling is unchanged.
- No device testing — the owner's phone is the real test, as
  with every release. In particular the link payment itself
  (a real, if tiny, ORN payment), the picture upload, and
  the live referral states are proven here only to the
  harness + build level.

## §36 — v0.9.0 (versionCode 24): the new Home menu in the desktop's style, and the COMBINED release — desktop parity PHASE 2 ships with it (owner's orders 1 Dec 2026 08:27 + 08:32 WIB; release ordered 17:52 WIB: "Mulai build menu sekarang")

The §35 hold is lifted by this release: v0.9.0 is ONE
GitHub release carrying both the §35 phase-2 build (the
Network account, wallet linking, referrals, members in the
address book — verified there and unchanged here) and the
new Home menu below. The unpublished v0.8.0 build is
superseded; its versionCode 23 was never released, so 24
follows 22 in the public line.

### 1. The menu

The official desktop wallet's new Home (announced by
@OrienNetwork, 1 Dec 04:03 WIB) puts a row of ROUND buttons
under the balance card — Send, Receive, Exchange, Articles,
Apps, Settings — each expanding to show its label when
highlighted. Home here now wears the same row, in the same
order, in the same place: directly under the balance group.
It REPLACES the three large Receive/Send/Swap pills that
stood there from §19 to v0.8.0 — the menu covers their
three destinations and adds Articles, Apps and Settings
beside them. The header gear still opens Settings as
before; nothing else on Home moves: the Market section,
the asset rows, the swap card and the Browser and Explorer
entries keep their places below the menu.

The item set, the tap rule and the pill geometry are pure
Kotlin in Menu.kt (HomeMenuItem / HomeMenu), pinned by the
harness's new menuChecks suite.

### 2. Tap to expand (there is no hover on a phone)

Desktop expands the label on hover. The owner's phone
ruling (08:32 WIB) is that the expansion runs on TAP and
must not collide with anything:

- First tap on a round button expands it: an accent-filled
  pill carrying the button's glyph and label appears OVER
  the row. A tap on the expanded pill navigates. A second
  tap on the still-open button navigates too. A tap on a
  different button moves the expansion there instead of
  navigating (HomeMenu.navigates: a tap navigates only when
  it lands on the already-expanded item).
- The pill is an overlay inside the menu's own frame: the
  row underneath never reflows, so no neighbour ever moves
  or gets squeezed. Its left edge is computed after layout
  by HomeMenu.pillLeft — anchored to the button's left edge
  while it fits, right-anchored to the button's right edge
  when it would run off the screen, and clamped into the
  frame whatever the numbers say. On a narrow phone the
  Settings pill therefore grows leftwards over the row and
  still lands fully on screen.
- The expansion state is a plain local of the Home build:
  leaving Home and returning rebuilds the menu collapsed,
  exactly as a fresh look at the desktop's Home starts
  un-hovered.

### 3. Where the six buttons go

Every button routes to a real destination; there are no
dead buttons, and no screen was added (NavGraph still
routes the same 57 screens, and the harness proves it):

- Send → openSend() — the Send flow, as the old pill.
- Receive → showReceive() — as the old pill.
- Exchange → showSwap() — the Swap screen: the direct SOL
  swaps and the board are this app's exchange, as the old
  Swap pill opened.
- Articles → the in-app Browser opened on the official
  guide, https://orien.network/how-it-works/ — the articles
  the project publishes (showBrowserAt points the one
  WebView at the page first; the Browser's orien.network-
  only rule is unchanged). A native Articles screen remains
  a later parity phase (§34's gap list); it is not faked
  here — the button opens the real published articles in
  the app's own browser.
- Apps → showBrowser() — the in-app Browser, the app's web
  surface, as the desktop's Apps opens its web view; the
  Browser entry card further down Home opens the same
  screen, as it has since §23.
- Settings → showSettings() — the same screen the header
  gear opens.

### 4. Phone comfort (owner, 1 Dec 08:32 WIB)

- Every menu slot is a 72dp-tall, equal-share tap target —
  at least 48dp wide on any real phone — and the round
  buttons themselves are 56dp circles, above the 48dp
  minimum in both dimensions.
- The expanded pill is 56dp tall with a 16sp bold label:
  readable at a glance, tappable without aim.
- The row sits directly under the balance, high in the
  one-thumb zone, with the same 18dp breathing room below
  it that the old pills had.
- Every slot carries its destination's label as a content
  description, so a screen reader names all six
  destinations without needing the visual expansion.
- Labels are real Strings keys in all sixteen languages:
  send / receive / settings already existed; exchange,
  articles and apps are new (§36 adds 3 keys × 16 tables —
  622 keys per table).

### 5. What did NOT change

No mining anywhere (the menu has no mining item and none
was added anywhere else). No seal, no biometrics — the
§17 no-lock storage and the §33 PIN are untouched, and the
PIN flow does not appear in this diff at all. The §35
money rule is untouched: the profile-link confirm screen
remains the only send path of phase 2, and the menu adds
no new way to move funds — Send and Exchange open the same
screens (and the same confirmations) as before.

### 6. Verification

- JVM harness: ALL CHECKS PASSED, including the new
  menuChecks suite (the six items and their order, every
  label key present in all sixteen tables, the tap state
  machine, and the pill geometry: left-anchor, right-anchor
  at the edge, always on screen, wider-than-frame pin) and
  the language suite at 622 keys × 16 tables. NavGraph
  still proves Back routing + termination for all 57
  screens — no screen was added.
- Rust bridge: cargo check clean; the release build
  rebuilds liborien_bridge.so from the same tree.
- APK: v0.9.0 (versionCode 24), 6,609,903 bytes, SHA-256
  3acee365f6e1a4b8fa244085ace1806d8c7b2cd649397aee13b56de4e6edea77,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0, so the
  update installs in place. (The byte total happens to
  equal v0.8.0's exactly; the contents differ — classes.dex
  grew 3,785,424 → 3,791,280 with the menu code and the 48
  new strings, and the SHA-256 above is this build's own.)
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v090.py — the §21.4 pattern set,
  APK + staging tree): 0 hits on the APK; the staging walk
  reports the same 26 pre-existing hits as the v0.7.0 and
  v0.8.0 trees (published BIP39 test vectors in fixtures +
  long-documented public addresses). This release adds
  zero new hits.
- Staging: synced and committed as Wiie20, pushed, and
  released on GitHub as v0.9.0 (Latest) with the APK
  attached — the combined release §35 promised. The
  UNOFFICIAL labelling is unchanged.
- No device testing — the owner's phone is the real test,
  as with every release. In particular the tap-expand feel
  of the menu (and the ⊞/≡ glyphs' rendering in the
  phone's font), the §35 link payment itself (a real, if
  tiny, ORN payment), the picture upload, and the live
  referral states are proven here only to the harness +
  build level.

## §37 — v0.9.2 (versionCode 26): Home restyled after the official desktop wallet — dark bronze/gold — and the action menu becomes WIDE PILLS (owner's order 1 Dec 2026 22:29 WIB: "Bikin tampilan home jadi kaya yg ini tanpa ngurangin fitur home yg baru"; corrections 22:11 and 22:21 WIB)

### 1. The new Home look

Home now follows the official desktop wallet's Home (the
owner's reference screenshot, 1 Dec 2026) without removing
anything the new Home already had:

- Home paints the bronze/gold identity while it is the
  screen being built: `show()` loads the EMAS palette
  (Themes.kt — accent #E9B949, card #251D11, the dark
  bronze gradient) whenever the screen is HOME. Every
  other screen keeps the theme picker's palette exactly
  as before — the forcing lives only in Home's build, and
  any later screen build re-reads the picker theme.
- The header group speaks serif, like the reference:
  the tagline ("Built for the Quantum Age") in serif
  italic, the big balance in serif bold, the fiat line,
  the last-trade line, the updated line and the
  pull-to-refresh hint in serif italic. The Market card's
  Activity | QR buttons, price line and offers line, the
  asset rows' names and figures, the swap preview's
  title and offer lines, and the Browser / Explorer rows
  take the same serif voice (bold titles, italic subs and
  offer lines).
- The reference's three wide action pills stand under the
  balance group: Receive / Send / Swap — a gold glyph
  over a serif-italic label in an equal-share card —
  routing to the same screens as always (showReceive,
  the Send flow, showSwap).
- Everything else on Home is where it was and works as
  it did: the wallet pill + gear row, the status line,
  the pending slot, the pull-to-refresh behaviour, the
  Market card (Activity | QR + the price block, card tap
  opens Market), the assets card (Orien + Solana rows),
  the swap preview card (top 5 offers + "…and N more",
  tap opens Swap), the Browser row, the Explorer row and
  the version line. The price convention is untouched —
  headline = the cheapest open ask on the swap board
  (GET /api/market/swaps), board empty → the last
  completed swap, both failing → "price unavailable" —
  and the painters (paintHomeMarketTexts, paintHomeSwap)
  are byte-for-byte the ones v0.9.1 shipped.

### 2. The action menu: wide pills, not round

This release's menu went through three specs in one
evening, and the shipped one is the last:

- The build brief said: restyle Home, keep §36's round
  menu (tap-to-expand labelled pill) fully working.
- Correction 1 (owner, 1 Dec 22:11 WIB: "Menu bundar
  jadi ke versi ini. Tapi isinya pake send/receive/
  exchange/apps aja") narrowed the round menu to FOUR
  items — Send, Receive, Exchange, Apps. Articles and
  Settings left the menu (Settings stays on the header
  gear; the Browser row remains the web door). The
  now-dead showBrowserAt helper, whose only caller was
  the Articles item, was removed.
- Correction 2 (owner, 1 Dec 22:21 WIB: "Tampilan menu
  bundar bikin jadi kaya gini" + "Jadi gak bundar lagi")
  removed the round shape altogether. The menu is now a
  2×2 grid of WIDE PILLS built by the very same
  actionPill builder as the Receive / Send / Swap row —
  card fill, gold glyph over a serif-italic label — so
  the label is printed on the pill and ONE tap navigates
  immediately. There is no expansion step, no overlay,
  and no tap state machine: Menu.kt's navigates() and
  pillLeft() are deleted, and HomeMenuItem now carries a
  `dest` (the NavGraph screen name its pill opens) so
  the JVM check pins the destinations instead.

### 3. Where the four pills go

Unchanged from the round menu's routing (menuNavigate):
SEND → the Send flow (openSend), RECEIVE → Receive
(showReceive), EXCHANGE → the Swap screen (showSwap —
the app's exchange), APPS → the in-app Browser
(showBrowser — the app's web surface). The menu adds no
new way to move funds; Send and Exchange open the same
screens and the same confirmations as before.

### 4. Phone comfort (owner, 1 Dec 08:32 WIB)

Each menu pill is half the content width (~155dp on a
360dp phone) and as tall as the action row's pills
(~88dp) — far past the 48dp minimum — with its label
readable without any interaction. The grid stands
directly under the balance group and the action row, in
the one-thumb zone. Every pill carries its label as a
content description, as the round buttons did.

### 5. What did NOT change

Every other screen, and every v0.9.1 feature and
behaviour: desktop parity phase 1 + 2 (address book,
ORN/SOL charts, Explorer, the Orien Network account,
wallet linking, referrals), the send/swap/market wiring,
the price convention, the PIN, the themes and languages
on all non-Home screens. No new strings were added — the
pill labels reuse the existing send / receive / exchange
/ apps keys, so the language suite still stands at 622
keys × 16 tables, and NavGraph still counts 57 screens.

### 6. Verification

- JVM harness: ALL CHECKS PASSED, including the
  rewritten menuChecks suite (the four pill items and
  their order, no Articles/Settings items, glyphs
  present and unique, every label key in all sixteen
  tables, and the destinations — SEND / RECEIVE / SWAP /
  BROWSER, all real NavGraph screens, all different) and
  the Network suite from §35. NavGraph still proves Back
  routing + termination for all 57 screens.
- APK: v0.9.2 (versionCode 26), 6,609,899 bytes, SHA-256
  f43a6b7d465d081b7fefe0142badc0b8b76001bb0de1016eeda494c1dc72c55a,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0, so the
  update installs in place over v0.9.1. Permissions
  unchanged: INTERNET + CAMERA. (Build note, for the
  record: the first build attempt was killed by a
  service restart at the lint stage, after
  compileReleaseKotlin had already succeeded; the re-run
  completed BUILD SUCCESSFUL.)
- Secret scan (secret-scan-v092.py — the §21.4 pattern
  set, APK + staging tree): 0 hits on the APK; the
  staging walk reports the same 26 pre-existing hits as
  every tree since v0.7.0 (published BIP39 test vectors
  in fixtures + long-documented public addresses). This
  release adds zero new hits.
- Screenshot: home-v092.png beside this file is an
  OFF-DEVICE RENDER of the shipped Home layout
  (render-home-v092.py — the EMAS palette values, the
  view order, sizes and strings from showHome, and the
  reference screenshot's sample data), not a device
  capture: this toolchain carries no emulator or system
  images, so no on-device screenshot exists. It shows
  the full new Home, the 2×2 pill menu included.
- No device testing — the owner's phone is the real
  test, as with every release. In particular the bronze
  Home's readability in daylight, the pill grid's feel,
  and the forced-EMAS Home against a non-default picker
  theme are proven here only to the harness + build
  level.

## §38 — v0.9.3 (versionCode 27): Home deduped and tightened — Send/Receive stand once, proportions follow the reference, the real Solana logo (owner's orders 1 Dec 2026 22:52 + 23:00 WIB) — BUILT, NOT PUBLISHED (owner's stop-publish order 1 Dec 2026 22:59 WIB)

### 0. Publication status

This build was completed and verified locally, and its
source is committed in the staging tree — but it was NOT
published: no GitHub release was created, no tag was
pushed, and nothing was marked Latest. The owner's order
(1 Dec 2026 22:59 WIB: "Jangan dipublish v.0.9.3. Publish
aja yg v0.9.4") folds this work into v0.9.4, which builds
on top of it and supersedes it. The version bump in the
code (versionCode 27 / versionName "0.9.3") stays as
committed; v0.9.4 raises it from here.

### 1. Fix 1 — the Send/Receive duplication is gone

The owner installed v0.9.2 on his real phone and flagged
the obvious (1 Dec 2026 22:52 WIB: "Perbaiki send
receive. Masa ada 2 di home."): the hero row carried
Receive / Send / Swap, and the menu grid directly under
it carried Send / Receive again — two doors twice.

- The hero row is untouched: Receive / Send / Swap,
  exactly as §37 shipped it.
- Menu.kt now holds only the two destinations the hero
  row does not have — EXCHANGE and APPS. HomeMenu.ITEMS
  is those two items; the SEND and RECEIVE enum entries
  are deleted, and menuNavigate's `when` is exhaustive
  over the two remaining items.
- The menu renders as ONE ROW of two wide pills, built
  by the same actionPill as the hero row, destinations
  unchanged (EXCHANGE → the Swap screen, APPS → the
  in-app Browser), one tap navigates, labels printed on
  the pills. Settings stays on the header gear.
- No destination was lost: Send and Receive stand in
  the hero row, opening the very same screens as
  before.

### 2. Fix 2 — proportions tightened to the reference

The owner's second word on the same screenshot (1 Dec
2026 22:52 WIB: "Bikin lebih proporsional"): on the
real phone §37's Home stood vertically stretched — the
pills too tall, the grid cells oversized, the spacing
between blocks too loose, the balance number dominant.
All figures below are Home-only; the shared builders
(card(), body()) are untouched, so every other screen
stands exactly as v0.9.2 shipped it.

- actionPill: vertical padding 16dp → 7dp, glyph 21sp
  → 20sp, label top padding 5dp → 3dp. A pill now
  stands ~63dp tall (was ~88dp) — still well past the
  48dp touch minimum.
- The balance: 38sp → 33sp, its top padding 14dp →
  10dp, so the number balances with the blocks below
  instead of dominating them. The Updated line's top
  padding 8dp → 6dp; the pull hint's bottom padding
  16dp → 12dp.
- Block spacing: the hero row's bottom margin 18dp →
  12dp; the menu's bottom margin 18dp → 12dp; the
  Market price line's top padding 10dp → 8dp; the
  assets card's divider margins 12dp → 8dp; the
  Browser and Explorer rows' vertical padding 6dp →
  4dp.
- The swap preview's lines, tightened inside
  paintHomeSwap's serif loop (a Home-only painter):
  the title's bottom padding 12dp → 8dp, the offer
  lines' 12dp → 7dp, the closing line's → 0.
- The EMAS palette, the block order, every text and
  every behaviour are §37's, unchanged.

### 3. The real Solana logo

The owner's third order that evening (1 Dec 2026 23:00
WIB: "Logo solana juga dibikin logo aslinya kaya
orien"): the Solana row on Home showed a "☰" text
glyph as a placeholder since §30, while the Orien row
carried the real Orien logo. Now both rows carry the
real marks.

- New asset: res/drawable/solana_logo.xml — a vector
  drawable of the official Solana mark. Three slanted
  parallelogram bars (96×80 viewport: bar height 18,
  gaps 13, slant offset 12, the official proportions)
  under ONE diagonal linear gradient in the brand's
  own stops — #9945FF → #8752F3 → #5497D5 → #43B4CA →
  #28E0B7 → #19FB9B. The gradient's coordinates live
  in the viewport's space, so all three bars sample
  the same single gradient exactly as in the official
  artwork: the top bar reads purple, the middle blue,
  the bottom green.
- Home's Solana row shows it through an ImageView in
  the same 38dp slot the Orien logo occupies (3dp
  padding); the "☰" TextView is deleted. The Orien
  logo itself is untouched.
- Verified in the built APK: AAPT compiled the asset
  to drawable/solana_logo (plus its three gradient
  path companions), each path carrying the full
  six-stop gradient.

### 4. What did NOT change

Every other screen, and every v0.9.2 feature and
behaviour: desktop parity phase 1 + 2, the send/swap/
market wiring, the price convention, the PIN, the
themes and languages. No new strings — the menu labels
reuse the existing exchange / apps keys, so the
language suite still stands at 622 keys × 16 tables,
and NavGraph still counts 57 screens.

### 5. Verification

- JVM harness: ALL CHECKS PASSED, including the
  rewritten menuChecks suite (the two items and their
  order — exchange, apps; exactly two items; Send and
  Receive pinned OUT of the menu; glyphs present and
  unique; every label key in all sixteen tables; the
  destinations SWAP / BROWSER, both real NavGraph
  screens, both different) and the Network suite from
  §35. NavGraph still proves Back routing +
  termination for all 57 screens.
- APK: v0.9.3 (versionCode 27), 6,612,163 bytes,
  SHA-256
  213c79f76246d3613623deb9ce91647f0bc4d197f597a0b6e61696bac6407a53,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v093.py — the §21.4 pattern
  set, APK + staging tree): 0 hits on the APK; the
  staging walk reports the same 26 pre-existing hits
  as every tree since v0.7.0 (published BIP39 test
  vectors in fixtures + long-documented public
  addresses). This build adds zero new hits.
- Screenshot: home-v093.png beside this file is an
  OFF-DEVICE RENDER of the shipped Home layout
  (render-home-v093.py — the EMAS palette values, the
  view order, sizes and strings from showHome, and the
  reference screenshot's sample data), not a device
  capture: this toolchain carries no emulator or
  system images, so no on-device screenshot exists. It
  shows the deduped menu row, the tightened
  proportions, and the real Solana logo in the coin
  list.
- No device testing — the owner's phone is the real
  test, as with every release. This build was never
  published (see §0), so its real-phone verification
  happens when v0.9.4 ships the same Home.

## 39. v0.9.4 — SOL one package with Orien (owner, 1 Dec 22:54–23:00 WIB)

The owner ordered Solana unified with Orien the way the
desktop wallet does it ("Bikin SOL 1 paket sama Orien.
Jadi tambah/import phrase, dapet 2 address langsung
Orien & SOL"), ordered the legacy separate-phrase Solana
account deleted ("Hapus aja sol yg lama. Ga ada isinya
juga" — it held 0 SOL), ordered that v0.9.3 NOT be
published and its Home fixes ship inside this release
instead, and ordered the real Solana logo wherever SOL
appears. versionCode 28 / versionName "0.9.4" — the
version jumps 0.9.2 → 0.9.4; no v0.9.3 release or tag
exists.

### 39.1 The derived account (desktop-identical)

The bridge's Solana module is rewritten around the
desktop model of §30, using the upstream code the bridge
already links — no re-implementation of the derivation:

- `derived_secret(wallet)` is `wallet.solana_secret()`:
  `blake3::derive_key("orien wallet solana 2026-11-16
  ed25519", seed)` with `seed =
  phrase::account_seed(master, 1)` (official Rust:
  `orien-src/crates/net/src/keys.rs:263-265`). The
  address is `base58(ed25519 verifying key)` of that
  secret, the desktop's own conversion
  (`orien_swap::solana::Keypair::from_secret`).
- `nativeSolanaStatus` collapses to the derived account:
  `linked` ⇔ an Orien wallet file exists in the
  directory; the address is the derived one. A directory
  with no wallet answers `{"linked":false,"address":""}`
  (the Wallets cache's no-account shape); a SEALED
  wallet answers the new error `wallet_sealed` (the
  account exists but stays undisplayed while sealed);
  other load failures answer `wallet_error`.
- The create / restore / show-phrase Solana flows are
  GONE: the bridge no longer exports
  `nativeSolanaCreate` / `nativeSolanaRestore` /
  `nativeSolanaPhrase`, the whole BIP39 + SLIP-0010 stack
  and the `solana.json` store are deleted from the
  bridge, and the app's four link screens leave the
  graph (53 screens). One phrase creates and restores
  BOTH accounts because there is only the phrase.
- Sends are unchanged in shape and sign with the derived
  secret: `nativeSolanaBuildSolTx` /
  `nativeSolanaBuildUsdcTx` resolve the wallet from the
  directory and build the same pinned legacy transactions
  (§30.2/§30.3) from the derived key. USDC ATA etc.
  follow the derived address, as on desktop.
- LEGACY REMOVAL (owner's override): `solana.json` is
  never read. The status call and both send paths delete
  it best-effort whenever they run, so an upgraded phone
  sheds the dead store on first use; no legacy view,
  label or carry-over exists anywhere. The app's Wallets
  cache self-heals the same way it always has: a cached
  record whose address differs from the fresh status is
  replaced, balances dropped.

### 39.2 Derivation proof (three independent computations)

A throwaway test phrase was manufactured for this proof
(its master is the BLAKE3 hash of a labelled string —
test material only, controls nothing):

    swear face empty season isolate harbor smooth useless
    stumble actual industry swim screen dream sad borrow
    crunch swear hammer post off sorry web plastic

    derived secret (hex):
      250c8334a49eaf3bc03a974ade1df9f9522e90f108723b2275bd64c9ac34ca2a
    derived Solana address:
      ELyWZJSoLe2mCgmxjRXxve2MfmjM1wKbP57wrT4hVQ7D

Three computations agree to the byte: (1) the bridge's
Rust test `derivation_matches_desktop_reference`
restores the phrase through `core::restore_wallet` and
checks `wallet.solana_secret()`, the `orien_swap`
Keypair conversion, the module's address and `status()`
against the vector; (2) the desktop source itself is the
code path under test (the bridge calls the upstream
`Wallet::solana_secret`); (3) `verify-solana-derived.py`
recomputes the whole chain in pure Python (BLAKE3
derive-key + RFC 8032 ed25519 + base58) and prints the
same secret and address — its ed25519 implementation is
itself pinned against the published §30 PyNaCl vector.
Bridge suite on the host: 19 passed, 0 failed, 1 ignored
(the ignored one is the pre-existing manual test).

### 39.3 App side

- The Solana screen's linked body gains the real Solana
  logo beside the address (the §38 vector drawable) and
  the note `sol_derived_body`: the account is made from
  this wallet's Orien phrase; there is no separate
  Solana phrase. The Show-phrase button and the whole
  not-linked body (create / restore invitations) are
  gone; Home's Solana row no longer offers a link
  invitation — an unlinked Home (no wallet yet) paints
  the row blank, and the account simply exists with the
  wallet.
- Strings (all sixteen tables, 622 → 608 keys): the
  fifteen link-flow keys are removed; `sol_derived_body`
  is added; `phrase_warn` and `restore_body` are
  rewritten to state the new truth — ONE paper controls
  BOTH the Orien wallet and its Solana account (SOL +
  USDC), here and on desktop. The JVM Language checks pin
  the absence of the fifteen keys in every table, the
  presence of the note, and the one-paper wording in EN
  and ID.
- Error surface shrinks with the flows: `bad_address` and
  `bad_amount` keep their dedicated lines; every other
  bridge error (including `wallet_sealed` /
  `wallet_error`) lands on the generic line, as before.

### 39.4 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — Language tables at 608 keys × 16 with the §39
  pins, NavGraph re-proved over the 53 remaining
  screens, the §38 menu checks standing.
- Release APK built by build-release-apk-v094.sh
  (bridge rebuilt for aarch64 first, then the signed
  release build): 6,570,091 bytes, SHA-256
  042b0455805a678e7ad099ab05a7c9371de39a8b365796fea6018d64d7f1a5f4, signed with the standing release
  keystore — signer certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v094.py — the §21.4 pattern
  set + the §39 throwaway vector as documented test
  material): 0 hits on the APK. The staging walk reports 372
  hits, every one of them documented test material:
  the \u00a739 throwaway phrase's own word windows in the
  two places \u00a739 documents it (the bridge tests and
  this section, 360), the \u00a730 + \u00a739 test secrets and
  addresses across the tests, this file and the verify
  scripts (11), and the one pre-existing harness
  fixture of the owner's public Orien address in
  UiLogicCheck.kt (1). The real wallet phrases, their
  secrets, the second real address and the keystore
  password match nowhere \u2014 and the \u00a730 BIP39
  mnemonic's 21 coincidental window hits in the old
  bridge are gone with the deleted BIP39 stack.
- The folded-in Home is §38's, unchanged: its
  off-device render home-v093.png stands as the layout
  record. No device testing — the owner's phone is the
  real test, as with every release.

## 40. v0.9.5 — Home follows the theme, Referrals moves to Home, Buy matches Sell (owner, 2 Dec 04:25–04:42 WIB)

Four fixes, all ordered from the owner's phone on
2 Dec 2026: the three entry-point changes (04:25 WIB),
the Home theme fix (04:31 WIB, with a correction of
which Referrals door goes), and Buy/Sell form parity
(04:42 WIB, from screenshots of both post forms).
versionCode 29 / versionName "0.9.5".

### 40.1 The Home menu: Exchange out, Referrals in

The hero row's Swap pill and the menu's Exchange pill
were two doors to the ONE Swap screen (the §38 dedupe
had removed Send/Receive from the menu for exactly
this sin, one row down). The Exchange pill is removed;
HomeMenu.ITEMS is now REFERRALS + APPS. The Referrals
pill carries the existing ref_title label (all sixteen
tables already held it) and the ✉ glyph, names
Screen.REFERRALS as its destination, and routes to
showReferrals() — whose built-in sign-in gate (the
sign-in screen with signInReturnScreen = REFERRALS) is
the same flow as entering via the Orien Network
screens, so a signed-out user is routed through it
unchanged. The swap/exchange screen itself is
untouched; Swap stands in the hero row alone. The JVM
menu checks are re-pinned to §40: items
[ref_title, apps], destinations [REFERRALS, BROWSER],
and an explicit pin that "exchange" is NOT a menu item
any more. The now-uncalled "exchange" Strings key stays
in the catalogues (the Swap screen's vocabulary; the
key count below is unaffected either way — it was
counted in the 608).

### 40.2 The Settings Referrals row is removed

Change 3 as first relayed named the Referrals door
"inside Settings → Orien Network"; the owner's
Settings screenshot (04:31 WIB) corrected it: the door
he meant is the STANDALONE Referrals row on the
Settings screen itself, directly under the Orien
Network row. That row is removed from showSettings().
The Referrals screen is untouched, and its OTHER door
— the button beside Blocked inside the Orien Network
account screen — stays, as does the Settings list's
Orien Network row. Referrals' doors are now: the Home
menu pill (§40.1) and the account-screen button.
NavGraph is unchanged (REFERRALS' Back parent remains
SETTINGS, as §35 pinned it).

### 40.3 Home follows the active theme

§37 forced Home onto the EMAS palette: show() ran
`if (screen == Screen.HOME) appTheme = Themes.EMAS`
after loadTheme(), so Home wore the desktop
reference's bronze/gold whatever the picker held —
while Settings itself rendered in the picked theme
(the owner's phone: Ocean Blue picked, Settings blue,
Home bronze). §40 deletes the override and its
comment. Home now paints with the appTheme loadTheme()
loaded from the picker, exactly like every other
screen; the colour getters were always theme-driven,
and line 1406 was the ONLY palette literal forced on
any screen (the remaining 0xFF literals in
MainActivity are the QR/icon whites and the PIN pad's
own fixed palette, by design). The §37/§38 Home
LAYOUT is untouched — serif tagline, big serif
balance, wide pills, block order. EMAS remains a
picker theme: choose it and Home is bronze by the
user's own hand. All ten themes work; nothing in the
fix names a theme. Verified off-device by
render-home-v095.py (the §38 spec render, palette now
taken from Themes.kt by theme id): home-v095-biru.png
paints Home in Biru Samudra (deep ocean blues, sky
accent — the owner's pick) and home-v095-ungu.png
paints the identical layout in Ungu Orien; both show
the Referrals + Apps menu row under the unchanged
Receive / Send / Swap hero row.

### 40.4 The Buy form matches the Sell form

The post-a-buy form had only: You buy (ORN), You pay
(SOL), refund address, Review offer — no USD toggle,
no USD fields, no rate note. The sell form (§22) is
the reference structure and is NOT modified by this
release. showSwapPostBuy() is rewritten as its exact
parallel:

- solRates() at entry, then the SOL amounts / USD
  amounts toggle row, driven by a new buyUsdMode state
  (kept separate from sellUsdMode so each form
  remembers its own mode), re-showing the form on
  switch — the sell form's behaviour, verbatim shape.
- Field order: You buy (ORN) → in SOL mode, You pay
  (SOL); in USD mode, You pay (USD, total) → "…or a
  price per ORN (USD)" → the board-rate note → refund
  address + Paste address → Review offer.
- The rate note is rate_from_board_buy: the sell
  note's format, direction-adjusted — "…so you never
  PAY more than the USD figure says." Three keys are
  added for the buy side (you_pay_usd,
  rate_from_board_buy, err_usd_figures_buy), each in
  all sixteen tables: 608 → 611 keys per table.
- The money math is the sell form's own: the USD
  total goes through SwapMath.lamportsForUsd and the
  per-ORN price through SwapMath.lamportsForPerOrnUsd
  — the same functions, the same board rate
  (boardSolUsd), the same FLOOR rounding to whole
  lamports, so a posted buy never pays more than the
  USD figure says. The reviewed-once rule is kept:
  the summary card (fillOfferSummary, selling = false,
  plus worth_note in USD mode) is computed once and
  the post button posts exactly the reviewed amounts
  while fieldKey() — now including the mode and both
  USD fields — still matches. The minimum-offer rule
  (10,000,000 lamports) and the error ladder mirror
  Sell's, with err_buy_amount / err_refund keeping
  their buy-side lines. nativeBoardPostBuy is called
  exactly as before; no bridge change.

### 40.5 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — Language tables at 611 keys × 16 with the
  §40 pins, the §40 Home menu checks, NavGraph
  re-proved over the 53 screens, SwapMath's floor
  rounding checks standing (the buy form's USD math
  is those very functions).
- Rust bridge suite on the host: 19 passed, 0 failed,
  1 ignored — the bridge is untouched by this release.
- Release APK built by build-release-apk-v095.sh:
  6,570,091 bytes (byte-count coincidentally equal to
  v0.9.4's; the content differs — the three §40.4 keys
  are present in the DEX), SHA-256
  a603b8055568388001ff0326550778de65f29536294126e534c96ef4d8e2f95c,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 29 / versionName "0.9.5" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v095.py — the §21.4
  pattern set + the §39 throwaway vector as documented
  test material): 0 hits on the APK. The staging walk
  reports 372 hits, every one of them documented test
  material, identical in count and composition to
  §39's: the §39 throwaway phrase's own word windows
  in the two places §39 documents it (the bridge tests
  and this file, 360), the §30 + §39 test secrets and
  addresses across the tests, this file and the verify
  scripts (11), and the one pre-existing harness
  fixture of the owner's public Orien address in
  UiLogicCheck.kt (1). The real wallet phrases, their
  secrets, the second real address and the keystore
  password match nowhere.
- Home renders home-v095-biru.png / home-v095-ungu.png
  (§40.3) stand as the layout + theme record. No
  device testing — the owner's phone is the real
  test, as with every release.

## 41. v0.9.6 — Back from Referrals returns to its opener; the Settings card tagline; Home fits (owner, 2 Dec 05:12–05:21 WIB)

One bug fix and three polish items, all ordered from
the owner's phone on 2 Dec 2026 with v0.9.5 installed:
the bug report (05:12 WIB), the Settings card decision
(05:16 WIB), and the two Home fit orders (05:19 WIB,
corrected 05:21). versionCode 30 / versionName "0.9.6".

### 41.1 The bug: Back on Referrals landed on Settings

§40.2 moved Referrals' doors — the standalone Settings
row was removed and the Home menu pill became the main
door, the Orien Network account screen's button the
other — but recorded in the same breath that "NavGraph
is unchanged (REFERRALS' Back parent remains SETTINGS,
as §35 pinned it)". Settings no longer opened the
screen, yet Back still routed there: the owner opened
Referrals from Home on his phone, pressed Back, and
landed on Settings.

The fix follows the graph's own origin-flag pattern
(bookPicker, §34): NavGraph.parent gains a
referralsFromHome flag, and REFERRALS' parent becomes
the screen that opened it — HOME when the Home menu
pill opened it, NETWORK_ACCOUNT when the account
screen's button did. MainActivity holds the flag
beside signInReturnScreen; it is set at exactly those
two doors and nowhere else, so the screen's own
repaints (retry, tab switch, a code applied) and the
sign-in return (signInReturnScreen = REFERRALS) re-show
the screen without touching it — the origin survives
the sign-in detour — and onBackPressed resets it after
use, like bookPicker. No destination is hardcoded to
Settings anywhere in the path; Settings is simply no
longer Referrals' parent at all.

### 41.2 The audit: Referrals was the only stale parent

Every other screen whose entry point moved or changed
in §40 was checked against its parent: SWAP (the menu's
Exchange pill left, the hero Swap pill remains — a Home
door, parent HOME), BROWSER (the Apps pill — Home,
parent HOME), SWAP_POST_BUY (the form restructured
inside the Swap flow — parent SWAP, entered from
SWAP), NETWORK_ACCOUNT (its Settings door intact —
parent SETTINGS, never moved), SETTINGS itself (Home
gear — parent HOME). All already return to the screen
that opens them. Referrals was the only one affected.

### 41.3 The Settings info card carries the tagline

On the owner's explicit decision (05:16 WIB), the
settings_about paragraph — the test-wallet / no-lock
warning that closed the Settings info card — is
deleted from the card in full, and in its place the
card carries the Home tagline: tr("tagline"), "Built
for the Quantum Age", in Home's own styling (serif
italic, MUTED, 13sp). The version line and the Active
wallet line above it are byte-for-byte as they were.
The settings_about key stays in all sixteen
catalogues, uncalled (the §40.1 "exchange" precedent);
the key count is unchanged at 611.

### 41.4 Home fits: a shorter Swap preview, a higher stack

The owner's Home screenshot (05:19 WIB) showed the
Swap preview card — five offers, "…and 12 more", "Tap
to open Swap" — pushing the Explorer row off the
bottom of the screen. His first order cut the preview
to three offers; his correction (05:21 WIB) kept five
and shrank the type instead. As corrected:

- paintHomeSwap: the offer lines drop 14.5→13sp, and
  the §38 serif loop's bottom paddings tighten again
  (title 8→6dp, the middle lines 7→4dp, the closing
  line still 0). The title, the five-offer cut (§28),
  the "…and N more" line and "Tap to open Swap" all
  stay; the Swap and Market screens' full lists are
  untouched — this painter runs on Home only.
- The whole stack rides higher (his 05:21 order with
  it): show() gives HOME's column a 12dp top padding
  instead of 20 (every other screen keeps 20), and
  showHome's status row drops its top padding 10→6dp.
  No block order or content changes anywhere; when
  Home fits the viewport the flex spacers absorb the
  difference, and when it overflows the stack simply
  starts 12dp higher and runs ~23dp shorter in the
  preview card.

Modelled off-device (render-home-v096.py, the §40
spec render with §41's numbers): the full column is
1225dp against v0.9.5's modelled 1260dp — ~35dp
shorter, the Explorer card's bottom edge at 1175dp.
A spec model, not a device measurement: the owner's
phone is the real test of the fit, as of the Back fix.

### 41.5 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — the §35 Referrals pin is re-pinned to §41:
  parent(REFERRALS) = NETWORK_ACCOUNT (the account
  door) and parent(REFERRALS, referralsFromHome) =
  HOME, and the termination proof now runs every
  screen over the adding × referralsFromHome flag
  axes. Language tables stand at 611 keys × 16 (no
  key added or removed); the §40 Home menu pins stand.
- Rust bridge suite on the host: 19 passed, 0 failed,
  1 ignored — the bridge is untouched by this release.
- Release APK built by build-release-apk-v096.sh:
  6,570,091 bytes (the byte count equals v0.9.4's and
  v0.9.5's for the third release running; the content
  differs), SHA-256
  629082842b7ec0753f740c035ed71ceef3363c359d792c317563a758d22b7fef,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 30 / versionName "0.9.6" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v096.py — the §21.4
  pattern set + the §39 throwaway vector as documented
  test material): 0 hits on the APK. The staging walk
  reports 372 hits, every one of them documented test
  material, identical in count and composition to
  §40's: the §39 throwaway phrase's own word windows
  in the two places §39 documents it (the bridge tests
  and this file, 360), the §30 + §39 test secrets and
  addresses across the tests, this file and the verify
  scripts (11), and the one pre-existing harness
  fixture of the owner's public Orien address in
  UiLogicCheck.kt (1). The real wallet phrases, their
  secrets, the second real address and the keystore
  password match nowhere.
- Home render home-v096-biru.png (§41.4) stands as
  the layout record. No device testing — the owner's
  phone is the real test, as with every release.

## 42. v0.9.7 — Home rides higher still (owner, 2 Dec 06:12 WIB)

### 42.1 The order, and what the two screenshots measure

The owner installed v0.9.6 and confirmed its two other
items on his phone — Explorer now shows, the Swap
preview's small type is right — but Home's framing was
still not the one he wants: "Bikin jadi pas, masih
kurang keatas. Bikin jadi kaya ss yg ke 2" ("make it
fit, it still needs to go higher — make it like the
second screenshot"). He sent the pair: his v0.9.6 Home
as it stands, and the target framing.

Measured off the two 921×2048 images before any code
was touched: aligning their row-brightness profiles
band by band, the target is the current stack shifted
up by a uniform 20px in every band from the wallet
pill to the Explorer card (best-fit shift 19–20px per
band, mean absolute error under 2 grey levels), and
the sheet's top edge sits at the same row (y=88) in
both — nothing inside the stack changes its spacing;
the whole stack simply starts higher, leaving the
Explorer card the same 20px further from the bottom
edge. At his phone's density (~2.5px/dp) 20px ≈ 8dp.

### 42.2 The change: one padding, 12→4dp

show() gives HOME's column a 4dp top padding instead
of §41's 12 (every other screen keeps the standard
20). Top padding is the single lever that produces
exactly the measured uniform shift: when Home's
content overflows the viewport — the owner's case —
the whole stack (pill, status line, header group,
pills, menu, cards, Explorer) starts 8dp higher and
nothing else moves; when it fits, the flex spacers
absorb the difference as before. The status row keeps
§41's 6dp top padding; no inter-block spacing, block
order or content changes anywhere; the Swap preview
is untouched (five offers at 13sp, as the owner
confirmed), and Referrals, Settings and all other
screens are byte-for-byte the v0.9.6 behaviour.

### 42.3 The model

render-home-v097.py (the §41 spec render with §42's
number): the modelled column is 1217dp against
v0.9.6's 1225dp, and the Explorer card's bottom edge
sits at 1167dp against 1175dp — exactly the 8dp lift,
no more, no less. Renders home-v097-biru.png and
home-v097-ungu.png stand as the layout record. A spec
model, not a device measurement: the owner's phone is
the real test of the framing, as with every release.

### 42.4 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — language tables stand at 611 keys × 16 (no
  key added or removed); the §41 Referrals navigation
  pins and the §40 Home menu pins stand.
- Rust bridge suite on the host: 19 passed, 0 failed,
  1 ignored — the bridge is untouched by this release.
- Release APK built by build-release-apk-v097.sh:
  6,570,091 bytes (the byte count equals v0.9.4's,
  v0.9.5's and v0.9.6's for the fourth release running;
  the content differs), SHA-256
  7d25b598948c9ff9a819a6b2f6bbbfbf0d7dc72d399570efc8ed1638848d1051,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 31 / versionName "0.9.7" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA. (Build
  note: the runtime killed the build's shell at
  ~13.6 min while its Gradle daemon ran detached; the
  daemon completed BUILD SUCCESSFUL in 18m 52s and the
  versioned APK was copied from that fresh output.)
- Secret scan (secret-scan-v097.py — the §21.4
  pattern set + the §39 throwaway vector as documented
  test material): 0 hits on the APK. The staging walk
  reports 372 hits, every one of them documented test
  material, identical in count and composition to
  §41's. The real wallet phrases, their secrets, the
  second real address and the keystore password match
  nowhere.
- Home renders home-v097-biru.png / home-v097-ungu.png
  (§42.3) stand as the layout record. No device
  testing — the owner's phone is the real test, as
  with every release.

## 43. v0.9.8 — Mini apps, the signed exchange list in Swap, payment receipts, SOL/USDC payments (owner, 5 Dec 02:54–02:55 WIB)

The owner ordered the desktop wallet's 1.10–1.12.1 surface
on 5 Dec 02:54 WIB ("Gass update wallet, tambahin receipt
di network, perbarui mini app, daftar exchange taro di
dalem swap"), plus, one minute later, SOL/USDC payments as
their own item ("Tambahin juga bayar pake sol/usdc"). The
desktop source (orien-src, pulled to main bb8c1fb — wallet
1.12.0; the 1.12.1 exchange list's mechanism was read from
the live signed list itself, §43.2) is the spec throughout.
No mining anywhere in this surface; the no-lock + PIN
posture is untouched; per-payment biometrics are NOT
implemented (owner's standing §33-era decision — the
prompt itself is the approval, as with this app's sends).

### 43.1 What was built

1. **Exchange list inside Swap** (desktop 1.12.1). Under
   the board, Swap now paints "Other exchanges" from
   Orien's signed list: logo (48dp), name, about, one row
   per pair with an Open button (48dp) to the trading
   page. Cache-first like the board; a list that does not
   verify is never shown.
2. **Mini apps** (desktop 1.10.0–1.12.0). The Home menu's
   APPS pill (whose destination was the Browser since §40)
   now opens APPS: My Apps (large per-app icons in the
   person's order, hold-and-drag rearrange, per-app
   remove) + Discover (catalog with icons, developer,
   Add/Update/Open). Apps run in APP_RUN under a 52dp
   Orien bar. New Nav screens APPS (parent HOME) and
   APP_RUN (parent APPS); the JVM check's Home-menu
   destination pin moved BROWSER → APPS with them.
3. **Network receipts** (desktop 1.12.0) — §43.2.
4. **SOL/USDC payments.** (a) Mini-app prompts take SOL
   and USDC from the wallet's own derived Solana account
   (desktop 1.11.0), quoted with the network fee (and the
   USDC-account rent when it applies) BEFORE the prompt,
   the app's memo riding under Solana's Memo program.
   (b) The general send flow already had SOL + USDC sends
   with the fee (and rent) on the confirm screen (§30);
   audited for this release and unchanged.

### 43.2 The mechanisms, as the desktop defines them

- **Exchange list.** GET orien.network/exchanges.json →
  {list, signature, signer}; the proof is a signin proof
  (borsh, URL-safe base64) whose nonce is
  `orien-exchanges/1 <blake3-hex of the list string>` and
  whose origin is the dashboard origin; the signer must
  be Orien's be5b7cc8… and the list carries its own
  `expires`. The bridge (jni-bridge/src/apps.rs) verifies
  all of it; the logo's `logoHash` is the BLAKE3 of the
  PNG (verified in the bridge via nativeBlake3Hex). A
  host-side test verifies the LIVE list end to end.
- **Catalog + packages.** GET /api/market/apps (and /<id>)
  with User-Agent `orien-wallet/1.12.0` — the version this
  build implements; the server gates minWallet on it.
  A package lands only when blake3(zip) equals the
  catalog hash AND Orien's approval proof verifies
  (nonce `orien-app/1 <id> <version> <hash>`, signer
  be5b7cc8…), then Kotlin unpacks under the desktop's
  rules (relative slash paths only, no dot parts, ≤4000
  files, ≤150MB) and the manifest's id must match.
- **Sign-in proofs.** The desktop's sitesignin shape:
  per-device random slot + leaf counter, the counter
  persisted BEFORE signing (signin-count.json in the
  wallet dir), proof good for 300s. One bridge entry
  (nativeSignInProof) serves an app's signIn, a pay's
  sign-in part, and a receipt — exactly the desktop's
  one signer under three nonces.
- **Receipts.** After an ORN app payment is final with a
  known seq, the wallet signs nonce
  `orien-pay/1 <seq> <order>` for the app's origin and
  POSTs {proof, to, amount (smallest units), memo} to
  /api/market/apps/<id>/payments — 3 tries, 2s apart, a
  4xx stops. The pay answer gains `order` and
  `receipt: true/false`. Bridge v3, as the desktop's.
- **The bridge script** is the desktop's (MiniApps.kt
  carries it with its two format placeholders as tokens):
  window.orien frozen, version 3, the same client-side
  checks, the same refusal texts ("The person said no.").
  Asks are permission-gated as the desktop gates them.
- **Sync.** My Apps order + add/remove lines sync through
  the Market session exactly as the desktop's sync_apps
  (PUT /api/market/me/apps, strictly-newer order wins);
  per-app data syncs via /me/apps/<id>/data with the
  desktop's localStorage mirror script; leaderboards post
  and read via /me/apps/<id>/scores and
  /apps/<id>/scores, answers shown with the desktop's
  shown_board (pictures made whole, handle kept back).

### 43.3 Android differences, stated plainly

- App pages are served to the WebView under
  https://<id>.apps.orien.network/ (the origin the
  sign-in proofs name) by shouldInterceptRequest, not
  the desktop's private orienapp:// scheme; /__orien/ask
  is carried by a JavascriptInterface because a POST body
  cannot be read out of an interception — a small fetch
  prelude routes the desktop's own fetches to it, so the
  bridge object apps see is unchanged. The "ready"
  reveal is a no-op (the app is visible from first
  paint).
- The folder permission is answered with an honest
  refusal (this wallet can't open folders for apps) —
  never a fake folder. Developer Mode is not carried.
- The leaderboard account ask keeps the app open across
  the sign-in screen (the WebView is kept, as the
  Browser's is; signInReturnScreen = APP_RUN) and answers
  when sign-in finishes.
- Home's APPS pill changed destination (§43.1.2); the
  Browser remains reachable from Home's own web door, as
  before.

### 43.4 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — language tables stand at 642 keys × 16 (611 +
  the 31 §43 keys), the navigation pins cover APPS and
  APP_RUN, and a new miniAppsChecks() pins the id rules,
  the minWallet gate against the 1.12.0 API level, the
  manifest read, the policy, the unpack rules, the
  order/lines round-trips and the bridge script's shape.
- Rust bridge suite on the host: 22 passed, 0 failed,
  1 ignored — including the live exchange list verified
  end to end and the proof checks (wrong nonce, wrong
  origin, wrong signer all refused).
- Release APK built by build-release-apk-v098.sh:
  6,693,523 bytes, SHA-256
  156c7fe8c12662b1ce1f7ef7c0279433fb9e2719691122e4cd62ba186a28a5ac,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 32 / versionName "0.9.8" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA. (Build note:
  the first attempt failed on two BigInteger(int)
  constructor calls in the new Solana pay path — Kotlin
  has no such constructor; fixed with valueOf and rebuilt
  clean.)
- Secret scan (secret-scan-v098.py): 0 hits on the APK.
  The staging walk reports 372 hits, every one of them
  documented test material, identical in count and
  composition to §42's — none in the new §43 files.
- No device testing — the owner's phone is the real
  test, as with every release. Mini apps especially:
  first runs should use tiny amounts.

## 44. v0.9.9 — "Other exchanges" moves to the top of Swap (owner, 5 Dec 04:02 WIB)

The owner installed v0.9.8 and sent a screenshot of Swap:
the §43 signed exchange list ("Other exchanges" —
NoirTrade, ORN/USDT) painted at the very bottom, under
every offer on the board. His order: "Pindahin other
exchange ke paling atas" — move it to the very top.

### 44.1 What changed

One move in showSwap() (MainActivity.kt): the
exchangesSlot block — slot creation, paintExchanges(),
refreshExchanges() — now runs FIRST in the Swap column,
before the intro line, "Your swaps", the four action
buttons and the board slot; the old block under the
board is gone. Nothing else changed: the same card,
the same verified-list-only painting, the same
cache-first behaviour (last verified list paints
instantly, the fresh fetch replaces it only if it
verifies), the same 48dp Open buttons. paintExchanges()
itself is untouched — it paints into the slot wherever
the slot sits.

### 44.2 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED (unchanged from §43 — the harness pins logic,
  not this screen's section order).
- Release APK built by build-release-apk-v099.sh:
  6,693,523 bytes, SHA-256
  4f07b6488c4bb0600d40580aeaa10eaa59b44f09e768a369a71becdc8296df7d,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 33 / versionName "0.9.9" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v099.py): 0 hits on the APK;
  the staging walk's hits are the same documented test
  material as §43's — none new.
- No device testing — the owner's phone is the real
  test, as with every release.

## 45. v0.9.10 — Your rigs on Home, in the swap card's place (owner, 5 Dec 22:48–22:56 WIB)

The owner sent a screenshot of the official wallet's Mine
ORN page — his machines under "Your rigs", each with its
state, cores, version and rate — and ordered the list into
this wallet WITHOUT the mining: "Tambahin fitur ini di
wallet, tapi fitur miningnya gausah. Tambahin juga total
tried keseluruhan worker secara realtime" (add this
feature, not the mining itself; add the total tries over
all workers, in real time). Two follow-ups placed it:
the rigs go where Home's "Swap ORN for SOL" offers card
stands, and that card goes away ("Yg ini taro di swap orn
for sol" / "Swap orn to sol ilangin aja"), and the new
card gets its own icon and opens its contents inside
itself ("Kartu rig bikin ikon sendiri. Kalo di klik baru
muncul semua didalemnya").

### 45.1 What was built

1. **The swap offers card is gone from Home.**
   paintHomeSwap and its slot are removed, with the two
   repaint calls that fed it (the board-price poll and the
   Home refresh's board fetch). The board itself is
   untouched: the Swap and Market screens, the price
   ladder and the offers line on Home's Market card all
   read the same replies exactly as before — only the
   Home preview card is gone.
2. **The rigs card stands in its place.** Collapsed, it
   shows its own drawn icon (RigIconDrawable: a pick over
   a ground line, drawn in code in the accent, §26's
   no-font-glyph reasoning), the title "Your rigs", the
   TOTAL tries/second summed over every machine that is
   online and mining, and the mining count ("2,036/s
   total · 6 of 7 mining"). Tapping the card expands the
   full machine list inside the card; tapping again
   collapses it. Each machine mirrors the official
   wallet's row: its name; its status (below); "N cores ·
   orien <version> · <system>", each part only when the
   board sent it; and "<rate>/s · <shares> shares/hr".
   An offline machine shows no rate line — its last rate
   is history, not a live figure, and the card never
   presents it as one.
3. **States are honest.** Before the first reply the
   card is a loading line; a failed first load is an
   error line whose tap retries (a later failure keeps
   the last good list on screen instead); signed out, the
   card is the sign-in prompt and its tap routes to the
   Network sign-in (returning to the account screen, the
   standing route); an account with no machines gets the
   empty line. No figure is ever painted from anything
   but the board's own reply.

### 45.2 The endpoint and the boundary

- **One read.** GET https://orien.network/api/market/rigs
  through the existing board/Network session (the same
  cookie store as every board call). The bridge's
  board_rigs mirrors board_me exactly: no cookie →
  {"signed_in": false} without a call; a 401 (the
  board's own SignIn failure) → the same; on success the
  payload passes through with "signed_in": true merged
  in. The JNI entry is nativeBoardRigs beside
  nativeBoardMe. The payload's rigs carry id, name, kind
  ("app" | "rig"), address, mining, tries_per_second,
  threads, epoch, shares, version, system, machine,
  last_seen (unix seconds) and online, beside the
  account's pairing code, the network's wanted shares an
  hour and the online window — of which this build reads
  only the rig fields it paints; the pairing code is
  never read, never shown, never stored by the UI.
- **Status logic** (the board's own): online false →
  "Offline · <relative time> ago" from last_seen (just
  now under a minute, then whole minutes, hours, days);
  online and mining → "Mining"; online and not mining →
  "Not mining". The rate is the whole number nearest
  tries_per_second; the total sums that rate over the
  rigs that are online AND mining; the shares shown are
  the rig's own shares figure — its count for the
  current epoch, the epoch the payload names.
- **Live.** While Home is on screen the card re-reads
  the endpoint every 10 seconds (rigsPoll, the price
  poll's self-stopping shape, §23) and repaints through
  the §25 signature — which includes the current minute,
  so an offline machine's "ago" line ages even when the
  reply stands still. Leaving Home stops the poll; a
  wallet switch or a sign-out drops the reply, so one
  account's machines can never paint under another
  wallet (§21).
- **Display only — the boundary.** There is no mining
  anywhere in this surface, as there is none in the
  wallet: no start/stop, no pairing-code display (the
  desktop's POST /rigs/code has no counterpart here), no
  rename or remove (no PUT/DELETE /rigs/{id}), and this
  app never reports itself as a rig (no POST /rigs/app)
  and never opens the desktop's /rigs/live stream — the
  10 s poll is this build's live. The bridge's one new
  function can only read the list.

### 45.3 Verification (this build)

- JVM harness (app/ui-check/run-check.sh): ALL CHECKS
  PASSED — language tables stand at 657 keys × 16 (642 +
  the 15 §45 keys, placeholders matched per key in every
  table).
- Rust bridge suite on the host: 22 passed, 0 failed,
  1 ignored — unchanged from §43; the new board_rigs and
  its JNI wrapper compile into both the host suite and
  the Android build, and the packaged .so carries the
  nativeBoardRigs symbol.
- Release APK built by build-release-apk-v0910.sh:
  6,711,451 bytes, SHA-256
  928dad832d889f7721bc94fc9541640d4da9cf79d53a8b39a48bd37d5137f742,
  signed with the standing release keystore — signer
  certificate SHA-256
  fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b,
  the same signer as every release since v0.3.0.
  versionCode 34 / versionName "0.9.10" (aapt badging).
  Permissions unchanged: INTERNET + CAMERA.
- Secret scan (secret-scan-v0910.py): 0 hits on the
  APK; the staging walk reports 372 hits, identical in
  count and composition to §44's — every one of them
  the documented test material in solana.rs,
  PROTOCOL.md, verify-solana-derived.py and
  UiLogicCheck.kt; none in the §45 files, and §45's own
  prose added none to PROTOCOL.md's count.
- No device testing — the owner's phone is the real
  test, as with every release. First look: sign in to
  Orien Network, and the card should name his machines
  with the same rates the official wallet shows.
