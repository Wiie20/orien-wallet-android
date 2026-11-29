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
    // Built-in Solana account (§30, v0.6.0): one linked account per
    // wallet directory, with its OWN BIP39 phrase (24 words, real
    // checksum; SLIP-0010 m/44'/501'/0'/0') — a different scheme
    // from the Orien phrase, never derived from it. The bridge
    // holds the phrase and the key; Kotlin owns the Solana
    // JSON-RPC (balances, blockhash, send) and hands the bridge
    // the public inputs of a send. Error replies carry stable
    // CODES ("invalid_phrase", "bad_checksum", "already_linked",
    // "not_linked", "bad_address", "bad_blockhash", "bad_amount")
    // that MainActivity maps through the string tables.
    // ---------------------------------------------------------------

    /** {"ok":true,"linked":bool,"address"?} for this wallet. */
    external fun nativeSolanaStatus(dir: String): String

    /** Create the linked account; reply carries "phrase" (once,
     * for the FLAG_SECURE screen) + "address". */
    external fun nativeSolanaCreate(dir: String): String

    /** Restore the linked account from its 12/24-word phrase. */
    external fun nativeSolanaRestore(dir: String, phrase: String): String

    /** The linked account's phrase, for the FLAG_SECURE screen. */
    external fun nativeSolanaPhrase(dir: String): String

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
}
