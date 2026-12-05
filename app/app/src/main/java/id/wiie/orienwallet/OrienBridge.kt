package id.wiie.orienwallet

/**
 * JNI surface to the Rust `orien-bridge` crate (liborien_bridge.so), which
 * wraps the official `orien-net` wallet library. See ../PROTOCOL.md.
 *
 * Phase 3b: send / pending / resume / history / show-phrase, and the
 * owner-ordered NO-LOCK design (PROTOCOL.md section 17): the app has no
 * password and no unlock screen; the wallet file is unsealed in
 * app-private storage. The only password that ever crosses this boundary
 * is the ONE-TIME migration password for a wallet sealed by v0.2.0.
 *
 * All wallet operations return a JSON string: {"ok": true, ...} or
 * {"ok": false, "error": "..."}. Amounts travel as decimal strings of
 * billionths (1 ORN = 1e9 units). Send replies carry a "status":
 * "final" | "pending" | "blocked" — a pending payment must be finished
 * with nativeResume, never re-sent.
 *
 * What crosses this boundary, deliberately:
 *  - the restore phrase and the one-time migration password, typed by
 *    the user (Kotlin -> Rust);
 *  - the recovery phrase at creation (once) and from nativeShowPhrase
 *    (Rust -> Kotlin), both for FLAG_SECURE screens only;
 *  - public data otherwise: addresses, balances, history, fee quotes.
 * Seeds and derived keys never cross.
 */
object OrienBridge {
    init {
        System.loadLibrary("orien_bridge")
    }

    /** Phase-2 spike regression check: ephemeral address, no storage. */
    external fun nativeCreateTestAddress(): String

    /** Whether a wallet file exists in the app's internal files dir. */
    external fun nativeHasWallet(dir: String): Boolean

    /** Whether the stored wallet file is sealed (a v0.2.0 wallet). */
    external fun nativeIsSealed(dir: String): Boolean

    /** {"ok":true,"address":...} — the public address, no open needed. */
    external fun nativePeekAddress(dir: String): String

    /** Creates a new unsealed wallet; reply carries "phrase" (once) + "address". */
    external fun nativeCreateWallet(dir: String): String

    /** Restores from the user's 24 words into a new unsealed wallet. */
    external fun nativeRestoreWallet(dir: String, phrase: String): String

    /** Loads the stored unsealed wallet; a sealed file errors "wallet is sealed". */
    external fun nativeLoadWallet(dir: String): String

    /** One-time migration of a sealed v0.2.0 wallet: password -> unsealed. */
    external fun nativeMigrateWallet(dir: String, password: String): String

    /** Deletes the wallet file (confirmed start-fresh path). */
    external fun nativeDeleteWallet(dir: String): Boolean

    external fun nativeIsLoaded(): Boolean

    /** The loaded wallet's recovery phrase, for the FLAG_SECURE screen. */
    external fun nativeShowPhrase(): String

    /** One wallet directory's recovery phrase (§22), for the
     * Settings → Wallets list. The loaded wallet is untouched. */
    external fun nativePhraseFor(dir: String): String

    /** Validator balances: "provenUnits" (checkpoint-proven) + "spendableUnits". */
    external fun nativeGetBalance(): String

    /** The account's activity from the validators, oldest first. */
    external fun nativeGetHistory(): String

    /** The account's activity from one epoch on (§22) — the
     * incremental read the Activity screen merges with its cache. */
    external fun nativeGetHistorySince(fromEpoch: Long): String

    /** {"ok":true,"address":<canonical>} for a well-formed address. */
    external fun nativeValidateAddress(text: String): String

    /** Local validation + the fee a send will pay: feeUnits + totalUnits. */
    external fun nativeQuoteSend(to: String, amountUnits: String): String

    /** The MAX shortcut: largest sendable amountUnits + its feeUnits. */
    external fun nativeMaxSendable(): String

    /** Sign once (upstream) and submit. See the status contract above. */
    external fun nativeSend(to: String, amountUnits: String): String

    /** Pending-payment state for the home banner. */
    external fun nativePending(): String

    /** Finish the already-signed pending payment. Never signs anew. */
    external fun nativeResume(): String

    /**
     * Where one payment stands, from validator reads alone:
     * {"state": "waiting"|"final"|"gone"|"unknown", "canFinish"?}.
     * Takes no wallet lock, so the Sending screen can poll it while
     * nativeSend is still running (§18.6). `beforeUnits` is the
     * spendable known before the send ("" when unknown).
     */
    external fun nativePaymentState(address: String, seq: Long, amountUnits: String, beforeUnits: String): String

    // ---------------------------------------------------------------
    // Swaps (v0.4.0, PROTOCOL.md section 18): direct SOL swaps via
    // the upstream orien-swap driver in the bridge. A swap's secret
    // and one-time keys live in the bridge's own store file in the
    // app's private dir; they never cross this boundary — only the
    // public offer/reply codes and the swap views do. SOL amounts
    // travel as decimal strings of lamports (1 SOL = 1e9 lamports),
    // ORN amounts as strings of billionths, like everywhere else.
    // ---------------------------------------------------------------

    /** The kept swaps as views (cached state, no network). */
    external fun nativeSwapList(dir: String): String

    /** Start a manual sale to a named buyer; the view carries the offer code. */
    external fun nativeSwapSell(dir: String, buyer: String, ornUnits: String, lamports: String, payout: String): String

    /** Start a manual buy from a seller's offer code; the view carries the reply code. */
    external fun nativeSwapBuy(dir: String, code: String, refund: String): String

    /** Accept a buyer's reply code on a kept sale. */
    external fun nativeSwapAccept(dir: String, id: String, code: String): String

    /** Step every unfinished swap once; returns the fresh views. */
    external fun nativeSwapStep(dir: String): String

    /** Remove a finished swap's record (and its secret). */
    external fun nativeSwapDiscard(dir: String, id: String): String

    /** Board drive + step-all: {"swaps": views, "mine": board items, "signed_in": bool}. */
    external fun nativeSwapSync(dir: String): String

    /** The board's open SOL offers (public). */
    external fun nativeBoardOffers(dir: String): String

    /** Completed swaps with real prices (public). */
    external fun nativeBoardHistory(dir: String): String

    /** {"signed_in": bool, "name"?, "email"?} for this device. */
    external fun nativeBoardMe(dir: String): String

    /** Your rigs (§45, v0.9.10): the board's GET /rigs payload
     * with "signed_in" merged in — {"signed_in": false} alone
     * when this device has no session. Read-only: the bridge
     * has no rig write of any kind (no pairing code, no
     * rename/remove, no self-report) — mining never happens
     * in this wallet. */
    external fun nativeBoardRigs(dir: String): String

    /** Ask the board to email a sign-in code. */
    external fun nativeBoardEmailStart(dir: String, email: String): String

    /** Sign in with the code; "needs_name": true asks for a name and a retry. */
    external fun nativeBoardEmailFinish(dir: String, email: String, code: String, name: String): String

    /** Sign this device out of the board. */
    external fun nativeBoardSignOut(dir: String): String

    /** Post a sell offer (ORN for SOL, paid to `payout`). */
    external fun nativeBoardPostSell(dir: String, ornUnits: String, lamports: String, payout: String): String

    /** Post a buy offer (SOL for ORN; `refund` stays on this phone). */
    external fun nativeBoardPostBuy(dir: String, ornUnits: String, lamports: String, refund: String): String

    /** Take a sell offer (this app buys); ornUnits may be part of the offer. */
    external fun nativeBoardTakeSell(dir: String, offerId: Long, ornUnits: String, refund: String): String

    /** Take a buy offer (this app sells), paid to `payout`. */
    external fun nativeBoardTakeBuy(dir: String, offerId: Long, payout: String): String

    /** Take one of this app's offers down. */
    external fun nativeBoardClose(dir: String, offerId: Long): String

    /** This account's board swaps plus this app's links. */
    external fun nativeBoardMine(dir: String): String

    // ---------------------------------------------------------------
    // Orien Network accounts (§35, v0.8.0 — desktop-parity phase 2):
    // the signed-in account's profile, its proven wallets, referrals,
    // member profiles, blocks and reports. The session is the board
    // session above (same cookie store in the bridge). Amounts and
    // rules are the desktop wallet's: a wallet link costs the
    // board's own proof amount — under 0.001 ORN including its fee —
    // and nativeNetworkLinkConfirm is the ONLY call here that can
    // move coins: it pays only the exact quote (to + payment) that
    // nativeNetworkVerifyQuote returned and the user approved on
    // the confirm screen; the bridge re-reads the proof and refuses
    // if it no longer matches. There is no mining anywhere in this
    // surface: referrals only read the state the server reports.
    // ---------------------------------------------------------------

    /** The signed-in Network account: signed_in + the profile
     * fields (id, name, picture, banner, bio, contact, wallet,
     * wallet_verified, messages_from) + the saved email. */
    external fun nativeNetworkMe(dir: String): String

    /** Save the profile (name, bio, Telegram/X/Discord usernames);
     * an empty messagesFrom leaves the stored choice untouched. */
    external fun nativeNetworkSaveProfile(
        dir: String, name: String, bio: String, telegram: String,
        x: String, discord: String, messagesFrom: String
    ): String

    /** Take the profile's banner away. */
    external fun nativeNetworkRemoveBanner(dir: String): String

    /** Upload a picked picture's raw bytes as the profile picture
     * (banner = false) or the banner (true). At most 10 MB. */
    external fun nativeNetworkUploadImage(dir: String, bytes: ByteArray, banner: Boolean): String

    /** A profile picture by name: {"base64": ..., "kind": ...},
     * cached on disk in the wallet's dir after the first fetch. */
    external fun nativeNetworkImage(dir: String, name: String): String

    /** The account's wallets and where each stands: {"wallets":
     * [{address, to, orn, verified, solana_devnet, name?}]}. */
    external fun nativeNetworkWalletStates(dir: String): String

    /** The link quote for this wallet: {to, payment (null when
     * none is owed), linked}. Asks only — sends NOTHING. */
    external fun nativeNetworkVerifyQuote(dir: String, account: Long, orn: String): String

    /** Confirm a wallet link with the approved quote: pays the
     * proof payment when one is owed (an empty payment finishes
     * an already-paid link), then finishes the devnet link. */
    external fun nativeNetworkLinkConfirm(
        dir: String, account: Long, orn: String, to: String, payment: String
    ): String

    /** Make a verified wallet the one Market buyers pay. */
    external fun nativeNetworkSetPaidWallet(dir: String, address: String): String

    /** Take a wallet off the profile (and clear its link attempt). */
    external fun nativeNetworkRemoveWallet(dir: String, account: Long, address: String): String

    /** The referral program's state for this account. */
    external fun nativeNetworkReferrals(dir: String): String

    /** Apply a friend's referral code; replies with the fresh state. */
    external fun nativeNetworkApplyReferral(dir: String, code: String): String

    /** A member's public profile: {"profile": {account, wallets,
     * blocked, ...}}. */
    external fun nativeNetworkProfile(dir: String, id: Long): String

    /** Profiles whose name matches the text: {"profiles": [...]}. */
    external fun nativeNetworkSearch(dir: String, text: String): String

    /** Profiles for wallet addresses (comma-joined in, the board's
     * lookup object out, under "lookup"). */
    external fun nativeNetworkLookup(dir: String, addresses: String): String

    /** Block (true) or unblock (false) a member. */
    external fun nativeNetworkBlock(dir: String, id: Long, block: Boolean): String

    /** The people this account has blocked: {"blocked": [...]}. */
    external fun nativeNetworkBlocked(dir: String): String

    /** Report a member's account with a reason. */
    external fun nativeNetworkReport(dir: String, id: Long, reason: String): String

    /** Delete the signed-in account for good; confirm is the
     * account's name, typed to be sure. Signs out after. */
    external fun nativeNetworkDeleteAccount(dir: String, confirm: String): String

    /** Sign this device out of the Network account. */
    external fun nativeNetworkSignOut(dir: String): String

    // ---------------------------------------------------------------
    // Built-in Solana account (§30, v0.6.0; unified in §39,
    // v0.9.4): the account is DERIVED from the wallet's Orien
    // phrase, exactly as the desktop wallet derives it
    // (Wallet::solana_secret) — one phrase, two addresses, no
    // second phrase and no link step. The bridge derives the
    // key from the stored wallet per call (it never crosses
    // this boundary, and no phrase crosses it here at all);
    // Kotlin owns the Solana JSON-RPC (balances, blockhash,
    // send) and hands the bridge the public inputs of a send.
    // Error replies carry stable CODES ("no_wallet",
    // "wallet_sealed", "wallet_error", "bad_address",
    // "bad_blockhash", "bad_amount") that MainActivity maps
    // through the string tables. Reading the status also
    // deletes any legacy §30 solana.json from the directory.
    // ---------------------------------------------------------------

    /** {"ok":true,"linked":bool,"address"?} for this wallet —
     * linked exactly when an Orien wallet lives in the dir;
     * the address is its derived Solana address. */
    external fun nativeSolanaStatus(dir: String): String

    /** The USDC associated token account of any owner address. */
    external fun nativeSolanaUsdcAta(owner: String): String

    /** Build + sign a SOL transfer; reply carries "txBase64". */
    external fun nativeSolanaBuildSolTx(dir: String, to: String, lamports: String, blockhash: String): String

    /** Build + sign a USDC transfer (optionally creating the
     * recipient's token account); reply carries "txBase64". */
    external fun nativeSolanaBuildUsdcTx(
        dir: String, to: String, micro: String, blockhash: String,
        destTokenAccount: String, createAta: Boolean
    ): String

    /** A mini app's SOL payment (§43): the transfer plus the
     * app's note under Solana's Memo program. */
    external fun nativeSolanaBuildSolTxMemo(
        dir: String, to: String, lamports: String, blockhash: String, memo: String
    ): String

    /** A mini app's USDC payment (§43): as the plain USDC
     * builder, plus the app's Memo-program note. */
    external fun nativeSolanaBuildUsdcTxMemo(
        dir: String, to: String, micro: String, blockhash: String,
        destTokenAccount: String, createAta: Boolean, memo: String
    ): String

    /** {"ok":true,"wallet":bool} — whether an address is a
     * wallet key (on the Ed25519 curve), the only kind a mini
     * app may be paid at. */
    external fun nativeSolanaIsWallet(address: String): String

    // ---------------------------------------------------------------
    // Mini apps, receipts, the signed exchange list (§43, v0.9.8):
    // the desktop wallet's 1.10–1.12 surface. The bridge owns the
    // Market calls (with the versioned User-Agent the server
    // gates minWallet on), the sign-in proofs — made for an app's
    // signIn and for a payment receipt, checked for Orien's own
    // app approvals and the exchange list — and the package
    // download with its hash + approval checks. Kotlin owns the
    // screens, the WebView, the prompts and the unpacking. No
    // mining anywhere in this surface.
    // ---------------------------------------------------------------

    /** {"ok":true,"address":...,"proof":...} — this wallet's
     * sign-in proof for an origin + one-time value. */
    external fun nativeSignInProof(dir: String, origin: String, nonce: String): String

    /** {"ok":true,"hex":...} — the BLAKE3 of base64'd bytes
     * (an exchange logo's check against the signed list). */
    external fun nativeBlake3Hex(b64: String): String

    /** Check the signed exchange list end to end; on success
     * the reply carries the parsed list under "list". */
    external fun nativeVerifyExchanges(text: String): String

    /** Orien's signed approval check for one app version. */
    external fun nativeVerifyAppApproval(
        app: String, version: String, hash: String, signer: String, signature: String
    ): String

    /** The Discover catalog (id "" = all apps, else one app);
     * the reply carries it under "catalog". */
    external fun nativeAppsCatalog(id: String): String

    /** Download + fully check one app version and write its zip
     * to destPath; reply carries {version, hash, size}. */
    external fun nativeAppFetch(id: String, destPath: String): String

    /** POST one payment receipt to the Market; an error starting
     * "refused:" is the server's refusal, not a network problem. */
    external fun nativeAppReceipt(app: String, bodyJson: String): String

    /** Send this device's app lines + order, get the account's
     * merged back under "sync" (or "signedIn": false). */
    external fun nativeAppsSync(dir: String, linesJson: String, orderJson: String): String

    /** The account's saved data for one app, under "kept"
     * (or "signedIn": false). */
    external fun nativeAppDataGet(dir: String, id: String): String

    /** Keep one app's saved data with the account. */
    external fun nativeAppDataSave(dir: String, id: String, dataJson: String, changed: Long): String

    /** Put a score on an app's leaderboard; the server's answer
     * lands under "posted" (or "signedIn": false). */
    external fun nativeAppScorePost(dir: String, id: String, board: String, score: Long): String

    /** The top of an app's leaderboard, under "board". */
    external fun nativeAppScores(dir: String, id: String, board: String, limit: Long): String
}
