package id.wiie.orienwallet

/**
 * Switchable UI themes (§24, v0.5.3; ten palettes since
 * §29, v0.5.8) — pure Kotlin, no android.* imports, so the
 * standalone JVM check in app/ui-check/ can pin the registry
 * off-device, exactly like Currencies and Wallets.
 *
 * The owner (29 Nov 20:43 WIB): "Bikin juga tema bisa digonta
 * ganti" — make the theme switchable. Settings → "Theme — <name>"
 * opens a picker with ten complete palettes; the choice is an
 * APP setting in the plain prefs ([PREF_KEY]) — like the display
 * currency it survives restarts and wallet switches, because it
 * is not wallet data. It applies instantly: MainActivity re-reads
 * it at every screen build, and every colour the UI paints comes
 * from the active theme's roles — there are no leftover palette
 * literals in the screens (the only fixed colours left are the
 * QR code's own black-on-white, which is a QR code, not a theme).
 *
 * A theme's NAME is not stored here: [AppTheme.nameKey] is a
 * Strings.kt key, and the picker paints Strings' translation of
 * it in the active language (§29 — the owner's "Gelap, kalo pake
 * inggris jadi Dark"). The [AppTheme.id] is the persisted
 * identity and never changes; only the painted name follows the
 * language.
 *
 * Roles: every theme defines EVERY role below — the JVM check
 * walks [ROLES] against [rolesOf] for all ten themes, so a
 * palette that forgets a role fails off-device, not on the
 * owner's phone. Contrast rules carry over from the shipped
 * pearl-violet theme: [AppTheme.accentInk] is the text colour on
 * a filled [AppTheme.accent] surface, [AppTheme.dangerInk] the
 * text on a filled [AppTheme.danger] surface, and text roles
 * (primary/secondary/muted/dangerText/amber) stay readable on
 * the card and background surfaces of their own theme.
 *
 * The background is a vertical gradient (bgTop → bgMid →
 * bgBottom) with three soft radial glows; the glow roles carry
 * RGB only — AppBackground composes the shipped alpha falloffs.
 * [AppTheme.pillFill] is the pull-to-refresh pill's fill, alpha
 * included, since it floats over arbitrary content.
 */
data class AppTheme(
    val id: String,
    /** The Strings.kt key of this theme's display name (§29):
     * the picker paints the active language's translation, so
     * the same theme is "Gelap" in Indonesian and "Dark" in
     * English. The [id] above is the stable persisted identity. */
    val nameKey: String,
    val accent: Int,
    val accentInk: Int,
    val primary: Int,
    val secondary: Int,
    val muted: Int,
    val card: Int,
    val cardStroke: Int,
    val inset: Int,
    val danger: Int,
    val dangerInk: Int,
    val dangerText: Int,
    val amber: Int,
    val warnFill: Int,
    val bgTop: Int,
    val bgMid: Int,
    val bgBottom: Int,
    val glowA: Int,
    val glowB: Int,
    val glowC: Int,
    val pillFill: Int
)

object Themes {

    /** The plain-prefs key the picker's choice is stored under. */
    const val PREF_KEY = "appTheme"

    /** Every colour role a theme must define — the completeness
     * contract the JVM check enforces against [rolesOf]. */
    val ROLES: List<String> = listOf(
        "accent", "accentInk", "primary", "secondary", "muted",
        "card", "cardStroke", "inset", "danger", "dangerInk",
        "dangerText", "amber", "warnFill",
        "bgTop", "bgMid", "bgBottom", "glowA", "glowB", "glowC",
        "pillFill"
    )

    /** Role name → colour for one theme. Built from the data
     * class's own fields, so it cannot drift from them. */
    fun rolesOf(t: AppTheme): Map<String, Int> = mapOf(
        "accent" to t.accent,
        "accentInk" to t.accentInk,
        "primary" to t.primary,
        "secondary" to t.secondary,
        "muted" to t.muted,
        "card" to t.card,
        "cardStroke" to t.cardStroke,
        "inset" to t.inset,
        "danger" to t.danger,
        "dangerInk" to t.dangerInk,
        "dangerText" to t.dangerText,
        "amber" to t.amber,
        "warnFill" to t.warnFill,
        "bgTop" to t.bgTop,
        "bgMid" to t.bgMid,
        "bgBottom" to t.bgBottom,
        "glowA" to t.glowA,
        "glowB" to t.glowB,
        "glowC" to t.glowC,
        "pillFill" to t.pillFill
    )

    /** Ungu Orien — the shipped desktop pearl-violet theme
     * (§18.7/§23), value for value. The default. */
    val UNGU = AppTheme(
        id = "ungu", nameKey = "theme_name_ungu",
        accent = 0xFFB8C7FF.toInt(), accentInk = 0xFF2B2C31.toInt(),
        primary = 0xFFEDF3F7.toInt(), secondary = 0xFF9DB2C3.toInt(),
        muted = 0xFF6E8296.toInt(),
        card = 0xFF1A2433.toInt(), cardStroke = 0xFF263242.toInt(),
        inset = 0xFF121A26.toInt(),
        danger = 0xFFC4554D.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF7A72.toInt(),
        amber = 0xFFE0A83E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF191924.toInt(), bgMid = 0xFF12121C.toInt(),
        bgBottom = 0xFF0C0C13.toInt(),
        glowA = 0xFFCABBFC.toInt(), glowB = 0xFFBACAE5.toInt(),
        glowC = 0xFFAADCD2.toInt(),
        pillFill = 0xE6141C28.toInt()
    )

    /** Gelap — a neutral charcoal dark: silver-white accent,
     * monochrome surfaces, no hue of its own. */
    val GELAP = AppTheme(
        id = "gelap", nameKey = "theme_name_gelap",
        accent = 0xFFD9D9E0.toInt(), accentInk = 0xFF17171A.toInt(),
        primary = 0xFFF2F2F4.toInt(), secondary = 0xFFA8A8B0.toInt(),
        muted = 0xFF71717A.toInt(),
        card = 0xFF1D1D20.toInt(), cardStroke = 0xFF2C2C30.toInt(),
        inset = 0xFF121214.toInt(),
        danger = 0xFFC4554D.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8577.toInt(),
        amber = 0xFFE0A83E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF17171A.toInt(), bgMid = 0xFF101013.toInt(),
        bgBottom = 0xFF08080A.toInt(),
        glowA = 0xFF8E99AE.toInt(), glowB = 0xFF75808F.toInt(),
        glowC = 0xFF5F6B66.toInt(),
        pillFill = 0xE6121214.toInt()
    )

    /** Terang — the light theme: soft lavender-white backdrop,
     * white cards, dark text, a deep violet accent that stays
     * readable on white. */
    val TERANG = AppTheme(
        id = "terang", nameKey = "theme_name_terang",
        accent = 0xFF6246C9.toInt(), accentInk = 0xFFFFFFFF.toInt(),
        primary = 0xFF20242E.toInt(), secondary = 0xFF4C5A6C.toInt(),
        muted = 0xFF7C8798.toInt(),
        card = 0xFFFFFFFF.toInt(), cardStroke = 0xFFD9D5E4.toInt(),
        inset = 0xFFECEAF3.toInt(),
        danger = 0xFFB3372F.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFC0392B.toInt(),
        amber = 0xFFA8740F.toInt(), warnFill = 0xFFFBEFD2.toInt(),
        bgTop = 0xFFF8F6FB.toInt(), bgMid = 0xFFF1EEF6.toInt(),
        bgBottom = 0xFFE9E5F1.toInt(),
        glowA = 0xFF9D7BEB.toInt(), glowB = 0xFF7FA3D9.toInt(),
        glowC = 0xFF57BFA6.toInt(),
        pillFill = 0xE6E2DEF0.toInt()
    )

    /** Biru Samudra — deep ocean blues with a sky accent and a
     * teal second glow. */
    val BIRU = AppTheme(
        id = "biru", nameKey = "theme_name_biru",
        accent = 0xFF6EC1E8.toInt(), accentInk = 0xFF0A2436.toInt(),
        primary = 0xFFEAF4FB.toInt(), secondary = 0xFF9CC3DE.toInt(),
        muted = 0xFF5F829E.toInt(),
        card = 0xFF102A42.toInt(), cardStroke = 0xFF1E405C.toInt(),
        inset = 0xFF0A1D30.toInt(),
        danger = 0xFFD06055.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8577.toInt(),
        amber = 0xFFE8B34B.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF0B2036.toInt(), bgMid = 0xFF07182A.toInt(),
        bgBottom = 0xFF030B16.toInt(),
        glowA = 0xFF4A90D9.toInt(), glowB = 0xFF38B2AC.toInt(),
        glowC = 0xFF2C6E9E.toInt(),
        pillFill = 0xE60A1C2C.toInt()
    )

    /** Emas — warm near-black browns with a gold accent; the
     * amber role leans orange so warnings never read as the
     * accent itself. */
    val EMAS = AppTheme(
        id = "emas", nameKey = "theme_name_emas",
        accent = 0xFFE9B949.toInt(), accentInk = 0xFF241A05.toInt(),
        primary = 0xFFF7EFDD.toInt(), secondary = 0xFFD8C49A.toInt(),
        muted = 0xFF9A875F.toInt(),
        card = 0xFF251D11.toInt(), cardStroke = 0xFF3D2F1B.toInt(),
        inset = 0xFF171106.toInt(),
        danger = 0xFFD06055.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8577.toInt(),
        amber = 0xFFF08A2E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF1E180E.toInt(), bgMid = 0xFF130E07.toInt(),
        bgBottom = 0xFF0A0703.toInt(),
        glowA = 0xFFD9A441.toInt(), glowB = 0xFFB57E2E.toInt(),
        glowC = 0xFF8A6D3B.toInt(),
        pillFill = 0xE61C1408.toInt()
    )

    /** Zamrud — emerald green (§29): deep forest surfaces, a
     * bright emerald accent, a teal third glow. */
    val ZAMRUD = AppTheme(
        id = "zamrud", nameKey = "theme_name_zamrud",
        accent = 0xFF34D399.toInt(), accentInk = 0xFF06231A.toInt(),
        primary = 0xFFEAF7F0.toInt(), secondary = 0xFF9CC9B4.toInt(),
        muted = 0xFF64917B.toInt(),
        card = 0xFF12271E.toInt(), cardStroke = 0xFF1F4030.toInt(),
        inset = 0xFF0B1B14.toInt(),
        danger = 0xFFD06055.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8577.toInt(),
        amber = 0xFFE0A83E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF0C1F16.toInt(), bgMid = 0xFF08160F.toInt(),
        bgBottom = 0xFF040B07.toInt(),
        glowA = 0xFF2FA36B.toInt(), glowB = 0xFF1F7A5C.toInt(),
        glowC = 0xFF57BFA6.toInt(),
        pillFill = 0xE60C1A12.toInt()
    )

    /** Sakura — pink (§29): deep plum surfaces, a soft sakura
     * accent, a lavender third glow; the amber leans orange so
     * warnings never read as the accent itself. */
    val SAKURA = AppTheme(
        id = "sakura", nameKey = "theme_name_sakura",
        accent = 0xFFF49AC1.toInt(), accentInk = 0xFF33101F.toInt(),
        primary = 0xFFFDF0F5.toInt(), secondary = 0xFFE3B7CB.toInt(),
        muted = 0xFFB08A9C.toInt(),
        card = 0xFF2B1622.toInt(), cardStroke = 0xFF462536.toInt(),
        inset = 0xFF1D0E17.toInt(),
        danger = 0xFFD64541.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8A7A.toInt(),
        amber = 0xFFE8A33E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF241118.toInt(), bgMid = 0xFF180A12.toInt(),
        bgBottom = 0xFF0D0509.toInt(),
        glowA = 0xFFF28BB4.toInt(), glowB = 0xFFD96C9B.toInt(),
        glowC = 0xFFB57EDC.toInt(),
        pillFill = 0xE61E0D16.toInt()
    )

    /** Sunset — orange (§29): warm ember surfaces, a vivid
     * orange accent; the amber leans yellow so warnings never
     * read as the accent itself. */
    val SUNSET = AppTheme(
        id = "sunset", nameKey = "theme_name_sunset",
        accent = 0xFFFB923C.toInt(), accentInk = 0xFF331A04.toInt(),
        primary = 0xFFFFF3E8.toInt(), secondary = 0xFFE8C39A.toInt(),
        muted = 0xFFB08A68.toInt(),
        card = 0xFF2B1A0E.toInt(), cardStroke = 0xFF472C17.toInt(),
        inset = 0xFF1C110A.toInt(),
        danger = 0xFFCE3A30.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8A7A.toInt(),
        amber = 0xFFF5C542.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF221206.toInt(), bgMid = 0xFF160B04.toInt(),
        bgBottom = 0xFF0B0502.toInt(),
        glowA = 0xFFF0762B.toInt(), glowB = 0xFFD95D39.toInt(),
        glowC = 0xFFE8A33E.toInt(),
        pillFill = 0xE61E1206.toInt()
    )

    /** Marun — maroon/crimson (§29): deep wine surfaces, a
     * bright crimson accent; danger stays a deeper pure red so
     * it still reads as danger against the red family. */
    val MARUN = AppTheme(
        id = "marun", nameKey = "theme_name_marun",
        accent = 0xFFEF6A62.toInt(), accentInk = 0xFF2B0705.toInt(),
        primary = 0xFFFBEDEA.toInt(), secondary = 0xFFDCA49E.toInt(),
        muted = 0xFFB08681.toInt(),
        card = 0xFF2B1214.toInt(), cardStroke = 0xFF472024.toInt(),
        inset = 0xFF1C0B0D.toInt(),
        danger = 0xFFCE2B1F.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFFA198.toInt(),
        amber = 0xFFE8A33E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF20090C.toInt(), bgMid = 0xFF150507.toInt(),
        bgBottom = 0xFF0A0203.toInt(),
        glowA = 0xFFC93A4B.toInt(), glowB = 0xFF9E2B3A.toInt(),
        glowC = 0xFFD96C57.toInt(),
        pillFill = 0xE61C080A.toInt()
    )

    /** Monokrom — grayscale slate (§29): blue-grey slate
     * surfaces and glows with a pale slate accent; no hue of
     * its own beyond the slate. Danger and amber keep their
     * safety colours, as in Gelap. */
    val MONOKROM = AppTheme(
        id = "monokrom", nameKey = "theme_name_monokrom",
        accent = 0xFFCBD5E1.toInt(), accentInk = 0xFF0F172A.toInt(),
        primary = 0xFFF1F5F9.toInt(), secondary = 0xFFA8B3C2.toInt(),
        muted = 0xFF7787A0.toInt(),
        card = 0xFF1E293B.toInt(), cardStroke = 0xFF334155.toInt(),
        inset = 0xFF0F172A.toInt(),
        danger = 0xFFC4554D.toInt(), dangerInk = 0xFFFFFFFF.toInt(),
        dangerText = 0xFFFF8577.toInt(),
        amber = 0xFFE0A83E.toInt(), warnFill = 0xFF2A2118.toInt(),
        bgTop = 0xFF1B2434.toInt(), bgMid = 0xFF111826.toInt(),
        bgBottom = 0xFF070B12.toInt(),
        glowA = 0xFF8CA3C3.toInt(), glowB = 0xFF64748B.toInt(),
        glowC = 0xFF94A3B8.toInt(),
        pillFill = 0xE6121622.toInt()
    )

    /** The picker order: Ungu Orien first (the default), then
     * Gelap, Terang, Biru Samudra, Emas, and the five §29
     * additions — Zamrud, Sakura, Sunset, Marun, Monokrom. */
    val ALL: List<AppTheme> = listOf(
        UNGU, GELAP, TERANG, BIRU, EMAS,
        ZAMRUD, SAKURA, SUNSET, MARUN, MONOKROM
    )

    val DEFAULT: AppTheme = UNGU

    /** The theme for a stored id — null, blank and unknown ids
     * all land on the default, so a corrupt pref can never leave
     * the app unpaintable. */
    fun byId(id: String?): AppTheme =
        ALL.firstOrNull { it.id == id } ?: DEFAULT
}
