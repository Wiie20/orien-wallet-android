# Security Review #2 — Orien Android Wallet (re-audit, phase 3a gate)

**Date:** 29 Nov 2026 (WIB) · **Scope:** the real wallet code and the real built APK —
`jni-bridge/src/lib.rs` (800 lines, final phase-2+3a state), `app/` Kotlin source,
and `orien-wallet-phase3a.apk` (2,598,392 bytes, SHA-256
`83279190…a83cab3`, package `id.wiie.orienwallet`, versionName 0.2.0).
**Purpose:** the gate Wiie ordered before this APK may be handed to him for
installation on his phone ("Jangan lupa audit lagi biar apk nya aman di hp gua").
**Method:** fresh-eyes source review (builder claims re-verified, not trusted),
independent `aapt`/`apksigner`/`llvm-nm` inspection of the APK, a whole-APK byte
scan using the phase-1 test wallet's secret material as in-process patterns
(values never printed), and an independent re-run of the bridge test suite.
**Prior audit:** `SECURITY-REVIEW.md` (phase 1: design + skeleton). No seed
phrase, password, or private key value appears anywhere in this document.

## Verdict: **PASS-WITH-FIXES**

The wallet code itself is sound: seal-at-creation, the Argon2id floor, phrase
handling, genesis pinning, and balance integrity all verify against the code and
the built artifact, and the bridge test suite passes independently (3/3). Three
small, cheap fixes — all in the exact "seed gak bocor" blast radius — are
required before this APK is handed over for test install. They are listed first
below. Nothing found is architectural; none requires redesign.

---

## Required fixes before test install (blockers for THIS handover)

### F1 — The APK to be installed is debuggable and signed with the public Android Debug key (Medium, confirmed)

Evidence (independent re-check, not the builder's numbers):
- `aapt dump badging orien-wallet-phase3a.apk` prints `application-debuggable`;
  the compiled manifest has `android:debuggable = 0xffffffff` (true).
- `apksigner verify --print-certs`: signer DN `C=US, O=Android, CN=Android
  Debug`, cert SHA-256 `8fa6c6a2…f0579ce` — the debug certificate that is
  identical on every developer machine in the world.
- Cause: `app/app/build.gradle.kts` has no release signing config; the shipped
  artifact is the Gradle `debug` build.

Why it matters on Wiie's phone: a debuggable app lets anyone with brief
physical access and USB debugging read (and write) the app's private files via
`run-as` — that is the sealed wallet file (then it is down to his password vs.
Argon2id) and any stale temp file (F2). The public debug key also destroys
update authenticity: anyone can build a same-package "update" that Android
will accept as this app's own successor if Wiie is ever tricked into
installing it.
*Fix (minutes of work, already specced as must-fix #2 in audit #1):* produce
a `release` build — `debuggable=false` by construction — signed with a locally
generated private keystore stored **outside** the project tree, mode 600, and
re-verify the final APK with `aapt`/`apksigner` before handover. The keystore
backup is itself a secret; losing it means future updates need an uninstall
first (acceptable for a test wallet, and worth one line in the handover note).

### F2 — A crash during create/restore can leave a PLAINTEXT wallet temp file on the phone forever (Low, confirmed)

Evidence: `jni-bridge/src/lib.rs:199–219` (`build_new_wallet`) creates the
wallet at `.{WALLET_FILE_NAME}.tmp-<random>` inside the files dir;
`Wallet::from_master` writes it **unsealed** (upstream behaviour, audit #1),
`set_password` then re-saves it sealed, `verify_sealed_file` re-reads and
checks it, and only then is it renamed to `wallet`. The failure path deletes
the temp (`lib.rs:215–218`) — but only if the function returns. If the
*process dies* inside the window (app killed, battery, crash — the window
includes the seconds-long Argon2id sealing run), the plaintext temp persists
in the app-private dir indefinitely. Nothing ever cleans it up: grep confirms
the only `remove_file` for the temp is that one failure path, and neither the
bridge nor the Kotlin side sweeps stale `.wallet.tmp-*` files at startup. In
the restore case that temp holds the master secret of the restored wallet —
exactly the material that must never sit unsealed on the phone.
Mitigations already present: the temp is inside the app-private dir, written
by upstream `write_replacing` at mode 0600, and the **final** path never holds
a plaintext wallet (verified — §1 below). The exposure is latent: reading it
needs a sandbox escape (root, or `run-as` — see F1).
*Fix:* at startup (e.g. inside `nativeHasWallet` or a dedicated init call),
delete any `.wallet.tmp-*` files in the files dir before doing anything else.
Five lines; closes the only path by which unsealed key material can persist
on the phone beyond the creation moment.

### F3 — The app open path accepts an UNSEALED wallet file, and upstream then ignores the password (Low, confirmed)

Evidence: `core::enforce_kdf_floor` (`lib.rs:138–160`) returns `Ok(())` when
the file has no `sealed` member ("an unsealed wallet file has no KDF to
check"). Upstream `Wallet::open` (`orien-src/crates/net/src/keys.rs:314–327`)
only unseals when `sealed` is present; with no `sealed` it loads the
plaintext `seed`/`master` fields and **never looks at the supplied password**.
So a wallet file substituted into the files dir in unsealed form would open
with any password. (The reverse tamper — adding plaintext fields *alongside*
a real seal — does not work: upstream overwrites the plaintext fields with
the unsealed secret, keys.rs:323–324; and a weakened-KDF seal is refused by
the floor, §2 below.)
Impact bound: an attacker must already write to the app-private dir (root /
`run-as` / sandbox escape), and to substitute the *user's* wallet they would
need the user's seed — which they don't have. Realistic outcomes are wallet
substitution (a different, visibly different address — data loss/confusion)
rather than theft. Still, this app **only ever creates sealed files**, so
accepting an unsealed one buys nothing and removes the password from the loop
entirely.
*Fix:* in `open_wallet` (the single funnel — verified, §2), refuse any file
whose JSON lacks a `sealed` member. Three lines next to F2's change.

---

## Verified — the phase-3a claims hold up

### 1. Seal-at-creation (§14.1) — VERIFIED

Trace of `nativeCreateWallet`/`nativeRestoreWallet` → `core::create_wallet` /
`core::restore_wallet` → `core::build_new_wallet` (`lib.rs:186–219`):
create/restore build at a random temp path **inside the app-private files
dir** (Kotlin passes `filesDir.absolutePath`, `MainActivity.kt:63`); the
password is set on the temp wallet, re-saving it sealed; `verify_sealed_file`
(`lib.rs:162–178`) then re-reads the file **from disk** and requires: a
`sealed` blob present, `seed` absent-or-empty, `master` absent-or-null, and
an `address` present; only then `std::fs::rename` (same directory → atomic)
moves it to `wallet`, and the wallet is re-opened from the final path (which
also proves the password unseals). Any error removes the temp file. The final
path is never written unsealed. Overwrite is refused up front
(`lib.rs:201–203`: "a wallet already exists on this device") — and the host
test asserts it. The one hole in the story is the process-death window, F2.

### 2. Argon2id floor (§14.2) — VERIFIED, one gap (F3)

`core::enforce_kdf_floor` (`lib.rs:138–160`) parses the stored seal and
refuses memory < 64 MiB (65,536 KiB) or passes < 3, and refuses a seal whose
parameters are missing/mistyped. It runs before **every** unseal: the only
production `Wallet::open` call in the bridge is inside `core::open_wallet`
(`lib.rs:169`), which calls the floor first, and both entry points that open
an existing wallet (unlock, and the re-open at the end of create/restore)
funnel through it. `Wallet::peek` does not unseal; `Wallet::load` appears
only in `#[cfg(test)]` code and is not in the shipped `.so`. The host test
tampers a genuine sealed file down to 1 MiB / 1 pass and the open is refused
with the floor error before unsealing — I re-ran that test myself (§8). The
remaining gap is the no-`sealed`-at-all route, F3.

### 3. Secret hygiene in the bridge — VERIFIED, with notes

- **Panic containment:** every JNI export routes through `jni_json` /
  `jni_bool`, both of which wrap the body in `catch_unwind(AssertUnwindSafe)`
  (`lib.rs:324–347`); the spike export has its own `catch_unwind`
  (`lib.rs:610–621`). A no-payload panic hook is installed once by both
  helpers (`lib.rs:71–76`) — panic messages never reach logcat.
  *Note (informational):* `nativeCreateTestAddress` does not call
  `install_panic_hook()` itself; in practice the hook is installed by the
  first helper call (`nativeHasWallet` runs at startup) before this export
  can be reached, the 3a UI never calls it, and it only ever touches an
  ephemeral, worthless secret.
- **Zeroizing coverage:** the master secret is `Zeroizing` in both create
  (`lib.rs:228`) and restore (`lib.rs:242`); the account seed and both
  derived secret streams in the spike path are `Zeroizing` plus
  overwrite-before-drop with `black_box` for the upstream OTS `SecretKey`
  and spare `KeyTree` (`lib.rs:585–601`). Passwords and the restore phrase
  are wrapped in `Zeroizing` immediately after crossing JNI in every export
  that takes them (`lib.rs:440, 476–483, 515`). The created phrase is held
  in `Zeroizing` and returned exactly once (§4).
- **No logging of anything:** grep over bridge + Kotlin finds no
  `println!`/`eprintln!`/`dbg!`/`log::` and no `Log.*`/`println` — there is
  no logging code at all, so there is no log channel for secrets to leak
  through.
- **Known limits (documented by the builder, confirmed real, accepted for
  now):** the JSON reply string that carries the phrase at creation is a
  plain Rust `String` (freed, not scrubbed) and becomes a JVM `String`;
  Kotlin likewise holds the typed password/phrase as JVM strings; upstream
  `Wallet` keeps its seed in plain struct fields with no wipe-on-drop, so
  `nativeLock` drops the wallet (memory released, not scrubbed). These are
  platform/upstream limitations, recorded in PROTOCOL.md §15 — they matter
  against memory-forensics attackers, not against the realistic threat
  model of a test wallet on the owner's phone.

### 4. Phrase handling — VERIFIED

- Create: the phrase is generated inside Rust, returned **once** in the
  create reply (`lib.rs:449`), held by Kotlin only in `pendingPhrase`
  during the create flow, and cleared the moment the word-check passes
  (`MainActivity.kt:333`). Nothing phrase-shaped is persisted anywhere:
  no SharedPreferences anywhere in the app (grep: none), no file writes in
  Kotlin at all (grep: none).
- Restore: validation is upstream `phrase::from_words` (checksum enforced)
  inside `core::restore_wallet` (`lib.rs:241–246`); the restore reply
  contains address/account/nextSeq only — the phrase is never returned.
  A bad phrase fails inside `from_words`, **before** `build_new_wallet` is
  called, so failed restores leave no wallet file; the host test asserts
  exactly that (non-list words, wrong count, checksum-breaking swap all
  refused, no file left) — re-run by me, §8.
- The create flow's 3-word re-entry check uses Kotlin's default `shuffled()`
  — a UX check, not a cryptographic one; fine as such.

### 5. Genesis pinning + balance integrity — VERIFIED

- Genesis is compile-time embedded: `include_str!("../../genesis-mainnet.json")`
  (`lib.rs:55`), parsed and `validate()`d on every use via `pinned_genesis()`.
  I verified the source file's SHA-256 is
  `6b49dd08d9e6a81600c80ed5d792c3ec2e9ba5eb7945d283f9ce9c9a63234b58` and that
  the **exact 1,352 bytes appear verbatim inside the shipped `.so`**. There
  is no runtime genesis fetch anywhere: no `load_genesis`/HTTP in bridge or
  Kotlin (grep: only a doc comment); the bridge has no HTTP client dependency
  at all.
- Balance: `core::fetch_balance` (`lib.rs:292–308`) builds `Client` from the
  pinned genesis and the headline figure is `status.proven` — the
  checkpoint balance carrying a Merkle proof against the checkpoint state
  root. The UI renders `provenUnits` as the big number and shows the
  quorum-agreed `spendableUnits` only as a "±X since the checkpoint (not
  yet settled)" note (`MainActivity.kt:451–476`). The explorer API is not
  referenced anywhere in the code (grep: only comments saying it is unused).

### 6. Kotlin UI — VERIFIED, with notes

- **FLAG_SECURE:** the `show()` helper sets `FLAG_SECURE` for exactly the
  phrase-display, word-check, and restore screens (`MainActivity.kt:140–152`,
  call sites `secure = true` at lines 277, 319, 353) and clears it elsewhere.
  *Note (low, hardening):* the password-entry screens (create-password,
  unlock) are not FLAG_SECURE. The fields are masked password fields, so a
  screenshot/recents thumbnail shows dots, not characters — acceptable, but
  setting FLAG_SECURE there too is free.
- **Clipboard:** the only clipboard call in the app copies the **address**
  (`MainActivity.kt:412–415`). The address `TextView` is user-selectable —
  it is the public address, by design. The phrase never touches the
  clipboard; the phrase grid is plain `TextView`s without selection.
- **Restore field:** `TYPE_TEXT_FLAG_NO_SUGGESTIONS`,
  `IMPORTANT_FOR_AUTOFILL_NO`, long-press consumed, and a selection action
  mode callback that refuses to create the toolbar carrying Paste
  (`MainActivity.kt:363–378`). Password fields also set
  `IMPORTANT_FOR_AUTOFILL_NO`. *Needs-validation (platform residual):* an
  IME's own clipboard/suggestion features live outside the app's control;
  behaviour on Wiie's actual keyboard cannot be verified from here. This is
  the standard residual every mobile wallet carries.
- **Auto-lock:** `onStop` calls `nativeLock()` unconditionally
  (`MainActivity.kt:77–85`); `onResume` bounces a locked HOME screen to the
  unlock screen (`:87–91`); the Lock button does the same. *Note (low):*
  `nativeGetBalance` holds the bridge's state mutex across blocking
  validator network I/O (`lib.rs:541–560`), so an `onStop` lock call can be
  *delayed* (not prevented) until an in-flight refresh finishes or times
  out; symmetrically, a create/restore that completes just after `onStop`
  fired will store its wallet into the state after the lock ran. Both are
  seconds-scale races in a test app — record for 3b (don't hold the state
  lock across network I/O), not a test-install blocker.
- **Storage:** the wallet file lives only at `filesDir/wallet` (Kotlin
  passes `filesDir`; the bridge writes nothing anywhere else). No secrets
  in SharedPreferences (none used), logs (none emitted), or intents (none
  sent).
- **Honest Keystore labelling:** the deferred Keystore/biometric layer is
  NOT faked. First-run and password copy states plainly that the typed
  password *is* the seal password ("This password seals the wallet file on
  this phone… You will type it to unlock. There is no password reset"),
  and the class doc + PROTOCOL.md §15 record Keystore/biometric as a later
  phase. The multi-device warning from audit #1 (C2) is present on the
  first-run screen.

### 7. The APK itself — VERIFIED (independent inspection)

Artifact: `orien-wallet-phase3a.apk`, 2,598,392 bytes, SHA-256
`83279190dc23c590ffd429f2df76037040281658717ef905944d8ad1ba83cab3`.
- Badging: `id.wiie.orienwallet`, versionCode 2 / 0.2.0, minSdk 26,
  targetSdk 34, native code arm64-v8a only. Permissions: **INTERNET only**.
  Compiled manifest: `allowBackup = false`; the only component is
  `MainActivity`, `exported = true` solely as MAIN/LAUNCHER; no services,
  receivers, providers, or deep links. `debuggable = true` → F1.
- Signing: v2 signature by the public Android Debug certificate → F1.
- `.so` ↔ DEX agreement: the packaged `lib/arm64-v8a/liborien_bridge.so`
  (SHA-256 `1f1535fe…a208b00ea`) is byte-identical to the cargo release
  build in `jni-bridge/target/aarch64-linux-android/release/`. Its dynamic
  exports are exactly the 9 JNI functions declared in `OrienBridge.kt`
  (all 9 names also present in the DEX) plus one benign blake3 C symbol
  (`blake3_compress_in_place_portable` — informational hygiene only; a
  version script could hide it).
- **Secret scan (whole APK, extracted contents + raw bytes):** patterns
  were the phase-1 test wallet's master and seed (each as hex string and
  as raw bytes), the test wallet's 24-word phrase line, the test wallet's
  address, and the VM mining wallet's address (derived in-process from
  its wallet file via the phase-1 Python derivation; the derivation
  self-check — recomputed account seed equals the seed recorded in that
  file — passed, so the pattern is genuinely the mining address). Pattern
  values were never printed. **Result: every pattern absent from every
  file in the APK.** The test wallet's master/seed hex, present in
  plaintext on this VM (audit #1, E1), did not make it into the artifact.
- **Phrase-shape scan:** no individual string in any DEX is a run of ≥8
  wordlist words; no phrase-like string exists in the `.so` either. The
  `.so` contains the upstream 2,048-word list verbatim, in order — that is
  the public BIP39 wordlist (`words.txt`), not a secret.

### 8. Bridge test suite — independently re-run: 3/3 PASS

`cargo test --offline` in `jni-bridge/` with the project's cached toolchain
(RUSTUP_HOME/CARGO_HOME under `toolchain/`), run by me, not quoted from the
builder: `create_seal_verify_reopen_roundtrip` ✔,
`restore_reproduces_phase1_test_wallet_address` ✔,
`bad_phrases_are_rejected` ✔ — 3 passed, 0 failed (61 s wall including
compile). These tests exercise the exact `core` functions the JNI exports
call, and between them they evidence: on-disk sealed format after create,
wrong-password refusal, KDF-tamper refusal by the floor, restore
reproducing the official CLI's phase-1 address, overwrite refusal, and
bad-phrase refusal leaving no file.

### 9. The accepted-for-now question: debug-signed + debuggable for THIS install

Wiie's intended use: sideload onto his own phone, a **new** wallet, trivial
test amounts, phrase on paper. Weighed strictly for that use:
- The realistic attack the debug build enables is `run-as` extraction of
  the sealed wallet file (and any F2 temp) by someone with the phone in
  hand and USB debugging on — after which everything rides on his password
  vs. Argon2id (64 MiB / 3 passes is a real cost per guess, but a weak
  8-character password is not a strong vault).
- The debug key being public also means signature continuity — Android's
  only update-authenticity check — is worthless for this app.
- Against that: the amounts are trivial, the wallet is new, and the phrase
  (the real master key) never touches the phone's storage unsealed in
  normal operation.
**Recommendation: do not hand over this debug build.** Not because a test
wallet would be reckless with it, but because the fix is minutes of work
and removes the single most realistic extraction path — for a gate whose
whole point is "aman di hp gua", shipping the one build type Android
documents as not-for-distribution is the wrong default. Build the release
APK (F1), add the two three-to-five-line bridge fixes (F2, F3) in the same
pass, re-run the §7 checks on the new artifact, and *that* APK is the one
to install.

---

## Blockers for real funds (later — NOT blockers for the test install)

1. **Keystore/biometric wrap (§14.3)** — still deferred and honestly
   labelled; before real funds: hardware-backed wrap key, per-use user
   authentication, invalidation on biometric enrollment change, and the
   auto-lock/Keystore interaction specified and implemented.
2. **Release-signing as a permanent pipeline** — keystore backup discipline
   (it is now a wallet-grade secret), R8/shrink + native symbol stripping,
   and an `aapt`/`apksigner` check as a standing pre-install step.
3. **On-device verification** — nothing in phases 1–3a has run on a phone
   or emulator. FLAG_SECURE effectiveness, Argon2id timing, fsync
   durability on the phone's flash, QR rendering, and the auto-lock races
   in §6 are all unverified on-device. The test install is the first
   device test; treat its results as audit input.
4. **Send flow (phase 3b) needs its own audit before it ships** — signing
   is where one-time-key discipline becomes user-facing (pending-order
   recovery, never re-sign), and the state-mutex-across-I/O pattern noted
   in §6 must not be repeated on the sign path.
5. **Root stance** — still undocumented (audit #1, C5). On a rooted phone
   the sandbox assumptions behind F1–F3 weaken; state the stance and warn
   in-app before any non-trivial deposit.
6. **Upstream trust ceiling (audit #1, D4a)** — all four validators sit on
   one physical host; quorum guarantees reduce to that host's security.
   Not our code and not fixable here; it caps what this wallet should
   ever hold, regardless of app quality.
7. **Password strength is user-chosen** — the app enforces ≥ 8 characters
   only. With the sealed file as the last line of defence, a weak password
   is the weakest link; consider a strength meter / longer minimum before
   real funds.

## Needs-validation (hypotheses, no severity assigned)

- IME/keyboard handling of typed phrase words on Wiie's actual device
  (§6) — platform behaviour, not observable from this VM.
- Whether USB debugging is enabled on Wiie's phone, which decides how
  practical the F1 `run-as` path is in his specific case (the fix is
  recommended regardless).
- On-device fsync/flash behaviour for the upstream persist-before-sign
  discipline on the phone's filesystem (inherited from audit #1; matters
  once sends exist, i.e. 3b).

## NOT covered by this review

- The phase-3b send flow — it does not exist yet.
- Anything running on a real device or emulator — none was available.
- A line-by-line cryptographic audit of `ots.rs`/`keytree.rs` internals
  (unchanged from audit #1's scope).
- The VM's own wallets and miner (out of scope; the mining wallet file was
  read only to derive a scan pattern in-process, its contents untouched
  and unprinted).
- The phase-2 APK and skeleton APK — superseded by the phase-3a artifact
  reviewed here.
