package id.wiie.orienwallet

/**
 * The Home action menu (§37, v0.9.2) — the grid of wide
 * pills under the balance: Send, Receive, Exchange, Apps.
 *
 * History, so the shape makes sense: §36 (v0.9.0) built
 * this menu as a row of ROUND buttons in the new style of
 * the official desktop wallet (owner's order, 1 Dec 2026
 * 08:27 WIB), the label expanding into a floating pill on
 * the first tap — the desktop expands on hover, and a
 * phone has no hover. The owner's first v0.9.2 correction
 * (1 Dec 2026 22:11 WIB: "Menu bundar jadi ke versi ini.
 * Tapi isinya pake send/receive/exchange/apps aja")
 * narrowed the round menu to these four items. His second
 * (1 Dec 2026 22:21 WIB: "Tampilan menu bundar bikin jadi
 * kaya gini" + "Jadi gak bundar lagi") removed the round
 * shape altogether: the menu now uses the same WIDE
 * LABELLED PILLS as the desktop reference's action boxes —
 * the label is printed on the pill, and one tap navigates;
 * there is no expansion step and no tap state machine.
 *
 * Articles and Settings are not menu items: Settings
 * stays on the header gear (top-right, as in the desktop
 * reference), and the Browser row further down Home
 * remains the web entry. No destination was lost in
 * either correction — the four pills open the same flows
 * the round buttons did.
 *
 * Pure Kotlin, no android.* imports, so the JVM check in
 * app/ui-check/ can pin the item set and the destinations
 * off-device, like Nav.kt and the other logic files.
 * MainActivity owns the views and the routing; this file
 * owns the item set those views follow. Each item names
 * its destination screen ([HomeMenuItem.dest], a Nav.kt
 * Screen name) so the check can prove every pill lands on
 * a real screen: SEND → the Send flow, RECEIVE → Receive,
 * EXCHANGE → the Swap screen (the app's exchange), APPS →
 * the in-app Browser (the app's web surface, as the
 * desktop's Apps opens its web view). No mining anywhere
 * in this menu, and no item is a dead button.
 */
enum class HomeMenuItem(val labelKey: String, val glyph: String, val dest: String) {
    SEND("send", "↗", "SEND"),
    RECEIVE("receive", "↙", "RECEIVE"),
    EXCHANGE("exchange", "⇄", "SWAP"),
    APPS("apps", "⊞", "BROWSER")
}

object HomeMenu {

    /** The four items (§37), in the desktop menu's order. */
    val ITEMS: List<HomeMenuItem> = HomeMenuItem.values().toList()
}
