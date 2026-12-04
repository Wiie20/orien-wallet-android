package id.wiie.orienwallet

/**
 * The app's screens and where the Android system Back button goes
 * from each — pure Kotlin, no android.* imports, so the standalone
 * JVM check in app/ui-check/ can pin the routing off-device.
 *
 * Owner order, 29 Nov 06:10 WIB (§19): Back must navigate BACK
 * inside the app — sub-screens to their parent, parents to Home —
 * and the app may only exit from Home (and from the two startup
 * gates, First run and Migration, which have no parent inside the
 * app). Before v0.4.1 there was no back handling at all, so Back
 * exited the app from every screen.
 *
 * v0.4.2 (§20): the Mining placeholder tab is gone on the owner's
 * order, so MINING left this graph with it; the address book's
 * non-picker parent stays Home (it is reached from Settings now,
 * its tab root having been removed in the same order).
 *
 * v0.5.0 (§21): multi-wallet adds WALLETS (the switcher, a Home
 * sub-screen), WALLET_EDIT and WALLET_REMOVE (its children), and
 * the Browser tab root. The create/restore flows now run in two
 * lives — first-run onboarding and "add another wallet" — so
 * [parent] takes an [addingWallet] flag: while adding, the phrase
 * and restore screens return to the Wallets list instead of the
 * First run gate. The Browser tab's WebView history is handled
 * before this graph is consulted (MainActivity steps the WebView
 * back first when it can); the graph only routes the screen.
 *
 * v0.5.1 (§22): the Settings currency picker is CURRENCY, a
 * Settings child. VIEW_PHRASE's parent becomes WALLETS: phrase
 * viewing moved off Home into the Settings → Wallets list,
 * one phrase per wallet row.
 *
 * v0.5.2 (§23): the bottom tab bar is GONE — Home is the single
 * hub and every former tab root is a Home sub-screen. QR joins
 * the graph: the QR screen (my code + scan, reached from the
 * button beside Home's Market section) is a Home child. No
 * screen's parent changes: the tab roots already routed Home.
 *
 * v0.5.3 (§24): THEME joins the graph — the Settings theme
 * picker, a Settings child like CURRENCY.
 *
 * v0.5.6 (§27): LANGUAGE joins the graph — the Settings
 * language picker, a Settings child like THEME.
 *
 * v0.6.0 (§30): the built-in Solana account adds SOLANA (the
 * account screen, a Home child like the other former tab roots),
 * its create flow (SOLANA_PHRASE → SOLANA_CONFIRM, mirroring the
 * Orien pair), SOLANA_RESTORE, SOLANA_RECEIVE, the send chain
 * (SOLANA_SEND → SOLANA_SEND_CONFIRM → SOLANA_SEND_RESULT) and
 * SOLANA_VIEW_PHRASE — the create/restore family returns to
 * SOLANA, not to FIRST_RUN/WALLETS: linking is a per-wallet act
 * done from the account screen, never onboarding.
 *
 * v0.9.4 (§39): the Solana account is unified with the Orien
 * phrase (derived, desktop-identical), so the link family
 * leaves the graph with the model it served: SOLANA_PHRASE,
 * SOLANA_CONFIRM, SOLANA_RESTORE and SOLANA_VIEW_PHRASE are
 * gone. SOLANA keeps its account screen, SOLANA_RECEIVE and
 * the send chain, with the routing they always had.
 *
 * v0.6.2 (§32): PIN and LOCK leave the graph with the PIN
 * feature (owner reversal — the app is no-lock again), and
 * ADDRESS_BOOK / ADDRESS_EDIT leave with the address book.
 * [parent] loses the bookPicker flag with them. The graph
 * itself — system Back routing — is otherwise unchanged; the
 * in-app Back BUTTONS are gone app-wide in the same release,
 * so this graph is now the only back navigation there is.
 *
 * v0.6.3 (§33): the owner reverses the reversal — PIN and LOCK
 * return to the graph exactly as §30 had them: LOCK is a root
 * (Back leaves the app from the pad, never routes around the
 * gate) and PIN is the Settings child for the app PIN. The
 * address book does NOT return.
 *
 * v0.7.0 (§34): the owner's desktop-parity order reverses the
 * book's half of §32 — ADDRESS_BOOK and ADDRESS_EDIT return,
 * with the [parent] bookPicker flag and their §20 routing
 * (the picker returns to SEND, the book itself to HOME;
 * ADDRESS_EDIT to the book). EXPLORER joins as a Home child
 * and EXPLORER_DETAIL (an address or checkpoint page) as its
 * child. PIN and LOCK are untouched.
 *
 * v0.8.0 (§35): the Orien Network phase adds the account family —
 * NETWORK_ACCOUNT (a Settings child, its desktop home),
 * NETWORK_SIGNIN / NETWORK_EDIT / NETWORK_LINK_CONFIRM /
 * NETWORK_PROFILE / NETWORK_BLOCKED / NETWORK_DELETE (the
 * account's children), MEMBER_DETAIL (a member's profile reached
 * from the address book — its child) and REFERRALS (a Settings
 * child, as on desktop). PIN and LOCK are untouched again.
 *
 * v0.9.6 (§41): REFERRALS' parent stops being a fixed screen.
 * §40 (v0.9.5) moved its doors — the Settings row was removed
 * and the Home menu pill became its main door, the account
 * screen's button the other — but the parent stayed SETTINGS,
 * a screen that no longer opens it, so Back from Referrals
 * (opened from Home) landed on Settings. [parent] now takes a
 * [referralsFromHome] flag, the bookPicker pattern: Referrals
 * returns to the screen that opened it — HOME from the Home
 * menu, NETWORK_ACCOUNT from the account screen's button.
 * NETWORK_ACCOUNT keeps SETTINGS: its own Settings door is
 * intact and its parent never moved. No other screen's entry
 * point moved in §40 without its parent already matching
 * (SWAP and BROWSER are Home's, parent HOME; SWAP_POST_BUY
 * hangs off SWAP as before) — the audit is §41's.
 */
enum class Screen {
    FIRST_RUN, SHOW_PHRASE, CONFIRM_PHRASE, RESTORE, MIGRATION, DELETE_CONFIRM,
    HOME, SEND, SEND_CONFIRM, SENDING, SEND_RESULT, PENDING, HISTORY, RECEIVE,
    SETTINGS, VIEW_PHRASE,
    SWAP, SWAP_DETAIL, SWAP_POST_SELL, SWAP_POST_BUY, SWAP_TAKE,
    SWAP_MANUAL_SELL, SWAP_MANUAL_BUY, BOARD_SIGNIN, MARKET,
    WALLETS, WALLET_EDIT, WALLET_REMOVE, BROWSER, CURRENCY, QR, THEME, LANGUAGE,
    SOLANA, SOLANA_RECEIVE,
    SOLANA_SEND, SOLANA_SEND_CONFIRM, SOLANA_SEND_RESULT,
    PIN, LOCK,
    ADDRESS_BOOK, ADDRESS_EDIT, EXPLORER, EXPLORER_DETAIL,
    NETWORK_ACCOUNT, NETWORK_SIGNIN, NETWORK_EDIT, NETWORK_LINK_CONFIRM,
    NETWORK_PROFILE, MEMBER_DETAIL, NETWORK_BLOCKED, NETWORK_DELETE,
    REFERRALS,
    APPS, APP_RUN
}

object NavGraph {
    /**
     * The screen Back lands on from [screen], or null when Back
     * leaves the app. [deleteFromMigration] is the delete
     * screen's origin; [addingWallet] is the create/restore
     * flow's life (adding to an existing list vs. first-run
     * onboarding); [bookPicker] is the address book's origin
     * (the Send picker vs. the book itself); [referralsFromHome]
     * is the Referrals screen's origin (§41: the Home menu pill
     * vs. the Network account screen's button).
     * Every chain of parents ends at HOME (whose parent is null) in
     * at most a few steps — the JVM check proves termination.
     */
    fun parent(
        screen: Screen,
        deleteFromMigration: Boolean,
        addingWallet: Boolean = false,
        bookPicker: Boolean = false,
        referralsFromHome: Boolean = false
    ): Screen? =
        when (screen) {
            // Roots: Back leaves the app from here, and only here.
            // LOCK is a root on purpose (§30/§33): Back from the
            // PIN pad exits — it must never route around the gate.
            Screen.HOME, Screen.FIRST_RUN, Screen.MIGRATION, Screen.LOCK -> null
            // Create/restore flow: back to the gate that opened it.
            Screen.SHOW_PHRASE, Screen.RESTORE ->
                if (addingWallet) Screen.WALLETS else Screen.FIRST_RUN
            Screen.CONFIRM_PHRASE -> Screen.SHOW_PHRASE
            Screen.DELETE_CONFIRM ->
                if (deleteFromMigration) Screen.MIGRATION else Screen.SETTINGS
            // Former tab roots and Home's own sub-screens go
            // straight Home (§23: Home is the only hub now).
            Screen.SEND, Screen.HISTORY, Screen.RECEIVE, Screen.SETTINGS,
            Screen.SWAP, Screen.MARKET, Screen.WALLETS, Screen.BROWSER,
            Screen.QR, Screen.SOLANA, Screen.EXPLORER, Screen.APPS -> Screen.HOME
            // Mini apps (§43): an app runs over the Apps screen.
            Screen.APP_RUN -> Screen.APPS
            // The Explorer's detail pages (§34).
            Screen.EXPLORER_DETAIL -> Screen.EXPLORER
            // The address book (§20, restored §34): the Send
            // picker returns to Send; the book itself, reached
            // from Settings, returns Home — its §20 routing.
            Screen.ADDRESS_BOOK -> if (bookPicker) Screen.SEND else Screen.HOME
            Screen.ADDRESS_EDIT -> Screen.ADDRESS_BOOK
            // Solana (§30; the link family left in §39): the
            // account screen's family.
            Screen.SOLANA_RECEIVE, Screen.SOLANA_SEND,
            Screen.SOLANA_SEND_RESULT -> Screen.SOLANA
            Screen.SOLANA_SEND_CONFIRM -> Screen.SOLANA_SEND
            // Send flow.
            Screen.SEND_CONFIRM -> Screen.SEND
            Screen.SENDING, Screen.SEND_RESULT, Screen.PENDING -> Screen.HOME
            Screen.VIEW_PHRASE -> Screen.WALLETS
            Screen.CURRENCY -> Screen.SETTINGS
            Screen.THEME -> Screen.SETTINGS
            Screen.LANGUAGE -> Screen.SETTINGS
            // The PIN settings screen (§30, restored §33).
            Screen.PIN -> Screen.SETTINGS
            // Orien Network (§35): the account hangs off Settings;
            // its screens hang off the account; the member detail
            // belongs to the address book. Referrals (§41) returns
            // to the screen that opened it — Home since §40
            // promoted it there, the account screen from its
            // button there; never Settings, which no longer
            // opens it.
            Screen.NETWORK_ACCOUNT -> Screen.SETTINGS
            Screen.REFERRALS ->
                if (referralsFromHome) Screen.HOME else Screen.NETWORK_ACCOUNT
            Screen.NETWORK_SIGNIN, Screen.NETWORK_EDIT,
            Screen.NETWORK_LINK_CONFIRM, Screen.NETWORK_PROFILE,
            Screen.NETWORK_BLOCKED, Screen.NETWORK_DELETE ->
                Screen.NETWORK_ACCOUNT
            Screen.MEMBER_DETAIL -> Screen.ADDRESS_BOOK
            // Swap flow.
            Screen.SWAP_DETAIL, Screen.SWAP_POST_SELL, Screen.SWAP_POST_BUY,
            Screen.SWAP_TAKE, Screen.SWAP_MANUAL_SELL, Screen.SWAP_MANUAL_BUY,
            Screen.BOARD_SIGNIN -> Screen.SWAP
            // Wallet management (§21).
            Screen.WALLET_EDIT, Screen.WALLET_REMOVE -> Screen.WALLETS
        }
}
