# Security Review #3 — Orien Android Wallet (phase 3b gate: send + no-lock)

**Date:** 29 Nov 2026 (WIB) · **Scope:** everything new in phase 3b —
`jni-bridge/src/lib.rs` (2,029 lines, final 3b state), the Kotlin app
(`MainActivity.kt` 1,665 lines, `ScanActivity.kt`, `OrienBridge.kt`,
manifest), and the shipped artifact `orien-wallet-release-v030.apk`
(2,664,855 bytes, SHA-256
`54b6f6e1ffb655e8a89ddcab4bc03589d045120b932c576336d2b98b8c1230b0`,
package `id.wiie.orienwallet`, versionCode 4 / versionName 0.3.0).
**Purpose:** the gate before v0.3.0 may be handed to Wiie — the first
build that can **send** ORN, and the first built to his no-lock order.
**Method:** fresh-eyes source review (builder claims re-verified, not
trusted), independent `aapt`/`apksigner`/`llvm-nm` inspection of the
APK, a whole-APK byte scan using secret material from four local
wallet fixtures as in-process patterns (values never printed), and an
independent re-run of the bridge test suite.
**Prior audits:** `SECURITY-REVIEW.md` (phase 1), `SECURITY-REVIEW-2.md`
(phase 3a gate). No seed phrase, password, or private key value appears
anywhere in this document.

## Verdict: **PASS-WITH-FIXES**

The send path — the critical new surface — verifies sound: exactly one
signing site, all state transitions inside upstream `Wallet`/`Client`,
double-pay structurally prevented in the bridge (not just in the UI),
resume that never signs, and an end-to-end devnet send I re-ran myself
(8/8 tests pass). The owner-ordered no-lock design is implemented
exactly as ordered, with no additional leakage beyond the accepted
plaintext wallet file. One small confirmed defect — the smoothness
cache survives a wallet delete and can briefly show the *deleted*
wallet's balance/pending banner on a recreated wallet — must be fixed
before handover (one line). It cannot move funds or leak secrets; it
is a money-display integrity bug, and the fix is trivial.

**Owner-accepted design (NOT findings):** no lock at all, wallet file
unsealed in app-private storage, no auto-lock, show-phrase without
re-auth — Wiie's explicit, informed choice of 29 Nov 01:31 WIB for a
test wallet (PROTOCOL.md §17), superseding §14.1 and audit #2's F3 for
this app's own file. This review verified the implementation matches
the order and adds no leakage beyond it; it does not re-litigate the
choice, and the choice does not transfer to any future wallet holding
real funds.

---

## Required fix before handover

### F1 — Smoothness cache is not cleared when the wallet is deleted; a recreated wallet briefly displays the deleted wallet's data (Low, confirmed)

Evidence: the `cache` SharedPreferences are written at six sites
(`MainActivity.kt:843–856, 1068, 1202, 1319, 1346` — keys `balance`,
`balanceAt`, `pending`, `history`) and **never cleared or keyed by
address anywhere** (grep: no `prefs().edit().clear()`, no `.remove(`).
The delete flow (`showDeleteConfirm`, `MainActivity.kt:556–591`)
clears only the in-memory fields `walletAddress`/`lastPending`. So
after Settings → "Delete wallet & start over" (or the migration
screen's start-fresh) followed by creating/restoring a **different**
wallet, `renderCachedHome()` paints the deleted wallet's cached
balance as "Available to spend", its history is offered on the
Activity screen, and — if the deleted wallet had a signed-but-unfinal
payment — its pending banner renders with a "Finish this payment"
button (whose resume then fails harmlessly in the bridge: the new
wallet has no such payment).

Impact bound: confusion, not theft. The bridge never reads the cache;
quotes, sends, and resumes are computed from the loaded wallet and
live validator state, so no funds can move on stale data, and the
paint self-corrects as soon as the background refresh lands (seconds).
The cached data is also the user's own prior wallet's *public* chain
data, in app-private preferences — no secret is involved. Still, a
wallet that can show someone-else's (here: a previous wallet's)
balance under "Available to spend" fails the honesty bar this project
has held since §14.5, and the fix is one line.
*Fix:* clear the cache in the delete path —
`prefs().edit().clear().apply()` alongside the `nativeDeleteWallet`
call in `showDeleteConfirm` (both delete routes pass through it) — or
key every cache entry by wallet address and ignore mismatches on
paint. Rebuild, re-verify badging/signature/`.so` hash on the new
artifact, and it is the one to hand over.

---

## Verified — the phase-3b claims hold up

### 1. Send path (the critical surface) — VERIFIED

- **Upstream-only signing/submission.** Grep over the bridge: exactly
  one `.sign(` call site (`lib.rs:791`, inside
  `core::send_payment_full`), one `Client::pay` funnel
  (`finish_payment`, `lib.rs:624`), plus `adopt`/`confirm`/`forget` —
  all upstream `Wallet`/`Client` methods. No hand-rolled WOTS, no
  modified state transitions, no `solana_secret` or any other
  out-of-scope upstream surface (grep: none). `orien-src/` is a clean
  git checkout (no local modifications). Persist-before-sign is
  upstream's and untouched (audit #1, D3): `Wallet::sign` durably
  records the order and the spent key before returning.
- **Unknown-outcome handling — no re-sign path exists.** After any
  `TransferError`, `finish_payment` returns `Pending` and the signed
  order stays in the wallet file. Every route forward was traced:
  `nativeResume` → `resume_payment_on` contains **no** `.sign(` call —
  it adopts (only orders verifiably signed by this wallet's own key,
  upstream `adopt`) and re-runs `Client::pay` on the *same* order.
  A fresh `nativeSend` first runs `settle_earlier` (a pending order
  whose number has been used is confirmed final in the wallet; if it
  *is* the payment now asked for — same kind/to/amount — the send
  reports it final instead of paying twice, `lib.rs:714–729`), then
  the unfinished-list logic: exactly one unfinished payment that
  matches the request → finish *it*; any other unfinished payment →
  `Blocked`, nothing signed. The UI mirrors this honestly: the
  pending and blocked result screens and the home pending banner
  offer only "Finish this payment" (`nativeResume`) — there is no
  "send again" button anywhere on those screens, and `openSend()`
  itself routes to the pending screen while a payment is unfinished.
  (The UI gate uses `lastPending`, which is populated by refresh; in
  the brief cold-start window before refresh lands, the send form is
  reachable — but the bridge guard above is the real barrier and it
  does not depend on UI state. All bridge calls are also serialized
  by the single state mutex, so two sends cannot interleave.)
- **Settle-earlier and foreign-lock logic — no bypass found.**
  `settle_earlier` only confirms a wallet-file pending order whose
  seq is strictly below the validators' account seq. The
  foreign-lock refusal (`lib.rs:738–746`) runs before *every* branch
  that can sign: any validator lock whose digest no unfinished
  own-signed payment explains → refuse to sign. `drop_cancelled`
  forgets only a pending order a checkpoint provably retired
  (signer-mismatch check in `retired`), and upstream `forget` keeps
  the key marked spent.
- **Fees and overdraw.** `payment_fee` is `genesis.fee.on(Payment,
  amount)` from the compile-time pinned genesis (the shipped `.so`
  contains the genesis bytes verbatim; file SHA-256
  `6b49dd08…34b58`, re-verified by me) — the same rule `Wallet::sign`
  enforces via `accept_fee(genesis.fee)`. The pre-sign balance check
  refuses when `spendable < amount + fee` (i128 arithmetic,
  `lib.rs:750`). `max_sendable` is a fixed-point iteration over
  u64/u128 with a belt-and-braces fit loop — no floats anywhere in
  the money path (Kotlin converts user input with `BigDecimal`,
  scale ≤ 9 enforced, `toBigIntegerExact`; grep confirms no
  `Double`/`toDouble` in amount handling). The fee-schedule test
  pins the edges (min 0.000001 ORN, 0.1%, cap 1 ORN) — re-run by me,
  §8.

### 2. No-lock implementation — VERIFIED, exactly as ordered

- Create/restore call upstream `Wallet::from_master` directly at the
  final path in `filesDir` (`build_new_wallet`, `lib.rs:169–181`):
  unsealed upstream default format, overwrite refused, atomic write
  via upstream `write_replacing`. No bridge temp file is created.
- The normal open path is `Wallet::load` (no password). A sealed
  file fails upstream with `OpenError::NeedsPassword`, mapped to the
  stable `"wallet is sealed"` error that routes the UI to migration.
- **No password prompt exists anywhere except the migration
  screen**: `passwordField` has exactly one call site
  (`MainActivity.kt:534`); `nativeUnlock`/`nativeLock`/
  `nativeIsUnlocked` are gone from both the Kotlin declarations and
  the bridge (grep: zero references); there is no `onStop`/`onPause`
  override at all (only a comment recording the owner's decision),
  so no stale lock state can strand the wallet.
- Show-phrase (`nativeShowPhrase` → `core::show_phrase`) returns the
  loaded wallet's words with no re-auth, as ordered — and still:
  FLAG_SECURE screen (`showViewPhrase`, `secure = true`), rendered
  as non-selectable `TextView`s, never on the clipboard (the only
  clipboard *write* in the app copies the address,
  `MainActivity.kt:728`), never persisted (fetched fresh per view;
  the create-flow `pendingPhrase` is nulled after the word check),
  never logged (no logging code exists anywhere in the app or
  bridge — grep: none).

### 3. Migration — VERIFIED

- Detection: `wallet_is_sealed` reads the stored JSON and checks for
  a non-null `sealed` member; a missing/damaged file reads unsealed
  here and the open paths produce the real error.
- Wrong password: `migrate_wallet` opens via `open_wallet_sealed`
  (Argon2id floor first — `enforce_kdf_floor` with the §14.2 values,
  retained for this one path) and upstream `Wallet::open`; a wrong
  password fails inside `unseal` **before any write** — the file is
  untouched and still sealed, the prompt returns next launch. The
  migration test asserts exactly this — re-run by me, §8.
- Correct password: `set_password(None)` → upstream `save()` →
  `write_replacing` (temp file, fsync, rename, directory sync), so a
  crash mid-migration leaves either the sealed original or the
  finished unsealed file — never a truncated wallet. The bridge then
  re-reads the file from disk and errors if a seal is still present.
- "Start fresh": reachable only through `showDeleteConfirm`, whose
  copy names the consequence ("can only be recovered from the
  24-word phrase on paper… the ORN is gone for good") behind a
  dedicated danger button; `nativeDeleteWallet` removes the wallet
  file, sweeps temps, and drops the loaded wallet from bridge state.
  (That this path must also clear the smoothness cache is F1.)

### 4. Smoothness cache — VERIFIED public-only (one defect: F1)

Every value written to the `cache` SharedPreferences is a verbatim
bridge JSON reply: `balance` (address, proven/spendable units, seq,
epoch, validator counts), `pending` (seq, recipient, amount, fee,
can-finish/locked flags), `history` (chain activity entries). All of
it is public chain data — the replies of `nativeGetBalance`/
`nativePending`/`nativeGetHistory` contain no phrase, seed, or key
field, and no other bridge reply is ever cached. The cache's only
defect is its lifecycle, F1.

### 5. QR scan — VERIFIED

Compiled manifest: `ScanActivity` `exported = 0x0` (false);
MainActivity is the only exported component, with only the
MAIN/LAUNCHER intent filter — no deep links, no VIEW/BROWSABLE
filters, nothing else can invoke the scanner or inject an address.
The CAMERA permission is requested only from `scanQr()` (the Send
screen's Scan button handler). Scanned text lands in the recipient
field only when the current screen is SEND, and it cannot reach
signing unvalidated: Continue → `nativeQuoteSend` →
`core::parse_address` (strict 64-hex `AccountId` parse), and
`nativeSend` re-parses independently. Frames are decoded in memory
and dropped; nothing is recorded.

### 6. Address book — VERIFIED

`address-book.json` in `filesDir` (fixed filename — no user input in
the path), entries written through `JSONObject` (proper escaping),
rendered only as `TextView` text, addresses validated through
`nativeValidateAddress` and stored in canonical form before saving.
Names cannot break out of the JSON or into anything executable;
worst case for a crafted name is cosmetic (unbounded length).
Contents are names + public addresses only.

### 7. Kept properties — regression-checked on the shipped artifact

- `allowBackup = false` in the compiled manifest (xmltree
  `0x01010280 = 0x0`); no `application-debuggable` in badging
  (release build); permissions exactly **INTERNET + CAMERA**.
- Wallet file only under `filesDir` (Kotlin passes `filesDir`;
  the bridge writes nowhere else); MainActivity the only exported
  component.
- FLAG_SECURE on exactly the phrase-display, word-check, restore,
  and view-phrase screens (`secure = true` call sites verified);
  clipboard writes copy only the address; clipboard *reads* happen
  only in the Send recipient field and the address-book editor
  (addresses) — the restore field keeps its paste suppression
  (long-press consumed, selection toolbar refused).
- Zero logging in bridge and Kotlin (grep: no `Log.*`, `println`,
  `println!`, `dbg!`, `log::`).
- The `.wallet.tmp-*` startup sweep still runs at every wallet
  entry point (`sweep_stale_temps`). *Informational note:* the
  sweep pattern covers the phase-3a bridge temp naming; upstream's
  own save temp (`wallet.tmp`, from `write_replacing`) is a
  different name — it exists only inside the write+rename window,
  is consumed by the rename or overwritten by the next save, and
  under the no-lock design its contents carry exactly the exposure
  of the wallet file itself (owner-accepted), so this is not a
  defect — but PROTOCOL.md §17's "nothing stray can persist" is
  slightly overstated and could be tightened.

### 8. Bridge test suite — independently re-run: 8/8 PASS

`cargo test --offline` in `jni-bridge/` with the project's cached
toolchain, run by me: `create_unsealed_load_roundtrip` ✔,
`sealed_wallet_migrates_with_one_password` ✔,
`restore_reproduces_phase1_test_wallet_address` ✔,
`bad_phrases_are_rejected` ✔,
`stale_temp_files_are_swept_at_startup` ✔, `fee_schedule_edges` ✔,
`address_and_amount_validation` ✔, **`devnet_end_to_end_send` ✔** —
8 passed, 0 failed (48.6 s). The devnet test is the real thing: four
upstream validator nodes on localhost, two wallets created through
this bridge's core, and `send_payment_full` — the exact function
`nativeSend` calls — moving 1 ORN with the 0.1% fee, final, nothing
left pending. The migration test covers sealed-detection,
no-password refusal, wrong-password-leaves-file-sealed, and
right-password-unseals-on-disk.

### 9. The shipped APK — VERIFIED (independent inspection)

Artifact: `orien-wallet-release-v030.apk`, **2,664,855 bytes**,
SHA-256 `54b6f6e1ffb655e8a89ddcab4bc03589d045120b932c576336d2b98b8c1230b0`
— identical to the builder's claim.
- Badging: `id.wiie.orienwallet`, versionCode **4** / 0.3.0 (an
  in-place update over the installed v0.2.0), minSdk 26, targetSdk
  34, arm64-v8a only, **no application-debuggable**, permissions
  INTERNET + CAMERA only. Compiled manifest: `allowBackup=false`,
  MainActivity sole exported component (MAIN/LAUNCHER only),
  ScanActivity `exported=false`, no other components or intent
  filters.
- Signing: `apksigner verify --print-certs` — signer DN
  `CN=Orien Wallet, O=Wiie, C=ID`, cert SHA-256 `fa04599f…40b`: the
  private release certificate of §16 — **not** the Android Debug
  certificate.
- `.so` ↔ source agreement: packaged
  `lib/arm64-v8a/liborien_bridge.so` SHA-256 `1fb2e810…1f0b` is
  byte-identical to the cargo release build. Its dynamic exports
  are exactly the 19 JNI functions declared in `OrienBridge.kt`
  (all 19 names present in the DEX) plus the one benign blake3 C
  symbol noted in audit #2. No extra JNI surface — nothing exports
  seeds, phrases, or the upstream Solana derivation.
- **Secret scan (whole APK, extracted contents + raw bytes):** 17
  patterns across 4 fixture groups, all loaded and used
  in-process only: the phase-1 test wallet's master/seed (hex +
  raw bytes), its 24-word phrase, and its derived address; the VM
  mining wallet's master/seed (hex + raw), its phrase (located in
  its seed file by wordlist-filter + checksum search), and its
  derived address; the new test wallet's master/seed (hex + raw)
  and derived address. Self-checks passed (each derived
  account-seed equals the seed recorded in its wallet file; the
  mining phrase decodes to the mining wallet's master), so the
  patterns are genuinely the secrets. **Result: every pattern
  absent from every file in the APK.** The package contains no
  wallet/seed/phrase data files (file listing: manifest, one DEX,
  the `.so`, resources, Kotlin builtins — nothing else).

---

## Informational notes (not defects, no fix required)

- **State mutex held across network I/O** (carried over from audit
  #2 §6): bridge calls serialize on one mutex, including the 90 s
  `Client::pay` window. For the send path this is protective (no
  interleaved sends); the cost is that a balance refresh can wait
  behind an in-flight send. Acceptable.
- **`showPending` repaint polling:** while the user sits on the
  Pending screen, each background `nativePending` reply that still
  shows pending repaints the screen, which launches another check —
  an unbounded poll for the duration of that screen (it stops on
  leaving the screen or on settlement). Battery/network churn only.
- **Migration screen is not FLAG_SECURE** — the one-time password
  field is a masked password field (thumbnails show dots), the same
  accepted note as audit #2 §6 for password screens; this screen is
  also shown at most once in the app's life.
- **`nativeCreateTestAddress` spike is still shipped** in the `.so`
  and DEX declarations. It derives an address from a fresh ephemeral
  master and returns only the address; audited in phases 2–3a and
  harmless. Removing it in a future phase would shrink the surface
  by one function.
- **Delete ignores the bridge's return value** (`MainActivity.kt`
  delete handler): if file removal ever failed, the UI would still
  route to first-run and creation would then refuse ("a wallet
  already exists"). Cosmetic failure mode, no security impact.

## Blockers for real funds (later — NOT blockers for this handover)

Unchanged from audit #2 and now sharper, because sends exist:

1. **The no-lock design itself.** It is the owner's informed choice
   for this test wallet. Any future wallet meant to hold real funds
   must return to the §14 design (seal-at-creation + Keystore wrap)
   and be re-audited as such — this build's posture must not be
   inherited by default.
2. **On-device verification.** Still nothing has run on a phone or
   emulator: Camera2 scanning, fsync durability of
   persist-before-sign on the phone's flash, `Client::pay` over the
   phone's network, cold-start timing. Wiie's first runs of v0.3.0
   are the first device test; treat surprises as audit input.
3. **Release-signing discipline** (keystore backup — it is now a
   wallet-grade secret; losing it means future updates need an
   uninstall first, which under no-lock would strand the wallet
   file — the paper phrase is the recovery), R8/symbol stripping.
4. **Root stance** — still undocumented (audit #1, C5); under
   no-lock, root access is direct key access. State it before any
   non-trivial amount is received.
5. **Upstream trust ceiling** (audit #1, D4a): all four validators
   on one physical host. Not our code; it caps what this wallet
   should ever hold.

## Needs-validation (hypotheses, no severity assigned)

- On-device behaviour of the migration on Wiie's actual phone
  (his v0.2.0 sealed wallet is the only real migration fixture;
  the host test uses a synthetic sealed wallet built by the same
  upstream code).
- Cold-start race noted in §1: the send form is reachable for a
  moment before the first refresh populates `lastPending`. The
  bridge guard makes this safe by construction, but the exact
  on-device timing is unverifiable from this VM.
- IME/keyboard handling of the typed phrase on Wiie's device
  (platform residual, carried from audit #2).

## NOT covered by this review

- Anything running on a real device or emulator — none available.
- A line-by-line cryptographic audit of `ots.rs`/`keytree.rs`
  internals (unchanged from prior audits' scope).
- The VM's own wallets and miner (out of scope; wallet files were
  read only to derive scan patterns in-process, contents untouched
  and unprinted).
- The official Tauri GUI wallet and validator server-side code.
