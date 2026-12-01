package id.wiie.orienwallet

/**
 * The Home menu (§36, v0.9.0) — the row of round buttons under
 * the balance, in the new style of the official desktop wallet
 * (owner's order, 1 Dec 2026 08:27 WIB: "samain ama desktop";
 * the desktop's own announcement post is dated 1 Dec 04:03
 * WIB). Six destinations, in the desktop's order: Send,
 * Receive, Exchange, Articles, Apps, Settings.
 *
 * Pure Kotlin, no android.* imports, so the JVM check in
 * app/ui-check/ can pin the item set, the tap state machine
 * and the pill geometry off-device, like Nav.kt and the other
 * logic files. MainActivity owns the views and the routing;
 * this file owns the rules those views follow:
 *
 *  - Desktop expands a button's label on hover. A phone has
 *    no hover, so the expansion is driven by TAP (owner,
 *    1 Dec 08:32 WIB: "pelebaran label menu pakai TAP"): the
 *    first tap on a round button expands it into a pill that
 *    shows its label; a tap on the expanded pill (or a second
 *    tap on the open button) navigates. Tapping a different
 *    button moves the expansion there instead of navigating —
 *    [navigates] is that rule.
 *  - The expanded pill is an overlay inside the menu's frame:
 *    the row underneath never reflows, so nothing can collide
 *    or jump on a narrow screen. [pillLeft] keeps the pill
 *    fully inside the frame — anchored to its button's left
 *    edge while it fits, right-anchored to the button's right
 *    edge when it would run off the screen, and clamped to
 *    the frame whatever the numbers say.
 *
 * Routing (MainActivity): SEND → the Send flow, RECEIVE →
 * Receive, EXCHANGE → the Swap screen (the app's exchange),
 * ARTICLES → the in-app Browser opened on the official
 * guide (https://orien.network/how-it-works/ — the articles
 * the project publishes; a native Articles screen is a later
 * parity phase, not faked here), APPS → the in-app Browser
 * (the app's web surface, as the desktop's Apps opens its web
 * view), SETTINGS → Settings. No mining anywhere in this
 * menu, and no item is a dead button.
 */
enum class HomeMenuItem(val labelKey: String, val glyph: String) {
    SEND("send", "↗"),
    RECEIVE("receive", "↙"),
    EXCHANGE("exchange", "⇄"),
    ARTICLES("articles", "≡"),
    APPS("apps", "⊞"),
    SETTINGS("settings", "⚙")
}

object HomeMenu {

    /** The six items, in the desktop menu's order. */
    val ITEMS: List<HomeMenuItem> = HomeMenuItem.values().toList()

    /**
     * What a tap means. [expanded] is the index of the item
     * currently expanded, or -1 when none is. A tap navigates
     * only when it lands on the already-expanded item; every
     * other tap just expands (or moves the expansion).
     */
    fun navigates(expanded: Int, tapped: Int): Boolean = expanded == tapped

    /**
     * The expanded pill's left edge, in the menu frame's
     * coordinates. The pill prefers to start at its button's
     * left edge; if it would run past the frame's right edge
     * it right-anchors to the button's right edge instead;
     * and the result is always clamped so the pill lies fully
     * inside the frame (a pill wider than the frame pins to
     * the left edge — it cannot fit, but it never starts
     * off-screen).
     */
    fun pillLeft(slotLeft: Int, slotWidth: Int, pillWidth: Int, containerWidth: Int): Int {
        val maxLeft = maxOf(0, containerWidth - pillWidth)
        val leftAnchored = slotLeft
        return if (leftAnchored + pillWidth <= containerWidth) {
            leftAnchored.coerceIn(0, maxLeft)
        } else {
            (slotLeft + slotWidth - pillWidth).coerceIn(0, maxLeft)
        }
    }
}
