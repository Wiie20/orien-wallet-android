import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import id.wiie.orienwallet.AppTheme
import id.wiie.orienwallet.ChartMath
import id.wiie.orienwallet.ChooserFiles
import id.wiie.orienwallet.Contacts
import id.wiie.orienwallet.Explorer
import id.wiie.orienwallet.RefreshGate
import id.wiie.orienwallet.Currencies
import id.wiie.orienwallet.Currency
import id.wiie.orienwallet.FeeMath
import id.wiie.orienwallet.HomeMenu
import id.wiie.orienwallet.HomeMenuItem
import id.wiie.orienwallet.MiniApps
import id.wiie.orienwallet.NavGraph
import id.wiie.orienwallet.Network
import id.wiie.orienwallet.PinLock
import id.wiie.orienwallet.PullPhase
import id.wiie.orienwallet.PullTracker
import id.wiie.orienwallet.QrPixels
import id.wiie.orienwallet.Recents
import id.wiie.orienwallet.Lang
import id.wiie.orienwallet.Screen
import id.wiie.orienwallet.Solana
import id.wiie.orienwallet.Strings
import id.wiie.orienwallet.SwapMath
import id.wiie.orienwallet.Themes
import id.wiie.orienwallet.WalletEntry
import id.wiie.orienwallet.WalletRow
import id.wiie.orienwallet.WalletSolanaInfo
import id.wiie.orienwallet.Wallets
import id.wiie.orienwallet.pullPhase
import java.math.BigInteger

/**
 * Standalone JVM regression check for the app's pure-Kotlin UI
 * logic — FeeMath (fee quote / MAX / USD price), NavGraph (the
 * system Back routing, §19), PullTracker (the pull-to-refresh
 * gesture decisions, §20/§21), Recents (the Send screen's
 * recently-used list, §20), Wallets (the multi-wallet registry
 * rules, §21) and Currencies (world-currency formatting,
 * conversion and the price fallback rule, §22). NOT part of the
 * APK; it compiles the app's own pure sources and runs on a
 * desktop JVM:
 *
 *   app/ui-check/run-check.sh
 *
 * History: this harness began as the QrPixels check in v0.3.1,
 * after a receive QR shipped rendering as a blank white box. The
 * QR left the app in §19 and the QR checks retired with it; in
 * §23 (v0.5.2) the owner ordered the QR back, and the QR checks
 * returned with it — the blank box must never ship again. §23
 * also adds the price-ladder checks (best ask + headline
 * fallback + poll repaint decision) for the live-price model.
 * §24 (v0.5.3) adds Themes (the five palettes' completeness,
 * persistence key and default) and ChooserFiles (the Browser
 * file chooser's accept-type parsing).
 * §26 (v0.5.5) extends the Wallets checks with the switcher
 * screen's row model: address truncation, active marking and
 * the total over known balances.
 * §27 (v0.5.6) adds Strings (the sixteen language tables'
 * completeness, the fallback chain and template substitution)
 * and the LANGUAGE screen's Back routing.
 * §34 (v0.7.0) adds Contacts (the restored address book's
 * desktop save rules, refusals, search and store round trip,
 * plus the 49 restored/new keys in all sixteen tables),
 * ChartMath (the ORN/SOL chart's point extraction, change and
 * scaling) and Explorer (the network screen's figure formats
 * and search routing), and the four new screens' Back routing.
 * §35 (v0.8.0) adds Network (the saved-member store and its
 * tombstones, the referral code/state rules, the profile
 * helpers and the link's money rule, plus the 118 new keys in
 * all sixteen tables) and the nine Network screens' routing.
 * §36 (v0.9.0) adds HomeMenu (the new Home menu's item set
 * and order, the tap-to-expand state machine and the
 * expanded pill's on-screen geometry, plus the 3 new keys in
 * all sixteen tables). No new screens: the menu routes to
 * existing ones, so the routing checks stand unchanged.
 * §37 (v0.9.2) narrows the menu to four items — Send,
 * Receive, Exchange, Apps (owner's correction, 1 Dec 22:11
 * WIB): Articles and Settings leave the menu; Settings is
 * still reached from Home's header gear, which the routing
 * checks above already pin (Settings -> Home). The owner's
 * second correction (1 Dec 22:21 WIB) then removed the
 * round shape: the menu is wide labelled pills now, one
 * tap navigates, so the tap state machine and the pill
 * geometry checks are replaced by destination checks —
 * each item names the NavGraph screen its pill opens.
 * §38 (v0.9.3) cuts the menu to two items — Exchange and
 * Apps (owner, 1 Dec 22:52 WIB): the hero row above the
 * menu already carries Receive / Send / Swap, so Send and
 * Receive stood on Home twice. The menu checks now pin
 * the two remaining items, their destinations (SWAP,
 * BROWSER), and the dedupe itself.
 * §39 (v0.9.4) unifies the Solana account with the Orien
 * phrase: the four link-flow screens leave the graph (the
 * routing checks iterate the enum, so they re-prove Back
 * routing + termination for the 53 remaining screens on
 * their own), and the Language checks pin the string
 * surgery — the derived-account note present in all
 * sixteen tables, the one-paper warning in the create and
 * restore texts, and the fifteen link-flow keys absent
 * everywhere.
 */
fun main() {
    feeChecks()
    usdChecks()
    navChecks()
    pullChecks()
    recentsChecks()
    walletsChecks()
    currencyChecks()
    swapMathChecks()
    qrChecks()
    priceLadderChecks()
    themeChecks()
    languageChecks()
    chooserChecks()
    refreshChecks()
    solanaChecks()
    pinChecks()
    contactsChecks()
    chartChecks()
    explorerChecks()
    networkChecks()
    menuChecks()
    miniAppsChecks()
    println("ALL CHECKS PASSED")
}

/** Mini apps (§43, v0.9.8): the id rules, the minWallet gate,
 * the manifest read, the order + sync-line files, the unpack
 * safety rules, the content policy, and the bridge script's
 * shape — the pure half of the desktop's miniapps.rs. */
private fun miniAppsChecks() {
    // Ids: 1–40 of lowercase letters, digits and dashes.
    check(MiniApps.cleanId("alexandria") == "alexandria", "app id passes")
    check(MiniApps.cleanId("") == null, "empty app id refused")
    check(MiniApps.cleanId("Bad Id") == null, "spaced app id refused")
    check(MiniApps.cleanId("a".repeat(41)) == null, "long app id refused")
    check(MiniApps.cleanId("under_score") == null, "underscore app id refused")
    // Boards and orders.
    check(MiniApps.validBoard("main"), "board name passes")
    check(!MiniApps.validBoard("Main"), "board capitals refused")
    check(!MiniApps.validBoard("a".repeat(25)), "long board refused")
    check(MiniApps.validOrder("order-42"), "order passes")
    check(!MiniApps.validOrder("a".repeat(121)), "long order refused")
    check(!MiniApps.validOrder("two\nlines"), "control order refused")
    check(MiniApps.receiptNonce(7, "order-42") == "orien-pay/1 7 order-42",
        "receipt nonce shape")
    check(MiniApps.origin("alexandria") == "https://alexandria.apps.orien.network",
        "app origin shape")
    // The minWallet gate judges against the API level this
    // build implements (1.12.0).
    check(!MiniApps.walletTooOld(null), "no minWallet, no gate")
    check(!MiniApps.walletTooOld("1.10.0"), "older minWallet passes")
    check(!MiniApps.walletTooOld("1.12.0"), "same minWallet passes")
    check(MiniApps.walletTooOld("1.12.1"), "newer minWallet gates")
    check(MiniApps.walletTooOld("2"), "a future major gates")
    // The manifest read: fields, servers pruned to origins,
    // permissions, the controller flag, minWallet.
    val manifest = MiniApps.parseManifest(
        """{"id":"alexandria","name":"Alexandria","version":"1.1.1",
          "description":"Books","icon":"icon.png",
          "servers":["https://books.example.com/app","http://no.example.com"],
          "permissions":["signIn","pay"],"bestWithController":true,
          "minWallet":"1.12.0"}"""
    )
    check(manifest != null, "manifest parses")
    check(manifest!!.id == "alexandria" && manifest.name == "Alexandria",
        "manifest identity")
    check(manifest.servers == listOf("https://books.example.com"),
        "manifest servers pruned to https origins, was ${manifest.servers}")
    check(manifest.may("pay") && manifest.may("signIn") && !manifest.may("folder"),
        "manifest permissions")
    check(manifest.bestWithController && manifest.minWallet == "1.12.0",
        "manifest flags")
    check(MiniApps.parseManifest("""{"name":"No id"}""") == null,
        "a manifest without an id is refused")
    // The content policy: self + named servers; the market
    // joins only with the leaderboard permission.
    val policy = MiniApps.policy(manifest)
    check(policy.contains("connect-src 'self' https://books.example.com"),
        "policy names the app's servers")
    check(!policy.contains("orien.network"), "no market without leaderboard")
    val boardManifest = MiniApps.parseManifest(
        """{"id":"game","name":"Game","version":"1","servers":[],
          "permissions":["leaderboard"]}""")
    check(MiniApps.policy(boardManifest!!).contains("https://orien.network"),
        "leaderboard adds the market to the policy")
    // Unpack safety: the desktop's rules.
    check(MiniApps.safeEntryName("index.html"), "plain entry passes")
    check(MiniApps.safeEntryName("js/app.js"), "nested entry passes")
    check(!MiniApps.safeEntryName("/abs.html"), "absolute entry refused")
    check(!MiniApps.safeEntryName("a\\b.html"), "backslash entry refused")
    check(!MiniApps.safeEntryName("../up.html"), "dot-dot entry refused")
    check(!MiniApps.safeEntryName(".hidden/x"), "hidden entry refused")
    check(!MiniApps.safeEntryName("a//b"), "empty part refused")
    // The order file round-trips; ids that are not ids drop.
    val order = MiniApps.parseOrder("""{"apps":["alexandria","game"],"changed":42}""")
    check(order.apps == listOf("alexandria", "game") && order.changed == 42L,
        "order parses")
    check(MiniApps.parseOrder(MiniApps.serializeOrder(order)) == order,
        "order round-trips")
    check(MiniApps.parseOrder("""{"apps":["Bad Id"],"changed":1}""").apps.isEmpty(),
        "order drops bad ids")
    // The sync lines round-trip, both shapes.
    val lines = MiniApps.parseLines(
        """{"alexandria":{"added":true,"changed":5},"game":{"added":false,"changed":9}}""")
    check(lines["alexandria"] == MiniApps.Line(true, 5), "line parses")
    check(lines["game"] == MiniApps.Line(false, 9), "removed line parses")
    check(MiniApps.parseLines(MiniApps.serializeLines(lines)) == lines,
        "lines round-trip")
    check(MiniApps.linesJson(lines).contains("\"id\":\"game\""),
        "lines send as an array")
    // Exchange links: https only.
    check(MiniApps.isHttpsUrl("https://noirtrade.com/trade?pair=ORN_USDT"),
        "exchange link passes")
    check(!MiniApps.isHttpsUrl("http://noirtrade.com/trade"),
        "plain http refused")
    // The bridge script: version 3, the app's identity, the
    // currencies, the Android prelude in front.
    val script = MiniApps.bridgeScript(manifest, "null", false)
    check(script.contains("window.__OrienBridge"), "bridge prelude present")
    check(script.contains("version: 3"), "bridge is v3")
    check(script.contains("\"alexandria\""), "bridge names the app")
    check(script.contains("[\"ORN\", \"SOL\", \"USDC\"]"), "bridge currencies")
    check(!script.contains("__orien_synced"), "no sync script when signed out")
    val synced = MiniApps.bridgeScript(
        manifest, """{"data":{},"changed":1}""", false)
    check(synced.contains("__orien_synced"), "sync script when the account keeps a copy")
    check(!script.contains("controller"), "no controller card unasked")
}

private fun check(cond: Boolean, msg: String) {
    if (!cond) throw AssertionError("CHECK FAILED: $msg")
}

private fun feeChecks() {
    fun fee(ornUnits: String) = FeeMath.feeUnits(BigInteger(ornUnits))

    // The pinned genesis rule: 0.1%, min 0.000001 ORN, max 1 ORN.
    check(fee("100000000") == BigInteger("100000"), "fee(0.1 ORN) must be 0.0001 ORN") // Wiie's live send
    check(fee("1000000000") == BigInteger("1000000"), "fee(1 ORN) must be 0.001 ORN") // devnet send, §17
    check(fee("1") == BigInteger("1000"), "fee(1 unit) must clamp to the 0.000001 ORN minimum")
    check(fee("999999") == BigInteger("1000"), "fee just under the percentage/min cross must be the minimum")
    check(fee("2000000000000") == BigInteger("1000000000"), "fee(2000 ORN) must clamp to the 1 ORN maximum")

    // MAX fixed point: amount + fee(amount) <= spendable, and one
    // more unit would not fit — the bridge's own tightness property.
    for (spendable in listOf("1", "1000", "100000", "100000000", "101000000", "1000000000", "123456789012345")) {
        val s = BigInteger(spendable)
        val amount = FeeMath.maxSendableUnits(s)
        val total = amount + FeeMath.feeUnits(amount)
        check(total <= s, "maxSendable($spendable): amount+fee $total exceeds spendable")
        val plusOne = amount + BigInteger.ONE
        check(plusOne + FeeMath.feeUnits(plusOne) > s, "maxSendable($spendable): not tight, one more unit fits")
    }
    check(FeeMath.maxSendableUnits(BigInteger.ZERO) == BigInteger.ZERO, "maxSendable(0) must be 0")
    check(FeeMath.maxSendableUnits(BigInteger("-5")) == BigInteger.ZERO, "maxSendable(negative) must be 0")

    // Address shape: the bridge's parse_address contract.
    check(FeeMath.isAddress("0123456789abcdef".repeat(4)), "64-hex must be an address")
    check(FeeMath.isAddress("  " + "0123456789ABCDEF".repeat(4) + " "), "uppercase + whitespace must be an address")
    check(!FeeMath.isAddress("0123456789abcdef".repeat(3)), "48-hex must not be an address")
    check(!FeeMath.isAddress("g123456789abcdef".repeat(4)), "non-hex must not be an address")
    check(FeeMath.canonicalAddress("  " + "0123456789ABCDEF".repeat(4)) ==
        "0123456789abcdef".repeat(4), "canonical form must be trimmed lowercase")

    println("FeeMath checks PASSED (fee rule + MAX tightness + address shape)")
}

private fun usdChecks() {
    // The real last completed swap from the field reports: 248.22
    // ORN for 0.14 SOL, SOL at $70 → (0.14 / 248.22) * 70 ≈ $0.0395.
    val price = FeeMath.usdPerOrn("140000000", "248220000000", 70.0)
    check(price != null && price > 0.0394 && price < 0.0396, "usdPerOrn of the real swap must be ≈0.0395, was $price")
    check(FeeMath.usdPerOrn("0", "248220000000", 70.0) == null, "zero lamports must give no price")
    check(FeeMath.usdPerOrn("140000000", "0", 70.0) == null, "zero ORN must give no price")
    check(FeeMath.usdPerOrn("140000000", "248220000000", 0.0) == null, "zero SOL price must give no price")
    check(FeeMath.usdPerOrn("junk", "248220000000", 70.0) == null, "non-numeric amounts must give no price")

    check(FeeMath.formatUsd(2.75) == "$2.75", "formatUsd(2.75)")
    check(FeeMath.formatUsd(0.0395) == "$0.04", "formatUsd(0.0395) rounds to cents")
    check(FeeMath.formatUsd(0.003) == "$0.0030", "formatUsd(0.003) keeps 4 decimals")
    check(FeeMath.formatUsd(0.0) == "$0.0000", "formatUsd(0)")

    check(FeeMath.balanceUsable(ok = true, answered = 4), "ok + answers is usable")
    check(!FeeMath.balanceUsable(ok = true, answered = 0), "ok with zero answers is NOT usable")
    check(!FeeMath.balanceUsable(ok = false, answered = 4), "not-ok is NOT usable")

    println("USD checks PASSED (last-swap price + formatting + usable-balance rule)")
}

private fun navChecks() {
    fun parent(
        s: Screen,
        fromMigration: Boolean = false,
        adding: Boolean = false
    ) = NavGraph.parent(s, fromMigration, adding)

    // The owner's rule (§19): only Home and the two startup gates exit.
    check(parent(Screen.HOME) == null, "Back on Home must leave the app")
    check(parent(Screen.FIRST_RUN) == null, "Back on First run must leave the app")
    check(parent(Screen.MIGRATION) == null, "Back on Migration must leave the app")

    // Sub-screens land on their parents.
    check(parent(Screen.SEND) == Screen.HOME, "Send -> Home")
    check(parent(Screen.SEND_CONFIRM) == Screen.SEND, "Send confirm -> Send")
    check(parent(Screen.SENDING) == Screen.HOME, "Sending -> Home")
    check(parent(Screen.SEND_RESULT) == Screen.HOME, "Send result -> Home")
    check(parent(Screen.PENDING) == Screen.HOME, "Pending -> Home")
    check(parent(Screen.HISTORY) == Screen.HOME, "History -> Home")
    check(parent(Screen.RECEIVE) == Screen.HOME, "Receive -> Home")
    check(parent(Screen.SETTINGS) == Screen.HOME, "Settings -> Home")
    check(parent(Screen.VIEW_PHRASE) == Screen.WALLETS, "View phrase -> Wallets (moved in §22)")
    check(parent(Screen.CURRENCY) == Screen.SETTINGS, "Currency picker -> Settings")
    check(parent(Screen.THEME) == Screen.SETTINGS, "Theme picker (§24) -> Settings")
    check(parent(Screen.LANGUAGE) == Screen.SETTINGS, "Language picker (§27) -> Settings")
    check(parent(Screen.LOCK) == null, "Lock pad (§30/§33) is a root: Back leaves, never routes around the gate")
    check(parent(Screen.PIN) == Screen.SETTINGS, "PIN settings (§30/§33) -> Settings")
    check(parent(Screen.SWAP) == Screen.HOME, "Swap tab -> Home")
    check(parent(Screen.SWAP_DETAIL) == Screen.SWAP, "Swap detail -> Swap")
    check(parent(Screen.SWAP_POST_SELL) == Screen.SWAP, "Post sell -> Swap")
    check(parent(Screen.SWAP_POST_BUY) == Screen.SWAP, "Post buy -> Swap")
    check(parent(Screen.SWAP_TAKE) == Screen.SWAP, "Take -> Swap")
    check(parent(Screen.SWAP_MANUAL_SELL) == Screen.SWAP, "Manual sell -> Swap")
    check(parent(Screen.SWAP_MANUAL_BUY) == Screen.SWAP, "Manual buy -> Swap")
    check(parent(Screen.BOARD_SIGNIN) == Screen.SWAP, "Board sign-in -> Swap")
    check(parent(Screen.MARKET) == Screen.HOME, "Market -> Home")
    check(parent(Screen.QR) == Screen.HOME, "QR (§23) -> Home")
    check(parent(Screen.SHOW_PHRASE) == Screen.FIRST_RUN, "Show phrase (first run) -> First run")
    check(parent(Screen.CONFIRM_PHRASE) == Screen.SHOW_PHRASE, "Confirm phrase -> Show phrase")
    check(parent(Screen.RESTORE) == Screen.FIRST_RUN, "Restore (first run) -> First run")
    check(parent(Screen.DELETE_CONFIRM) == Screen.SETTINGS, "Delete (from Settings) -> Settings")
    check(parent(Screen.DELETE_CONFIRM, fromMigration = true) == Screen.MIGRATION,
        "Delete (from Migration) -> Migration")

    // Multi-wallet + Browser (§21).
    check(parent(Screen.WALLETS) == Screen.HOME, "Wallets -> Home")
    check(parent(Screen.WALLET_EDIT) == Screen.WALLETS, "Wallet edit -> Wallets")
    check(parent(Screen.WALLET_REMOVE) == Screen.WALLETS, "Wallet remove -> Wallets")
    check(parent(Screen.BROWSER) == Screen.HOME, "Browser tab -> Home")
    check(parent(Screen.SHOW_PHRASE, adding = true) == Screen.WALLETS,
        "Show phrase (adding) -> Wallets")
    check(parent(Screen.RESTORE, adding = true) == Screen.WALLETS,
        "Restore (adding) -> Wallets")
    check(parent(Screen.CONFIRM_PHRASE, adding = true) == Screen.SHOW_PHRASE,
        "Confirm phrase (adding) -> Show phrase")

    // Address book + Explorer (§34, v0.7.0): the book returns
    // with its §20 routing — the picker (bookPicker) returns to
    // Send, the book itself to Home — and the Explorer is a
    // Home child with its detail pages beneath it.
    check(parent(Screen.ADDRESS_BOOK) == Screen.HOME, "Address book (§34) -> Home")
    check(
        NavGraph.parent(Screen.ADDRESS_BOOK, false, false, bookPicker = true) == Screen.SEND,
        "Address book as Send picker (§34) -> Send"
    )
    check(parent(Screen.ADDRESS_EDIT) == Screen.ADDRESS_BOOK, "Address edit (§34) -> Address book")
    check(parent(Screen.EXPLORER) == Screen.HOME, "Explorer (§34) -> Home")
    check(parent(Screen.EXPLORER_DETAIL) == Screen.EXPLORER, "Explorer detail (§34) -> Explorer")

    // Orien Network (§35, v0.8.0): the account hangs off
    // Settings, the account's screens off the account, and
    // the member detail off the address book.
    check(parent(Screen.NETWORK_ACCOUNT) == Screen.SETTINGS, "Network account (§35) -> Settings")
    // Referrals (§41, v0.9.6): Back returns to the screen
    // that opened it. §35 pinned it to Settings, its door
    // then; §40 removed the Settings door and promoted it
    // to the Home menu, leaving the parent stale — Back
    // from a Home-opened Referrals landed on Settings
    // (the owner's phone, 2 Dec 2026 05:12 WIB). The
    // account-screen door is the default origin; the Home
    // menu pill passes referralsFromHome.
    check(parent(Screen.REFERRALS) == Screen.NETWORK_ACCOUNT,
        "Referrals (§41, opened from the account screen) -> Account")
    check(
        NavGraph.parent(Screen.REFERRALS, false, false, false, referralsFromHome = true) ==
            Screen.HOME,
        "Referrals (§41, opened from Home) -> Home"
    )
    check(parent(Screen.NETWORK_SIGNIN) == Screen.NETWORK_ACCOUNT, "Network sign-in (§35) -> Account")
    check(parent(Screen.NETWORK_EDIT) == Screen.NETWORK_ACCOUNT, "Profile edit (§35) -> Account")
    check(parent(Screen.NETWORK_LINK_CONFIRM) == Screen.NETWORK_ACCOUNT, "Link confirm (§35) -> Account")
    check(parent(Screen.NETWORK_PROFILE) == Screen.NETWORK_ACCOUNT, "Member profile (§35) -> Account")
    check(parent(Screen.NETWORK_BLOCKED) == Screen.NETWORK_ACCOUNT, "Blocked list (§35) -> Account")
    check(parent(Screen.NETWORK_DELETE) == Screen.NETWORK_ACCOUNT, "Account delete (§35) -> Account")
    check(parent(Screen.MEMBER_DETAIL) == Screen.ADDRESS_BOOK, "Member detail (§35) -> Address book")

    // Every chain terminates at a root within a few steps, in
    // every flag combination — Back can never loop. §41 adds
    // the referralsFromHome axis: Referrals -> Home directly,
    // or Referrals -> Account -> Settings -> Home.
    for (s in Screen.values()) {
        for (adding in listOf(false, true)) {
            for (refHome in listOf(false, true)) {
                var cur: Screen? = s
                var steps = 0
                while (cur != null && steps <= 6) {
                    cur = NavGraph.parent(cur, false, adding, false, refHome)
                    steps++
                }
                check(cur == null,
                    "parent chain from $s (adding=$adding, refHome=$refHome) must terminate, " +
                        "took $steps steps")
            }
        }
    }

    println("NavGraph checks PASSED (Back routing + termination for all ${Screen.values().size} screens)")
}

private fun pullChecks() {
    // Slop 10px, threshold 100px of pull past the slop.
    fun tracker() = PullTracker(slopPx = 10f, thresholdPx = 100f)

    // A tap and a sub-slop wiggle never take the gesture over.
    val tap = tracker()
    tap.onDown(500f)
    check(!tap.onMove(505f, atTop = true), "5px move must not intercept")
    check(!tap.onMove(509f, atTop = true), "9px move must not intercept")
    check(!tap.intercepted, "tap must leave the tracker un-intercepted")

    // A downward drag at the top past the slop intercepts, and the
    // distance is measured past the slop.
    val drag = tracker()
    drag.onDown(500f)
    check(drag.onMove(511f, atTop = true), "11px down at the top must intercept")
    check(drag.intercepted, "tracker must report intercepted")
    check(drag.pullDistance == 1f, "distance past slop must be 1px, was ${drag.pullDistance}")
    check(!drag.armed(), "1px of pull must not be armed")
    check(drag.onPull(560f) == 50f, "pull to 560 must measure 50px")
    check(!drag.armed(), "50px of pull must not be armed")
    check(drag.onPull(610f) == 100f, "pull to 610 must measure 100px")
    check(drag.armed(), "100px of pull must be armed")
    // Pushing back up shrinks the distance and disarms.
    check(drag.onPull(580f) == 70f, "push back to 580 must measure 70px")
    check(!drag.armed(), "70px of pull must not be armed")

    // An upward drag never intercepts (that is scrolling).
    val up = tracker()
    up.onDown(500f)
    check(!up.onMove(400f, atTop = true), "upward move must not intercept")
    check(!up.onMove(100f, atTop = true), "long upward move must not intercept")

    // The false-trigger guard (§20): while the content is not at
    // the top the anchor follows the finger, so a long scroll that
    // ends at the top with a small downward drift measures from
    // the top — it cannot fire on the scroll's momentum.
    val scroll = tracker()
    scroll.onDown(100f)
    check(!scroll.onMove(400f, atTop = false), "move while scrolled must not intercept")
    check(!scroll.onMove(405f, atTop = true), "5px drift after reaching the top must not intercept")
    check(scroll.onMove(415f, atTop = true), "15px from the top anchor must intercept")
    check(scroll.pullDistance == 5f, "distance must be measured from the top anchor, was ${scroll.pullDistance}")

    // Reset clears everything; a MOVE with no DOWN just anchors.
    scroll.reset()
    check(!scroll.intercepted && scroll.pullDistance == 0f, "reset must clear the tracker")
    check(!scroll.onMove(700f, atTop = true), "move with no down must only anchor")

    // §21, failure mode 1 — the gesture the ScrollView owns from
    // the start (the finger landed on a view that consumed
    // nothing, so interception was never consulted and every MOVE
    // arrives through onTouchEvent). PullScrollView now feeds
    // those MOVEs to onMove exactly as interception would; the
    // pull must arm and fire identically.
    val owned = tracker()
    owned.onDown(300f)
    check(!owned.onMove(305f, atTop = true), "touch path: 5px must not intercept")
    check(owned.onMove(320f, atTop = true), "touch path: 20px down at the top must intercept")
    check(owned.onPull(420f) == 110f, "touch path: pull must measure 110px, was ${owned.pullDistance}")
    check(owned.armed(), "touch path: 110px of pull must be armed")

    // §21, failure mode 2 — one continuous gesture: scroll up
    // through content, reach the top mid-gesture, keep pulling
    // down. While scrolled, the anchor follows the finger (fed
    // from onTouchEvent, ScrollView having taken the gesture for
    // scrolling); at the top the pull measures from there and
    // cannot fire on the scroll's own travel.
    val journey = tracker()
    journey.onDown(900f)
    check(!journey.onMove(700f, atTop = false), "journey: scrolling up must not intercept")
    check(!journey.onMove(500f, atTop = false), "journey: still scrolling must not intercept")
    check(!journey.onMove(300f, atTop = false), "journey: anchor keeps following while scrolled")
    check(!journey.onMove(305f, atTop = true), "journey: 5px past the top anchor must not intercept")
    check(journey.onMove(315f, atTop = true), "journey: 15px past the top anchor must intercept")
    check(journey.pullDistance == 5f, "journey: distance from the top anchor, was ${journey.pullDistance}")
    check(!journey.armed(), "journey: the scroll's travel must not arm the pull")
    check(journey.onPull(405f) == 95f, "journey: continued pull must measure 95px")
    check(!journey.armed(), "journey: 95px must not be armed")
    check(journey.onPull(415f) == 105f, "journey: pull to threshold must measure 105px")
    check(journey.armed(), "journey: a deliberate pull past the threshold must be armed")

    // A fresh gesture after a fired pull starts clean.
    journey.reset()
    journey.onDown(100f)
    check(!journey.onMove(105f, atTop = true), "after reset, a 5px move must not intercept")
    check(journey.pullDistance == 0f, "after reset, no distance may carry over")

    // The indicator phases.
    check(pullPhase(0f, 100f) == PullPhase.HIDDEN, "no pull must hide the indicator")
    check(pullPhase(50f, 100f) == PullPhase.PULLING, "half pull must show PULLING")
    check(pullPhase(100f, 100f) == PullPhase.ARMED, "full pull must show ARMED")
    check(pullPhase(160f, 100f) == PullPhase.ARMED, "over-pull must stay ARMED")

    println("PullTracker checks PASSED (interception + re-anchor guard + phases)")
}

private fun recentsChecks() {
    fun addr(i: Int) = "%064x".format(i)

    check(Recents.push(emptyList(), addr(1)) == listOf(addr(1)), "push onto empty")
    check(Recents.push(listOf(addr(1)), addr(2)) == listOf(addr(2), addr(1)), "newest first")
    check(
        Recents.push(listOf(addr(2), addr(1)), addr(1)) == listOf(addr(1), addr(2)),
        "re-send must move the address to the front, deduplicated"
    )
    check(
        Recents.push(listOf(addr(1)), "not an address") == listOf(addr(1)),
        "a malformed address must change nothing"
    )
    check(
        Recents.push(listOf(addr(1)), addr(2).uppercase()) == listOf(addr(2), addr(1)),
        "uppercase input must canonicalise and dedupe"
    )

    // The cap: ten distinct sends keep the newest eight.
    var list = emptyList<String>()
    for (i in 1..10) list = Recents.push(list, addr(i))
    check(list.size == Recents.MAX, "list must cap at ${Recents.MAX}, was ${list.size}")
    check(list.first() == addr(10) && list.last() == addr(3), "the oldest must fall off the tail")

    // The store round-trips, and junk on disk reads back as the
    // addresses it contains (or nothing).
    check(Recents.parse(Recents.serialize(list)) == list, "serialize/parse must round-trip")
    check(Recents.parse(null).isEmpty(), "null store must be empty")
    check(Recents.parse("").isEmpty(), "empty store must be empty")
    check(Recents.parse("no addresses here").isEmpty(), "junk store must be empty")
    check(
        Recents.parse("[\"${addr(5)}\",\"${addr(5)}\",\"${addr(6)}\"]") == listOf(addr(5), addr(6)),
        "stored duplicates must collapse"
    )

    println("Recents checks PASSED (push/dedupe/cap + store round-trip)")
}

private fun walletsChecks() {
    fun entry(id: String, address: String = "addr-$id") =
        WalletEntry(id, Wallets.defaultLabel(id), address)

    // Ids climb past the largest in use and never recycle one.
    check(Wallets.nextId(emptyList()) == "w1", "first wallet id must be w1")
    check(Wallets.nextId(listOf("w1")) == "w2", "second wallet id must be w2")
    check(Wallets.nextId(listOf("w1", "w3")) == "w4", "ids must climb past the largest")
    check(Wallets.nextId(listOf("w2")) == "w3", "a removed wallet's id must not be recycled")
    check(Wallets.nextId(listOf("junk", "w7")) == "w8", "non-numeric ids are ignored")
    check(Wallets.defaultLabel("w3") == "Wallet 3", "default label follows the id")

    // Add appends; a duplicate id is left alone.
    val one = Wallets.add(emptyList(), entry("w1"))
    check(one.size == 1 && one[0].id == "w1", "add must append")
    check(Wallets.add(one, entry("w1")).size == 1, "add with an existing id must change nothing")
    val two = Wallets.add(one, entry("w2"))
    check(two.map { it.id } == listOf("w1", "w2"), "add must keep order")

    // Address lookup is case-insensitive (the §21 duplicate rule).
    val mixed = listOf(WalletEntry("w1", "Wallet 1", "ABCDEF"))
    check(Wallets.byAddress(mixed, "abcdef")?.id == "w1", "byAddress must match case-insensitively")
    check(Wallets.byAddress(mixed, "123456") == null, "byAddress must miss unknown addresses")

    // Rename trims and applies; a blank label changes nothing.
    val renamed = Wallets.rename(two, "w2", "  Savings  ")
    check(renamed[1].label == "Savings", "rename must trim and apply")
    check(renamed[0].label == "Wallet 1", "rename must touch only its wallet")
    check(Wallets.rename(two, "w2", "   ") == two, "a blank rename must change nothing")
    check(Wallets.rename(two, "w9", "Nope") == two, "renaming a missing wallet must change nothing")

    // Removal + the active wallet afterwards.
    check(Wallets.remove(two, "w1").map { it.id } == listOf("w2"), "remove must drop only its wallet")
    check(Wallets.remove(two, "w9") == two, "removing a missing wallet must change nothing")
    check(Wallets.activeAfterRemoval(two, "w2", "w1") == "w1",
        "removing a non-active wallet keeps the active one")
    check(Wallets.activeAfterRemoval(two, "w1", "w1") == "w2",
        "removing the active wallet activates the first remaining")
    check(Wallets.activeAfterRemoval(one, "w1", "w1") == null,
        "removing the last wallet leaves no active wallet")
    check(Wallets.activeAfterRemoval(two, "w9", null) == null,
        "no active wallet stays no active wallet")

    // The row model (§26): truncation, active marking, totals.
    check(Wallets.truncatedAddress("6fb0c1d4e5e3f2459dfb83c97446d5697c0d1b9f623b367174eb09730f77b42b") ==
        "6fb0c1…77b42b", "a 64-hex address truncates to first 6 … last 6")
    check(Wallets.truncatedAddress("short") == "short", "a short address is shown whole")
    check(Wallets.truncatedAddress("1234567890123") == "1234567890123", "13 chars are shown whole")
    check(Wallets.truncatedAddress("12345678901234") == "123456…901234", "14 chars truncate")

    val balances = mapOf<String, BigInteger?>(
        "addr-w1" to BigInteger("1500000000"),
        "addr-w2" to null,
        "addr-w3" to BigInteger("500000000")
    )
    val three = two + entry("w3")
    val rows: List<WalletRow> = Wallets.rows(three, "w2", balances)
    check(rows.map { it.entry.id } == listOf("w1", "w2", "w3"), "rows keep registry order")
    check(rows.map { it.active } == listOf(false, true, false), "only the active wallet is marked")
    check(rows[0].balanceUnits == BigInteger("1500000000"), "a row carries its own address's balance")
    check(rows[1].balanceUnits == null, "a never-loaded wallet's balance stays unknown, not zero")
    check(rows[2].balanceUnits == BigInteger("500000000"), "the third row carries its balance")
    check(rows[0].shortAddress == Wallets.truncatedAddress("addr-w1"),
        "a row carries its truncated address")
    check(Wallets.rows(two, "w9", balances).none { it.active },
        "an unknown active id marks nothing")
    check(Wallets.rows(two, null, balances).none { it.active },
        "no active id marks nothing")
    check(Wallets.totalUnits(rows) == BigInteger("2000000000"),
        "the total sums the known balances only")
    check(Wallets.unknownBalances(rows) == 1, "unknown balances are counted, not zeroed silently")
    check(Wallets.totalUnits(Wallets.rows(two, "w1", emptyMap())) == BigInteger.ZERO,
        "no known balances total zero")
    check(Wallets.unknownBalances(Wallets.rows(two, "w1", emptyMap())) == 2,
        "every row unknown counts every row")

    // The Solana block of the row model (§31): known states
    // ride along keyed by the wallet's OWN Orien address; a
    // wallet missing from the map is UNKNOWN (no info object),
    // never "no account"; a linked wallet's row truncates the
    // Solana address with the same rule as the Orien one.
    val solAddress = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk"
    val solana = mapOf<String, WalletSolanaInfo?>(
        "addr-w1" to WalletSolanaInfo(
            linked = true, address = solAddress,
            lamports = BigInteger("250000000"), usdcMicro = BigInteger("12500000")
        ),
        "addr-w2" to WalletSolanaInfo(
            linked = false, address = null, lamports = null, usdcMicro = null
        ),
        "addr-w3" to WalletSolanaInfo(
            linked = true, address = solAddress, lamports = null, usdcMicro = null
        )
    )
    val solRows = Wallets.rows(three, "w2", balances, solana)
    check(solRows[0].solana?.linked == true, "a linked wallet's row says linked")
    check(solRows[0].solana?.lamports == BigInteger("250000000"),
        "a linked row carries its own lamports")
    check(solRows[0].solana?.usdcMicro == BigInteger("12500000"),
        "a linked row carries its own USDC")
    check(solRows[0].shortSolanaAddress == Wallets.truncatedAddress(solAddress),
        "the Solana address truncates like the Orien one")
    check(solRows[1].solana?.linked == false, "a known-unlinked wallet's row says so")
    check(solRows[1].shortSolanaAddress == null, "an unlinked wallet has no Solana address")
    check(solRows[2].solana?.linked == true && solRows[2].solana?.lamports == null,
        "a linked wallet with never-loaded balances keeps them unknown, not zero")
    check(rows[0].solana == null && rows[0].shortSolanaAddress == null,
        "rows built without the Solana map stay unknown")
    check(Wallets.rows(three, "w2", balances, emptyMap()).all { it.solana == null },
        "an empty Solana map leaves every row unknown")

    println("Wallets checks PASSED (ids + add/dedupe + rename + removal/active rules + row model)")
}

private fun currencyChecks() {
    fun cur(code: String?): Currency = Currencies.byCode(code)

    // The supported set: exactly the owner's list, USD the
    // default first and IDR — his own currency — second, easy to
    // find. Zero-decimal currencies are IDR/JPY/KRW/VND only.
    val required = listOf(
        "USD", "IDR", "EUR", "GBP", "JPY", "CNY", "HKD", "SGD", "MYR",
        "THB", "PHP", "VND", "KRW", "INR", "AUD", "CAD", "CHF", "AED"
    )
    check(Currencies.ALL.map { it.code }.toSet() == required.toSet(),
        "the currency set must be exactly the required 18, was ${Currencies.ALL.map { it.code }}")
    check(Currencies.ALL.size == required.size, "no duplicate currencies")
    check(Currencies.ALL[0].code == "USD", "USD must be first (the default)")
    check(Currencies.ALL[1].code == "IDR", "IDR must be second (easy to find)")
    for (c in Currencies.ALL) {
        val want = if (c.code in listOf("IDR", "JPY", "KRW", "VND")) 0 else 2
        check(c.decimals == want, "${c.code} must have $want decimals, has ${c.decimals}")
        check(c.symbol.isNotEmpty() && c.name.isNotEmpty(), "${c.code} needs a symbol and a name")
    }

    // Stored-code lookup: case-insensitive; junk falls back to
    // USD, never to a guess at another currency.
    check(cur("idr").code == "IDR", "lowercase idr must resolve")
    check(cur(" Eur ").code == "EUR", "padded mixed-case must resolve")
    check(cur("XXX").code == "USD", "an unknown code must fall back to USD")
    check(cur(null).code == "USD", "a missing code must fall back to USD")
    check(cur("").code == "USD", "an empty code must fall back to USD")

    // Rate lookup over a CoinGecko-shaped map (lowercase keys).
    val rates = mapOf("usd" to 70.0, "idr" to 1_085_000.0, "eur" to 64.0)
    check(Currencies.rate(rates, "USD") == 70.0, "rate lookup must be case-insensitive")
    check(Currencies.rate(rates, "idr") == 1_085_000.0, "rate lookup must find IDR")
    check(Currencies.rate(rates, "JPY") == null, "a missing rate must be null")
    check(Currencies.rate(mapOf("usd" to 0.0), "USD") == null, "a zero rate is unusable")
    check(Currencies.rate(mapOf("usd" to -5.0), "USD") == null, "a negative rate is unusable")

    // The per-ORN price in another currency: the same real swap
    // as the USD checks (248.22 ORN for 0.14 SOL), SOL at
    // Rp1,085,000 → one ORN ≈ Rp612.
    val idrPrice = Currencies.pricePerOrn("140000000", "248220000000", 1_085_000.0)
    check(idrPrice != null && idrPrice > 605.0 && idrPrice < 620.0,
        "pricePerOrn of the real swap in IDR must be ≈612, was $idrPrice")
    check(Currencies.pricePerOrn("0", "248220000000", 70.0) == null, "zero lamports must give no price")
    check(Currencies.pricePerOrn("140000000", "0", 70.0) == null, "zero ORN must give no price")
    check(Currencies.pricePerOrn("140000000", "248220000000", 0.0) == null, "zero SOL rate must give no price")
    check(Currencies.pricePerOrn("junk", "248220000000", 70.0) == null, "non-numeric amounts must give no price")

    // Conversion between two SOL-rated currencies: the board
    // history's $9.94 swap is Rp154,070 at 15,500 per dollar.
    val rp = Currencies.convert(9.94, 70.0, 1_085_000.0)
    check(rp != null && rp > 154_000.0 && rp < 154_150.0, "convert $9.94 to IDR must be ≈154,070, was $rp")
    check(Currencies.convert(9.94, 0.0, 1_085_000.0) == null, "a zero source rate must give no conversion")
    check(Currencies.convert(9.94, 70.0, 0.0) == null, "a zero target rate must give no conversion")

    // The fallback rule (§22): the selected currency's own price
    // when it can be derived; the USD price (rendered AS USD)
    // when it cannot; null when there is no price at all.
    val usd = Currencies.USD
    val idr = cur("IDR")
    val pickedUsd = Currencies.pickPrice(usd, 0.0395, "140000000", "248220000000", rates)
    check(pickedUsd != null && pickedUsd.second == usd && pickedUsd.first == 0.0395,
        "USD selected must pick the USD price")
    val pickedIdr = Currencies.pickPrice(idr, 0.0395, "140000000", "248220000000", rates)
    check(pickedIdr != null && pickedIdr.second == idr && pickedIdr.first > 605.0 && pickedIdr.first < 620.0,
        "IDR selected with a rate must pick the IDR price, was $pickedIdr")
    val noRates = Currencies.pickPrice(idr, 0.0395, "140000000", "248220000000", emptyMap())
    check(noRates != null && noRates.second == usd && noRates.first == 0.0395,
        "IDR selected without a rate must fall back to the USD price in USD")
    val noSwap = Currencies.pickPrice(idr, 0.0395, null, null, rates)
    check(noSwap != null && noSwap.second == usd, "no swap amounts must fall back to USD")
    check(Currencies.pickPrice(idr, null, "140000000", "248220000000", emptyMap()) == null,
        "no rate and no USD price must give no price")
    check(Currencies.pickPrice(usd, null, "140000000", "248220000000", rates) == null,
        "USD selected with no USD price must give no price")

    // Formatting: symbols, grouping, per-currency decimals.
    check(Currencies.format(1234.5, usd) == "$1,234.50", "USD grouping + 2 decimals")
    check(Currencies.format(1234567.89, usd) == "$1,234,567.89", "USD multi-group")
    check(Currencies.format(15500.0, idr) == "Rp15,500", "IDR grouping, 0 decimals")
    check(Currencies.format(870.0, idr) == "Rp870", "IDR plain amount")
    check(Currencies.format(0.0, idr) == "Rp0", "IDR zero")
    check(Currencies.format(123456.0, cur("JPY")) == "¥123,456", "JPY grouping, 0 decimals")
    check(Currencies.format(0.0, cur("EUR")) == "€0.00", "EUR zero keeps 2 decimals")

    // The never-zero rule: a real positive amount never renders
    // as zero in any currency (FeeMath's USD honesty, generalised).
    check(Currencies.format(62.5, idr) == "Rp62.50", "small IDR keeps 2 decimals, not Rp63/Rp0")
    check(Currencies.format(0.06, idr) == "Rp0.06", "sub-rupiah dust must not render as Rp0")
    check(Currencies.format(0.004, idr) == "Rp0.0040", "deep dust keeps 4 decimals")
    check(Currencies.format(0.003, cur("EUR")) == "€0.0030", "sub-cent EUR keeps 4 decimals")

    // Unit prices: fine at small magnitudes, plain at large ones.
    check(Currencies.formatUnitPrice(0.0416, usd) == "$0.042", "USD unit price keeps 3 decimals")
    check(Currencies.formatUnitPrice(0.034, cur("EUR")) == "€0.034", "EUR unit price keeps 3 decimals")
    check(Currencies.formatUnitPrice(620.0, idr) == "Rp620", "IDR unit price is a whole number")
    check(Currencies.formatUnitPrice(18500.0, idr) == "Rp18,500", "IDR unit price groups")
    check(Currencies.formatUnitPrice(6.2, cur("JPY")) == "¥6.2", "small JPY unit price keeps 1 decimal")
    check(Currencies.formatUnitPrice(0.0004, usd) == "$0.0004", "a dust unit price must not render as zero")

    println("Currencies checks PASSED (set + lookup + rates + conversion + fallback + formatting)")
}

private fun swapMathChecks() {
    // The real board rate of the last completed swap (§19):
    // SOL at $70. $10 buys 1/7 SOL = 0.142857142857… SOL; rounded
    // DOWN to whole lamports that is 142,857,142 lamports, whose
    // exact value is $9.99999994 — never a lamport more than the
    // $10 implies.
    val lamports = SwapMath.lamportsForUsd(10.0, 70.0)
    check(lamports == 142_857_142L, "lamportsForUsd(10, 70) must floor to 142857142, was $lamports")
    val exact = SwapMath.usdForLamports(142_857_142L, 70.0)
    check(exact < 10.0 && exact > 9.9999, "the rounded amount must be worth just under $10, was $exact")
    check(SwapMath.usdForLamports(140_000_000L, 70.0).let { it > 9.79 && it < 9.81 },
        "0.14 SOL at $70 is $9.80")

    // An exactly-dividing case loses nothing.
    check(SwapMath.lamportsForUsd(7.0, 70.0) == 100_000_000L, "lamportsForUsd(7, 70) must be 0.1 SOL exactly")
    check(SwapMath.usdForLamports(SwapMath.lamportsForUsd(7.0, 70.0)!!, 70.0).let { it > 6.99 && it < 7.01 },
        "an exact conversion must round-trip")

    // The round-DOWN rule against a repeating rate: $1 at $3/SOL
    // is 0.333… SOL → 333,333,333 lamports, worth $0.999999999.
    val third = SwapMath.lamportsForUsd(1.0, 3.0)
    check(third == 333_333_333L, "lamportsForUsd(1, 3) must floor, was $third")
    check(SwapMath.usdForLamports(third!!, 3.0) < 1.0, "a floored amount never exceeds the typed USD")

    // Per-ORN entry: 248.22 ORN at $0.04/ORN is $9.9288 total →
    // at $70/SOL, 141,840,000 lamports exactly.
    val perOrn = SwapMath.lamportsForPerOrnUsd(0.04, 248_220_000_000L, 70.0)
    check(perOrn == 141_840_000L, "lamportsForPerOrnUsd(0.04, 248.22 ORN, 70) must be 141840000, was $perOrn")
    // And the two entry modes agree on the same offer.
    check(SwapMath.lamportsForUsd(9.9288, 70.0) == perOrn,
        "total-USD and per-ORN entry must agree")

    // Unusable inputs give null — the UI disables USD mode
    // rather than guessing a rate (§22).
    check(SwapMath.lamportsForUsd(10.0, null) == null, "no rate must give null")
    check(SwapMath.lamportsForUsd(10.0, 0.0) == null, "a zero rate must give null")
    check(SwapMath.lamportsForUsd(10.0, -70.0) == null, "a negative rate must give null")
    check(SwapMath.lamportsForUsd(10.0, Double.NaN) == null, "a NaN rate must give null")
    check(SwapMath.lamportsForUsd(0.0, 70.0) == null, "a zero USD amount must give null")
    check(SwapMath.lamportsForUsd(-5.0, 70.0) == null, "a negative USD amount must give null")
    check(SwapMath.lamportsForPerOrnUsd(0.04, 0L, 70.0) == null, "zero ORN must give null")
    check(SwapMath.lamportsForPerOrnUsd(0.0, 248_220_000_000L, 70.0) == null, "a zero price must give null")
    check(SwapMath.lamportsForPerOrnUsd(0.04, 248_220_000_000L, null) == null, "per-ORN with no rate must give null")
    // A dust USD amount that floors to zero lamports is no offer.
    check(SwapMath.lamportsForUsd(0.000000001, 70.0) == null, "a sub-lamport USD amount must give null")

    println("SwapMath checks PASSED (USD→lamports floor rounding + per-ORN + unusable inputs)")
}

private fun qrChecks() {
    // A SYNTHETIC address — the same hex pattern the fee checks
    // use, never a real wallet's address.
    val addr = "0123456789abcdef".repeat(4)

    // The matrix must exist and be genuinely two-tone: the
    // v0.3.0 failure was a BLANK (all-light) render, so dark and
    // light module counts are both pinned in a sane range.
    val m = QrPixels.matrix(addr)
    check(m != null, "matrix must encode a 64-hex address")
    val mm = m!!
    check(mm.isNotEmpty() && mm.all { it.size == mm[0].size }, "matrix must be rectangular")
    var dark = 0
    var total = 0
    for (row in mm) for (cell in row) { total++; if (cell) dark++ }
    check(dark > total / 5 && dark < total * 4 / 5,
        "matrix must be two-tone (dark $dark of $total — a blank or solid box fails here)")

    // The quiet zone: all four corners are light modules.
    val h = mm.size
    val w = mm[0].size
    check(!mm[0][0] && !mm[0][w - 1] && !mm[h - 1][0] && !mm[h - 1][w - 1],
        "the quiet-zone corners must be light")
    // The finder pattern: ZXing pads a 4-module quiet zone, so
    // the top-left finder's centre sits at (7, 7) and its outer
    // corner at (4, 4) — both dark in any real QR.
    check(mm[4][4], "the finder outer corner (4,4) must be dark")
    check(mm[7][7], "the finder centre (7,7) must be dark")

    // The pixel render: whole-module scaling on white — corners
    // white, and a large dark-pixel population (a blank render
    // has none).
    val size = 660
    val px = QrPixels.argb(addr, size)
    check(px != null && px.size == size * size, "argb must produce a full pixel array")
    val pixels = px!!
    val black = 0xFF000000.toInt()
    val white = 0xFFFFFFFF.toInt()
    check(pixels[0] == white && pixels[size - 1] == white &&
        pixels[(size - 1) * size] == white && pixels[size * size - 1] == white,
        "the rendered corners must be white (quiet zone)")
    val darkPx = pixels.count { it == black }
    check(darkPx > 50_000, "the render must carry the code (dark pixels $darkPx — blank fails)")
    check(pixels.all { it == black || it == white }, "the render must be pure black on white")

    // The round trip: ZXing's own reader must decode the pixels
    // back to the exact input — the code is not just non-blank,
    // it is SCANNABLE.
    val source = RGBLuminanceSource(size, size, pixels)
    val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    check(decoded == addr, "the rendered QR must decode back to the address, was $decoded")

    // Failure is null, never a blank success.
    check(QrPixels.matrix("") == null, "empty text must give no matrix")
    check(QrPixels.argb("", size) == null, "empty text must give no pixels")
    check(QrPixels.argb(addr, 0) == null, "a zero size must give no pixels")

    println("QrPixels checks PASSED (non-blank matrix + quiet zone + finder + decode round-trip)")
}

private fun priceLadderChecks() {
    // Best ask: the minimum SOL-per-ORN over the open sells,
    // chosen by exact cross-multiplication.
    val realSwap = 140_000_000L to "248220000000" // 0.14 SOL / 248.22 ORN ≈ 0.000564
    val dearer = 200_000_000L to "200000000000"   // 0.20 SOL / 200 ORN = 0.001
    val best = Currencies.bestAskSolPerOrn(listOf(dearer, realSwap))
    check(best != null && best > 0.00056 && best < 0.00057,
        "the best ask must be the cheaper offer's rate, was $best")
    check(Currencies.bestAskSolPerOrn(listOf(realSwap)) == best, "a single offer is its own best")
    // An exact-arithmetic near-tie: 1000000007/3000000022 is a
    // hair BELOW 1/3 — the pick must follow the exact order.
    val hair = Currencies.bestAskSolPerOrn(listOf(1L to "3", 1_000_000_007L to "3000000022"))
    check(hair != null && hair < 1.0 / 3.0 && hair > 0.3333,
        "the exact minimum must win the near-tie, was $hair")
    // Junk is not an offer.
    check(Currencies.bestAskSolPerOrn(emptyList()) == null, "no offers must give no ask")
    check(Currencies.bestAskSolPerOrn(listOf(0L to "100")) == null, "zero lamports is not an offer")
    check(Currencies.bestAskSolPerOrn(listOf(-5L to "100")) == null, "negative lamports is not an offer")
    check(Currencies.bestAskSolPerOrn(listOf(100L to "0")) == null, "zero ORN is not an offer")
    check(Currencies.bestAskSolPerOrn(listOf(100L to "junk")) == null, "unparseable ORN is not an offer")
    check(Currencies.bestAskSolPerOrn(listOf(0L to "5", realSwap)) == best,
        "junk entries must not disturb the real minimum")

    // The headline ladder: ask first (in the selected currency
    // when rated, else USD), then the last swap, then nothing.
    val rates = mapOf("usd" to 70.0, "idr" to 1_085_000.0)
    val ask = 0.0005 // SOL per ORN
    val idr = Currencies.byCode("IDR")
    val jpy = Currencies.byCode("JPY")
    val headlineIdr = Currencies.pickHeadline(idr, ask, 0.0395, "140000000", "248220000000", rates)
    check(headlineIdr != null && headlineIdr.second == idr &&
        headlineIdr.first > 542.0 && headlineIdr.first < 543.0,
        "ask + IDR rate must headline in IDR (0.0005 × 1,085,000 = 542.5), was $headlineIdr")
    val headlineJpy = Currencies.pickHeadline(jpy, ask, 0.0395, "140000000", "248220000000", rates)
    check(headlineJpy != null && headlineJpy.second == Currencies.USD &&
        headlineJpy.first > 0.034 && headlineJpy.first < 0.036,
        "ask without a JPY rate must headline in USD (0.0005 × 70 = 0.035), was $headlineJpy")
    val swapIdr = Currencies.pickHeadline(idr, null, 0.0395, "140000000", "248220000000", rates)
    check(swapIdr != null && swapIdr.second == idr && swapIdr.first > 605.0 && swapIdr.first < 620.0,
        "no ask must fall back to the last swap in IDR, was $swapIdr")
    val swapUsdOnly = Currencies.pickHeadline(idr, null, 0.0395, "140000000", "248220000000", emptyMap())
    check(swapUsdOnly != null && swapUsdOnly.second == Currencies.USD && swapUsdOnly.first == 0.0395,
        "no ask and no rates must fall back to the USD swap price, was $swapUsdOnly")
    check(Currencies.pickHeadline(idr, null, null, null, null, rates) == null,
        "no ask and no swap must give no headline")
    check(Currencies.pickHeadline(idr, ask, null, null, null, emptyMap()) == null,
        "an ask with no SOL rate anywhere cannot be priced — no invented price")
    val zeroAsk = Currencies.pickHeadline(idr, 0.0, 0.0395, "140000000", "248220000000", rates)
    check(zeroAsk != null && zeroAsk.second == idr && zeroAsk.first > 605.0,
        "a zero ask is no ask — the swap fallback must lead, was $zeroAsk")

    // The poll's repaint decision: transitions count, real moves
    // count, float noise does not.
    check(!Currencies.priceChanged(null, null), "no price -> no price is not a change")
    check(Currencies.priceChanged(null, 0.045), "a first price is a change")
    check(Currencies.priceChanged(0.045, null), "a lost price is a change")
    check(!Currencies.priceChanged(0.045, 0.045), "the same price is not a change")
    check(!Currencies.priceChanged(1.0, 1.0 + 1e-12), "float noise is not a change")
    check(Currencies.priceChanged(1.0, 1.001), "a real move is a change")
    check(Currencies.priceChanged(0.039, 0.045), "the ask replacing the stale swap is a change")

    println("Price ladder checks PASSED (best ask + headline fallback + repaint decision)")
}

/** Theme registry (§24; ten palettes since §29): the picker's
 * order and name keys, the persistence key, the default, the
 * byId fallback — and above all COMPLETENESS: every theme
 * defines every role, so no screen can meet a palette with a
 * hole in it. The Ungu Orien values are pinned to the shipped
 * §23 palette, since the default theme must be the old app,
 * colour for colour. The persisted ids of the original five
 * are pinned too: an existing user's stored choice must keep
 * resolving to the same palette. */
private fun themeChecks() {
    check(Themes.PREF_KEY == "appTheme", "theme persistence key must be 'appTheme'")
    check(Themes.ALL.size == 10, "exactly ten themes, was ${Themes.ALL.size}")
    check(
        Themes.ALL.map { it.nameKey } ==
            listOf(
                "theme_name_ungu", "theme_name_gelap", "theme_name_terang",
                "theme_name_biru", "theme_name_emas", "theme_name_zamrud",
                "theme_name_sakura", "theme_name_sunset", "theme_name_marun",
                "theme_name_monokrom"
            ),
        "theme picker order/name keys, was ${Themes.ALL.map { it.nameKey }}"
    )
    check(
        Themes.ALL.map { it.id } ==
            listOf("ungu", "gelap", "terang", "biru", "emas", "zamrud", "sakura", "sunset", "marun", "monokrom"),
        "theme ids (persisted identities) must stay stable, was ${Themes.ALL.map { it.id }}"
    )
    check(Themes.ALL.map { it.id }.distinct().size == 10, "theme ids must be unique")
    check(Themes.ALL.map { it.nameKey }.distinct().size == 10, "theme name keys must be unique")
    check(Themes.DEFAULT == Themes.UNGU, "the default theme is Ungu Orien")
    check(Themes.ALL.first() == Themes.DEFAULT, "Ungu Orien sits first in the picker")

    // Completeness: every theme defines every role, no extras.
    for (t in Themes.ALL) {
        val roles = Themes.rolesOf(t)
        check(
            roles.keys == Themes.ROLES.toSet(),
            "${t.id} must define exactly the ${Themes.ROLES.size} roles, was ${roles.keys}"
        )
        check(roles.size == Themes.ROLES.size, "${t.id} role count")
    }

    // Lookup: known ids resolve; anything else lands on default.
    for (t in Themes.ALL) check(Themes.byId(t.id) == t, "byId(${t.id})")
    check(Themes.byId(null) == Themes.DEFAULT, "byId(null) is the default")
    check(Themes.byId("") == Themes.DEFAULT, "byId(blank) is the default")
    check(Themes.byId("purple-rain") == Themes.DEFAULT, "byId(unknown) is the default")

    // The default theme IS the shipped palette (§23), pinned.
    val u = Themes.UNGU
    check(u.accent == 0xFFB8C7FF.toInt(), "Ungu accent is the shipped pearl violet")
    check(u.accentInk == 0xFF2B2C31.toInt(), "Ungu accentInk")
    check(u.primary == 0xFFEDF3F7.toInt(), "Ungu primary")
    check(u.card == 0xFF1A2433.toInt(), "Ungu card")
    check(u.inset == 0xFF121A26.toInt(), "Ungu inset")
    check(u.bgTop == 0xFF191924.toInt() && u.bgBottom == 0xFF0C0C13.toInt(), "Ungu backdrop")
    check(u.glowA == 0xFFCABBFC.toInt() && u.glowC == 0xFFAADCD2.toInt(), "Ungu glows")
    check(u.pillFill == 0xE6141C28.toInt(), "Ungu pull pill")

    // The ten palettes are genuinely ten: accents all differ.
    check(
        Themes.ALL.map { it.accent }.distinct().size == 10,
        "every theme's accent must differ (a copy-pasted palette is not a theme)"
    )

    println("Theme checks PASSED (10 complete palettes, default Ungu Orien, key '${Themes.PREF_KEY}')")
}

/** Multi-language strings (§27, v0.5.6): the sixteen tables are
 * COMPLETE on their own — every table carries exactly the
 * English key set with no blank value, so no screen can ever
 * come up half-translated — the fallback chain works (active
 * language → English → the key itself), template substitution
 * fills {0}, {1}… in order, the brand tagline stays identical
 * in every language, and no value anywhere looks like wallet
 * data (a 64-hex address). */
private fun languageChecks() {
    check(Strings.PREF_KEY == "appLanguage", "language persistence key must be 'appLanguage'")
    check(Strings.ALL.size == 16, "exactly sixteen languages, was ${Strings.ALL.size}")
    check(
        Strings.ALL.map { it.id } ==
            listOf("en", "id", "ms", "zh", "es", "pt", "hi", "vi", "th", "ru", "ja", "ko", "tr", "ar", "fr", "de"),
        "language picker order/ids, was ${Strings.ALL.map { it.id }}"
    )
    check(Strings.ALL.map { it.id }.distinct().size == 16, "language ids must be unique")
    check(Strings.DEFAULT == Lang.EN, "the default language is English")
    check(Strings.ALL.first() == Strings.DEFAULT, "English sits first in the picker")
    check(Strings.KEYS.size > 300, "the key set is the full UI catalog, was ${Strings.KEYS.size}")

    // Completeness: every language's OWN table (no fallback)
    // carries exactly the English keys, with no blank values,
    // the same placeholders per key, and no wallet-shaped data.
    val hex64 = Regex("\\b[0-9a-fA-F]{64}\\b")
    for (lang in Strings.ALL) {
        val table = Strings.tableOf(lang)
        check(
            table.keys == Strings.KEYS,
            "${lang.id} must carry exactly the ${Strings.KEYS.size} English keys; " +
                "missing=${Strings.KEYS - table.keys} extra=${table.keys - Strings.KEYS}"
        )
        for ((key, value) in table) {
            check(value.isNotBlank(), "${lang.id}/$key must not be blank")
            check(!hex64.containsMatchIn(value), "${lang.id}/$key must not contain a 64-hex address")
            val want = Regex("\\{\\d+\\}").findAll(Strings.lookup(Lang.EN, key)).map { it.value }.toSet()
            val got = Regex("\\{\\d+\\}").findAll(value).map { it.value }.toSet()
            check(got == want, "${lang.id}/$key placeholders $got must match English $want")
        }
        check(
            table["tagline"] == "Built for the Quantum Age",
            "${lang.id} tagline stays the English brand line"
        )
    }

    // Lookup: known ids resolve; anything else lands on default.
    for (lang in Strings.ALL) check(Strings.byId(lang.id) == lang, "byId(${lang.id})")
    check(Strings.byId(null) == Lang.EN, "byId(null) is English")
    check(Strings.byId("") == Lang.EN, "byId(blank) is English")
    check(Strings.byId("klingon") == Lang.EN, "byId(unknown) is English")

    // Fallback chain: unknown key echoes itself in every language.
    check(Strings.lookup(Lang.DE, "no_such_key_xyz") == "no_such_key_xyz", "unknown key echoes itself")

    // t() follows the active language; the pull hint is the
    // owner's own wording in Indonesian (§27).
    Strings.current = Lang.ID
    check(Strings.t("pull_hint") == "Seret ke bawah buat refresh", "ID pull hint is the owner's wording")
    check(Strings.t("receive") == "Terima", "ID receive")
    Strings.current = Lang.EN
    check(Strings.t("pull_hint") == "Pull down to refresh", "EN pull hint")
    check(Strings.t("receive") == "Receive", "EN receive")

    // tf(): placeholders substitute in order, nulls go empty.
    check(Strings.tf("payment_n", 7) == "Payment #7", "tf single placeholder")
    check(Strings.tf("fee_total", "0.1", "1.1") == "Fee 0.1 ORN · Total 1.1 ORN", "tf two placeholders")
    check(Strings.tf("payment_n", null) == "Payment #", "tf null argument goes empty")
    Strings.current = Lang.ID
    check(Strings.tf("payment_n", 3) == "Pembayaran #3", "tf in the active language")
    Strings.current = Lang.EN

    // Theme names (§29): every theme's name key is present in
    // all sixteen tables (the completeness loop above already
    // forces this — this pins the RESOLVED names, incl. the
    // owner's own example: Gelap in Indonesian, Dark in
    // English) and no two themes share a name in any language.
    for (lang in Strings.ALL) {
        val names = Themes.ALL.map { Strings.lookup(lang, it.nameKey) }
        check(
            names.none { it.isBlank() } && names.none { it.startsWith("theme_name_") },
            "${lang.id} must resolve every theme name, was $names"
        )
        check(names.distinct().size == Themes.ALL.size, "${lang.id} theme names must be distinct, was $names")
    }
    check(Strings.lookup(Lang.ID, Themes.GELAP.nameKey) == "Gelap", "ID name of the gelap theme")
    check(Strings.lookup(Lang.EN, Themes.GELAP.nameKey) == "Dark", "EN name of the gelap theme is 'Dark' (owner's example)")
    check(Strings.lookup(Lang.ID, Themes.UNGU.nameKey) == "Ungu Orien", "ID name of the default theme")
    check(Strings.lookup(Lang.EN, Themes.UNGU.nameKey) == "Orien Purple", "EN name of the default theme")
    Strings.current = Lang.EN
    check(Strings.t(Themes.BIRU.nameKey) == "Ocean Blue", "theme name through t() in English")
    Strings.current = Lang.ID
    check(Strings.t(Themes.BIRU.nameKey) == "Biru Samudra", "theme name through t() in Indonesian")
    Strings.current = Lang.EN

    // The Wallets row's no-Solana line (§31): resolved in
    // every language (the completeness loop forces presence;
    // these pin the owner's two working languages' wording).
    check(Strings.lookup(Lang.EN, "wallets_sol_none") == "No Solana account yet",
        "EN wallets_sol_none")
    check(Strings.lookup(Lang.ID, "wallets_sol_none") == "Belum ada akun Solana",
        "ID wallets_sol_none")
    for (lang in Strings.ALL) {
        check(
            Strings.lookup(lang, "wallets_sol_none") != "wallets_sol_none",
            "${lang.id} must resolve wallets_sol_none"
        )
    }
    Strings.current = Lang.EN

    // §39 (v0.9.4): the Solana unification's string rules. The
    // derived-account note resolves in every language; the
    // create warning states the one-paper rule (pinned in the
    // owner's two working languages); and the §30 link flows'
    // keys are GONE from every table — a lookup falls through
    // to the key itself, which is how absence reads here.
    for (lang in Strings.ALL) {
        check(
            Strings.lookup(lang, "sol_derived_body") != "sol_derived_body",
            "${lang.id} must resolve sol_derived_body"
        )
        for (gone in listOf(
            "sol_not_linked_body", "sol_create", "sol_restore",
            "sol_restore_body", "sol_phrase_title", "sol_phrase_warn",
            "sol_phrase_count", "sol_view_phrase_title",
            "sol_view_phrase_body", "sol_show_phrase", "sol_link_cta",
            "sol_err_invalid_phrase", "sol_err_bad_checksum",
            "sol_err_already_linked", "sol_err_not_linked"
        )) {
            check(
                Strings.lookup(lang, gone) == gone,
                "${lang.id} must NOT carry the removed link-flow key $gone"
            )
        }
    }
    check(
        Strings.lookup(Lang.EN, "phrase_warn").contains("BOTH"),
        "EN phrase_warn states the one-paper rule"
    )
    check(
        Strings.lookup(Lang.ID, "phrase_warn").contains("DAN akun Solana"),
        "ID phrase_warn states the one-paper rule"
    )
    check(
        Strings.lookup(Lang.EN, "restore_body").contains("BOTH"),
        "EN restore_body states that restoring brings back both"
    )

    println("Language checks PASSED (16 complete tables of ${Strings.KEYS.size} keys, fallback + templates, key '${Strings.PREF_KEY}')")
}

/** File-chooser parsing (§24): the page's accept list collapses
 * to the ONE MIME type the system picker takes, and the
 * multiple/capture helpers read the page's request faithfully. */
private fun chooserChecks() {
    check(ChooserFiles.pickerMime(null) == "*/*", "no accept list -> */*")
    check(ChooserFiles.pickerMime(emptyArray()) == "*/*", "empty accept list -> */*")
    check(ChooserFiles.pickerMime(arrayOf("*/*")) == "*/*", "wildcard stays wildcard")
    check(ChooserFiles.pickerMime(arrayOf("image/*")) == "image/*", "image family")
    check(ChooserFiles.pickerMime(arrayOf("image/png")) == "image/png", "one concrete type wins as-is")
    check(
        ChooserFiles.pickerMime(arrayOf("image/png", "image/jpeg")) == "image/*",
        "two image types collapse to the family"
    )
    check(
        ChooserFiles.pickerMime(arrayOf("image/png", "application/pdf")) == "*/*",
        "mixed families collapse to */*"
    )
    check(ChooserFiles.pickerMime(arrayOf(".jpg")) == "image/jpeg", "extension .jpg maps")
    check(
        ChooserFiles.pickerMime(arrayOf(".jpg", ".png")) == "image/*",
        "extensions collapse to the family too"
    )
    check(ChooserFiles.pickerMime(arrayOf(".xyz")) == "*/*", "unknown extension -> */*")
    check(ChooserFiles.pickerMime(arrayOf(" IMAGE/PNG ")) == "image/png", "case/space normalised")

    check(ChooserFiles.wantsMultiple(ChooserFiles.MODE_OPEN_MULTIPLE), "multiple mode")
    check(!ChooserFiles.wantsMultiple(ChooserFiles.MODE_OPEN), "single mode")

    check(ChooserFiles.imagesOnly(arrayOf("image/*")), "image/* is image-only")
    check(ChooserFiles.imagesOnly(arrayOf(".jpg", "image/png")), "image list is image-only")
    check(!ChooserFiles.imagesOnly(arrayOf("*/*")), "*/* is not image-only")
    check(!ChooserFiles.imagesOnly(null), "no list is not image-only")
    check(!ChooserFiles.imagesOnly(arrayOf("image/png", "application/pdf")), "mixed is not image-only")

    println("Chooser checks PASSED (accept parsing + multiple + image-only)")
}

/** §24 (v0.5.3): the stale-balance bug's factored rules —
 * per-address in-flight dedupe, the reply guard, the honest
 * status decision, and send write-through invalidation. */
private fun refreshChecks() {
    val w1 = "a".repeat(64)
    val w3 = "c".repeat(64)
    val now = 1_000_000L

    // mayStart: nothing in flight -> start; ANOTHER wallet's
    // fetch in flight -> still start (the switch-during-in-flight
    // rule); THIS wallet's fresh fetch in flight -> dedupe; an
    // orphaned entry (older than the stale bound) -> start again.
    check(RefreshGate.mayStart(emptyMap(), w1, now)) { "no fetch in flight must allow a start" }
    check(RefreshGate.mayStart(mapOf(w3 to now), w1, now)) {
        "a fetch for another wallet must never block this wallet's refresh"
    }
    check(!RefreshGate.mayStart(mapOf(w1 to now), w1, now)) {
        "a fresh in-flight fetch for the same wallet must dedupe"
    }
    check(RefreshGate.mayStart(mapOf(w1 to now - RefreshGate.STALE_IN_FLIGHT_MS - 1), w1, now)) {
        "an orphaned in-flight entry must stop blocking"
    }
    check(!RefreshGate.mayStart(mapOf(w1 to now - RefreshGate.STALE_IN_FLIGHT_MS), w1, now)) {
        "an entry exactly at the stale bound still counts as in flight"
    }

    // The full switch scenario: W3's fetch is in flight, the user
    // switches to W1 -> W1's fetch starts; W3's reply lands and
    // is dropped; W1's entry is untouched by the drop (its own
    // fetch still dedupes), and W1's own reply applies.
    val started = mutableMapOf(w3 to now)
    check(RefreshGate.mayStart(started, w1, now)) { "switch during in-flight must start the new wallet's fetch" }
    started[w1] = now
    check(!RefreshGate.replyApplies(w3, w3, w1)) { "the old wallet's reply must be dropped after a switch" }
    check(!RefreshGate.mayStart(started, w1, now)) {
        "dropping the old reply must not consume the new wallet's fetch"
    }
    check(RefreshGate.replyApplies(w1, w1, w1)) { "the active wallet's own reply must apply" }
    check(!RefreshGate.replyApplies(w1, w3, w1)) {
        "a reply carrying another wallet's address (bridge not yet reloaded) must be dropped"
    }
    check(!RefreshGate.replyApplies(null, w1, w1)) { "a fetch with no pinned wallet applies nothing" }

    // statusFor: "Up to date" only for fresh, settled, unfailed
    // data — the exact claim the bug violated.
    check(RefreshGate.statusFor(30_000L, inFlight = false, failed = false) == RefreshGate.Status.UP_TO_DATE) {
        "a 30 s old balance with nothing running is up to date"
    }
    check(RefreshGate.statusFor(RefreshGate.FRESH_WINDOW_MS, false, false) == RefreshGate.Status.UP_TO_DATE) {
        "a balance exactly at the freshness bound is still up to date"
    }
    check(RefreshGate.statusFor(RefreshGate.FRESH_WINDOW_MS + 1, false, false) == RefreshGate.Status.UPDATING) {
        "a balance past the freshness bound must not claim up to date"
    }
    check(RefreshGate.statusFor(7_200_000L, false, false) == RefreshGate.Status.UPDATING) {
        "the bug's two-hour-old cache must not claim up to date"
    }
    check(RefreshGate.statusFor(30_000L, inFlight = true, failed = false) == RefreshGate.Status.UPDATING) {
        "while a fetch runs the status must not claim up to date"
    }
    check(RefreshGate.statusFor(30_000L, inFlight = false, failed = true) == RefreshGate.Status.UNREACHABLE) {
        "a settled failure reads as unreachable"
    }
    check(RefreshGate.statusFor(null, inFlight = false, failed = false) == RefreshGate.Status.UPDATING) {
        "never-fetched data is updating, never up to date"
    }
    check(RefreshGate.statusFor(null, inFlight = true, failed = true) == RefreshGate.Status.UPDATING) {
        "an in-flight retry after a failure reads as updating"
    }

    // Send write-through: the sender's cache — and only the
    // sender's — is invalidated, over exactly the painted keys.
    check(RefreshGate.SEND_INVALIDATED_KEYS == listOf("balance", "balanceAt", "pending")) {
        "a send invalidates exactly the balance, its timestamp and the pending state"
    }
    check(RefreshGate.sendInvalidates(w1, w1)) { "a send invalidates its own wallet's cache" }
    check(!RefreshGate.sendInvalidates(w1, w3)) { "a send must not touch another wallet's cache" }
    check(!RefreshGate.sendInvalidates(null, w1)) { "no cache address, nothing invalidated" }
    check(!RefreshGate.sendInvalidates(w1, null)) { "no sender, nothing invalidated" }

    println("RefreshGate checks PASSED (per-address dedupe + reply guard + honest status + send invalidation)")
}

/** §30 (v0.6.0): the Solana pure logic — strict amount parsing
 * and formatting, base58 address validity, the send rules
 * (amount+fee, the ATA-rent fee rule) and the JSON-RPC request
 * bodies, byte-for-byte the shapes the §30 mainnet reads ran. */
private fun solanaChecks() {
    val testAddress = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk"

    // Constants the whole feature agrees on.
    check(Solana.USDC_MINT == "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v", "USDC mint")
    check(Solana.FEE_LAMPORTS == BigInteger("5000"), "network fee is 5000 lamports")
    check(Solana.ATA_RENT_LAMPORTS == BigInteger("2039280"), "ATA rent is 2039280 lamports")

    // Amount parsing: strict decimals, per-asset precision.
    check(Solana.parseSol("1.5") == BigInteger("1500000000"), "parseSol(1.5)")
    check(Solana.parseSol("0.000000001") == BigInteger.ONE, "parseSol(one lamport)")
    check(Solana.parseSol("1.0000000001") == null, "parseSol rejects 10 fractional digits")
    check(Solana.parseSol("-1") == null, "parseSol rejects a sign")
    check(Solana.parseSol("+1") == null, "parseSol rejects a plus")
    check(Solana.parseSol("1,5") == null, "parseSol rejects a comma")
    check(Solana.parseSol("1e3") == null, "parseSol rejects an exponent")
    check(Solana.parseSol("") == null, "parseSol rejects empty")
    check(Solana.parseSol(".") == null, "parseSol rejects a bare dot")
    check(Solana.parseSol(".5") == BigInteger("500000000"), "parseSol(.5)")
    check(Solana.parseSol("5.") == BigInteger("5000000000"), "parseSol(5.)")
    check(Solana.parseUsdc("2.25") == BigInteger("2250000"), "parseUsdc(2.25)")
    check(Solana.parseUsdc("0.000001") == BigInteger.ONE, "parseUsdc(one micro)")
    check(Solana.parseUsdc("0.0000001") == null, "parseUsdc rejects 7 fractional digits")

    // Formatting: trimmed, and a round trip through the parser.
    check(Solana.formatSol(BigInteger("1500000000")) == "1.5", "formatSol(1.5 SOL)")
    check(Solana.formatSol(BigInteger.ONE) == "0.000000001", "formatSol(one lamport)")
    check(Solana.formatSol(BigInteger.ZERO) == "0", "formatSol(0)")
    check(Solana.formatSol(BigInteger("2039280")) == "0.00203928", "formatSol(ATA rent)")
    check(Solana.formatUsdc(BigInteger("2250000")) == "2.25", "formatUsdc(2.25)")
    check(Solana.formatUsdc(BigInteger("1000000")) == "1", "formatUsdc(1)")
    for (text in listOf("0.1", "1", "12.345678", "0.000001", "999999.999999")) {
        check(Solana.formatUsdc(Solana.parseUsdc(text)!!) == text, "USDC round trip $text")
    }
    for (text in listOf("0.1", "1", "3.141592653", "0.000000001")) {
        check(Solana.formatSol(Solana.parseSol(text)!!) == text, "SOL round trip $text")
    }

    // Addresses: base58 for exactly 32 bytes.
    check(Solana.isValidAddress(Solana.USDC_MINT), "the USDC mint is a valid address")
    check(Solana.isValidAddress(testAddress), "the reference-derived address is valid")
    check(Solana.isValidAddress("11111111111111111111111111111111"), "the System Program is valid")
    check(!Solana.isValidAddress(""), "empty is not an address")
    check(!Solana.isValidAddress("garbage!!"), "non-alphabet is not an address")
    check(!Solana.isValidAddress("1111"), "too short is not an address")
    check(!Solana.isValidAddress("$testAddress="), "padding is not base58")
    check(Solana.base58Decode("1")!!.contentEquals(byteArrayOf(0)), "base58 '1' is one zero byte")
    check(Solana.base58Decode("0") == null, "'0' is not in the alphabet")

    // SOL send rules: amount + fee must fit the balance.
    val rich = BigInteger("1000000")
    check(Solana.checkSolSend(rich, testAddress, BigInteger("995000")) == Solana.SendCheck.OK,
        "SOL send at exactly balance-fee is OK")
    check(Solana.checkSolSend(rich, testAddress, BigInteger("995001")) == Solana.SendCheck.INSUFFICIENT_SOL,
        "SOL send one lamport over is INSUFFICIENT_SOL")
    check(Solana.checkSolSend(rich, testAddress, BigInteger.ZERO) == Solana.SendCheck.BAD_AMOUNT,
        "SOL send of zero is BAD_AMOUNT")
    check(Solana.checkSolSend(rich, "nope", BigInteger("1")) == Solana.SendCheck.BAD_ADDRESS,
        "SOL send to garbage is BAD_ADDRESS")

    // USDC send rules: amount from USDC, fee (+ ATA rent) from SOL.
    val usdc = BigInteger("1000000")
    check(Solana.checkUsdcSend(usdc, Solana.FEE_LAMPORTS, testAddress, usdc, false) == Solana.SendCheck.OK,
        "USDC send with exactly the fee in SOL is OK")
    check(Solana.checkUsdcSend(usdc, Solana.FEE_LAMPORTS, testAddress, usdc, true) == Solana.SendCheck.INSUFFICIENT_FEE,
        "USDC send creating an ATA without the rent is INSUFFICIENT_FEE")
    check(Solana.checkUsdcSend(usdc, Solana.FEE_LAMPORTS + Solana.ATA_RENT_LAMPORTS, testAddress, usdc, true) == Solana.SendCheck.OK,
        "USDC send with fee+rent in SOL is OK")
    check(Solana.checkUsdcSend(usdc, rich, testAddress, usdc + BigInteger.ONE, false) == Solana.SendCheck.INSUFFICIENT_USDC,
        "USDC send over the USDC balance is INSUFFICIENT_USDC")
    check(Solana.checkUsdcSend(usdc, rich, testAddress, BigInteger.ZERO, false) == Solana.SendCheck.BAD_AMOUNT,
        "USDC send of zero is BAD_AMOUNT")
    check(Solana.checkUsdcSend(usdc, rich, "nope", BigInteger.ONE, false) == Solana.SendCheck.BAD_ADDRESS,
        "USDC send to garbage is BAD_ADDRESS")

    // The wire shapes, byte-for-byte.
    check(Solana.balanceRequest("X") ==
        """{"jsonrpc":"2.0","id":1,"method":"getBalance","params":["X"]}""",
        "getBalance body")
    check(Solana.tokenAccountsRequest("X") ==
        """{"jsonrpc":"2.0","id":1,"method":"getTokenAccountsByOwner","params":["X",{"mint":"EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"},{"encoding":"jsonParsed"}]}""",
        "getTokenAccountsByOwner body")
    check(Solana.blockhashRequest() ==
        """{"jsonrpc":"2.0","id":1,"method":"getLatestBlockhash","params":[{"commitment":"finalized"}]}""",
        "getLatestBlockhash body")
    check(Solana.sendRequest("QUJD") ==
        """{"jsonrpc":"2.0","id":1,"method":"sendTransaction","params":["QUJD",{"encoding":"base64","maxRetries":3}]}""",
        "sendTransaction body")

    println("Solana checks PASSED (amounts + addresses + send rules + RPC shapes)")
}

/** §30 (v0.6.0), restored §33 (v0.6.3): the app PIN's pure
 * logic — the EXACTLY-4 format, the pinned iterated-SHA-256
 * vector (computed independently in Python: PIN 1357, salt
 * 00112233445566778899aabbccddeeff, 20,000 iterations), the
 * set/confirm/unlock record round trip, wrong-PIN rejection,
 * corrupt-record behaviour, the failure delay ladder, the lock
 * decision, and the restored pin_* key set in all 16 tables. */
private fun pinChecks() {
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    val salt = byteArrayOf(
        0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
        0x88.toByte(), 0x99.toByte(), 0xaa.toByte(), 0xbb.toByte(),
        0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte()
    )

    // Format: exactly 4 digits, nothing else (§33 — the §30
    // 4–6 range is gone, so a 5th digit has no PIN to make: the
    // pad completes at four, and the logic rejects five).
    check(PinLock.PIN_LENGTH == 4, "the PIN length is 4")
    check(PinLock.isValidFormat("1357"), "4 digits is a PIN")
    check(!PinLock.isValidFormat("12345"), "5 digits is not a PIN (no 5th digit)")
    check(!PinLock.isValidFormat("123456"), "6 digits is not a PIN anymore")
    check(!PinLock.isValidFormat("123"), "3 digits is not a PIN")
    check(!PinLock.isValidFormat("1234567"), "7 digits is not a PIN")
    check(!PinLock.isValidFormat("12a4"), "letters are not a PIN")
    check(!PinLock.isValidFormat(""), "empty is not a PIN")

    // The pinned cross-implementation vector.
    check(hex(PinLock.hash("1357", salt, PinLock.ITERATIONS)) ==
        "26326ad441a7c39095b976e3bf61864f1ae1b7d3e33e72d6e210e983de36e84a",
        "the iterated hash matches the independent Python vector")

    // Set → confirm → unlock round trip: a record written for a
    // PIN verifies that same PIN (the confirm step's equality is
    // the pad comparing two entries; the record is what lands),
    // and rejects everything else.
    val record = PinLock.newRecord("1357", salt)
    check(record == "v1:20000:00112233445566778899aabbccddeeff:" +
        "26326ad441a7c39095b976e3bf61864f1ae1b7d3e33e72d6e210e983de36e84a",
        "the record is the pinned vector in storage form")
    check(PinLock.hasPin(record), "a fresh record is a PIN")
    check(PinLock.verify("1357", record), "unlock: the right PIN verifies")
    check(!PinLock.verify("1358", record), "unlock: a wrong PIN does not verify")
    check(!PinLock.verify("135", record), "unlock: a short PIN does not verify")
    check(!PinLock.verify("01357", record), "unlock: a 5-digit candidate does not verify")
    check(!PinLock.verify("13570", record), "unlock: the PIN plus a digit does not verify")

    // Corrupt or absent records mean NO PIN — never a forever lockout.
    check(!PinLock.hasPin(null), "no record, no PIN")
    check(!PinLock.hasPin(""), "blank record, no PIN")
    check(!PinLock.hasPin("garbage"), "garbage record, no PIN")
    check(!PinLock.hasPin("v2:20000:0011:0022"), "unknown version, no PIN")
    check(!PinLock.hasPin("v1:0:0011:0022"), "zero iterations, no PIN")
    check(!PinLock.hasPin("v1:20000:zz:0022"), "non-hex salt, no PIN")
    check(!PinLock.verify("1357", null), "no record verifies nothing")
    check(!PinLock.verify("1357", "garbage"), "a corrupt record verifies nothing")

    // The failure-counting delay ladder: nothing before 5
    // consecutive failures, then 5 s doubling, capped at 60 s.
    val ladder = listOf(0 to 0L, 1 to 0L, 4 to 0L, 5 to 5L, 6 to 10L, 7 to 20L, 8 to 40L, 9 to 60L, 10 to 60L, 100 to 60L)
    for ((fails, expected) in ladder) {
        check(PinLock.delaySeconds(fails) == expected, "delay after $fails failures is $expected s")
    }

    // The lock decision.
    check(PinLock.shouldLock(pinSet = true, backgrounded = true), "PIN + backgrounded locks")
    check(!PinLock.shouldLock(pinSet = true, backgrounded = false), "PIN + foreground does not lock")
    check(!PinLock.shouldLock(pinSet = false, backgrounded = true), "no PIN never locks")
    check(!PinLock.shouldLock(pinSet = false, backgrounded = false), "no PIN, foreground, no lock")

    // The restored string set (§33): all 22 pin_* keys are in
    // the catalog and in every language's OWN table, and the
    // length copy says 4 — in English provably, and nowhere
    // does a pin value still promise the old 4–6 range.
    val pinKeys = listOf(
        "pin_row", "pin_on", "pin_off", "pin_title", "pin_body_off", "pin_body_on",
        "pin_honest", "pin_set", "pin_change", "pin_remove", "pin_enter_new",
        "pin_confirm_new", "pin_enter_current", "pin_enter", "pin_locked_body",
        "pin_wrong", "pin_mismatch", "pin_format", "pin_set_done", "pin_changed",
        "pin_removed", "pin_wait"
    )
    check(pinKeys.size == 22, "the PIN key set is 22 keys")
    for (key in pinKeys) {
        check(key in Strings.KEYS, "$key is in the catalog")
        for (lang in Strings.ALL) {
            check(Strings.tableOf(lang).containsKey(key), "${lang.id} carries $key in its own table")
        }
    }
    check(Strings.lookup(Lang.EN, "pin_format") == "A PIN is 4 digits.", "EN pin_format says 4 digits")
    check(Strings.lookup(Lang.EN, "pin_enter_new") == "Enter a new PIN (4 digits)", "EN pin_enter_new says 4 digits")
    for (lang in Strings.ALL) {
        for (key in pinKeys) {
            val v = Strings.lookup(lang, key)
            check(!v.contains("4–6") && !v.contains("4-6") && !v.contains("4~6") && !v.contains("4〜6"),
                "${lang.id}/$key must not promise the old 4-6 range: $v")
        }
    }

    println("PIN checks PASSED (exactly-4 format + pinned hash vector + round trip + wrong-PIN rejection + delay ladder + lock decision + 22 keys x 16 tables)")
}

private fun contactsChecks() {
    val bob = "01487c022b1d56bcff496df629ddca5c1488e6dcffec284311c228eecdea321b"
    val carol = "25e6dcd54bf195cb5a9fa522ed03db563254fab0898e37d440498086e1995b91"

    // The desktop's rules (contacts.rs), mirrored: save,
    // canonicalise, sort by name.
    var book = Contacts.upsert(emptyList(), "Bob", bob, nowSeconds = 100)
    book = Contacts.upsert(book, "carol", carol.uppercase(), nowSeconds = 200)
    check(book.size == 2, "two contacts saved")
    check(book[0].name == "Bob" && book[1].name == "carol", "book is sorted by name, case-insensitively")
    check(book[1].address == carol, "an uppercase Orien address is canonicalised to lowercase")
    check(book[0].updated == 100L && book[1].updated == 200L, "updated stamps are kept")

    // Rename by saving over the same address.
    book = Contacts.upsert(book, "Bobby", bob, previous = bob, nowSeconds = 300)
    check(book.size == 2 && Contacts.nameFor(book, bob) == "Bobby", "rename replaces in place")

    // Validation: the desktop's refusals, in order.
    check(Contacts.validate(book, "  ", carol) == Contacts.Refusal(Contacts.Problem.NAME_EMPTY),
        "a blank name is refused")
    check(Contacts.validate(book, "x".repeat(41), carol)?.problem == Contacts.Problem.NAME_LONG,
        "a 41-char name is refused")
    check(Contacts.validate(book, "x".repeat(40), "dddd".repeat(16)) == null,
        "a 40-char name with a fresh address validates")
    check(Contacts.validate(book, "New", "not-an-address")?.problem == Contacts.Problem.ADDRESS_INVALID,
        "a malformed address is refused")
    val dupAddr = Contacts.validate(book, "Someone", bob)
    check(dupAddr?.problem == Contacts.Problem.DUP_ADDRESS && dupAddr.otherName == "Bobby",
        "a duplicate address is refused, naming the other contact")
    val dupName = Contacts.validate(book, "CAROL", "aaaa".repeat(16))
    check(dupName?.problem == Contacts.Problem.DUP_NAME && dupName.otherName == "carol",
        "a duplicate name (any case) is refused, naming the other contact")
    check(Contacts.validate(book, "Bobby", bob, previous = bob) == null,
        "keeping your own name and address while editing is not a duplicate")
    check(Contacts.validate(book, "Dave", "aaaa".repeat(16)) == null,
        "a fresh name and address validate")

    // Delete + search + lookup.
    book = Contacts.delete(book, bob)
    check(book.size == 1 && !Contacts.contains(book, bob), "delete removes by address")
    check(Contacts.contains(book, carol), "contains finds the survivor")
    check(Contacts.search(book, "CAR").size == 1, "search matches name, case-insensitively")
    check(Contacts.search(book, carol.take(8)).size == 1, "search matches an address prefix")
    check(Contacts.search(book, "").size == 1, "an empty search returns the whole book")
    check(Contacts.search(book, "nobody").isEmpty(), "a miss returns nothing")

    // The store round trip, including a name that needs JSON
    // escaping, and the tolerant parse of a torn file.
    val tricky = Contacts.upsert(book, "A \"quoted\" \\ name", "bbbb".repeat(16), nowSeconds = 42)
    val roundTripped = Contacts.parse(Contacts.serialize(tricky))
    check(roundTripped == Contacts.parse(Contacts.serialize(roundTripped)), "serialize/parse is a stable round trip")
    check(Contacts.nameFor(roundTripped, "bbbb".repeat(16)) == "A \"quoted\" \\ name",
        "an escaped name survives the round trip")
    check(Contacts.parse(null).isEmpty() && Contacts.parse("junk").isEmpty(),
        "a missing or junk store parses as an empty book")
    check(Contacts.parse("[{\"name\":\"Half\",\"address\":\"" + "cccc".repeat(16) + "\"}]").size == 1,
        "a legacy entry without 'updated' still parses (stamp 0)")

    // The restored + new string set (§34): the 14 book keys
    // that §32 removed are back, with the 5 book additions, the
    // 5 chart keys and the 25 explorer keys — 49 keys in the
    // catalog and in every language's OWN table.
    val keys34 = listOf(
        "add_contact", "address_book", "book_address_hint", "book_body", "book_empty",
        "delete_contact", "edit_contact", "name_addr", "name_for_address", "name_hint",
        "no_name", "save_address", "save_address_q", "saved_book",
        "book_search_hint", "book_name_empty", "book_name_long", "book_dup_address", "book_dup_name",
        "chart_title", "chart_body", "chart_empty", "chart_latest", "chart_change",
        "explorer", "explorer_sub", "explorer_search_hint", "explorer_search",
        "exp_epoch", "exp_validators", "exp_hashrate", "exp_released", "exp_holding",
        "exp_miners", "exp_up", "exp_down", "exp_stake", "exp_checkpoints", "exp_checkpoint",
        "exp_top", "exp_balance", "exp_staked", "exp_payments_made", "exp_agreed",
        "exp_state", "exp_digest", "exp_time", "exp_not_found", "exp_unreachable"
    )
    check(keys34.size == 49, "the §34 key set is 49 keys")
    for (key in keys34) {
        check(key in Strings.KEYS, "$key is in the catalog")
        for (lang in Strings.ALL) {
            check(Strings.tableOf(lang).containsKey(key), "${lang.id} carries $key in its own table")
        }
    }

    println("Contacts checks PASSED (desktop save rules + refusals + search + store round trip + 49 keys x 16 tables)")
}

private fun chartChecks() {
    fun swap(at: Long, lamports: String, orn: String, coin: String = "sol") =
        ChartMath.Swap(at, coin, lamports, orn)

    // Point extraction: SOL rows with two positive legs only,
    // oldest first; price is lamports over ORN units.
    val points = ChartMath.points(
        listOf(
            swap(300, "150000000", "300000000000"),
            swap(100, "100000000", "200000000000"),
            swap(200, "0", "200000000000"),
            swap(400, "100000000", "200000000000", coin = "btc"),
            swap(500, "junk", "200000000000")
        )
    )
    check(points.size == 2, "only the two valid SOL swaps plot, was ${points.size}")
    check(points[0].timeSeconds == 100L && points[1].timeSeconds == 300L, "points are oldest first")
    check(kotlin.math.abs(points[0].solPerOrn - 0.0005) < 1e-12, "price is lamports per ORN unit")

    // Change over the window.
    val rising = listOf(
        ChartMath.Point(1, 0.0004), ChartMath.Point(2, 0.0005), ChartMath.Point(3, 0.0006)
    )
    check(kotlin.math.abs((ChartMath.changePercent(rising) ?: 0.0) - 50.0) < 1e-9,
        "first-to-last change is +50%")
    check(ChartMath.changePercent(listOf(ChartMath.Point(1, 0.0005))) == null,
        "a single point has no change")
    check(ChartMath.changePercent(emptyList()) == null, "no points, no change")
    check(ChartMath.formatChange(2.54) == "+2.5%", "formatChange signs and rounds")
    check(ChartMath.formatChange(-0.44) == "-0.4%", "formatChange negative")
    check(ChartMath.formatSolPerOrn(0.0005) == "0.0005", "formatSolPerOrn trims zeros")
    check(ChartMath.formatSolPerOrn(0.0005678) == "0.000568", "formatSolPerOrn keeps 6 decimals")

    // Scaling: endpoints land on the padded box, price up is
    // screen up; a flat window centres; degenerate boxes and
    // empty input give nothing.
    val scaled = ChartMath.scale(rising, 300f, 200f, 10f)
    check(scaled.size == 3, "every point scales")
    check(scaled[0].first == 10f && scaled[2].first == 290f, "time spans the padded width")
    check(scaled[0].second == 190f && scaled[2].second == 10f, "the highest price is at the top")
    val flat = ChartMath.scale(
        listOf(ChartMath.Point(1, 0.0005), ChartMath.Point(2, 0.0005)), 300f, 200f, 10f
    )
    check(flat.all { it.second == 100f }, "a flat window draws at mid-height")
    check(ChartMath.scale(emptyList(), 300f, 200f, 10f).isEmpty(), "no points, no line")
    check(ChartMath.scale(rising, 10f, 200f, 10f).isEmpty(), "a box narrower than its padding draws nothing")

    // The cap: a long history keeps only the newest points.
    val many = (1..200).map { swap(it.toLong(), "100000000", "200000000000") }
    check(ChartMath.points(many).size == ChartMath.MAX_POINTS, "history is capped at MAX_POINTS")
    check(ChartMath.points(many).first().timeSeconds == 81L, "the cap keeps the newest")

    println("Chart checks PASSED (point extraction + change + scaling + formats + cap)")
}

private fun explorerChecks() {
    // Hashrate scaling.
    check(Explorer.formatHashrate(0.0) == "0 H/s", "zero hashrate")
    check(Explorer.formatHashrate(950.0) == "950 H/s", "raw hashes stay H/s")
    check(Explorer.formatHashrate(1_500.0) == "1.50 kH/s", "thousands scale to kH/s")
    check(Explorer.formatHashrate(1_452_730.48) == "1.45 MH/s", "the live figure scales to MH/s")
    check(Explorer.formatHashrate(2_500_000_000.0) == "2.50 GH/s", "billions scale to GH/s")

    // Shares and counts.
    check(Explorer.formatShare(0.095147) == "9.51%", "a holder share formats as a percent")
    check(Explorer.formatShare(0.0) == "0%", "zero share")
    check(Explorer.formatCount(220) == "220", "small counts are plain")
    check(Explorer.formatCount(1_234_567) == "1,234,567", "counts group thousands")

    // Search routing: address -> its page, digits -> the
    // checkpoint, a name -> resolved as an address query,
    // blank -> nothing.
    val addr = "ab".repeat(32)
    check(Explorer.searchTarget("  $addr ") == "address/$addr", "an address opens its page")
    check(Explorer.searchTarget(addr.uppercase()) == "address/$addr", "an uppercase address canonicalises")
    check(Explorer.searchTarget("386") == "checkpoints/386", "a number opens that checkpoint")
    check(Explorer.searchTarget("") == null && Explorer.searchTarget("   ") == null,
        "blank search goes nowhere")
    check(Explorer.searchTarget("satoshi") == "address/satoshi", "a name is handed to the explorer to resolve")

    println("Explorer checks PASSED (hashrate/share/count formats + search routing)")
}

private fun networkChecks() {
    // ---- The saved-member store (desktop contacts.rs rules) --
    var members = Network.parseMembers(null)
    check(members.isEmpty(), "no file is an empty member store")
    check(Network.parseMembers("not json").isEmpty(), "a damaged file is an empty store")
    check(Network.parseMembers("""[{"id":0,"name":"Zero"}]""").isEmpty(),
        "id 0 is not a member")
    members = Network.saveMember(members, 7, "  Maya  ", 100)
        ?: throw AssertionError("CHECK FAILED: saving a member must succeed")
    check(members == listOf(Network.Member(7, "Maya", 100)), "save trims the name")
    members = Network.saveMember(members, 3, "Bo", 50)!!
    check(members.map { it.id } == listOf(3L, 7L), "the store stays sorted by id")
    // Newest wins: an older stamp does not overwrite a name.
    members = Network.saveMember(members, 7, "Maya Old", 90)!!
    check(members.first { it.id == 7L }.name == "Maya", "an older stamp loses")
    members = Network.saveMember(members, 7, "Maya New", 110)!!
    check(members.first { it.id == 7L }.name == "Maya New", "a newer stamp wins")
    // The 40-character cap and the bad-id refusal.
    val longName = "x".repeat(50)
    val capped = Network.saveMember(members, 9, longName, 10)!!
    check(capped.first { it.id == 9L }.name.length == 40, "member names cap at 40 characters")
    check(Network.saveMember(members, 0, "Zero", 1) == null, "id 0 is refused")
    check(Network.saveMember(members, -4, "Neg", 1) == null, "a negative id is refused")
    // Round trip, escapes included.
    val tricky = Network.saveMember(members, 11, "A \"quoted\" \\ name\nline", 5)!!
    val roundTrip = Network.parseMembers(Network.serializeMembers(tricky))
    check(roundTrip == tricky.sortedBy { it.id }, "the member store round-trips: $roundTrip")
    check(Network.deleteMember(tricky, 11).none { it.id == 11L }, "delete removes the member")

    // ---- Tombstones ------------------------------------------
    var tombs = Network.parseTombstones(null)
    check(tombs.isEmpty(), "no file is no tombstones")
    tombs = Network.withTombstone(tombs, 7, 123)
    check(tombs[Network.memberKey(7)] == 123L, "removing a member tombstones them")
    val tombsRt = Network.parseTombstones(Network.serializeTombstones(tombs))
    check(tombsRt == tombs, "tombstones round-trip")
    tombs = Network.withoutTombstone(tombs, 7)
    check(tombs.isEmpty(), "saving a member again clears the tombstone")

    // ---- Referral rules (the desktop's numbers) --------------
    check(Network.referralCode("ab12cd34ef56") == "AB12CD34EF56", "a lowercase code cleans up")
    check(Network.referralCode(" AB12CD34EF56 ") == "AB12CD34EF56", "a padded code cleans up")
    check(Network.referralCode("AB12CD34EF5") == null, "11 characters is not a code")
    check(Network.referralCode("AB12CD34EF567") == null, "13 characters is not a code")
    check(Network.referralCode("GH12CD34EF56") == null, "G is not a code letter")
    check(Network.inProgress(4, 1, open = true) == 3L, "in progress = invited - completed")
    check(Network.inProgress(1, 4, open = true) == 0L, "in progress never goes negative")
    check(Network.inProgress(4, 1, open = false) == 0L, "a closed program shows no in-progress")
    check(Network.inviteStatus(active = false, open = false, canInvite = false,
        completed = 0, inviteLimit = 5) == "not_opened", "an unopened program says so")
    check(Network.inviteStatus(active = true, open = false, canInvite = false,
        completed = 0, inviteLimit = 5) == "reserved", "a full program says reserved")
    check(Network.inviteStatus(active = true, open = true, canInvite = true,
        completed = 5, inviteLimit = 5) == "limit", "five friends is the limit")
    check(Network.inviteStatus(active = true, open = true, canInvite = false,
        completed = 0, inviteLimit = 5) == "link_for_code", "no linked wallet, no code")
    check(Network.inviteStatus(active = true, open = true, canInvite = true,
        completed = 2, inviteLimit = 5) == "", "an invitable account has no status line")
    check(Network.claimState(null, verified = false, hours = 0, required = 10) == "none",
        "no claim is no state")
    check(Network.claimState("pending", verified = false, hours = 0, required = 10) == "link_wallet",
        "an unverified claim waits for a wallet link")
    check(Network.claimState("pending", verified = true, hours = 3, required = 10) == "mine",
        "a verified claim counts mining hours")
    check(Network.claimState("pending", verified = true, hours = 10, required = 10) == "reserve_pending",
        "hours met waits for the reservation")
    check(Network.claimState("qualified", verified = true, hours = 10, required = 10) == "qualified",
        "qualified waits for payout")
    check(Network.claimState("paid", verified = true, hours = 10, required = 10) == "paid", "paid is paid")
    check(Network.claimState("closed", verified = false, hours = 0, required = 10) == "closed",
        "closed is closed")

    // ---- Profile helpers --------------------------------------
    check(Network.validUsername("abc"), "3 letters is a username")
    check(Network.validUsername("a_b_9"), "underscores and digits are fine")
    check(!Network.validUsername("ab"), "2 letters is too short")
    check(!Network.validUsername("a".repeat(21)), "21 letters is too long")
    check(!Network.validUsername("has space"), "spaces are not allowed")
    check(!Network.validUsername("dash-name"), "dashes are not allowed")
    check(Network.messagesFrom("talked") == "talked", "talked survives")
    check(Network.messagesFrom("nobody") == "nobody", "nobody survives")
    check(Network.messagesFrom("everyone") == "everyone", "everyone survives")
    check(Network.messagesFrom("junk") == "everyone", "an unknown choice reads as everyone")
    check(Network.messagesFrom(null) == "everyone", "a missing choice reads as everyone")
    check(Network.isBlockedName("Maya", listOf("maya")), "a blocked name matches case-insensitively")
    check(Network.isBlockedName("Maya – Savings", listOf("Maya")), "a noted blocked name matches")
    check(Network.isBlockedName("Maya - work", listOf("Maya")), "a hyphen-noted blocked name matches")
    check(!Network.isBlockedName("Mayan", listOf("Maya")), "a longer name is not the blocked person")
    check(!Network.isBlockedName("Maya", emptyList()), "nobody blocked, nobody hidden")
    check(Network.memberSubtitle(null, gone = false) == "unknown", "unfetched member is unknown")
    check(Network.memberSubtitle(null, gone = true) == "gone", "a gone profile says gone")
    check(Network.memberSubtitle(0, gone = false) == "none", "zero wallets is none")
    check(Network.memberSubtitle(1, gone = false) == "one", "one wallet is one")
    check(Network.memberSubtitle(3, gone = false) == "many", "three wallets is many")

    // ---- The link's money rule --------------------------------
    check(Network.parseOrnUnits("0.0004") == BigInteger("400000"), "0.0004 ORN is 400000 units")
    check(Network.parseOrnUnits("0.001") == BigInteger("1000000"), "0.001 ORN is a million units")
    check(Network.parseOrnUnits("1") == BigInteger("1000000000"), "1 ORN in units")
    check(Network.parseOrnUnits("0.000000001") == BigInteger.ONE, "one billionth parses")
    check(Network.parseOrnUnits("0.0000000001") == null, "ten decimal places is not an amount")
    check(Network.parseOrnUnits("abc") == null, "letters are not an amount")
    check(Network.parseOrnUnits("-0.5") == null, "a negative amount is refused")
    check(Network.parseOrnUnits("") == null, "an empty amount is refused")
    check(Network.linkTotalOk(BigInteger("400000"), BigInteger("1000")),
        "a small proof plus its fee is under the cap")
    check(!Network.linkTotalOk(BigInteger("999999"), BigInteger("1000")),
        "amount + fee reaching 0.001 ORN breaks the rule")
    check(!Network.linkTotalOk(BigInteger.ZERO, BigInteger("1000")),
        "a zero payment is not a payment")

    // ---- The §35 keys exist in all sixteen tables -------------
    val netKeys = listOf(
        "net_title", "net_signin_body", "net_unreachable", "net_retry", "net_email_line",
        "net_messages_from", "net_dm_everyone", "net_dm_talked", "net_dm_nobody",
        "net_paid_line", "net_paid_badge", "net_edit_profile", "net_edit_title",
        "net_username", "net_username_hint", "net_username_bad", "net_bio", "net_socials",
        "net_socials_note", "net_save_profile", "net_profile_saved", "net_change_picture",
        "net_change_banner", "net_remove_banner", "net_picture_too_big", "net_wallets_title",
        "net_wallets_body", "net_active_wallet", "net_wallet_label", "net_status_linked",
        "net_status_orn_linked", "net_status_not_linked", "net_link_wallet",
        "net_finish_linking", "net_link_done", "net_set_paid", "net_unlink", "net_unlink_arm",
        "net_link_title", "net_link_public", "net_link_to_line", "net_link_amount_line",
        "net_link_fee_line", "net_link_total_line", "net_link_no_payment", "net_link_send_btn",
        "net_link_finish_btn", "net_link_short", "net_sign_out", "net_delete_account",
        "net_delete_title", "net_delete_body", "net_delete_name_hint", "net_delete_go",
        "net_deleted", "net_blocked_title", "net_blocked_body", "net_blocked_empty",
        "net_blocked_done", "net_unblock", "net_search_title", "net_search_hint",
        "net_search_empty", "net_member_title", "net_member_view", "net_member_sub",
        "net_profile_unavailable", "net_no_wallets", "net_linked_one", "net_linked_many",
        "net_send_orn", "net_remove_contact", "net_remove_contact_arm", "net_removed",
        "net_block", "net_block_arm", "net_report", "net_report_hint", "net_report_send",
        "net_report_done",
        "ref_title", "ref_signin", "ref_not_opened", "ref_reserved", "ref_invite_tab",
        "ref_code_tab", "ref_invite_heading", "ref_link_first", "ref_your_code",
        "ref_copy_link", "ref_qualified", "ref_in_progress", "ref_orn_paid", "ref_limit",
        "ref_step_share", "ref_step_apply", "ref_step_mine", "ref_step_earn",
        "ref_code_heading", "ref_progress_heading", "ref_code_hint", "ref_apply",
        "ref_window_closed_title", "ref_window_closed_body", "ref_hours_line",
        "ref_claim_paid", "ref_claim_qualified", "ref_claim_closed", "ref_claim_link",
        "ref_claim_mine_phone", "ref_claim_mine_wallet", "ref_claim_pending_reserve",
        "ref_step_signin", "ref_step_enter", "ref_step_link", "ref_step_rewards",
        "ref_step_each", "ref_code_bad"
    )
    check(netKeys.size == 118, "the §35 key list is complete in the check itself")
    for (lang in Lang.values()) {
        val table = Strings.tableOf(lang)
        for (key in netKeys) {
            check(table[key]?.isNotEmpty() == true, "§35 key $key missing in $lang")
        }
    }

    println("Network checks PASSED (member store + tombstones + referral rules + profile helpers + link money rule + 118 keys x16)")
}

/** The Home action menu (§37, v0.9.2; §38, v0.9.3; §40,
 * v0.9.5): wide labelled pills in the desktop menu's
 * order, each with its Strings key (present in all
 * sixteen tables) and a glyph; and the destinations:
 * each item names the NavGraph screen its pill opens,
 * all real screens and all different. §37 shipped four
 * pills (Send, Receive, Exchange, Apps); §38 (owner,
 * 1 Dec 22:52 WIB) cut the menu to TWO — Exchange and
 * Apps — because the hero row above it already carries
 * Receive / Send / Swap, and Home showed Send and
 * Receive twice. §40 (owner, 2 Dec 04:25 WIB) swaps
 * Exchange for Referrals: the Exchange pill duplicated
 * the hero row's Swap (one screen, two doors), and
 * Referrals is promoted from the Orien Network screens
 * to Home. The checks below pin both dedupes: send /
 * receive / exchange must NOT be menu items — the hero
 * row carries them. The §36 tap-to-expand state machine
 * and pill geometry are gone with the round shape: a
 * pill shows its label and one tap navigates, so there
 * is nothing left to pin there. */
private fun menuChecks() {
    check(
        HomeMenu.ITEMS.map { it.labelKey } ==
            listOf("ref_title", "apps"),
        "home menu items/order (§40), was ${HomeMenu.ITEMS.map { it.labelKey }}"
    )
    check(HomeMenu.ITEMS.size == 2, "exactly two home menu items (§40)")
    check(
        HomeMenu.ITEMS.map { it.labelKey }.distinct().size == 2,
        "menu label keys must be unique"
    )
    check(
        HomeMenu.ITEMS.none { it.labelKey == "articles" || it.labelKey == "settings" },
        "Articles and Settings are out of the menu (§37)"
    )
    check(
        HomeMenu.ITEMS.none { it.labelKey == "send" || it.labelKey == "receive" },
        "Send and Receive are out of the menu — the hero row carries them (§38)"
    )
    check(
        HomeMenu.ITEMS.none { it.labelKey == "exchange" },
        "Exchange is out of the menu — the hero row's Swap is the only exchange door (§40)"
    )
    for (item in HomeMenu.ITEMS) {
        check(item.glyph.isNotBlank(), "menu glyph for ${item.labelKey} must not be blank")
        check(
            Strings.KEYS.contains(item.labelKey),
            "menu key ${item.labelKey} must exist in the Strings catalog"
        )
        for (lang in Strings.ALL) {
            check(
                Strings.tableOf(lang)[item.labelKey]?.isNotBlank() == true,
                "${lang.id} must carry the menu key ${item.labelKey}"
            )
        }
    }
    check(
        HomeMenu.ITEMS.map { it.glyph }.distinct().size == 2,
        "menu glyphs must be unique"
    )

    // The destinations (§40): the two pills open the
    // Referrals screen and the Browser. (The Swap screen
    // is the hero row's own door — §38's menu opened it
    // too, and that duplication is what §40 removes.)
    check(
        HomeMenu.ITEMS.map { it.dest } ==
            listOf("REFERRALS", "APPS"),
        "home menu destinations (§40), was ${HomeMenu.ITEMS.map { it.dest }}"
    )
    check(
        HomeMenu.ITEMS.map { it.dest }.distinct().size == 2,
        "menu destinations must be unique"
    )
    val screenNames = Screen.values().map { it.name }
    for (item in HomeMenu.ITEMS) {
        check(
            item.dest in screenNames,
            "menu destination ${item.dest} must be a real NavGraph screen"
        )
    }

    println("Home menu checks PASSED (2 pill items + destinations + keys x16)")
}
