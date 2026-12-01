# Orien Wallet for Android (Unofficial)

> ## ⚠️ UNOFFICIAL
> **This is an unofficial Orien wallet.** It is an unofficial, community-made project, built independently by a community member. It is **not** created, endorsed, sponsored, or approved by Gnosys Labs or the Orien project, and it is not distributed through any official Orien channel.
>
> The only official Orien wallet is the one published by the Orien team at [orien.network](https://orien.network) (desktop and iOS). If you did not get this app from this GitHub repository, do not trust it.
>
> Use at your own risk — see the [Security](#security) section, including the honest warnings, before storing any ORN in it.

An unofficial Android wallet for **Orien (ORN)** — the blockless, hash-based-signature Layer-1 from Gnosys Labs ([orien.network](https://orien.network)). Orien ships an official wallet for desktop and iOS only; this project brings the same protocol to Android.

The wallet is a native Kotlin app whose cryptography and networking come from the **official Orien Rust library** (`orien-net`), called through a small JNI bridge (`jni-bridge/`). Address derivation and signing are byte-for-byte the official implementation — no re-implemented crypto.

> **Status:** working, in daily use, and deliberately treated as a **test-class wallet**. Read the [Security](#security) section before putting real value in it.

## Features

- **Multi-wallet** — create or restore any number of 24-word wallets, one-tap switching, per-wallet balances, wallet list with totals (Create/Restore sit right under the total)
- **Built-in Solana account** — one Solana account linked to each Orien wallet, with its **own BIP39 phrase** (24 words; restore accepts 12 or 24), standard Phantom-compatible derivation (SLIP-0010, m/44'/501'/0'/0'). SOL and USDC balances, receive by QR, and SOL/USDC sends (including creating the recipient's USDC token account when needed). Note: this deliberately differs from the desktop wallet, which derives its Solana key from the Orien phrase — here the two phrases never double as each other, so a phone-created Solana account is *not* the desktop's Solana account for the same wallet
- **PIN lock screen** — optional 4-digit PIN (Settings → PIN), asked on cold start and whenever the app returns from the background/screen-off. It is a **UI gate only** (see the warnings below): only a salted, iterated hash of the PIN is stored, and unlocking is instant
- **Send / Receive** — official fee rule (0.1%, min 0.000001 ORN, max 1 ORN), QR receive + QR scan, recently-used recipients
- **Address book** — local contacts (name + Orien address) with the desktop wallet's save rules: names up to 40 characters, no duplicate address, no duplicate name; searchable by name right in Send, and saved contacts label your history and recent recipients
- **Swap board** — live ORN⇄SOL atomic-swap offers from orien.network, best-ask price ladder, sell in ORN or USD terms; your swaps and the action buttons sit on top, open offers (compact cards) at the bottom
- **Price chart** — ORN/SOL chart on the Market screen, drawn from completed swaps (the board history), with the window's price change in green/red
- **Explorer / Network** — read-only network view: validators, latest checkpoints with their digests, top wallets, network hashrate, ORN released, and search by address, checkpoint, or name (the public explorer API)
- **Activity** — full payment history per wallet
- **In-app browser** — orien.network inside the app, with working file upload and JS dialogs, and **no JavaScript bridge** into the wallet
- **10 themes** — Orien Purple, Dark, Light, Ocean Blue, Gold, Emerald, Sakura, Sunset, Maroon, Monochrome; applied instantly
- **16 languages** — English, Bahasa Indonesia, Bahasa Melayu, 简体中文, Español, Português, हिन्दी, Tiếng Việt, ไทย, Русский, 日本語, 한국어, Türkçe, العربية, Français, Deutsch; applied instantly (Arabic strings are translated; layout stays LTR in this version)
- **Currencies** — balances valued in 18 world currencies at the live board rate
- **Home menu** — the official desktop wallet's new round-button menu under the balance: Send, Receive, Exchange, Articles, Apps, Settings. Tap a button to expand its label, tap the expanded pill to go
- **Orien Network account** — sign in with email + code, edit your profile (name, bio, socials, profile picture and banner, who can message you), block list, sign out, delete account — one session shared with the swap board, as on desktop
- **Wallet linking** — link a wallet to your Network profile with a proof payment of under 0.001 ORN (fee included), confirmed on a dedicated screen that shows the exact destination, amount, fee and total before anything is sent
- **Referrals** — your invite code and link, apply a friend's code, and track claim progress: 7 ORN each side, up to 5 friends (mining itself happens in the desktop wallet — this app only reads referral state)
- **Members in the address book** — people you view are saved as members with their verified Orien + Solana-devnet wallets; send to a person by name, block/report from their profile

## Download

Grab the APK from **[Releases](../../releases)**. Current release: **v0.9.0**.

Verify what you downloaded:

- SHA-256 of `orien-wallet-release-v090.apk`: `3acee365f6e1a4b8fa244085ace1806d8c7b2cd649397aee13b56de4e6edea77`
- Signing certificate SHA-256 (must match on every release, so updates install in place):
  `fa04599fe3bca4192d4684fbdee7d93e652d77f338bd7a6d7bd7d96da861d40b`

## Security

Security work on this wallet is documented, not vibes:

- **Audits** — three written reviews ship in this repo: [SECURITY-REVIEW.md](SECURITY-REVIEW.md), [SECURITY-REVIEW-2.md](SECURITY-REVIEW-2.md), [SECURITY-REVIEW-3.md](SECURITY-REVIEW-3.md). The full development protocol, including every security decision and its reasoning, is in [PROTOCOL.md](PROTOCOL.md).
- **Secret scans** — every release APK is scanned before publication for any fragment of the real wallet phrases, fixture secrets, and the release keystore password (927 patterns over the raw APK and every zip entry). Result for every shipped release, including v0.9.0: **0 hits**. The published source tree has been scanned the same way.
- **App hardening** — permissions are INTERNET + CAMERA only; `allowBackup=false`; all phrase screens use `FLAG_SECURE`; the WebView exposes **no JavaScript interface** to pages; the app contains **no logging calls** that could leak key material; wallet files live only in app-private storage.
- **Release signing** — all releases are signed with one certificate (fingerprint above). An APK with a different fingerprint did not come from this project.

### Honest warnings — read these

- **No-lock design, by the owner's explicit choice.** This wallet has **no password seal and no biometric lock**: the master wallet file is stored unsealed in the app's private storage because the owner found password unsealing too slow on his phone. The optional 4-digit PIN is a **UI gate only** — it does not encrypt anything. Consequence: **anyone who gets the unlocked phone can take the ORN.** This is a documented, deliberate trade-off for a test wallet — it is not a bug that will be "fixed" silently, and you should not store meaningful value in a build with this design.
- **The network itself is young.** All four Orien validators currently run on **one physical host**. Orien has no block explorer and no transaction hashes by design; a payment is identified by (sender address, payment sequence).
- **Unofficial.** This is a community project, not a Gnosys Labs product. The 24-word phrases are **not BIP39**, even though they use the BIP39 wordlist — only restore them in Orien software.
- **Use small amounts.** Treat this wallet the way its owner does: a test wallet for small balances.

## Building from source

Requirements: JDK 17, Android SDK 34 + NDK, Rust with `cargo-ndk` (for the bridge), Python 3 (release checks).

```bash
# 1. Build the Rust bridge against the official orien source
#    (clone https://github.com/GnosysLabs/orien alongside this repo —
#     see jni-bridge/build-android.sh and PROTOCOL.md for the exact layout)
bash jni-bridge/build-android.sh

# 2. Run the JVM regression harness (pure-Kotlin logic: fees, swap math,
#    price ladder, themes, all 16 language tables, refresh gates)
bash app/ui-check/run-check.sh

# 3. Build the release APK (needs the release keystore — yours will differ;
#    a debug build works without it via the standard Gradle tasks)
bash build-release-apk.sh
```

## Layout

- `app/` — the Android app (Kotlin, programmatic UI, no AndroidX)
- `app/ui-check/` — standalone JVM test harness for the app's pure logic
- `jni-bridge/` — Rust JNI bridge over the official `orien-net` crate
- `PROTOCOL.md` — the complete development protocol and decision log
- `SWAP-RESEARCH.md` — how the ORN⇄SOL atomic-swap board works

## Disclaimer

Unofficial community software, provided as-is, no warranty. Cryptocurrency is risky; this wallet is test-class (see the warnings above). Never enter your phrase anywhere except the app's own restore screen, and never share it with anyone.
