package id.wiie.orienwallet

/**
 * The Home action menu (§37, v0.9.2; §38, v0.9.3; §40,
 * v0.9.5) — the row of wide pills under the balance's
 * action row: Referrals and Apps.
 *
 * History, so the shape makes sense: §36 (v0.9.0) built
 * this menu as a row of ROUND buttons in the new style of
 * the official desktop wallet (owner's order, 1 Dec 2026
 * 08:27 WIB), the label expanding into a floating pill on
 * the first tap — the desktop expands on hover, and a
 * phone has no hover. The owner's first v0.9.2 correction
 * (1 Dec 2026 22:11 WIB: "Menu bundar jadi ke versi ini.
 * Tapi isinya pake send/receive/exchange/apps aja")
 * narrowed the round menu to four items. His second
 * (1 Dec 2026 22:21 WIB: "Tampilan menu bundar bikin jadi
 * kaya gini" + "Jadi gak bundar lagi") removed the round
 * shape altogether: the menu became WIDE LABELLED PILLS —
 * the label printed on the pill, one tap navigates, no
 * expansion step and no tap state machine.
 *
 * §38 (v0.9.3) removes the duplication the owner flagged
 * on his real phone (1 Dec 2026 22:52 WIB: "Perbaiki send
 * receive. Masa ada 2 di home."): the desktop reference's
 * hero row above this menu already carries Receive / Send
 * / Swap, so the menu's own Send and Receive pills were
 * the same two doors twice. They are gone. The menu then
 * held only the two destinations the hero row did NOT
 * have — Exchange and Apps — as one row of two wide pills.
 * No destination was lost: Send and Receive still stand
 * in the hero row, opening the very same screens.
 *
 * §40 (v0.9.5) removes the same kind of duplication one
 * row up (owner's order, 2 Dec 2026 04:25 WIB): the
 * menu's Exchange pill and the hero row's Swap pill were
 * two doors to the ONE Swap screen. The Exchange pill is
 * gone — Swap stands in the hero row alone — and its
 * place in the menu is taken by REFERRALS: the §35
 * Referrals screen, promoted to Home. The standalone
 * Referrals row on the Settings screen is removed with
 * it (§40 in MainActivity) — Referrals keeps its door
 * inside the Orien Network account screen. The Referrals
 * screen itself is untouched — including its sign-in
 * gate, which is the same flow whichever door opens it.
 *
 * Articles and Settings are not menu items: Settings
 * stays on the header gear (top-right, as in the desktop
 * reference), and the Browser row further down Home
 * remains the web entry.
 *
 * Pure Kotlin, no android.* imports, so the JVM check in
 * app/ui-check/ can pin the item set and the destinations
 * off-device, like Nav.kt and the other logic files.
 * MainActivity owns the views and the routing; this file
 * owns the item set those views follow. Each item names
 * its destination screen ([HomeMenuItem.dest], a Nav.kt
 * Screen name) so the check can prove every pill lands on
 * a real screen: REFERRALS → the Referrals screen (§35),
 * APPS → the mini-apps screen (§43: My Apps + Discover,
 * the desktop's Apps surface; before §43 it opened the
 * in-app Browser). No mining anywhere in this menu, and
 * no item is a dead button.
 */
enum class HomeMenuItem(val labelKey: String, val glyph: String, val dest: String) {
    REFERRALS("ref_title", "✉", "REFERRALS"),
    APPS("apps", "⊞", "APPS")
}

object HomeMenu {

    /** The two items (§40), in the desktop menu's order. */
    val ITEMS: List<HomeMenuItem> = HomeMenuItem.values().toList()
}
