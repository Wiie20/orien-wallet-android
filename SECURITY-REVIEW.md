# Security Review — Orien Android Wallet (id.wiie.orienwallet)

**Date:** 29 Nov 2026 (WIB) · **Scope:** `~/workspace/orien-wallet-apk/` — skeleton APK,
app + JNI-bridge source, PROTOCOL.md design, upstream `orien-net` wallet path in
`orien-src/` (v1.10.6), VM-side hygiene.
**Snapshot warning:** phase 2 (JNI bridge) was *in flight* during this review. The bridge
code reviewed here (`jni-bridge/src/lib.rs`, timestamped 17:17) is a mid-build snapshot,
no `liborien_bridge.so` had been produced yet (`jni-bridge/target/` absent), and the
shipped skeleton APK contains no native code. Bridge findings must be re-checked when
phase 2 lands.
**Method:** read-only source review + `aapt`/`apksigner` inspection of the built APK.
No seed phrase or private key value is reproduced anywhere in this document.

## Bottom line

The upstream Orien wallet cryptography and state machine are unusually careful
(OS CSPRNG, Argon2id + XChaCha20-Poly1305 sealing, fsync-durable persist-before-sign
one-time-key protection, quorum-verified certificates/checkpoints). The design in
PROTOCOL.md **does** deliver "seed phrase gak bocor" — no data flow carries the phrase
or keys off the phone — **provided** the must-fix list at the end is implemented in
phases 2–3. Two confirmed traps would silently break that promise if carried into the
real app unchanged: (1) upstream wallets are written to disk **unsealed (plaintext)**
until a password is set, and (2) the only APK built so far is a **debuggable, debug-key
signed** build with no release pipeline. Neither affects today's test artifacts (the
test wallet holds 0 ORN), but both are release blockers.

---

## A. The built skeleton APK (`orien-wallet-skeleton.apk`)

Evidence: `aapt dump badging` / `aapt dump xmltree` / `apksigner verify --print-certs`
(build-tools 34.0.0); APK is byte-identical (md5) to `app/app/build/outputs/apk/debug/app-debug.apk`.

### CONFIRMED

- **A1 — APK is debuggable.** Compiled manifest: `android:debuggable = true`
  (xmltree `0x0101000f = 0xffffffff`); badging prints `application-debuggable`.
  A debuggable build lets anyone with USB/ADB access read the app's private files
  (the wallet file) via `run-as`. Expected for a phase-1 debug skeleton; a hard
  blocker for any build that touches a real wallet.
  *Fix:* ship only a `release` buildType with debuggable off (AGP default) and verify
  with `aapt` before distribution.
- **A2 — Signed with the public Android Debug certificate, v2 scheme only.**
  `apksigner`: signer DN `C=US, O=Android, CN=Android Debug`, cert SHA-256
  `8fa6c6a2…f0579ce` — the debug key is identical on every developer machine, so
  anyone could produce a "trusted update" to this app. There is **no release
  signing config at all**: `app/app/build.gradle.kts` release block (lines 22–26)
  only sets `isMinifyEnabled = false`.
  *Fix:* create a private release keystore, store it outside the project tree with
  mode 600, wire `signingConfigs` for release, and treat the keystore backup as a
  secret on par with a wallet backup.

### Verified good

- `android:allowBackup = false` in the compiled manifest (xmltree `0x01010280 = 0x0`)
  and in source (`app/app/src/main/AndroidManifest.xml:9`) — ADB/cloud backup
  extraction of the wallet file is off.
- Only permission: `android.permission.INTERNET`. Only component: `MainActivity`,
  `exported=true` solely as the MAIN/LAUNCHER entry. No services, receivers,
  providers, deep links.
- No `networkSecurityConfig` and no `usesCleartextTraffic` attribute; at
  targetSdk 34 the platform default denies HTTP cleartext. (The validator protocol
  is raw TCP by design — see D4 — not HTTP.)
- Strings scan of `classes*.dex` + `resources.arsc` for seed/key/phrase patterns
  (incl. the test wallet's address prefix): **nothing found**. The APK embeds no
  assets and no `.so` yet.

### Hardening notes

- Release build currently has minify off; enable R8 + strip native symbols for the
  production build (obfuscation is not a security boundary, but it raises the cost
  of tampering analysis).
- `build-apk.sh` copies `liborien_bridge.so` into `app/app/src/main/jniLibs/` inside
  the source tree — make sure the future release keystore and any wallet files are
  never placed where the build can sweep them into the APK.

---

## B. App + bridge source (phase-1/2 snapshot — NOT final)

Files: `app/app/src/main/java/id/wiie/orienwallet/{MainActivity.kt, OrienBridge.kt}`,
`jni-bridge/src/lib.rs`, `jni-bridge/Cargo.toml`.

### Verified good

- No logging anywhere: grep finds no `Log.*`, `println!`, clipboard API, or
  `FLAG_SECURE` usage in Kotlin or Rust sources. Nothing sensitive is logged
  because nothing is logged at all.
- The spike's only JNI function (`lib.rs:32–45`) generates the master secret
  *inside* Rust and returns only the derived address; `MainActivity.kt` displays
  only that (public) address. No secret crosses JNI, none is written to disk.
- No insecure storage in the app yet — there is no wallet storage code at all
  (phase 3). Nothing to leak.

### NEEDS-VALIDATION (re-check when phase 2/3 lands)

- **B1 — Incomplete secret wiping in the bridge.** `lib.rs:29–35` volatile-wipes
  `master` and `seed`, but the derived OTS `SecretKey` (`first_key`, `lib.rs:20–24`)
  and the PRF outputs inside it are dropped unwiped. Harmless for the spike's
  ephemeral, worthless secret; not acceptable as the pattern for real keys.
  *Smallest fix:* use `zeroize` on all secret-bearing values (seed, master, OTS
  secret keys) in the real bridge, not hand-rolled volatile loops.
- **B2 — No panic containment at the FFI boundary.** `jni-bridge/Cargo.toml`
  release profile sets LTO/codegen-units but not `panic = "abort"`, and the
  exported function does not `catch_unwind`. A Rust panic unwinding across an
  `extern "C"` boundary is undefined behavior. *Fix:* `panic = "abort"` in the
  bridge profile (or wrap every export in `catch_unwind` and return an error).
- **B3 — Design-claimed UI protections do not exist yet.** FLAG_SECURE, no-clipboard,
  screenshot protection (PROTOCOL.md §10) are unimplemented — there is no phrase
  screen. They must be verified in the phase-3 UI code, not assumed from the doc.

---

## C. PROTOCOL.md security design — does it deliver "seed phrase gak bocor"?

**Data-flow trace (every flow that touches the phrase or keys), per PROTOCOL.md
§§1–10 and the upstream code:**

1. **Generation** — inside Rust on the phone: `getrandom` → master secret →
   phrase (D1). Never in Kotlin, never typed into any form that syncs.
2. **Display** — once on the phone screen at creation (FLAG_SECURE, no clipboard,
   §10), then the user writes it on paper. Re-display only behind re-auth.
3. **At rest** — the official sealed format: Argon2id → XChaCha20-Poly1305
   (D2), with the sealing password wrapped by an Android Keystore key gated by
   PIN/biometric (§10). Address stored in the clear (public data, by design).
4. **In memory** — unsealed wallet only while unlocked; auto-lock wipes it (§10).
5. **Network** — exactly two flows: validator TCP carrying *signed orders and
   votes* (public, signed data — no key material), and explorer HTTPS carrying
   the *address only* (§10, §6). Nothing else leaves the device.

**Verdict: yes — as designed, the phrase never leaves the phone.** No flow
transmits, syncs, backs up, or logs it. The residual risks are implementation
gaps between the doc and phase-3 code, listed below.

### CONFIRMED design gaps

- **C1 — The doc never pins down where genesis comes from in the app.**
  PROTOCOL.md §7 describes `genesis.json` (fetched from orien.network; a copy is
  saved as `genesis-mainnet.json`), and §10's security list does not mention
  genesis provenance. Genesis is the root of trust for the whole validator
  committee (D4): a substituted genesis = a fake committee that can show fake
  balances/finality (it still cannot extract the phrase or forge the user's own
  signatures). *Fix:* embed the genesis file in the APK assets and verify the
  derived network id at startup; never fetch-and-trust genesis at runtime.
- **C2 — Multi-device discipline is the one real user-side leak path.**
  §4 correctly identifies it: two live copies of one phrase can race one-time
  keys. The doc says "manageable" for Wiie but specifies no in-app warning.
  *Fix:* first-launch + restore-flow warning: never use the same phrase on two
  devices at once; the test wallet must live only on this phone.

### NEEDS-VALIDATION

- **C3 — Keystore wrap is under-specified.** §10 says "hardware-backed where
  available" + "gated by PIN/biometric" but does not fix: StrongBox vs TEE,
  `setUserAuthenticationRequired`, auth-validity window, invalidation when a new
  biometric is enrolled, or what the sealing password actually is (a user-chosen
  wallet password vs. the device credential). If the Keystore key can unwrap the
  sealing password without fresh user authentication, the Argon2id layer adds
  little against an attacker who escapes the app sandbox. *Validate at phase-3
  design; write the parameters into PROTOCOL.md before coding.*
- **C4 — "Auto-lock wipes it" needs a mechanism.** On Android/JNI this means:
  Rust side zeroizes seed/master/OTS keys on lock (see B1), Kotlin drops its
  references, and the process doesn't keep the unsealed wallet in a static.
  None of this exists yet to audit.
- **C5 — No rooted-device stance.** The doc is silent on root. On a rooted phone,
  the sandbox and (partly) Keystore guarantees weaken and `allowBackup=false`
  can be bypassed by root-level file reads. For a test wallet this is an
  acceptable risk *if stated*; the doc should state it. *Smallest fix:* one
  paragraph in §10 + an in-app warning if root is detected, before any real
  deposit is encouraged.

### Verified good

- `allowBackup=false` is already implemented (A), matching the design's intent
  even though §10 doesn't call it out.
- The architecture decision to reuse the upstream `Wallet` state machine via JNI
  rather than reimplement it (§10) is the single most important security choice
  in the project — it inherits D3 wholesale.

---

## D. Upstream wallet code (`orien-src/crates/net`, `crates/ledger`, `crates/crypto`)

### D1 — RNG: CONFIRMED sound

`random_seed()` is a thin wrapper over the OS CSPRNG:
`crates/net/src/keys.rs:16–19` — `getrandom::fill(...)`, panicking (fail-closed)
if the OS cannot provide randomness. Wallet creation (`keys.rs:274–275`),
sealing salt/nonce (`keys.rs:208–209`) all draw from it. The phrase itself is a
direct encoding of that 256-bit secret with an 8-bit BLAKE3 checksum
(`crates/net/src/phrase.rs:22–38`) — checksum is typo-detection only, same
strength as BIP39's for 24 words. No `rand` crate, no home-grown entropy.

### D2 — Sealed-wallet implementation: CONFIRMED sound, one tamper note

`crates/net/src/keys.rs:192–246`:
- Argon2id, memory 64 MiB, 3 passes, parallelism 1, 32-byte output
  (`ARGON_MEMORY`/`ARGON_PASSES`, `stretch()`), Version 0x13.
- Fresh 32-byte salt and fresh 24-byte nonce per seal, both from `random_seed()`
  (no nonce reuse across seals).
- XChaCha20-Poly1305 with the **account address as AEAD associated data**
  (`seal()`, keys.rs:205–224), so a sealed blob transplanted into another
  wallet file fails to open. `unseal()` rejects wrong nonce lengths and maps
  AEAD failure to `WrongPassword`.

*Hardening note:* `unseal()` trusts the `memory`/`passes` stored in the file
(keys.rs:236). Someone who can rewrite the wallet file could lower them and
weaken offline guessing against a *re-sealed* copy. Smallest fix (app side):
enforce minimum KDF parameters (≥ 64 MiB / ≥ 3) when opening a wallet.

### D3 — WOTS one-time-key reuse protection: CONFIRMED strong

`Wallet::sign()` (`crates/net/src/keys.rs:552–639`):
- Before any signature is returned, the order digest is recorded in
  `used`/`used_spares`, the signed order is stored as `pending`, and `save()`
  completes — the order literally cannot leave the process before the record
  is durable. If `save()` fails, `sign()` returns an error and no order.
- A different order under a used seq/leaf is a hard error; re-signing the
  *identical* order returns the stored pending order. Abandoned orders keep
  their key spent forever (`retire_pending()`, keys.rs:641–653, `0xff`
  sentinel). `adopt()` (keys.rs:670–708) only takes over orders verifiably
  signed by this wallet's own key that hand over to the correct next key.
- Durability is real, not aspirational: `save()` → `write_replacing`
  (`crates/net/src/store.rs:20–43`) writes a temp file (mode 0600), `sync_all`s
  it, renames, then syncs the directory — a crash/power cut leaves the old or
  the new state, never a rolled-back "key unused" state, on any filesystem
  that honors fsync (Android ext4/f2fs app-private storage does).
- Covered by an upstream unit test literally named
  `no_key_ever_signs_two_different_orders` (keys.rs tests), including
  reload-from-disk cases.
- Residual risk is *not* in this code: two concurrently running copies of the
  same wallet (multi-device, C2) can each sign before seeing the other. The
  state machine cannot fix that; only user discipline can.

### D4 — Validator trust model: authenticated objects over an unauthenticated wire

- The wire is **plain TCP, no TLS, no connection authentication**
  (`crates/net/src/wire.rs:1–3`, `client.rs:149` `rpc()`). A network attacker
  can observe (addresses, amounts — a privacy leak), delay, drop, or inject
  messages.
- But everything value-bearing is a signed object verified against the
  committee, which chains back to the genesis file:
  - Votes/confirmations are validator key-tree signatures, verified per-member
    with stake accounting and duplicate-vote rejection
    (`crates/ledger/src/genesis.rs:589–591` quorum = `3·stake > 2·total`;
    `verify_signed`/`stake_behind`, genesis.rs:621–656).
  - Certificates require >2/3 of stake (`verify_certificate`, genesis.rs:657–667);
    receipts additionally require >2/3 confirmations (`verify_receipt`,
    genesis.rs:671–679).
  - Checkpoints are accepted only if `close::verify_decided` passes against
    the *current* committee and the chain link matches (`Client::follow`,
    client.rs:417–467; `Head::advance`, client.rs:232–246). Even the DNS-name
    fallback for moved validators only accepts answers that verify back to
    genesis (client.rs:424–441).
  - Balances: `Client::proven()` accepts an account state only with a Merkle
    path matching the checkpoint state root (client.rs:471–484).
    `Client::account()` anchors the sequence number to that proven state; a
    validator claiming a higher seq must produce the previous payment's
    certificate *and* get it quorum-confirmed (`proves_seq`, client.rs:878–891)
    — the code comments name the exact attack this blocks ("a lying validator
    could trick a wallet into signing with a key meant for later").
- **Conclusion:** a MITM or a single rogue validator can **censor, delay, and
  spy — but cannot steal funds, forge a balance proof, or fake finality.**
  Orders are created and signed only by the wallet; an altered order fails its
  own signature. Theft requires either the wallet file/phrase, or control of
  >2/3 of validator stake.

### CONFIRMED (upstream/network risk, not our code)

- **D4a — The >2/3 guarantee currently rests on one physical host.** The live
  genesis (`genesis-mainnet.json`) lists 4 validators, equal stake
  750,000 ORN each, **all at 217.77.11.197, ports 7101–7104**. Quorum is 3 of
  4. Whoever compromises that single server controls >2/3 of stake and could
  forge certificates/checkpoints and fully deceive any wallet (fake finality,
  fake balances) — though even then they cannot extract phrases or forge user
  signatures for *new* orders. This is the project's real trust assumption and
  the strongest argument for keeping this wallet test-only with trivial
  amounts until the validator set decentralizes.

### NEEDS-VALIDATION

- **D4b — Displayed "spendable" balance is view-based, not proof-based.**
  In `Client::account()` (client.rs:803–871) the seq and signer are
  proof-anchored, but the spendable figure is a stake-weighted pick among
  validators' *unsigned* `AccountView` replies at that seq. An attacker who
  controlled the network path to enough endpoints could inflate the *displayed*
  balance (they cannot make an over-amount order final — validators reject
  those). *Validate in phase 3:* display the checkpoint-proven balance as the
  headline number and label current-epoch changes as pending/unproven; never
  let the explorer API or raw views drive send decisions (the design already
  intends this — PROTOCOL.md §6).

### Other upstream notes

- **No `unsafe` blocks** in the wallet code path reviewed (grep over
  `keys.rs`, `client.rs`, `wire.rs`, `phrase.rs`, `crypto/src/ots.rs`,
  `crypto/src/keytree.rs`, `crypto/src/hash.rs`): zero hits.
- Panics: non-test `unwrap`/`expect` exist (e.g. `Head::members(...).expect`
  in `Client::committee()`, client.rs:401–405). A panic is a crash (DoS), not
  a key leak — but across JNI it must be contained (B2).
- Scope-creep trap: `Wallet` also derives a **Solana secret** from the same
  seed (`solana_secret()`, keys.rs:262–264) for the official wallet's swap
  features. Our bridge must never expose it — keep the JNI surface at the
  ~10 wallet functions PROTOCOL.md §10 promises.
- Unsealed default: see Must-fix #1 — `Wallet::create`/`from_master`
  (keys.rs:274–310) build the wallet with `sealed: None`, and `save()`
  (keys.rs:364–400) then writes `master` and `seed` as **plain hex** into the
  wallet file. Sealing happens only when `set_password()` is later called.

---

## E. VM-side hygiene

### Verified good

- Secret-bearing files are mode **600**: `test-wallet/home/.orien/wallet` and
  `test-wallet/wallet-new-output.txt` (both `-rw-------`, owner root).
- The project root is **not a git repository** (`git status`: not a repo), so
  there is no accidental-commit path for the test wallet; `orien-src/` is a
  public upstream clone and contains none of our wallet material. No
  `.gitignore` exists or is needed under the project root today.
- `build-apk.sh` and `verify_derivation.py` contain no embedded secrets; the
  script reads the phrase from the file above (by design, phase 1).
- PROTOCOL.md mentions the test wallet's address only in truncated form and
  contains no phrase or key material (verified by reading + strings scan).

### CONFIRMED (contained, test-only)

- **E1 — The throwaway test wallet exists on this VM in plaintext, twice.**
  `test-wallet/home/.orien/wallet` is an **unsealed** wallet file: JSON keys
  `master` and `seed` present in plain hex, `sealed` absent (verified by key
  inspection — values not reproduced here). Separately,
  `test-wallet/wallet-new-output.txt` (mode 600) holds the **plaintext
  24-word recovery phrase** of that same test wallet (location and type only,
  per review rules). Impact today: nil — the wallet is empty (0 ORN, verified
  against the explorer in phase 1) and was created for exactly this purpose.
  The risk is purely habitual: this pattern must never be repeated for a
  wallet holding funds. *Fix:* delete `wallet-new-output.txt` once derivation
  verification is no longer needed, and seal or delete the test wallet file
  when phase-2 testing wraps up.
- **E2 — Project directories are group-readable** (`drwxrws--- root:nogroup`,
  files mostly 660). Any process running under the `nogroup` group can read
  project files. The two secret-bearing files are 600, so the exposure is
  limited to non-secret material today — but if a future wallet file or
  keystore is ever written with default permissions under this tree, it would
  be group-readable. *Fix:* keep the 600 discipline (upstream
  `write_replacing` already forces 0600) and never store the release keystore
  under this tree.

---

## Must-fix before real funds (prioritized)

1. **Seal-at-creation invariant.** The app must create the wallet and set its
   password in one uninterrupted step, then verify the on-disk file actually
   contains `sealed` and no plaintext `seed`/`master` before doing anything
   else. Never let an unsealed Orien wallet file exist on the phone (D2/E1
   show the upstream default writes plaintext). Also enforce minimum Argon2id
   parameters when unsealing (D2 note).
2. **Real release build.** `debuggable=false`, private release keystore
   (stored outside the project tree, mode 600, backed up as a secret),
   v2+ signing, and an `aapt` check of the final APK before it is installed
   (A1/A2).
3. **Pin the genesis.** Embed `genesis-mainnet.json` in the APK and verify
   the network id at startup; no runtime fetch-and-trust (C1). Everything in
   D4 depends on this one file being genuine.
4. **Specify and implement the Keystore wrap properly** (C3/C4/B1):
   hardware-backed key, user-authentication required per unlock, invalidation
   on biometric enrollment change, defined auto-lock timeout, and `zeroize`
   of *all* Rust-side secrets (including derived OTS keys) on lock. Add
   `panic = "abort"` / `catch_unwind` at the JNI boundary (B2).
5. **Phrase-screen protections, verified in code** (B3): FLAG_SECURE, no
   clipboard, no keyboard-learning/autofill on phrase entry, phrase rendered
   from Rust on demand and cleared on lock/background.
6. **Balance honesty in the UI** (D4b): headline balance = checkpoint-proven
   balance; current-epoch movements labeled unproven; explorer API strictly
   display-only.
7. **Multi-device warning** (C2) in the create/restore flow, and keep the
   upstream `Wallet` state machine byte-for-byte unmodified (D3).
8. **VM cleanup:** delete the plaintext test phrase file (E1) when phase 1's
   verification is retired; the test wallet stays zero-value forever.
9. **Root stance** (C5): document it in PROTOCOL.md §10 and warn in-app if
   root is detected before any non-trivial deposit.

## NOT covered by this review

- **Phase-2 JNI bridge final code** — it was being written concurrently; the
  reviewed `lib.rs` is a snapshot and no compiled `.so` existed to inspect
  (symbols, exported functions, embedded strings of the `.so` are unchecked).
- **On-device behavior** — nothing was run on a phone or emulator: Keystore
  hardware backing on Wiie's actual device, fsync durability on its flash
  filesystem, FLAG_SECURE effectiveness, and biometric flows are all untested.
- **A line-by-line cryptographic audit of `ots.rs` / `keytree.rs` / merkle
  internals** — reviewed here through parameters, usage, verification call
  sites, and upstream tests, not as a formal proof audit.
- **The official Tauri GUI wallet** (`apps/wallet`) — not used by this app.
- **Validator server-side code and live-network operations** — only the
  client-visible trust model and the genesis facts were assessed (D4a is an
  observation from the genesis file, not an audit of that host).
- **Solana swap / market / vault code paths** in `orien-net` — excluded from
  the app by design; flagged only where they touch the wallet API surface (D).
- **The mining wallet on this VM** (`~/.orien/`) — out of scope by the task's
  own rule; untouched.
