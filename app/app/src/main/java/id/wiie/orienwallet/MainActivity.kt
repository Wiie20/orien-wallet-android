package id.wiie.orienwallet

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.math.BigDecimal
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import android.graphics.BitmapFactory
import android.util.Base64
import android.view.MotionEvent
import android.webkit.WebResourceResponse
import java.util.zip.ZipInputStream

/**
 * Orien Wallet — a My PCoin-style wallet on the official
 * orien-net library via JNI. Send (upstream signing only), activity,
 * receive, recovery phrase card, SOL swaps (§18).
 *
 * OWNER-ORDERED DESIGN (PROTOCOL.md section 17, 29 Nov 2026): NO LOCK,
 * NO PASSWORD. The owner chose this with the consequences stated
 * plainly: the wallet file holds its keys unsealed in this app's
 * private storage, and a lost phone means lost ORN. So the app opens
 * straight to Home; the only password ever asked is the ONE-TIME
 * migration of a wallet sealed by the previous version. Kept intact:
 * allowBackup=false, wallet file only in internal storage, phrase
 * screens under FLAG_SECURE, zero secret logging, and the headline
 * balance is the effective figure the validators agree on now
 * (checkpoint balance plus in-hour final deltas), as the CLI reports it.
 *
 * v0.6.2 (§32) RE-AFFIRMS the no-lock posture above: the §30 app
 * PIN (a UI-only gate added in v0.6.0) is removed entirely on the
 * owner's reversal, together with the address book; any stored
 * PIN record is cleared at first start. The same release puts the
 * wallet's own QR + a Scan button on Receive and removes every
 * in-app Back button (system Back, via NavGraph, is the only back
 * navigation).
 *
 * v0.6.3 (§33) — the owner reverses the PIN half of §32 the same
 * morning: the PIN gate RETURNS, exactly 4 digits, its screens
 * restyled to the owner's reference (fixed dark navy, four dots,
 * a large bare keypad), all of its text from the string tables
 * in the selected language. The §17 posture itself is unchanged
 * and still stated on the set-PIN screen: the PIN is a UI gate
 * only — it encrypts nothing. The address book does NOT return,
 * and §32's other changes (Receive QR + Scan, no in-app Back
 * buttons, Home riding higher) all stand. The same release
 * removes the Wallets row from Settings (the screen itself, and
 * its Home-pill access, are untouched).
 *
 * v0.7.0 (§34) — PHASE 1 of the owner's desktop-parity order
 * (1 Dec 2026: "Tambahin semua fitur yg ada di linux wallet" —
 * every Linux desktop wallet feature, MINING EXCEPTED by his
 * own word, and the password seal + biometrics SKIPPED by his
 * own word: the §17/§33 posture — no-lock storage, the 4-digit
 * PIN as a UI gate only — is untouched, and nothing in this
 * release goes near the PIN or seal machinery). Three features
 * land: (1) THE ADDRESS BOOK RETURNS — the §32 reversal is
 * itself reversed for the book only — rebuilt on the DESKTOP
 * contacts rules (Contacts.kt: name ≤ 40 chars, unique name
 * and address, sorted by name, an `updated` stamp per entry),
 * with the §20 lives restored (Settings row, the Send picker,
 * name labelling in Recents and History, the post-send save
 * offer) plus a name/address search the picker and the book
 * share; §32 deleted the old book's file, so the book starts
 * empty — nothing is resurrected. (2) THE ORN/SOL PRICE CHART
 * on the Market screen: completed-swap prices over time from
 * the board history the price poll already fetches, drawn on
 * a Canvas from ChartMath's scaling, the change line coloured
 * by the owner's delta convention (plus #0e7a3d, minus
 * #c4000f). (3) THE EXPLORER / NETWORK screen: the public
 * explorer's validators, latest checkpoints with their state
 * and digest fingerprints, top wallets, hashrate and released
 * supply, plus address / checkpoint / name search — read-only
 * network data, displayed only; it starts nothing and submits
 * nothing, and it is not a mining feature.
 *
 * OWNER OVERRIDE (29 Nov 2026, §18.8): the phrase MAY be copied, but
 * only by an explicit tap on the "Copy phrase" button on the two
 * FLAG_SECURE phrase screens (create backup + view phrase) — never
 * automatically, never from any other screen. Everywhere else the
 * clipboard still carries public data only (addresses, codes).
 *
 * v0.4.1 (§19), from the owner's field reports on v0.4.0: every
 * screen paints its last-known data instantly and refreshes in the
 * background (no blocking spinners); Home and Activity re-refresh
 * themselves while open and retry quietly before ever saying
 * "can't reach"; the system Back button navigates inside the app
 * (NavGraph) and exits only from Home; the QR code is GONE (owner:
 * "Ilangin fitur qr") — Receive is address text + Copy/Share, and
 * the camera remains only for scanning a recipient's QR on Send;
 * Home is rebuilt in the layout language the owner picked: address
 * pill on top, the big balance with its USD estimate in the centre,
 * Receive/Send/Swap pill actions, an asset list, and the tab bar at
 * the bottom.
 *
 * v0.4.2 (§20), from the owner's field reports on v0.4.1:
 * pull-to-refresh is rebuilt on ScrollView touch interception
 * (PullScrollView + PullTracker) — the old listener only saw
 * touches no child wanted, so pulls starting on a card or button
 * often never fired; the tab bar is exactly Send / Swap / Market
 * with icons (the Contacts and Mining tabs are gone on the owner's
 * order — the address book itself stays, reached from Settings and
 * the Send picker); Send lists "Recently used" recipients, one tap
 * from the To field; and the whole type scale is bumped up ~2sp.
 *
 * v0.5.0 (§21), on the owner's orders of 29 Nov: MULTI-WALLET —
 * the phone can hold several wallets (its own directory each,
 * filesDir/wallets/<id>/), created or restored from the Wallets
 * screen behind Home's address pill or from Settings, and tapping
 * one makes it active everywhere; the pre-v0.5.0 single wallet
 * becomes wallet #1 in place, untouched. A BROWSER tab — a
 * WebView on https://orien.network and its subdomains only, with
 * no wallet bridge of any kind; other links go to the system
 * browser. And pull-to-refresh is fixed properly this time: the
 * tracker is now fed from onTouchEvent as well as interception
 * (v0.4.2 starved it in the no-touch-target and
 * ScrollView-took-the-gesture cases), with a visible Refresh
 * button in the Home and Activity headers as the guaranteed path.
 *
 * v0.5.1 (§22), on the owner's orders of 29 Nov: WORLD CURRENCIES
 * — Settings gains a Currency picker (USD the default, IDR
 * second, 18 currencies in all), and every fiat figure the app
 * paints (Home's estimate + asset row, the board's per-ORN offer
 * prices and completed-swap values) renders in the chosen
 * currency. The math is Currencies': the last completed swap's
 * SOL-per-ORN rate times SOL's price in the chosen currency,
 * from ONE CoinGecko request for all currencies at once, cached
 * alongside the board price. USD keeps its FeeMath path exactly;
 * a currency with no rate falls back to showing the value in
 * USD, and no rate is ever invented or hardcoded. A SPEED PASS:
 * Home's balance fetch no longer queues behind the board reads
 * (parallel fetches; balance budget 20 s → 10 s), Activity
 * fetches history incrementally (only epochs newer than the
 * cache), and the send-outcome poll tightens to 1.5 s. The SELL
 * form gains a USD input mode (total or per-ORN, converted at
 * the board's SOL/USD by SwapMath, rounded DOWN to whole
 * lamports) and both post forms plus the take screen show a
 * plain summary card before anything posts. SWAP COMES HOME: a
 * board preview card sits on Home and opens the Swap tab; and
 * the recovery-phrase card leaves Home — phrases live in
 * Settings → Wallets, one "Show phrase" per wallet. And wallet
 * switching is ONE TAP: the "Use this wallet" button is gone —
 * tapping a wallet row activates it and lands back on Home.
 *
 * v0.5.2 (§23), on the owner's orders of 29 Nov (18:22–18:26 WIB,
 * from his v0.5.1 Home screenshot): THE TAB BAR IS GONE — "Bagian
 * paling bawah ilangin semua": Home is the single hub, and the
 * screens it used to tab between are Home sub-screens with Back.
 * MARKET COMES HOME: a Market section sits below the
 * Receive/Send/Swap pills and above the Orien asset row (live
 * price, last trade, open offers; the whole card opens the
 * Market screen), with a QR BUTTON beside its header opening a
 * QR screen — my address as a big code (QrPixels, the v0.3.1
 * pure-JVM encoder restored) plus a scan mode that validates a
 * scanned address and hands it to Send prefilled. The Browser
 * keeps a clear Home entry under the Swap card. The layout is
 * PROPORTIONAL: Home fills tall screens with flexible spacers
 * instead of leaving the bottom half empty. THE PRICE IS LIVE:
 * the headline per-ORN price is the best open ask on the board
 * when there is one (the last completed swap is only the
 * fallback, still shown small as "last trade"), and a ~30 s
 * board poll repaints the price/fiat texts while Home or Market
 * is on screen — only when the price actually moved. And a
 * SMOOTHNESS pass: refreshes keep cached content on screen and
 * end quietly on identical data (Activity's list no longer
 * rebuilds when nothing changed), wallet switching paints the
 * new wallet's cached Home at once instead of waiting for the
 * load, and the QR screen opens instantly with the encode
 * landing when ready.
 *
 * v0.5.3 (§24), on the owner's orders of 29 Nov (20:42–20:48
 * WIB): THE REFRESH BUTTONS ARE GONE — "Ilangin fitur refresh,
 * ganti pake tulisan seret ke bawah buat refresh": pull-to-
 * refresh is the only manual refresh left (Home and Activity),
 * and a small muted hint on Home — "Seret ke bawah buat
 * refresh" — replaces the button as the discoverable cue. THE
 * ICON IS 3D: the glossy violet coin artwork ships as the
 * launcher icon (full density set + adaptive). THEMES: five
 * complete palettes (Ungu Orien the default) behind Settings →
 * Theme, every colour routed through the active theme. THE
 * BROWSER GREW A CHROME CLIENT: file uploads work (banner and
 * profile photo pickers, camera capture included), JS
 * alert/confirm/prompt dialogs appear (message delete's
 * confirm among them), and popup windows open in-app. And the
 * Market section's header lost its "Market" title — Activity
 * and QR now share the row as two equal buttons.
 *
 * v0.5.4 (§25), on the owner's orders of 30 Nov (02:37 WIB):
 * THE HINT SPEAKS ENGLISH — "Pull down to refresh" replaces
 * "Seret ke bawah buat refresh", same place, same styling.
 * And a SMOOTHNESS pass over the refresh path, no behaviour
 * change: Home's text paints go through a changed-only setter
 * (an identical string no longer invalidates or re-layouts),
 * the swap card and the pending banner repaint only when
 * their content signature moved (the §23 history rule,
 * extended), the parsed board cache stays in memory instead
 * of being re-read from prefs on every swap-card paint, and
 * the pull pill's drag redraws only its own band, with its
 * label widths measured once instead of per frame.
 *
 * v0.5.5 (§26), on the owner's order of 30 Nov (02:51 WIB):
 * THE WALLETS SCREEN WEARS BITGET'S SHAPE — "Ubah tampilan
 * ini jadi kaya bitget wallet", with Bitget's own switch-
 * wallet sheet as the reference: a total line (every wallet's
 * ORN summed, valued at the §23 headline ladder) over one
 * slim row per wallet — the Orien coin in a themed circle,
 * the name in bold, its balance line, and the address
 * truncated first-6…last-6 with its own copy target — the
 * active row ringed in the theme accent with its ACTIVE tag
 * kept, and the four per-wallet actions (Copy / Rename /
 * Remove / Show phrase) behind the row's ⋮ overflow instead
 * of four chunky buttons. Rows paint instantly from the
 * per-address balance caches and revalidate in the
 * background: the board leg refreshes the price ladder's
 * inputs, and the active wallet's balance re-fetches under
 * §24's per-address guards (the bridge reads the loaded
 * wallet only, so other rows keep their last-known figures
 * until they are next active). Create stays the one filled
 * primary button, Restore the secondary under it.
 *
 * v0.5.6 (§27), on the owner's orders of 30 Nov (02:54–03:07
 * WIB): SIXTEEN LANGUAGES — Settings → Language switches
 * every user-visible string in the app between English
 * (default), Bahasa Indonesia, Bahasa Melayu, Simplified
 * Chinese, Spanish, Portuguese, Hindi, Vietnamese, Thai,
 * Russian, Japanese, Korean, Turkish, Arabic, French and
 * German, instantly and without restart, from the tables in
 * Strings.kt (English is the fallback for any missing key;
 * the tagline stays English everywhere; Arabic is
 * translated text over the same LTR layout — no RTL
 * mirroring in this build). The tagline "Built for the
 * Quantum Age" moves from the footer to directly above the
 * Home balance; the footer's Epoch line is gone (the footer
 * holds only the version line); and the Home delta pill —
 * the "includes +X ORN arrived this hour" banner in all its
 * states — is deleted entirely. The outgoing-send pending
 * banner is a different element and stays.
 *
 * v0.5.8 (§29), on the owner's orders of 30 Nov (04:09–04:11
 * WIB): TEN THEMES — "Tema tambahin warnanya": five new
 * complete palettes join the registry (Zamrud, Sakura,
 * Sunset, Marun, Monokrom), same roles, same completeness
 * contract. AND THE PICKER SPEAKS THE CHOSEN LANGUAGE —
 * "pake kata sesuai ama bahasa yg dipilih… Gelap, kalo pake
 * inggris jadi Dark": a theme's painted name is now the
 * active language's translation of its Strings key
 * (AppTheme.nameKey), in the picker rows, the "Use …"
 * buttons, the set-toast and the Settings theme row alike;
 * the persisted theme id is unchanged, so existing choices
 * keep working.
 */
class MainActivity : Activity() {

    companion object {
        // §24: the palette used to live here as constants; it is
        // theme state now (see appTheme below) — Themes.kt holds
        // the ten palettes, this class only reads the active one.
        private const val REQ_CAMERA = 41
        private const val REQ_SCAN = 42
        private const val REQ_FILE = 43
        /** The profile picture/banner pick (§35). */
        private const val REQ_PROFILE_IMAGE = 44

        /** Hard UI deadline for one read-only fetch attempt (balance,
         * pending, board). Upstream allows 5 s per request but
         * retries dropped connections, so one attempt can
         * legitimately take a while on a mobile carrier; the UI must
         * fail visibly long before that (§17 addendum, v0.3.1). The
         * native call itself is not interrupted — it finishes in the
         * background and its result simply arrives too late to be
         * used. Since §19 the bridge resumes from its remembered
         * chain head, so a healthy attempt takes seconds; screens
         * retry a failed attempt quietly (see refreshHome) before
         * ever showing a "can't reach" state. */
        private const val FETCH_TIMEOUT_SECONDS = 20L

        /** §22 speed pass: the balance/pending fetch budget. The
         * validators are asked in parallel by the bridge and the
         * answer is quorum-reconciled; a healthy attempt lands in
         * seconds, so the visible refresh caps at half the old
         * 20 s budget and the quiet-retry ladder (2 s, 4 s) covers
         * the rest. The board's HTTP reads keep the 20 s budget —
         * only the price waits on them now, never the balance. */
        private const val BALANCE_TIMEOUT_SECONDS = 10L

        /** §22 speed pass: the Activity fetch budget — halved
         * like the balance's, and the fetch itself is incremental
         * (only epochs newer than the cache), so a healthy
         * refresh is one short page, not the whole history. */
        private const val HISTORY_TIMEOUT_SECONDS = 10L

        /** How often SOL's multi-currency prices (§22) may be
         * re-requested from CoinGecko: the refresh TRIGGERS are the
         * board price's own (every Home refresh / board load), but
         * the request itself is cached for this long — the board
         * price is cache-first too (§19), and CoinGecko's free
         * tier rate-limits. */
        private const val SOL_RATES_TTL_MS = 300_000L

        /** The bridge's amount bound (a u64 of billionths). */
        private val U64_MAX = BigInteger("18446744073709551615")
    }

    private val io = Executors.newSingleThreadExecutor()

    /** Read-only validator fetches run on this pool instead, bounded
     * by [backgroundBounded]: a fetch stuck on a slow network must not
     * starve every other bridge call queued on [io] (v0.3.0's
     * app-wide "Working…" stalls). */
    private val fetchIo = Executors.newCachedThreadPool()
    private var screen: Screen = Screen.FIRST_RUN

    /** The new wallet's phrase, held only during the create flow. */
    private var pendingPhrase: String? = null
    private var confirmIndices: List<Int> = emptyList()
    private var walletAddress: String? = null

    // Home view refs (rebuilt per showHome; updated by background refresh).
    private var homeStatusDot: TextView? = null
    private var homeStatusText: TextView? = null
    private var homeBalance: TextView? = null
    private var homeUsd: TextView? = null
    private var homeUpdated: TextView? = null
    private var homePendingSlot: LinearLayout? = null
    /** The Home rigs card's slot (§45, v0.9.10): it stands where
     * the §22 swap card stood — the owner's order removed that
     * card and put Your rigs in its place. Painted by
     * paintHomeRigs from the last rigs reply, refreshed by the
     * card's own 10 s poll while Home shows. */
    private var homeRigsSlot: LinearLayout? = null

    /** Your rigs state (§45): the board's last rigs reply for
     * the wallet on screen (null until the first fetch lands),
     * whether the last fetch FAILED (the card's error state —
     * distinct from "no reply yet", its loading state), and
     * whether the card stands expanded. The expansion is the
     * owner's to toggle and survives repaints; the reply is
     * dropped on a wallet switch, like every wallet-scoped
     * board state. */
    private var rigsReply: JSONObject? = null
    private var rigsFailed = false
    private var rigsExpanded = false

    /** The rigs card's 10 s live poll (§45): while Home is on
     * screen it re-reads GET /rigs through the board session
     * and repaints the card; it stops itself the moment another
     * screen shows, exactly like the price poll (§23). */
    private var rigsPollRunning = false
    private val rigsPoll = object : Runnable {
        override fun run() {
            if (screen != Screen.HOME) {
                rigsPollRunning = false
                return
            }
            fetchRigs()
            swapHandler.postDelayed(this, 10_000)
        }
    }

    /** The Home Market section's slot (§23): built once per
     * showHome; its three lines are TEXT views the price poll
     * and the board fetches repaint in place — the card itself
     * is never rebuilt by a repaint, so a poll can never make
     * Home flicker or jump. */
    private var homeMarketSlot: LinearLayout? = null
    private var homeMarketPrice: TextView? = null
    private var homeMarketTrade: TextView? = null
    private var homeMarketOffers: TextView? = null

    /** The "last trade" line under Home's fiat estimate (§23):
     * the last completed swap's price, kept visible small while
     * the headline follows the live best ask. */
    private var homeLastTrade: TextView? = null

    /** The Market screen's own price lines (§23), repainted in
     * place by the same price poll while Market is open. */
    private var marketPrice: TextView? = null
    private var marketTrade: TextView? = null
    private var marketOffers: TextView? = null

    /** The headline per-ORN price currently on screen, in USD
     * (the ladder's comparison currency): the price poll
     * repaints only when Currencies.priceChanged says the new
     * headline differs from this. */
    private var headlineUsd: Double? = null

    /** The ~30 s live-price poll (§23): while Home or Market is
     * on screen it re-reads the board's public replies and
     * repaints the price/fiat texts if — and only if — the
     * headline price moved. It stops itself the moment another
     * screen shows (Swap keeps its own 15 s poll, §18). */
    private var pricePollRunning = false
    private val pricePoll = object : Runnable {
        override fun run() {
            if (screen != Screen.HOME && screen != Screen.MARKET) {
                pricePollRunning = false
                return
            }
            pollBoardPrices()
            swapHandler.postDelayed(this, 30_000)
        }
    }

    // Address book state (§20, restored §34): whether the book
    // is open as the Send flow's recipient picker (its Back
    // routing and tap behaviour follow it), and which entry the
    // edit screen is editing (-1 = adding a new one).
    private var bookPicker = false
    private var bookEditIndex = -1
    /** The book's search text, shared by the book and the
     * picker (one screen, two lives). Kept across the edit
     * round trip so a filtered list survives an edit. */
    private var bookQuery = ""

    // Price chart state (§34): the Market screen's chart views
    // and the completed-swap points the price poll's history
    // parses into (ChartMath's form), repainted in place like
    // the price lines above.
    private var marketChart: ImageView? = null
    private var marketChartLatest: TextView? = null
    private var marketChartChange: TextView? = null
    private var chartPoints: List<ChartMath.Point> = emptyList()

    // Explorer state (§34): the detail screen's target — the
    // explorer path being shown ("address/<…>" or
    // "checkpoints/<n>"), rebuilt by goToScreen on Back.
    private var explorerTarget: String? = null

    // Orien Network state (§35): the signed-in account as the
    // bridge last returned it, the member profile being viewed,
    // the pending wallet-link quote (the ONLY path to the link
    // confirm — the quote the user approved), and the referral
    // screen's tab + typed code, kept across its repaints.
    private var networkMe: JSONObject? = null
    private var networkAccountId = -1L
    private var profileTargetId = -1L
    private var linkQuote: JSONObject? = null
    private var linkTargetAddress: String? = null
    private var referralInviteTab = true
    private var referralCodeText = ""
    /** Where the Network sign-in returns to when it succeeds. */
    private var signInReturnScreen = Screen.NETWORK_ACCOUNT
    /** The screen Referrals was opened from (§41): true when
     * the Home menu pill (§40) opened it, false for the Orien
     * Network account screen's button — Back on Referrals
     * returns to the opener (NavGraph.parent's referralsFromHome).
     * Set at those two doors only: the screen's own repaints
     * (retry, tab switch, a code applied) and the sign-in
     * return re-show it without touching this, so the origin
     * survives the sign-in detour. Reset by Back itself, like
     * bookPicker. */
    private var referralsFromHome = false
    /** True while a picked banner (not picture) is in flight. */
    private var pendingProfileImageBanner = false
    /** Profile pictures already decoded this session, by name. */
    private val networkImageCache = mutableMapOf<String, android.graphics.Bitmap>()
    /** Member profiles fetched for the address book, by id; a
     * null value marks a profile that isn't available. */
    private val memberInfoCache = mutableMapOf<Long, JSONObject?>()
    /** Book address -> the profile it belongs to (the board
     * lookup), so a saved address groups under its member. */
    private val bookLookup = mutableMapOf<String, JSONObject>()
    /** The blocked people as the account screen last fetched
     * them: ids for member cards, names for the Contacts/Send
     * hiding rule (the desktop's). */
    private var networkBlockedIds: Set<Long> = emptySet()
    private var networkBlockedNames: List<String> = emptyList()

    // QR screen state (§23): which mode the screen shows, and
    // the address its scan mode last validated.
    private var qrScanMode = false
    private var qrScannedAddress: String? = null
    private var qrImage: ImageView? = null
    private var qrNote: TextView? = null

    /** A recipient address the QR scan hands to the Send screen
     * (§23): set before opening Send, consumed by its build. */
    private var sendPrefill: String? = null

    // Built-in Solana account state (§30, v0.6.0; unified in
    // §39, v0.9.4): the ACTIVE wallet's derived Solana address
    // (null = not read yet this session — the Solana screen and
    // the Home row read the bridge status on build), and the
    // send flow's fields and reviewed quote. All of it is
    // per-wallet state: resetWalletScopedState clears it on a
    // switch.
    private var solanaAddress: String? = null
    private var homeSolBalance: TextView? = null
    private var homeSolFiat: TextView? = null
    private var homeSolSub: TextView? = null
    private var solBalSolLine: TextView? = null
    private var solBalUsdcLine: TextView? = null
    private var solBalFiatLine: TextView? = null
    private var solSendAssetUsdc = false
    private var solSendToText = ""
    private var solSendAmountText = ""
    private var solSendQuote: JSONObject? = null
    private var solSendResultSig: String? = null

    // App PIN state (§30, v0.6.0; restored v0.6.3, §33): the
    // gate is UI-only — these fields track whether the pad is
    // up and whether the app has been backgrounded since it was
    // last unlocked. The PIN record itself lives in the prefs
    // (PinLock); the PIN is never held in a field.
    private var appLocked = false
    private var backgroundedSinceStop = false
    /** Set before launching an in-flow system UI (the QR scanner,
     * the browser's file chooser / camera capture, a share sheet):
     * returning from those is not "coming back to the app", so
     * the PIN pad does not fire for them. Consumed by onStop. */
    private var expectingInternalReturn = false
    /** The Settings → PIN flow's stage and the candidate PIN
     * between its enter and confirm steps. */
    private var pinFlowStage = 0
    private var pinCandidate: String? = null

    /** The signature of what renderHistory last painted (§23):
     * a refresh that returns identical entries ends quietly —
     * the list is not rebuilt, so it cannot flicker or jump. */
    private var historyRenderedSig: String? = null

    /** The signatures of what paintHomeRigs and paintPending
     * last painted (§25): a refresh whose rigs or pending data
     * is unchanged ends quietly — neither slot is torn down and
     * rebuilt, so a poll or refresh tick costs no layout pass
     * over sections that did not move. Reset on every showHome
     * build, whose slots are fresh views. */
    private var homeRigsSig: String? = null
    private var homePendingSig: String? = null
    private var homeAssetBalance: TextView? = null
    private var homeAssetUsd: TextView? = null
    private var lastPending: JSONObject? = null

    /** The units figure Home currently headlines (for the USD
     * estimate), and the last known ORN/USD price — from the last
     * completed board swap, the tracker convention (§19). Both are
     * display-only; sends never read them. */
    private var homeUnits: String? = null
    private var lastOrnUsd: Double? = null

    // Fiat display state (§22): the owner's chosen display
    // currency (an APP setting in the plain prefs — never keyed
    // per wallet, so it survives wallet switches), SOL's price in
    // every supported currency (one CoinGecko request, cached in
    // prefs next to the board price), and the last completed
    // swap's two amounts — the swap every currency's ORN price is
    // derived from, exactly as the USD price always has been.
    private var displayCurrencyCode: String? = null
    private var solRates: Map<String, Double> = emptyMap()
    private var solRatesLoaded = false
    private var solRatesAt = 0L
    private var solRatesAttemptAt = 0L
    private var lastSwapLamports: String? = null
    private var lastSwapOrn: String? = null

    // Theme state (§24): the active palette — an APP setting in
    // the plain prefs like the currency (Themes.PREF_KEY), never
    // keyed per wallet. Loaded in onCreate and re-read at every
    // screen build (show / showFixed / showBrowser), so a picker
    // change applies to the very next screen with no restart.
    // EVERY colour the UI paints reads through these getters —
    // the palettes themselves live in Themes.kt; no screen in
    // this file names a palette literal any more (the QR card's
    // white is the one exception: a QR code is black-on-white
    // in every theme, by design).
    private var appTheme: AppTheme = Themes.DEFAULT
    private val ACCENT get() = appTheme.accent
    private val ACCENT_INK get() = appTheme.accentInk
    private val PRIMARY get() = appTheme.primary
    private val SECONDARY get() = appTheme.secondary
    private val MUTED get() = appTheme.muted
    private val CARD get() = appTheme.card
    private val CARD_STROKE get() = appTheme.cardStroke
    private val INSET get() = appTheme.inset
    private val DANGER get() = appTheme.danger
    private val DANGER_INK get() = appTheme.dangerInk
    private val DANGER_TEXT get() = appTheme.dangerText
    private val AMBER get() = appTheme.amber

    private fun loadTheme() {
        appTheme = Themes.byId(prefs().getString(Themes.PREF_KEY, null))
    }

    // The UI language (§27): an APP setting in the plain prefs
    // like the theme (Strings.PREF_KEY), never keyed per wallet.
    // Loaded exactly where the theme is loaded — onCreate and
    // every screen build (show / showFixed / showBrowser) — so a
    // picker change applies to the very next screen with no
    // restart. EVERY user-visible string the UI paints goes
    // through tr/trf into Strings' active table; numbers,
    // amounts, addresses and tickers are data and never pass
    // through here.
    private var appLanguage: Lang = Strings.DEFAULT

    private fun loadLanguage() {
        appLanguage = Strings.byId(prefs().getString(Strings.PREF_KEY, null))
        Strings.current = appLanguage
    }

    private fun tr(key: String): String = Strings.t(key)

    private fun trf(key: String, vararg args: Any?): String = Strings.tf(key, *args)

    /** The locale for human-facing dates (history rows, swap
     * lock deadlines): follows the UI language. Amount and
     * clock-time formatting deliberately stays Locale.US. */
    private fun uiLocale(): java.util.Locale =
        java.util.Locale.forLanguageTag(appLanguage.localeTag)

    /** While Home is showing it re-refreshes itself on this loop
     * (§19): Wiie's v0.4.0 data went stale for hours because a
     * refresh only ever happened on screen build, pull, or button. */
    private var homeAutoRunning = false
    private val homeAutoRefresh = object : Runnable {
        override fun run() {
            if (screen != Screen.HOME) {
                homeAutoRunning = false
                return
            }
            refreshHome()
            swapHandler.postDelayed(this, 20_000)
        }
    }

    /** Pull-to-refresh state (Home): the spinner shown while a
     * pull-triggered refresh runs. The in-flight guard lives in
     * [homeRefreshStartedAt] now (§24). */
    private var homePullBar: ProgressBar? = null

    /** Home refresh in-flight state (§24): address → start time
     * of its fetch chain, PER WALLET — v0.5.2 had one global
     * flag, and a single lost settle wedged every later refresh
     * for every wallet behind it. RefreshGate decides when a
     * fetch may start (an entry older than its stale bound is
     * orphaned and stops blocking). */
    private val homeRefreshStartedAt = mutableMapOf<String, Long>()

    /** Whether the last settled Home fetch for the active
     * wallet failed — one input to the honest status line
     * (§24). Reset on every wallet switch. */
    private var homeFetchFailed = false

    // Send flow state.
    private var sendToField: EditText? = null
    private var sendAmountField: EditText? = null
    private var sendFeeLine: TextView? = null
    private var sendQuote: JSONObject? = null

    /** The "Available to spend" line on the send screen, and the
     * freshest spendable figure known (cache or this screen's
     * refresh) for the instant, local MAX. */
    private var sendBalanceLine: TextView? = null
    private var sendSpendable: BigInteger? = null

    // History state.
    private data class HEntry(
        val kind: String, val incoming: Boolean, val amountUnits: String,
        val epoch: Long, val time: Long?, val counterparty: String?, val payment: String?
    )
    private var historyAll: List<HEntry> = emptyList()
    private var historyFilter = "all"
    private var historyQuery = ""
    private var historySlot: LinearLayout? = null
    private var historySubtitle: TextView? = null
    private var historyPullBar: ProgressBar? = null
    private var historyRefreshing = false
    private var historyChips: MutableMap<String, Button> = mutableMapOf()

    /** True once any history fetch (or a cache from an earlier
     * session) has produced data this process can stand behind —
     * until then an empty list means "still loading", not "nothing
     * here" (§19: v0.4.0's Sent tab read as empty while its first,
     * slow fetch was still running). */
    private var historyLoaded = false

    /** Activity re-refreshes itself while open, like Home. */
    private var historyAutoRunning = false
    private val historyAutoRefresh = object : Runnable {
        override fun run() {
            if (screen != Screen.HISTORY) {
                historyAutoRunning = false
                return
            }
            refreshHistory(showError = false)
            swapHandler.postDelayed(this, 20_000)
        }
    }

    private var deleteFromMigration = false

    // Multi-wallet state (§21): the registry (entries + active id,
    // persisted as wallet-registry.json in filesDir), the create/
    // restore flow's life (first run vs. adding), and the wallet a
    // rename/remove screen is aimed at.
    private var walletEntries: List<WalletEntry> = emptyList()
    private var activeWalletId: String? = null
    private var addingWallet = false
    private var walletTargetId: String? = null
    private var deleteTargetId: String? = null

    // Wallets screen view refs (§26): the total line's two
    // halves and each row's balance line, keyed by wallet id —
    // repainted in place by paintWalletMoney when a cache or
    // the price moves, so a refresh never rebuilds the list.
    // Rebuilt with every showWallets; the map is reset there.
    private var walletsTotalOrn: TextView? = null
    private var walletsTotalFiat: TextView? = null
    private var walletRowLines: MutableMap<String, TextView> = mutableMapOf()

    // The rows' Solana blocks (§31): each row's Solana
    // container and its two lines (address, balance/status),
    // keyed by wallet id like walletRowLines — repainted in
    // place by paintWalletSolana when the status sweep or a
    // balance lands. Reset with every showWallets.
    private var walletRowSolBoxes: MutableMap<String, LinearLayout> = mutableMapOf()
    private var walletRowSolAddrLines: MutableMap<String, TextView> = mutableMapOf()
    private var walletRowSolBalLines: MutableMap<String, TextView> = mutableMapOf()

    // Browser tab state (§21): one WebView for the app's lifetime,
    // so its page and history survive screen rebuilds.
    private var browserView: WebView? = null
    private var browserHost: TextView? = null
    private var browserBackBtn: Button? = null
    private var browserForwardBtn: Button? = null

    // Browser chrome state (§24): popup windows the page opened
    // (a stack — Back closes the top one first), the frame the
    // main view and its popups share on the Browser screen, and
    // a pending file-chooser request (the page's callback plus
    // the MediaStore URI a camera capture is writing into).
    private val browserPopups = mutableListOf<WebView>()
    private var browserWebSlot: FrameLayout? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingCapture: Uri? = null

    // Send-outcome poll state (§18.6): while a send is in flight the
    // Sending screen also polls the payment's own state, and the
    // first path to prove an outcome routes it.
    private var lastKnownSeq: Long? = null
    private var sendResolved = false
    private var sendGeneration = 0
    private var sendingSeq: Long? = null
    private var sendingBefore: BigInteger? = null
    private var sendingStartedAt = 0L

    // Swap state (§18).
    private val swapIo = Executors.newSingleThreadExecutor()
    private val swapHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var swapPolling = false
    private var swapDetailId: String? = null
    private var swapViews: JSONArray? = null
    private var boardOffers: JSONArray? = null
    private var boardSolUsd: Double? = null
    private var boardHistory: JSONArray? = null
    private var boardMine: JSONArray? = null
    private var boardLinks: JSONArray? = null
    private var boardSignedIn = false
    private var boardName: String? = null
    private var boardNote: String? = null
    private var takeOfferJson: JSONObject? = null
    /** The sell form's input mode (§22): false = native SOL
     * amounts, true = USD amounts converted at the board rate. */
    private var sellUsdMode: Boolean = false
    /** The buy form's input mode (§40, v0.9.5): the same
     * SOL/USD switch as the sell form's, kept separate so
     * each form remembers its own mode. */
    private var buyUsdMode: Boolean = false
    /** Which wallet's phrase the VIEW_PHRASE screen shows (§22):
     * remembered so Back-navigation re-entry rebuilds the same
     * wallet's screen. */
    private var phraseEntryId: String? = null
    private var swapDetailPaintedKey: String? = null
    private var swapReplyField: EditText? = null
    private var signInCode: String? = null
    private var signInStep = 0
    private var signInEmail: String? = null
    // Swap screen slots, refilled by paintSwap() without a rebuild.
    private var swapStatusLine: TextView? = null
    private var swapMySlot: LinearLayout? = null
    private var swapBoardSlot: LinearLayout? = null
    private var exchangesSlot: LinearLayout? = null

    // ------------------------------------------------------------ wallets (§21)

    /** The active wallet's directory — the dir every bridge call
     * is handed. Each wallet lives in filesDir/wallets/<id>/, and
     * everything the bridge keeps per wallet is scoped to the dir
     * it is handed (the wallet file, the followed-chain head in
     * client-head, sol-swaps.json, board.json), so switching
     * wallets is handing the bridge another directory and loading
     * from it; the on-disk head file is per-wallet by the same
     * scoping. (The bridge's in-memory followed head is chain
     * state — checkpoint-verified public data, identical for
     * every account — so it is shared, correctly.) With no wallet
     * yet this falls back to the files root, the pre-v0.5.0
     * layout; the first-run flows pass their target dir
     * explicitly and never rely on the fallback. */
    private fun dir(): String =
        activeWalletId?.let { walletDirPath(it) } ?: filesDir.absolutePath

    private fun walletsRoot(): File = File(filesDir, "wallets")
    private fun walletDirPath(id: String): String = File(walletsRoot(), id).absolutePath
    private fun registryFile(): File = File(filesDir, "wallet-registry.json")

    private fun loadRegistry() {
        walletEntries = emptyList()
        activeWalletId = null
        try {
            val file = registryFile()
            if (!file.isFile) return
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("wallets") ?: JSONArray()
            val list = mutableListOf<WalletEntry>()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val id = e.optString("id")
                val address = e.optString("address")
                if (id.isEmpty() || address.isEmpty()) continue
                list.add(
                    WalletEntry(
                        id,
                        e.optString("label").ifEmpty { Wallets.defaultLabel(id) },
                        address
                    )
                )
            }
            walletEntries = list
            val active = root.optString("active")
            activeWalletId = list.firstOrNull { it.id == active }?.id ?: list.firstOrNull()?.id
        } catch (_: Exception) {
            walletEntries = emptyList()
            activeWalletId = null
        }
    }

    private fun saveRegistry() {
        try {
            val arr = JSONArray()
            for (e in walletEntries) {
                arr.put(JSONObject().put("id", e.id).put("label", e.label).put("address", e.address))
            }
            val root = JSONObject().put("wallets", arr).put("active", activeWalletId ?: "")
            registryFile().writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    /** One-time layout migration (§21): v0.4.2 and earlier kept
     * the single wallet directly in filesDir. When no registry
     * exists yet but that wallet file does, it becomes wallet #1
     * in its own directory — the wallet file, the followed-chain
     * head, the swap store, the board session and the recent
     * recipients move with it, contents untouched. A sealed
     * v0.2.0 wallet moves too; the one-time password migration
     * then runs on it in its new home exactly as before. */
    private fun ensureRegistry() {
        if (registryFile().isFile) {
            loadRegistry()
            return
        }
        val legacy = File(filesDir, "wallet")
        if (!legacy.isFile) return // genuinely first run
        val id = "w1"
        val target = File(walletsRoot(), id)
        target.mkdirs()
        for (name in listOf("wallet", "client-head", "sol-swaps.json", "board.json", "recent-recipients.json")) {
            moveFile(File(filesDir, name), File(target, name))
        }
        val address = try {
            parse(OrienBridge.nativePeekAddress(target.absolutePath))
                .takeIf { it.optBoolean("ok") }?.optString("address")
        } catch (_: Throwable) {
            null
        } ?: ""
        walletEntries = listOf(WalletEntry(id, Wallets.defaultLabel(id), address))
        activeWalletId = id
        saveRegistry()
    }

    private fun moveFile(from: File, to: File) {
        if (!from.isFile) return
        if (from.renameTo(to)) return
        try {
            from.copyTo(to, overwrite = true)
            from.delete()
        } catch (_: Exception) {
        }
    }

    /** Smoothness-cache keys for data that belongs to ONE wallet
     * (its balance, pending state, history) are namespaced by its
     * address (§21), so one wallet never paints another's cached
     * figures. Wallet-independent entries (the ORN/USD price, the
     * board's public offers and history) keep their plain keys. */
    private fun wkey(name: String): String =
        "$name@${walletAddress ?: activeWalletId ?: "none"}"

    /** Drop one wallet's smoothness-cache entries — its balance,
     * pending state and history are public data, but they are the
     * removed wallet's, so they go with it (SECURITY-REVIEW-3
     * F1's rule, per wallet now). */
    private fun clearWalletCache(address: String) {
        val edit = prefs().edit()
        for (name in listOf("balance", "balanceAt", "pending", "history")) {
            edit.remove("$name@$address")
        }
        edit.apply()
    }

    /** In-memory state that belongs to one wallet and must never
     * leak into another wallet's screens after a switch (§21).
     * The on-disk caches need no clearing — they are keyed by
     * wallet address (see wkey). */
    private fun resetWalletScopedState() {
        lastPending = null
        lastKnownSeq = null
        // §24: the honest-status failure flag belongs to the
        // wallet it was earned on — a switch starts clean. (The
        // per-address in-flight map is NOT cleared: other
        // wallets' fetches are theirs, and this wallet's own
        // entry self-heals via RefreshGate's stale bound.)
        homeFetchFailed = false
        sendSpendable = null
        sendQuote = null
        historyAll = emptyList()
        historyLoaded = false
        swapViews = null
        boardMine = null
        boardLinks = null
        boardSignedIn = false
        boardName = null
        boardNote = null
        // §45: the rigs reply belongs to the signed-in account
        // of the wallet it was read under — a switch starts the
        // card from its loading state again.
        rigsReply = null
        rigsFailed = false
        swapDetailId = null
        takeOfferJson = null
        swapDetailPaintedKey = null
        // §30/§39: the Solana account belongs to the wallet
        // too — the next wallet reads its own derived status on
        // demand.
        solanaAddress = null
        solSendQuote = null
        solSendResultSig = null
    }

    /** Register a just-created/restored wallet and make it
     * active. The bridge has already loaded it (create/restore
     * leave the wallet loaded), so activation is bookkeeping
     * plus clearing the previous wallet's in-memory state. */
    private fun registerWallet(id: String, address: String) {
        walletEntries = Wallets.add(
            walletEntries, WalletEntry(id, Wallets.defaultLabel(id), address)
        )
        activeWalletId = id
        saveRegistry()
        resetWalletScopedState()
    }

    /** Create a wallet (first run or adding one): a fresh
     * directory under wallets/, the bridge creates the wallet
     * inside it, and the wallet is registered + active the moment
     * it exists — the phrase screens that follow are about the
     * paper copy, not about whether the wallet counts, so leaving
     * them early can never orphan it. */
    private fun beginCreateWallet(btn: Button) {
        val id = Wallets.nextId(walletEntries.map { it.id })
        val dirPath = walletDirPath(id)
        File(dirPath).mkdirs()
        busyButton(btn, { parse(OrienBridge.nativeCreateWallet(dirPath)) }) { result ->
            if (result.optBoolean("ok")) {
                registerWallet(id, result.optString("address"))
                pendingPhrase = result.optString("phrase")
                walletAddress = result.optString("address")
                showPhrase()
            } else {
                File(dirPath).deleteRecursively()
                toast(result.optString("error", tr("creation_failed")))
            }
        }
    }

    /** Restore a wallet (first run or adding one) into a fresh
     * directory. If the phrase's address is already registered,
     * the duplicate file is deleted unused and the existing
     * wallet is activated instead — §21's one-file-per-account
     * rule: two wallet files for one account would track separate
     * payment counters, and a stale copy could re-use a one-time
     * key (§4). The duplicate never signed anything. */
    private fun beginRestoreWallet(phrase: String, field: EditText, error: TextView, btn: Button) {
        val id = Wallets.nextId(walletEntries.map { it.id })
        val dirPath = walletDirPath(id)
        File(dirPath).mkdirs()
        busyButton(btn, { parse(OrienBridge.nativeRestoreWallet(dirPath, phrase)) }) { result ->
            if (!result.optBoolean("ok")) {
                File(dirPath).deleteRecursively()
                error.text = result.optString("error", tr("restore_failed"))
                return@busyButton
            }
            field.text.clear()
            val address = result.optString("address")
            val existing = Wallets.byAddress(walletEntries, address)
            if (existing != null) {
                try { OrienBridge.nativeDeleteWallet(dirPath) } catch (_: Throwable) {}
                File(dirPath).deleteRecursively()
                toast(tr("already_in_list"))
                switchWallet(existing.id)
            } else {
                registerWallet(id, address)
                walletAddress = address
                showHome()
            }
        }
    }

    /** Make another wallet the active one: the bridge loads it
     * from its directory (replacing the loaded wallet), and only
     * then does the destination open — so no fetch can ever read
     * the previous wallet under the new wallet's name. The
     * destination still paints instantly, from this wallet's own
     * address-keyed cache. The load is a local file read (no
     * lock, no Argon2), so the beat is short. In-flight swaps
     * resume in the background. [after] is the destination —
     * Home by default; the Wallets rows' Solana block passes
     * the Solana screen (§31). */
    private fun switchWallet(id: String, after: () -> Unit = { showHome() }) {
        val entry = walletEntries.firstOrNull { it.id == id } ?: return
        activeWalletId = id
        saveRegistry()
        walletAddress = entry.address
        resetWalletScopedState()
        val dirPath = dir()
        // §23 smoothness: the destination paints AT ONCE from
        // the new wallet's own per-address cache (the cached
        // renders read prefs only) instead of waiting for the
        // bridge load. The load still runs in the background;
        // until it lands, a fetch can only read the PREVIOUS
        // wallet from the bridge — and every balance reply
        // carries its address, so the refresh paths drop any
        // reply that is not this wallet's (see
        // attemptHomeRefresh) and the quiet-retry ladder covers
        // the wait. Wrong-wallet data can never be painted or
        // cached under the new wallet.
        after()
        background({ parse(OrienBridge.nativeLoadWallet(dirPath)) }) {
            swapIo.execute {
                try { OrienBridge.nativeSwapStep(dirPath) } catch (_: Throwable) {}
            }
        }
    }

    /** Remove a wallet for good (the Wallets list, Settings, and
     * Migration's start-fresh all confirm into here): its
     * directory and its cached public data go; if it was active,
     * the next wallet takes over — or onboarding, when it was the
     * last. Removing a wallet that is NOT active never calls
     * nativeDeleteWallet: that call drops the loaded wallet
     * whichever directory it is handed, and the active wallet is
     * not ours to unload here. */
    private fun doRemoveWallet(id: String) {
        val entry = walletEntries.firstOrNull { it.id == id } ?: return
        val wasActive = id == activeWalletId
        val nextActive = Wallets.activeAfterRemoval(walletEntries, id, activeWalletId)
        if (wasActive) {
            try { OrienBridge.nativeDeleteWallet(walletDirPath(id)) } catch (_: Throwable) {}
        }
        File(walletDirPath(id)).deleteRecursively()
        clearWalletCache(entry.address)
        walletEntries = Wallets.remove(walletEntries, id)
        activeWalletId = nextActive
        saveRegistry()
        resetWalletScopedState()
        when {
            walletEntries.isEmpty() -> {
                walletAddress = null
                showFirstRun()
            }
            wasActive -> {
                val next = walletEntries.first { it.id == nextActive }
                walletAddress = next.address
                val dirPath = dir()
                background({ parse(OrienBridge.nativeLoadWallet(dirPath)) }) {
                    swapIo.execute {
                        try { OrienBridge.nativeSwapStep(dirPath) } catch (_: Throwable) {}
                    }
                    showHome()
                }
            }
            else -> showWallets()
        }
    }

    private fun prefs(): SharedPreferences = getSharedPreferences("cache", Context.MODE_PRIVATE)
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // §24: the theme loads before any screen builds — every
        // colour below reads it.
        loadTheme()
        // §27: the language loads beside it — every string
        // below reads it.
        loadLanguage()
        // §21: build the wallet registry first — on a pre-v0.5.0
        // install this moves the single wallet into wallets/w1/
        // (see ensureRegistry); the sealed check below then runs
        // on wallet #1 in its new home, as before.
        ensureRegistry()
        // §32 (v0.6.2) wiped the removed address book's file at
        // every start; §34 (v0.7.0) restores the book, so the
        // wipe is GONE — address-book.json is the live book's
        // store again. (What §32 deleted stays deleted: an
        // upgrading phone starts the restored book empty.)
        // §33 (v0.6.3): the PIN gate RETURNS (the owner reversed
        // the §32 removal) and comes before ANY wallet content.
        // With a PIN set and at least one wallet on the phone,
        // the pad is the first thing shown; the startup routing
        // (which loads the wallet and resumes swaps) runs only
        // after the unlock, from showLock's success path.
        if (pinIsSet() && activeWalletId != null) {
            appLocked = true
            showLock()
            return
        }
        routeStartup()
    }

    /** Where a cold start lands — also where a PIN unlock lands
     * (§30/§33): the gates in order, exactly as onCreate routed
     * them before the PIN existed. */
    private fun routeStartup() {
        when {
            activeWalletId == null -> showFirstRun()
            !File(dir(), "wallet").isFile -> showWallets()
            isSealed() -> showMigration()
            else -> {
                // Instant Home from cache + peek; the wallet loads and
                // the validators refresh in the background.
                val peek = try { parse(OrienBridge.nativePeekAddress(dir())) } catch (_: Throwable) { null }
                if (peek != null && peek.optBoolean("ok")) {
                    walletAddress = peek.optString("address")
                    // Repair a registry entry whose address the
                    // layout migration could not read at move time.
                    val entry = walletEntries.firstOrNull { it.id == activeWalletId }
                    if (entry != null && entry.address != walletAddress) {
                        walletEntries = walletEntries.map {
                            if (it.id == activeWalletId) it.copy(address = walletAddress!!) else it
                        }
                        saveRegistry()
                    }
                }
                showHome()
                // Resume any in-flight swaps in the background (§18):
                // a swap left mid-flight by a closed app picks itself
                // up here; while the Swap tab is open it also polls.
                swapIo.execute {
                    try {
                        if (!isLoaded()) parse(OrienBridge.nativeLoadWallet(dir()))
                        OrienBridge.nativeSwapStep(dir())
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    // The PIN gate's lifecycle (§30, v0.6.0; restored v0.6.3,
    // §33). The owner's rule: "kalo layar mati dia harus masukin
    // pin" — whenever the app has been backgrounded (screen off,
    // app switch, another app in front), coming back means the
    // pad. onStop is where "backgrounded" becomes true; it also
    // swaps the wallet UI for the opaque pad immediately, so the
    // view the system could snapshot while we are away is the
    // pad (which is FLAG_SECURE besides), never wallet data.
    // In-flow system UI the app itself launched (scanner,
    // chooser, share sheet) sets expectingInternalReturn first
    // and does not count.
    override fun onStop() {
        super.onStop()
        if (isFinishing) return
        if (expectingInternalReturn) {
            expectingInternalReturn = false
            return
        }
        backgroundedSinceStop = true
        if (pinIsSet() && !appLocked && activeWalletId != null) {
            appLocked = true
            showLock()
        }
    }

    /** Returning to the app refreshes whatever data screen is
     * showing (§19) — a screen left open must not sit on hours-old
     * data. The refresh functions dedupe, so a resume that lands
     * while a refresh is already running costs nothing. §30/§33:
     * a resume that finds the gate armed shows the pad instead —
     * and while the pad is up, nothing refreshes. */
    override fun onResume() {
        super.onResume()
        if (appLocked) return
        if (PinLock.shouldLock(pinIsSet(), backgroundedSinceStop)) {
            appLocked = true
            showLock()
            return
        }
        backgroundedSinceStop = false
        when (screen) {
            Screen.HOME -> refreshHome()
            Screen.HISTORY -> refreshHistory(showError = false)
            Screen.SOLANA -> showSolana()
            else -> {}
        }
    }

    /** The system Back button (§19, owner order 06:10 WIB): navigate
     * BACK inside the app — sub-screens to their parent, parents to
     * Home — and leave the app only from Home (or the startup
     * gates). The routing itself is NavGraph's, pinned by the JVM
     * check; this is only its Android wiring. */
    @Deprecated("The framework's single-activity back contract; " +
        "there is no AndroidX dispatcher in this app.")
    override fun onBackPressed() {
        // §43: an app prompt is open — Back is the person's
        // "no", and the waiting ask hears it.
        if (appPromptOverlay != null) {
            appPromptOutcome?.let { outcome ->
                outcome.envelope = askRefused("The person said no.")
                outcome.latch.countDown()
                appPromptOutcome = null
            }
            closeAppPrompt()
            return
        }
        if (screen == Screen.APP_RUN && appFullscreenView != null) {
            hideAppFullscreen()
            return
        }
        // The Browser unwinds its own stack first (§21, extended
        // §24): an open popup closes before the main view's
        // history steps back; the screen graph routes only once
        // both are exhausted.
        if (screen == Screen.BROWSER && browserPopups.isNotEmpty()) {
            closeBrowserPopup(browserPopups.last())
            return
        }
        if (screen == Screen.BROWSER && browserView?.canGoBack() == true) {
            browserView?.goBack()
            return
        }
        val parent = NavGraph.parent(screen, deleteFromMigration, addingWallet,
            bookPicker, referralsFromHome)
        if (screen == Screen.ADDRESS_BOOK) bookPicker = false
        if (screen == Screen.REFERRALS) referralsFromHome = false
        if (parent == null) {
            @Suppress("DEPRECATION") super.onBackPressed()
        } else {
            goToScreen(parent)
        }
    }

    /** Rebuild the screen Back lands on, from the state its flow
     * keeps in fields (the swap's id, the take's offer, the send's
     * quote). Screens that are never a Back parent fall through
     * to Home. */
    private fun goToScreen(target: Screen) {
        when (target) {
            Screen.FIRST_RUN -> showFirstRun()
            Screen.SHOW_PHRASE -> showPhrase()
            Screen.MIGRATION -> showMigration()
            Screen.RESTORE -> showRestore()
            Screen.HOME -> showHome()
            Screen.SEND -> showSend()
            Screen.SETTINGS -> showSettings()
            Screen.VIEW_PHRASE -> {
                val entry = walletEntries.firstOrNull { it.id == phraseEntryId }
                    ?: walletEntries.firstOrNull { it.id == activeWalletId }
                if (entry != null) showViewPhrase(entry) else showWallets()
            }
            Screen.HISTORY -> showHistory()
            Screen.RECEIVE -> showReceive()
            Screen.SWAP -> showSwap()
            Screen.SWAP_DETAIL -> swapDetailId?.let { showSwapDetail(it) } ?: showSwap()
            Screen.MARKET -> showMarket()
            Screen.WALLETS -> showWallets()
            Screen.WALLET_EDIT -> showWalletEdit()
            Screen.WALLET_REMOVE -> showWalletRemove()
            Screen.BROWSER -> showBrowser()
            Screen.APPS, Screen.APP_RUN -> showApps()
            Screen.CURRENCY -> showCurrency()
            Screen.THEME -> showTheme()
            Screen.LANGUAGE -> showLanguage()
            Screen.QR -> showQr()
            Screen.SOLANA -> showSolana()
            Screen.SOLANA_RECEIVE -> showSolanaReceive()
            Screen.SOLANA_SEND -> showSolanaSend()
            Screen.SOLANA_SEND_CONFIRM ->
                if (solSendQuote != null) showSolanaSendConfirm() else showSolanaSend()
            Screen.SOLANA_SEND_RESULT -> showSolana()
            Screen.PIN -> showPin()
            Screen.LOCK -> showLock()
            Screen.ADDRESS_BOOK -> showAddressBook()
            Screen.ADDRESS_EDIT -> showAddressEdit()
            Screen.EXPLORER -> showExplorer()
            Screen.EXPLORER_DETAIL -> explorerTarget?.let { showExplorerDetail(it) } ?: showExplorer()
            Screen.NETWORK_ACCOUNT -> showNetworkAccount()
            Screen.NETWORK_SIGNIN -> showNetworkSignIn()
            Screen.NETWORK_EDIT -> showNetworkEdit()
            Screen.NETWORK_LINK_CONFIRM ->
                if (linkQuote != null) showLinkConfirm() else showNetworkAccount()
            Screen.NETWORK_PROFILE ->
                if (profileTargetId > 0) showMemberProfile(Screen.NETWORK_PROFILE) else showNetworkAccount()
            Screen.MEMBER_DETAIL ->
                if (profileTargetId > 0) showMemberProfile(Screen.MEMBER_DETAIL) else showAddressBook()
            Screen.NETWORK_BLOCKED -> showNetworkBlocked()
            Screen.NETWORK_DELETE -> showNetworkDelete()
            Screen.REFERRALS -> showReferrals()
            else -> showHome()
        }
    }

    // ------------------------------------------------------------ helpers

    private fun isSealed(): Boolean =
        try { OrienBridge.nativeIsSealed(dir()) } catch (_: Throwable) { false }

    private fun isLoaded(): Boolean =
        try { OrienBridge.nativeIsLoaded() } catch (_: Throwable) { false }

    private fun parse(json: String): JSONObject =
        try { JSONObject(json) } catch (_: Exception) {
            JSONObject().put("ok", false).put("error", tr("core_nonsense"))
        }

    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        io.execute {
            val result = work()
            runOnUiThread { done(result) }
        }
    }

    /**
     * A read-only bridge fetch with a hard UI deadline, run on the
     * fetch pool (never the shared [io] queue). `done` receives the
     * result, or null when the fetch threw or did not finish within
     * [FETCH_TIMEOUT_SECONDS] — callers turn null into an honest
     * error/stale state instead of waiting forever. The underlying
     * native call is not interrupted; it may still complete later in
     * the background, and the bridge serialises wallet access, so a
     * late fetch can only delay — never corrupt — the next one.
     */
    private fun <T> backgroundBounded(work: () -> T, done: (T?) -> Unit) {
        backgroundBounded(work, FETCH_TIMEOUT_SECONDS, done)
    }

    /** [backgroundBounded] with a caller-chosen budget (§22: the
     * balance and history fetches run on a tighter 10 s cap than
     * the board's 20 s). */
    private fun <T> backgroundBounded(work: () -> T, timeoutSeconds: Long, done: (T?) -> Unit) {
        val future = fetchIo.submit(Callable { work() })
        fetchIo.execute {
            val result = try {
                future.get(timeoutSeconds, TimeUnit.SECONDS)
            } catch (_: Exception) {
                null
            }
            runOnUiThread { done(result) }
        }
    }

    /** A JSON string field that is really there: null when the key is
     * absent, JSON-null, or empty. (org.json's optString can hand back
     * the literal text "null" for a JSON null on some devices — that
     * is how v0.3.0's Sent screen came to print `null`.) */
    private fun optText(json: JSONObject, name: String): String? =
        if (json.isNull(name)) null else json.optString(name).takeIf { it.isNotEmpty() }

    /** The quorum-agreed spendable units from a balance reply, when
     * the validators provided one. */
    private fun spendableOf(balance: JSONObject): BigInteger? =
        optText(balance, "spendableUnits")?.let {
            try { BigInteger(it) } catch (_: Exception) { null }
        }

    /** Set a TextView's text only when it actually changed
     * (§25): TextView.setText invalidates and requests layout
     * even for an identical string, so the refresh/poll paint
     * path routes through here — a line whose content did not
     * move costs no invalidation and no layout pass, and Home
     * scrolling is never disturbed by a repaint of the same
     * numbers. */
    private fun setTextIfChanged(view: TextView?, value: String) {
        if (view != null && view.text.toString() != value) view.text = value
    }

    /** Switch screens; `secure` turns on FLAG_SECURE (phrase screens). */
    private fun show(screen: Screen, secure: Boolean, build: (LinearLayout) -> Unit) {
        // §24: re-read the theme at every build — a picker change
        // is visible on the very next screen, no restart.
        loadTheme()
        // §27: the language re-reads beside it, same rule.
        loadLanguage()
        // §37 (v0.9.2) forced Home onto the EMAS palette —
        // the desktop reference's bronze/gold — whatever the
        // theme picker held. §40 (v0.9.5, owner's order
        // 2 Dec 04:31 WIB, from his phone: Settings → Theme
        // says Ocean Blue and Settings itself renders blue,
        // but Home stayed bronze) removes that override:
        // Home now reads the SAME appTheme loadTheme() just
        // loaded from the picker, like every other screen.
        // The §37/§38 Home LAYOUT is untouched — serif
        // tagline, big serif balance, wide pills, block
        // order — only the colour SOURCE changes. Emas
        // remains a picker theme like any other: choose it
        // and Home is bronze again, by the user's own hand.
        this.screen = screen
        if (secure) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        // §41 (v0.9.6, owner's order 2 Dec 2026 05:21 WIB):
        // Home's whole stack rides a little higher — its
        // column's top padding is 12dp, not 20 — so the
        // header → balance → menu → blocks → Explorer stack
        // starts higher and fits better on the owner's
        // phone (with §41's shorter Swap preview, the
        // Explorer row reaches the screen without
        // scrolling). Home only: every other screen keeps
        // the 20dp top, and no block order or content
        // changes anywhere.
        // §42 (v0.9.7, owner's order 2 Dec 2026 06:12 WIB):
        // still not high enough on his phone — he sent the
        // v0.9.6 screenshot beside the framing he wants,
        // and the target is the same stack shifted up by a
        // uniform ~20px (≈8dp at his density), sheet edge
        // unmoved. So the top padding drops again, 12→4dp:
        // in the overflow regime the whole stack — pill,
        // status, header, blocks, Explorer — starts 8dp
        // higher, and nothing else moves: no inter-block
        // spacing, order or content changes anywhere.
        if (screen == Screen.HOME) {
            column.setPadding(dp(20), dp(4), dp(20), dp(20))
        }
        build(column)
        val scroll = PullScrollView(this).apply {
            background = AppBackground(appTheme)
            applyTheme(appTheme)
            addView(column)
        }
        if (screen == Screen.HOME) {
            scroll.onRefresh = { pullRefreshHome() }
            // §23 proportional layout: Home's column stretches
            // to at least the viewport height, so the flexible
            // spacers in showHome can distribute the leftover
            // space instead of leaving the bottom half empty.
            // When the content is taller than the screen the
            // spacers collapse to zero and it scrolls as before.
            scroll.isFillViewport = true
        }
        setContentView(scroll)
    }

    /** A flexible gap (§23): a zero-height view with layout
     * weight, soaking up an equal share of Home's leftover
     * vertical space so the sections spread proportionally over
     * tall screens. Outside the filled-viewport Home it simply
     * takes no room. */
    private fun flexSpacer(parent: LinearLayout, weight: Float = 1f) {
        parent.addView(View(this), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, weight
        ))
    }

    /** A screen with its own root (History's layout is fixed:
     * header, list). */
    private fun showFixed(screen: Screen, build: (LinearLayout) -> Unit) {
        loadTheme()
        loadLanguage()
        this.screen = screen
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppBackground(appTheme)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        build(root)
        setContentView(root)
    }

    // §23: the tab-root layout (showTabbed + the bottom tab bar)
    // is GONE — the owner ordered the bottom of the screen
    // removed entirely ("Bagian paling bawah ilangin semua").
    // Home is the single hub now; the former tab roots (Home,
    // Swap, Market, Browser) are ordinary screens reached from
    // Home's entries, and Back returns toward Home as before
    // (NavGraph parents unchanged).

    private fun title(parent: LinearLayout, text: String, size: Float = 25f) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })
    }

    private fun body(
        parent: LinearLayout, text: String, color: Int = SECONDARY, size: Float = 16f,
        bold: Boolean = false, mono: Boolean = false
    ) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            if (mono) typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, 0, 0, dp(12))
        })
    }

    private fun errorLabel(parent: LinearLayout): TextView {
        val label = TextView(this).apply {
            textSize = 16f
            setTextColor(DANGER_TEXT)
            setPadding(0, dp(6), 0, dp(10))
        }
        parent.addView(label)
        return label
    }

    private fun card(parent: LinearLayout, fill: Int = CARD): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
        parent.addView(c, lp)
        return c
    }

    private fun styledButton(text: String, filled: Boolean, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 17f
            // §23 touch-target pass (owner: "Bikin semuanya
            // lebih proporsional buat di klik"): every button
            // the app builds through here is at least ~48dp in
            // both dimensions — a comfortable, consistent finger
            // target, never a cramped text sliver.
            minHeight = dp(48)
            minWidth = dp(48)
            background = GradientDrawable().apply {
                if (filled) setColor(ACCENT) else setColor(0x00000000)
                cornerRadius = dp(14).toFloat()
                if (!filled) setStroke(dp(1), ACCENT)
            }
            setTextColor(if (filled) ACCENT_INK else ACCENT)
            setOnClickListener { onClick(this) }
        }
    }

    private fun button(parent: LinearLayout, text: String, filled: Boolean = false, onClick: (Button) -> Unit): Button {
        val btn = styledButton(text, filled, onClick)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
        parent.addView(btn, lp)
        return btn
    }

    /** Two buttons side by side, PCoin grid style. */
    private fun buttonRow(parent: LinearLayout, left: Button, right: Button) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val lpLeft = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(6); bottomMargin = dp(10)
        }
        val lpRight = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(6); bottomMargin = dp(10)
        }
        row.addView(left, lpLeft)
        row.addView(right, lpRight)
        parent.addView(row)
    }

    /** Run a bridge call off the UI thread with the button disabled. */
    private fun busyButton(btn: Button, work: () -> JSONObject, done: (JSONObject) -> Unit) {
        val original = btn.text
        btn.isEnabled = false
        btn.text = tr("working")
        background(work) { result ->
            btn.isEnabled = true
            btn.text = original
            done(result)
        }
    }

    private fun textField(parent: LinearLayout, hint: String, inputType: Int): EditText {
        val field = EditText(this).apply {
            this.hint = hint
            this.inputType = inputType
            setTextColor(PRIMARY)
            setHintTextColor(MUTED)
            background = GradientDrawable().apply {
                setColor(INSET)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
        parent.addView(field, lp)
        return field
    }

    private fun passwordField(parent: LinearLayout, hint: String): EditText =
        textField(parent, hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)

    /** Format billionths as an ORN amount with up to 9 decimals. */
    private fun formatOrn(units: String): String {
        val value = BigDecimal(units).divide(BigDecimal(1_000_000_000))
        return value.stripTrailingZeros().toPlainString()
    }

    /** Parse an ORN decimal the user typed into billionths; null if invalid. */
    private fun ornToUnits(text: String): String? {
        val bd = try { BigDecimal(text.trim()) } catch (_: Exception) { return null }
        if (bd.signum() <= 0 || bd.scale() > 9) return null
        return try { bd.movePointRight(9).toBigIntegerExact().toString() } catch (_: Exception) { null }
    }

    private fun shortAddress(address: String): String =
        if (address.length > 16) "${address.take(10)}…${address.takeLast(6)}" else address

    private fun versionText(): String =
        try {
            val info = packageManager.getPackageInfo(packageName, 0)
            @Suppress("DEPRECATION")
            "v${info.versionName} (${info.versionCode})"
        } catch (_: Exception) { "" }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------ first run / create / restore

    private fun showFirstRun() {
        addingWallet = false
        show(Screen.FIRST_RUN, secure = false) { col ->
            val logo = ImageView(this).apply {
                setImageResource(R.drawable.orien_logo)
                setPadding(0, dp(12), 0, dp(8))
            }
            col.addView(logo, LinearLayout.LayoutParams(dp(84), dp(84)))
            title(col, tr("app_title"), 29f)
            body(col, tr("firstrun_intro"))
            body(col, tr("firstrun_nolock"))
            button(col, tr("create_wallet"), filled = true) { btn ->
                addingWallet = false
                beginCreateWallet(btn)
            }
            button(col, tr("restore_from_phrase")) {
                addingWallet = false
                showRestore()
            }
        }
    }

    private fun phraseGrid(parent: LinearLayout, words: List<String>) {
        val grid = GridLayout(this).apply { columnCount = 3 }
        words.forEachIndexed { index, word ->
            grid.addView(TextView(this).apply {
                text = "${index + 1}. $word"
                textSize = 18f
                setTextColor(PRIMARY)
                typeface = Typeface.MONOSPACE
                // Tighter right padding than the pre-§20 grid: at
                // the bumped 18sp the three monospace columns need
                // the room more than the gutter does.
                setPadding(dp(6), dp(6), dp(8), dp(6))
            })
        }
        parent.addView(grid)
    }

    private fun showPhrase() {
        val words = (pendingPhrase ?: "").split(" ").filter { it.isNotEmpty() }
        show(Screen.SHOW_PHRASE, secure = true) { col ->
            title(col, tr("phrase_title"))
            body(col, trf("phrase_warn", words.size))
            val c = card(col)
            phraseGrid(c, words)
            button(col, tr("copy_phrase"), filled = false) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("Orien recovery phrase", pendingPhrase ?: "")
                )
                toast(tr("phrase_copied"))
            }
            button(col, tr("written_down"), filled = true) { showConfirmPhrase() }
        }
    }

    private fun showConfirmPhrase() {
        val words = (pendingPhrase ?: "").split(" ").filter { it.isNotEmpty() }
        if (words.size != 24) {
            showHome()
            return
        }
        if (confirmIndices.isEmpty()) {
            confirmIndices = (0..23).shuffled().take(3).sorted()
        }
        show(Screen.CONFIRM_PHRASE, secure = true) { col ->
            title(col, tr("confirm_title"))
            body(col, tr("confirm_body"))
            val fields = confirmIndices.map { index ->
                body(col, trf("word_n", index + 1), PRIMARY, 16f)
                textField(col, trf("word_hint", index + 1),
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            }
            val error = errorLabel(col)
            button(col, tr("confirm"), filled = true) {
                val typed = fields.map { it.text.toString().trim().lowercase() }
                val expected = confirmIndices.map { words[it] }
                if (typed == expected) {
                    pendingPhrase = null
                    confirmIndices = emptyList()
                    showHome()
                } else {
                    error.text = tr("words_mismatch")
                }
            }
        }
    }

    private fun showRestore() {
        show(Screen.RESTORE, secure = true) { col ->
            title(col, tr("restore_from_phrase"))
            body(col, tr("restore_body"))
            val phraseField = EditText(this).apply {
                hint = tr("restore_hint")
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                minLines = 3
                setTextColor(PRIMARY)
                setHintTextColor(MUTED)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                // Keep the selection toolbar (which carries Paste) from appearing.
                setOnLongClickListener { true }
                customSelectionActionModeCallback = object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
                    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
                    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false
                    override fun onDestroyActionMode(mode: ActionMode?) {}
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            col.addView(phraseField, lp)
            val error = errorLabel(col)
            button(col, tr("restore_wallet"), filled = true) { btn ->
                val phrase = phraseField.text.toString()
                if (phrase.split(Regex("\\s+")).filter { it.isNotEmpty() }.size != 24) {
                    error.text = tr("phrase_24")
                } else {
                    beginRestoreWallet(phrase, phraseField, error, btn)
                }
            }
        }
    }

    // ------------------------------------------------------------ migration (one-time, from v0.2.0)

    private fun showMigration() {
        show(Screen.MIGRATION, secure = false) { col ->
            title(col, tr("migration_title"))
            body(col, tr("migration_body"))
            val peek = try { parse(OrienBridge.nativePeekAddress(dir())) } catch (_: Throwable) { null }
            if (peek != null && peek.optBoolean("ok")) {
                walletAddress = peek.optString("address")
                body(col, trf("migration_address", walletAddress), MUTED, 15f)
            }
            val password = passwordField(col, tr("migration_hint"))
            val error = errorLabel(col)
            button(col, tr("migration_convert"), filled = true) { btn ->
                val pw = password.text.toString()
                busyButton(btn, { parse(OrienBridge.nativeMigrateWallet(dir(), pw)) }) { result ->
                    if (result.optBoolean("ok")) {
                        walletAddress = result.optString("address")
                        password.text.clear()
                        showHome()
                    } else {
                        error.text = result.optString("error", tr("migration_failed"))
                    }
                }
            }
            body(col, tr("migration_fresh_q"), MUTED, 15f)
            button(col, tr("migration_fresh")) {
                deleteFromMigration = true
                deleteTargetId = activeWalletId
                showDeleteConfirm()
            }
        }
    }

    private fun showDeleteConfirm() = showRemoveConfirm(Screen.DELETE_CONFIRM) {
        if (deleteFromMigration) showMigration() else showSettings()
    }

    private fun showWalletRemove() = showRemoveConfirm(Screen.WALLET_REMOVE) { showWallets() }

    /** The one removal confirmation (§21): Settings' "Remove this
     * wallet", Migration's "Start fresh" and the Wallets list's
     * Remove all land here, differing only in the screen they
     * report to NavGraph and in where Cancel goes. The removal
     * itself is doRemoveWallet — the wallet's directory and its
     * cached data go; every other wallet is untouched. */
    private fun showRemoveConfirm(asScreen: Screen, cancel: () -> Unit) {
        val targetId = deleteTargetId ?: activeWalletId
        val entry = walletEntries.firstOrNull { it.id == targetId }
        show(asScreen, secure = false) { col ->
            title(col, tr("remove_title"))
            if (entry != null) {
                body(col, "${entry.label}\n${entry.address}", PRIMARY, 16f)
            }
            body(col, tr("remove_body"))
            if (walletEntries.size > 1) {
                body(col, tr("remove_others"), MUTED, 15f)
            } else {
                body(
                    col,
                    tr("remove_only"),
                    MUTED, 15f
                )
            }
            val danger = Button(this).apply {
                text = tr("remove_wallet")
                isAllCaps = false
                textSize = 17f
                setTextColor(DANGER_INK)
                background = GradientDrawable().apply {
                    setColor(DANGER)
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener {
                    if (targetId != null) doRemoveWallet(targetId)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            col.addView(danger, lp)
            button(col, tr("cancel")) { cancel() }
        }
    }

    // ------------------------------------------------------------ tabs

    // §23: the bottom tab bar itself is deleted with it —
    // see the showTabbed tombstone above. Home is the hub.

    /** Market is a later parity phase (§18.1): the tab is here so
     * the navigation never has to change again. */
    private fun showMarket() {
        show(Screen.MARKET, secure = false) { col ->
            title(col, tr("market"))
            // The live price lines (§23): the same ladder Home's
            // Market section shows — headline = the board's best
            // open ask exactly as the website's board shows it,
            // the last completed swap as the smaller reference —
            // painted from cache now and repainted in place by
            // the price poll while this screen is open.
            val priceCard = card(col)
            marketPrice = TextView(this).apply {
                textSize = 19f
                setTextColor(PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
            }
            priceCard.addView(marketPrice)
            marketTrade = TextView(this).apply {
                textSize = 14.5f
                setTextColor(MUTED)
                setPadding(0, dp(4), 0, 0)
            }
            priceCard.addView(marketTrade)
            marketOffers = TextView(this).apply {
                textSize = 14.5f
                setTextColor(SECONDARY)
                setPadding(0, dp(4), 0, 0)
            }
            priceCard.addView(marketOffers)
            paintMarketTexts()
            // The ORN/SOL price chart (§34): completed-swap
            // prices over time — the desktop wallet's chart —
            // drawn from the same board history the price poll
            // fetches for the last-trade line. The bitmap is
            // rendered off the UI thread (the QrPixels pattern)
            // and repainted in place by paintMarketTexts.
            val chartCard = card(col)
            body(chartCard, tr("chart_title"), PRIMARY, 18f)
            body(chartCard, tr("chart_body"), MUTED, 14.5f)
            marketChart = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(170)
                ).apply { topMargin = dp(8); bottomMargin = dp(4) }
                scaleType = ImageView.ScaleType.FIT_XY
            }
            chartCard.addView(marketChart)
            marketChartLatest = TextView(this).apply {
                textSize = 15f
                setTextColor(PRIMARY)
            }
            chartCard.addView(marketChartLatest)
            marketChartChange = TextView(this).apply {
                textSize = 15f
                setPadding(0, dp(2), 0, 0)
            }
            chartCard.addView(marketChartChange)
            paintChart()
            val c = card(col)
            body(c, tr("market"), PRIMARY, 18f)
            body(c, tr("market_later"), SECONDARY, 15.5f)
            startPricePoll()
        }
    }

    // ------------------------------------------------------------ explorer (§34)

    /** One public explorer read: the HTTP status and the parsed
     * body (null when the body is not JSON). 0 means the fetch
     * itself failed — the screen shows the unreachable line,
     * never a blank. Same connection shape as the CoinGecko
     * rates fetch; the explorer is public, read-only data. */
    private fun fetchExplorer(path: String): Pair<Int, JSONObject?> {
        return try {
            val conn = URL("https://orien.network/api/explorer/$path")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 12_000
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }
            conn.disconnect()
            code to text?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        } catch (_: Exception) {
            0 to null
        }
    }

    /** A labelled figure row inside an explorer card. */
    private fun explorerRow(parent: LinearLayout, label: String, value: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(MUTED)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = value
            textSize = 15.5f
            setTextColor(PRIMARY)
            gravity = Gravity.END
        })
        parent.addView(row)
    }

    private fun explorerSection(parent: LinearLayout, titleText: String): LinearLayout {
        val c = card(parent)
        body(c, titleText, PRIMARY, 18f)
        return c
    }

    /** The Explorer / Network screen (§34): the public
     * explorer's overview — the network's figures, its
     * validators, the latest checkpoints and the top wallets —
     * with a search that opens an address or checkpoint page.
     * Read-only: nothing here starts, signs or submits
     * anything. Painted section by section as the three public
     * reads land (overview, top, checkpoints), each with its
     * own honest failure line. */
    private fun showExplorer() {
        show(Screen.EXPLORER, secure = false) { col ->
            title(col, tr("explorer"))
            val searchField = textField(col, tr("explorer_search_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            val searchError = errorLabel(col)
            button(col, tr("explorer_search"), filled = true) {
                val target = Explorer.searchTarget(searchField.text.toString())
                if (target == null) {
                    searchError.text = tr("exp_not_found")
                } else {
                    explorerTarget = target
                    showExplorerDetail(target)
                }
            }
            val overviewSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(overviewSlot)
            val validatorsSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(validatorsSlot)
            val checkpointsSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(checkpointsSlot)
            val topSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(topSlot)
            body(overviewSlot, tr("working"), MUTED, 15f)

            background({ fetchExplorer("overview") }) { (code, json) ->
                if (screen != Screen.EXPLORER) return@background
                overviewSlot.removeAllViews()
                validatorsSlot.removeAllViews()
                if (code != 200 || json == null) {
                    body(overviewSlot, tr("exp_unreachable"), SECONDARY, 15.5f)
                    return@background
                }
                val figures = explorerSection(overviewSlot, trf("exp_epoch", json.optLong("epoch")))
                json.optJSONObject("supply")?.let { supply ->
                    explorerRow(figures, tr("exp_released"),
                        trf("orn_fmt", formatOrn(supply.optString("released", "0"))))
                    explorerRow(figures, tr("exp_holding"),
                        Explorer.formatCount(supply.optLong("holding")))
                }
                json.optJSONObject("hashrate")?.let { hashrate ->
                    explorerRow(figures, tr("exp_hashrate"),
                        Explorer.formatHashrate(hashrate.optDouble("per_second")))
                }
                json.optJSONObject("miners")?.let { miners ->
                    explorerRow(figures, tr("exp_miners"),
                        Explorer.formatCount(miners.optLong("last_hour")))
                }
                val validators = json.optJSONArray("validators")
                if (validators != null && validators.length() > 0) {
                    val cardV = explorerSection(validatorsSlot, tr("exp_validators"))
                    for (i in 0 until validators.length()) {
                        val v = validators.optJSONObject(i) ?: continue
                        val head = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(5), 0, 0)
                        }
                        head.addView(TextView(this).apply {
                            text = v.optString("name").ifEmpty { "#${v.optInt("seat")}" }
                            textSize = 16f
                            setTextColor(PRIMARY)
                            setTypeface(typeface, Typeface.BOLD)
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        head.addView(TextView(this).apply {
                            text = if (v.optBoolean("up")) tr("exp_up") else tr("exp_down")
                            textSize = 14.5f
                            setTextColor(
                                android.graphics.Color.parseColor(
                                    if (v.optBoolean("up")) "#0e7a3d" else "#c4000f"
                                )
                            )
                        })
                        cardV.addView(head)
                        body(cardV, v.optString("address"), MUTED, 13.5f)
                        explorerRow(cardV, tr("exp_stake"),
                            trf("orn_fmt", formatOrn(v.optString("stake", "0"))))
                        explorerRow(cardV, tr("exp_agreed"),
                            "${v.optInt("agreed")}/${v.optInt("of")}")
                    }
                }
                // The overview carries the newest checkpoints
                // too — the same rows the checkpoints page lists.
                paintExplorerCheckpoints(checkpointsSlot, json.optJSONArray("checkpoints"))
            }

            background({ fetchExplorer("top") }) { (code, json) ->
                if (screen != Screen.EXPLORER) return@background
                topSlot.removeAllViews()
                if (code != 200 || json == null) return@background
                val holders = json.optJSONArray("holders") ?: return@background
                if (holders.length() == 0) return@background
                val cardT = explorerSection(topSlot, tr("exp_top"))
                for (i in 0 until minOf(holders.length(), 10)) {
                    val h = holders.optJSONObject(i) ?: continue
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(4), 0, dp(4))
                    }
                    row.addView(TextView(this).apply {
                        text = shortAddress(h.optString("address"))
                        textSize = 14.5f
                        typeface = Typeface.MONOSPACE
                        setTextColor(PRIMARY)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(this).apply {
                        text = trf("orn_fmt", formatOrn(h.optString("holds", "0"))) +
                            " · " + Explorer.formatShare(h.optDouble("share"))
                        textSize = 14.5f
                        setTextColor(SECONDARY)
                        gravity = Gravity.END
                    })
                    cardT.addView(row)
                }
            }
        }
    }

    /** The latest-checkpoints list, shared by the overview
     * paint (the overview embeds the newest page). A row tap
     * opens that checkpoint's page. */
    private fun paintExplorerCheckpoints(slot: LinearLayout, checkpoints: JSONArray?) {
        slot.removeAllViews()
        if (checkpoints == null || checkpoints.length() == 0) return
        val cardC = explorerSection(slot, tr("exp_checkpoints"))
        for (i in 0 until minOf(checkpoints.length(), 8)) {
            val cp = checkpoints.optJSONObject(i) ?: continue
            val epoch = cp.optLong("epoch")
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(5), 0, dp(5))
                setOnClickListener {
                    explorerTarget = "checkpoints/$epoch"
                    showExplorerDetail(explorerTarget!!)
                }
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(TextView(this).apply {
                text = trf("exp_checkpoint", epoch)
                textSize = 16f
                setTextColor(PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(this).apply {
                text = SimpleDateFormat("d MMM, HH:mm", uiLocale())
                    .format(Date(cp.optLong("time") * 1000))
                textSize = 14f
                setTextColor(MUTED)
                gravity = Gravity.END
            })
            row.addView(head)
            body(row,
                trf("orn_fmt", formatOrn(cp.optString("released", "0"))) + " · " +
                    "${cp.optInt("payments")} · " +
                    tr("exp_digest") + " " + shortAddress(cp.optString("digest")),
                MUTED, 13.5f)
            cardC.addView(row)
        }
    }

    /** An explorer detail page (§34): one address (balance,
     * stake, payments made, its recent activity) or one
     * checkpoint (its hour's figures, its state and digest
     * fingerprints, the validators that agreed). Reached from
     * the search and from the checkpoint rows; Back returns to
     * the Explorer via NavGraph. */
    private fun showExplorerDetail(target: String) {
        explorerTarget = target
        show(Screen.EXPLORER_DETAIL, secure = false) { col ->
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("working"), MUTED, 15f)
            background({ fetchExplorer(target) }) { (code, json) ->
                if (screen != Screen.EXPLORER_DETAIL) return@background
                slot.removeAllViews()
                if (code == 404) {
                    title(slot, tr("exp_not_found"))
                    return@background
                }
                if (code != 200 || json == null) {
                    body(slot, tr("exp_unreachable"), SECONDARY, 15.5f)
                    return@background
                }
                if (target.startsWith("checkpoints/")) {
                    paintCheckpointDetail(slot, json)
                } else {
                    paintAddressDetail(slot, json)
                }
            }
        }
    }

    private fun paintAddressDetail(slot: LinearLayout, json: JSONObject) {
        val address = json.optString("address")
        title(slot, shortAddress(address))
        val book = loadBook()
        Contacts.nameFor(book, address)?.let { body(slot, it, PRIMARY, 17f) }
        body(slot, address, MUTED, 13f)
        val figures = explorerSection(slot, tr("exp_balance"))
        explorerRow(figures, tr("exp_balance"),
            trf("orn_fmt", formatOrn(json.optString("balance", "0"))))
        explorerRow(figures, tr("exp_staked"),
            trf("orn_fmt", formatOrn(json.optString("staked", "0"))))
        explorerRow(figures, tr("exp_payments_made"),
            Explorer.formatCount(json.optLong("payments_made")))
        val activity = json.optJSONArray("activity") ?: return
        if (activity.length() == 0) return
        val cardA = explorerSection(slot, tr("activity"))
        for (i in 0 until minOf(activity.length(), 12)) {
            val a = activity.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = kindLabel(a.optString("kind"))
                textSize = 15f
                setTextColor(PRIMARY)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = formatOrn(a.optString("amount", "0"))
                textSize = 15f
                setTextColor(SECONDARY)
                gravity = Gravity.END
            })
            cardA.addView(row)
            body(cardA,
                SimpleDateFormat("d MMM yyyy, HH:mm", uiLocale())
                    .format(Date(a.optLong("time") * 1000)),
                MUTED, 13f)
        }
    }

    private fun paintCheckpointDetail(slot: LinearLayout, json: JSONObject) {
        val cp = json.optJSONObject("checkpoint") ?: run {
            body(slot, tr("exp_not_found"), SECONDARY, 15.5f)
            return
        }
        title(slot, trf("exp_checkpoint", cp.optLong("epoch")))
        val figures = explorerSection(slot, trf("exp_checkpoint", cp.optLong("epoch")))
        explorerRow(figures, tr("exp_time"),
            SimpleDateFormat("d MMM yyyy, HH:mm", uiLocale())
                .format(Date(cp.optLong("time") * 1000)))
        explorerRow(figures, tr("exp_released"),
            trf("orn_fmt", formatOrn(cp.optString("released", "0"))))
        val agreed = cp.optJSONArray("agreed")
        explorerRow(figures, tr("exp_agreed"),
            "${agreed?.length() ?: 0}/${cp.optInt("of")}")
        explorerRow(figures, tr("exp_payments_made"),
            Explorer.formatCount(cp.optLong("payments")))
        val prints = explorerSection(slot, tr("exp_digest"))
        body(prints, tr("exp_state"), MUTED, 14f)
        body(prints, cp.optString("state"), PRIMARY, 13f)
        body(prints, tr("exp_digest"), MUTED, 14f)
        body(prints, cp.optString("digest"), PRIMARY, 13f)
        val validators = json.optJSONArray("validators") ?: return
        if (validators.length() == 0) return
        val agreedSeats = mutableSetOf<Int>()
        if (agreed != null) {
            for (i in 0 until agreed.length()) agreedSeats.add(agreed.optInt(i))
        }
        val cardV = explorerSection(slot, tr("exp_validators"))
        for (i in 0 until validators.length()) {
            val v = validators.optJSONObject(i) ?: continue
            val seat = v.optInt("seat")
            explorerRow(cardV, "#$seat",
                (if (seat in agreedSeats) "✓ " else "— ") +
                    trf("orn_fmt", formatOrn(v.optString("stake", "0"))))
        }
    }

    // ------------------------------------------------------------ wallets (§21)

    /** The wallet switcher: every wallet on this phone, the
     * active one marked; tapping another makes it active (the
     * whole app — Home, Activity, Send, Swap, Receive, Market —
     * then works on it). Reached from Home's address pill and
     * from Settings. Create and Restore add to the list through
     * the same flows as first run.
     *
     * §26 (v0.5.5): the screen wears Bitget Wallet's switch-
     * wallet shape — a total line over one slim row per wallet,
     * the active row ringed in the theme accent, and the four
     * per-wallet actions behind the row's ⋮ overflow (see the
     * class header). The money paints instantly from the
     * per-address caches; refreshWallets revalidates it in the
     * background. */
    private fun showWallets() {
        addingWallet = false
        // The last-trade rung of the price ladder, loaded the
        // same way showHome loads it — this screen can be the
        // first one built in a process (the startup gate).
        if (lastOrnUsd == null) {
            lastOrnUsd = prefs().getString("ornUsd", null)?.toDoubleOrNull()
        }
        walletRowLines = mutableMapOf()
        walletRowSolBoxes = mutableMapOf()
        walletRowSolAddrLines = mutableMapOf()
        walletRowSolBalLines = mutableMapOf()
        show(Screen.WALLETS, secure = false) { col ->
            title(col, tr("wallets"))
            // The total (Bitget's "Total aset"): every wallet's
            // ORN summed, with its value at the headline ladder
            // price beside it — ORN alone when no price is
            // known, never an invented figure. paintWalletMoney
            // fills both halves (and re-fills them on refresh).
            col.addView(TextView(this).apply {
                text = tr("total_balance")
                textSize = 14f
                setTextColor(MUTED)
            })
            val totalRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, 0)
            }
            walletsTotalOrn = TextView(this).apply {
                textSize = 22f
                setTextColor(PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
            }
            totalRow.addView(walletsTotalOrn)
            walletsTotalFiat = TextView(this).apply {
                textSize = 15f
                setTextColor(SECONDARY)
                setPadding(dp(8), 0, 0, 0)
            }
            totalRow.addView(walletsTotalFiat)
            col.addView(totalRow)
            body(col, tr("wallets_hint"), MUTED, 13.5f)
            // §30 (v0.6.0, owner's reorder): the create/restore
            // buttons sit directly under the header, the wallet
            // rows BELOW them — the rows and their menus are
            // exactly as before. §31 (v0.6.1): the screen's Back
            // button is GONE at the owner's order ("Back
            // hapus") — the system back key leaves this screen,
            // as it always could; the rows now end the screen.
            button(col, tr("create_wallet"), filled = true) { btn ->
                addingWallet = true
                beginCreateWallet(btn)
            }
            button(col, tr("restore_wallet")) {
                addingWallet = true
                showRestore()
            }
            for (row in walletRowsModel()) {
                walletRow(col, row)
            }
            paintWalletMoney()
            refreshWallets()
        }
    }

    /** The Wallets screen's rows as pure data (Wallets.rows,
     * §26): registry order, the active wallet marked, and each
     * wallet's last-known balance read from its OWN per-address
     * cache — the same figures Home paints for it. §31 adds
     * each wallet's Solana info from ITS Solana cache, under
     * the same key the active wallet's cache uses. */
    private fun walletRowsModel(): List<WalletRow> {
        val balances = HashMap<String, BigInteger?>()
        val solana = HashMap<String, WalletSolanaInfo?>()
        for (entry in walletEntries) {
            balances[entry.address] = cachedBalanceUnits(entry.address)
            solana[entry.address] = cachedSolanaInfo(entry.address)
        }
        return Wallets.rows(walletEntries, activeWalletId, balances, solana)
    }

    /** One wallet's last-known Solana state from its OWN
     * per-address cache ("solbal@<its Orien address>" — the key
     * wkey() writes while that wallet is active, and the key
     * the Wallets screen's status sweep maintains for every
     * wallet). Null when this phone has never learned the
     * state: unknown, NOT "no account". A cached balance pair
     * rides only with the address it was read for. */
    private fun cachedSolanaInfo(orienAddress: String): WalletSolanaInfo? {
        val raw = prefs().getString("solbal@$orienAddress", null) ?: return null
        val cached = try { JSONObject(raw) } catch (_: Exception) { return null }
        if (!cached.optBoolean("linked")) {
            // The cache records "not linked" only in the shape
            // fetchSolanaHome / the sweep write; a cache without
            // the flag is no evidence at all.
            return if (cached.has("linked")) {
                WalletSolanaInfo(false, null, null, null)
            } else null
        }
        val address = cached.optString("address").ifEmpty { return null }
        val lamports = if (cached.has("lamports")) {
            try { BigInteger(cached.optString("lamports")) } catch (_: Exception) { null }
        } else null
        val usdcMicro = if (lamports != null) {
            try { BigInteger(cached.optString("usdcMicro", "0")) }
            catch (_: Exception) { BigInteger.ZERO }
        } else null
        return WalletSolanaInfo(true, address, lamports, usdcMicro)
    }

    /** One wallet's last-known effective balance from its
     * per-address smoothness cache: the quorum-agreed spendable
     * when the validators provided one, else the checkpoint
     * figure — Home's headline rule (applyBalance). Null when
     * this phone has never loaded a balance for the address. */
    private fun cachedBalanceUnits(address: String): BigInteger? {
        val raw = prefs().getString("balance@$address", null) ?: return null
        val bal = parse(raw)
        if (!bal.optBoolean("ok")) return null
        return spendableOf(bal)
            ?: optText(bal, "provenUnits")?.let {
                try { BigInteger(it) } catch (_: Exception) { null }
            }
    }

    /** One slim wallet row (§26): the Orien coin in a themed
     * circle, the name in bold (the active wallet keeps its
     * ACTIVE tag), the balance line, and the truncated address
     * — with a copy target of its own and the ⋮ overflow at the
     * right edge. The whole row is the switch, as since §22:
     * tapping another wallet activates it, tapping the active
     * row just goes Home; the targets inside keep their own
     * taps (they never trigger the switch). The active row is
     * ringed in the theme accent, Bitget's highlight. */
    private fun walletRow(parent: LinearLayout, row: WalletRow) {
        val entry = row.entry
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD)
                cornerRadius = dp(18).toFloat()
                if (row.active) setStroke(dp(2), ACCENT) else setStroke(dp(1), CARD_STROKE)
            }
            setPadding(dp(14), dp(12), dp(6), dp(12))
            setOnClickListener {
                if (row.active) showHome() else switchWallet(entry.id)
            }
        }
        parent.addView(box, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // The coin: the app's Orien emblem, circle-clipped over
        // a themed disc.
        val iconBox = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(INSET)
                setStroke(dp(1), CARD_STROKE)
            }
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.orien_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            contentDescription = tr("orien_coin")
        }
        iconBox.addView(icon, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        box.addView(iconBox, LinearLayout.LayoutParams(dp(44), dp(44)).apply {
            rightMargin = dp(12)
        })

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(TextView(this).apply {
            text = entry.label
            textSize = 17f
            setTextColor(PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
        })
        if (row.active) {
            nameRow.addView(TextView(this).apply {
                text = tr("active_tag")
                textSize = 12f
                setTextColor(ACCENT)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(8), 0, 0, 0)
            })
        }
        texts.addView(nameRow)
        val balanceLine = TextView(this).apply {
            textSize = 14.5f
            setTextColor(SECONDARY)
            setPadding(0, dp(2), 0, 0)
        }
        texts.addView(balanceLine)
        walletRowLines[entry.id] = balanceLine
        texts.addView(TextView(this).apply {
            text = row.shortAddress
            textSize = 13f
            setTextColor(MUTED)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(2), 0, 0)
        })
        // The Solana block (§31, v0.6.1): this wallet's linked
        // Solana account under its ORN lines — address and
        // balance, or the no-account line — visually
        // subordinate (smaller, muted-er) and a tap target of
        // its own: it opens THIS wallet's Solana screen,
        // switching first when the row is not the active one,
        // exactly like the row tap switches. An unknown state
        // paints nothing (the box starts GONE) until the
        // screen's sweep learns it; paintWalletSolanaRow fills
        // the two lines and toggles their visibility.
        val solBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(5), 0, 0)
            contentDescription = tr("sol_title")
            setOnClickListener {
                if (row.active) showSolana()
                else switchWallet(entry.id) { showSolana() }
            }
        }
        val solAddrLine = TextView(this).apply {
            textSize = 12.5f
            setTextColor(MUTED)
            typeface = Typeface.MONOSPACE
        }
        solBox.addView(solAddrLine)
        val solBalLine = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(1), 0, 0)
        }
        solBox.addView(solBalLine)
        texts.addView(solBox)
        walletRowSolBoxes[entry.id] = solBox
        walletRowSolAddrLines[entry.id] = solAddrLine
        walletRowSolBalLines[entry.id] = solBalLine
        paintWalletSolanaRow(entry.id, row)
        box.addView(texts, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ))

        // Copy: the FULL address, from a 48dp target whose glyph
        // is drawn in code (CopyIconDrawable), so it renders the
        // same on every device — no font glyph is trusted.
        val copyBtn = FrameLayout(this).apply {
            background = CopyIconDrawable(SECONDARY, CARD)
            contentDescription = tr("copy_address")
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Orien address", entry.address))
                toast(tr("address_copied"))
            }
        }
        box.addView(copyBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        // The overflow: the row's four actions, one menu.
        val menuBtn = TextView(this).apply {
            text = "⋮"
            textSize = 22f
            setTextColor(SECONDARY)
            gravity = Gravity.CENTER
            contentDescription = tr("wallet_actions")
            setOnClickListener { showWalletMenu(this, entry) }
        }
        box.addView(menuBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    /** The row's overflow menu (§26): the four per-wallet
     * actions that used to be chunky buttons on the card —
     * same actions, same destinations, same safeguards
     * (Remove still confirms on its own screen, with the
     * last-wallet and active-wallet rules in doRemoveWallet;
     * the phrase still opens on its FLAG_SECURE screen). */
    private fun showWalletMenu(anchor: View, entry: WalletEntry) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, tr("copy_address"))
        menu.menu.add(0, 2, 1, tr("rename"))
        menu.menu.add(0, 3, 2, tr("remove"))
        menu.menu.add(0, 4, 3, tr("show_phrase"))
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Orien address", entry.address))
                    toast(tr("address_copied"))
                }
                2 -> {
                    walletTargetId = entry.id
                    showWalletEdit()
                }
                3 -> {
                    deleteTargetId = entry.id
                    showWalletRemove()
                }
                4 -> showViewPhrase(entry)
            }
            true
        }
        menu.show()
    }

    /** Repaint the Wallets screen's money lines in place
     * (§26): every row's balance line and the total over all
     * wallets, from the per-address caches and the headline
     * price ladder — the same ladder Home uses (the best open
     * ask, else the last completed swap; no price → the ORN
     * figures stand alone, never an invented fiat value). A
     * wallet whose balance was never loaded says so; while
     * some are unknown the total is marked as the floor it is.
     * Changed-only paints, like everywhere since §25. */
    private fun paintWalletMoney() {
        if (screen != Screen.WALLETS) return
        val rows = walletRowsModel()
        for (row in rows) {
            val line = walletRowLines[row.entry.id] ?: continue
            val units = row.balanceUnits
            setTextIfChanged(line, when {
                units == null -> tr("balance_not_loaded")
                else -> {
                    val orn = trf("orn_fmt", formatOrn(units.toString()))
                    val fiat = fiatTextForUnits(units)
                    if (fiat != null) trf("fiat_orn", fiat, orn) else orn
                }
            })
        }
        val total = Wallets.totalUnits(rows)
        val unknown = Wallets.unknownBalances(rows)
        setTextIfChanged(walletsTotalOrn, when {
            rows.isEmpty() -> trf("orn_fmt", "0")
            unknown == rows.size -> tr("orn_unknown")
            unknown > 0 -> trf("total_floor", formatOrn(total.toString()))
            else -> trf("orn_fmt", formatOrn(total.toString()))
        })
        setTextIfChanged(walletsTotalFiat, when {
            rows.isEmpty() || unknown == rows.size -> ""
            else -> fiatTextForUnits(total)?.let { trf("fiat_approx", it) } ?: ""
        })
    }

    /** Paint one row's Solana block in place (§31): the three
     * states the model can be in. Unknown — the whole block
     * hides; the screen's sweep resolves it within the visit.
     * Known-unlinked — the no-account line alone. Linked — the
     * truncated address, and under it the SOL balance (with
     * the USDC figure appended when it is above zero) when a
     * balance was ever loaded for this wallet; never a figure
     * the phone does not have. Changed-only text, like
     * everywhere since §25. */
    private fun paintWalletSolanaRow(id: String, row: WalletRow) {
        val box = walletRowSolBoxes[id] ?: return
        val addrLine = walletRowSolAddrLines[id] ?: return
        val balLine = walletRowSolBalLines[id] ?: return
        val sol = row.solana
        when {
            sol == null -> box.visibility = View.GONE
            !sol.linked -> {
                box.visibility = View.VISIBLE
                addrLine.visibility = View.GONE
                balLine.visibility = View.VISIBLE
                balLine.setTextColor(MUTED)
                setTextIfChanged(balLine, tr("wallets_sol_none"))
            }
            else -> {
                box.visibility = View.VISIBLE
                addrLine.visibility = View.VISIBLE
                setTextIfChanged(addrLine, row.shortSolanaAddress ?: "")
                val lamports = sol.lamports
                if (lamports == null) {
                    balLine.visibility = View.GONE
                } else {
                    balLine.visibility = View.VISIBLE
                    balLine.setTextColor(SECONDARY)
                    val micro = sol.usdcMicro ?: BigInteger.ZERO
                    setTextIfChanged(balLine,
                        if (micro > BigInteger.ZERO) {
                            "${Solana.formatSol(lamports)} SOL · ${Solana.formatUsdc(micro)} USDC"
                        } else {
                            "${Solana.formatSol(lamports)} SOL"
                        })
                }
            }
        }
    }

    /** Repaint every row's Solana block from a fresh model —
     * the sweep's landing, mirroring paintWalletMoney. */
    private fun paintWalletSolana() {
        if (screen != Screen.WALLETS) return
        for (row in walletRowsModel()) {
            paintWalletSolanaRow(row.entry.id, row)
        }
    }

    /** A balance's value in the display currency at the
     * headline price (the §23 ladder), formatted for its
     * currency — null when the ladder has no price, so callers
     * show the ORN figure alone. Mirrors paintFiat's math. */
    private fun fiatTextForUnits(units: BigInteger): String? {
        val picked = headlinePrice() ?: return null
        val value = try {
            BigDecimal(units).divide(BigDecimal(1_000_000_000)).toDouble() * picked.first
        } catch (_: Exception) {
            return null
        }
        return if (picked.second.code == "USD") {
            FeeMath.formatUsd(value)
        } else {
            Currencies.format(value, picked.second)
        }
    }

    /** The Wallets screen's stale-while-revalidate (§26): the
     * rows already paint from cache; this refreshes the two
     * things that can move. The board leg re-reads the board's
     * public replies — exactly Home's parallel leg — so the
     * price behind every fiat figure is current. The balance
     * leg re-fetches the ACTIVE wallet's balance: the only one
     * the bridge can read without unloading the wallet the app
     * is using (other rows keep their last-known figures until
     * they are next active, which is when Home refreshes them).
     * It follows §24's rules — the per-address in-flight map
     * dedupes it against Home's own refresh, and a reply
     * counts only when it answers for the wallet that is
     * active now (RefreshGate.replyApplies). Nothing blocks
     * the screen; a failed leg leaves the cached figures
     * standing. */
    private fun refreshWallets() {
        val forDir = dir()
        backgroundBounded({
            val out = JSONObject()
            try { out.put("offers", OrienBridge.nativeBoardOffers(forDir)) } catch (_: Throwable) {}
            try { out.put("history", OrienBridge.nativeBoardHistory(forDir)) } catch (_: Throwable) {}
            out
        }) { out ->
            if (screen != Screen.WALLETS || out == null) return@backgroundBounded
            if (!out.isNull("offers")) {
                prefs().edit().putString("boardOffers", out.optString("offers")).apply()
            }
            updatePriceFromBoard(
                if (out.isNull("offers")) null else out.optString("offers"),
                if (out.isNull("history")) null else out.optString("history"),
                repaint = false
            )
            refreshSolRates()
            paintWalletMoney()
        }
        val address = walletAddress ?: return
        val now = System.currentTimeMillis()
        if (!RefreshGate.mayStart(homeRefreshStartedAt, address, now)) return
        homeRefreshStartedAt[address] = now
        backgroundBounded({
            if (!isLoaded()) parse(OrienBridge.nativeLoadWallet(forDir))
            OrienBridge.nativeGetBalance()
        }, BALANCE_TIMEOUT_SECONDS) { raw ->
            if (homeRefreshStartedAt[address] == now) {
                homeRefreshStartedAt.remove(address)
            }
            if (screen != Screen.WALLETS) return@backgroundBounded
            val bal = raw?.let { parse(it) }
            if (bal != null &&
                FeeMath.balanceUsable(bal.optBoolean("ok"), bal.optLong("answered")) &&
                RefreshGate.replyApplies(address, bal.optString("address"), walletAddress)
            ) {
                prefs().edit()
                    .putString("balance@$address", raw)
                    .putLong("balanceAt@$address", System.currentTimeMillis())
                    .apply()
                paintWalletMoney()
            }
        }
        // The Solana leg (§31): every wallet's link state and
        // Solana address re-read from its own directory — a
        // local bridge read per wallet, no network — and merged
        // into that wallet's Solana cache (a cached balance pair
        // survives only while the address it belongs to does).
        // The ACTIVE wallet's Solana balances then revalidate
        // over RPC, exactly as its ORN balance does above;
        // other rows keep their last-known figures until they
        // are next active, the §26 rule. A failed read leaves
        // the cached state standing.
        val entriesSnapshot = walletEntries
        backgroundBounded({
            val out = JSONObject()
            for (entry in entriesSnapshot) {
                try {
                    out.put(entry.address, parse(OrienBridge.nativeSolanaStatus(walletDirPath(entry.id))))
                } catch (_: Throwable) {}
            }
            out
        }) { out ->
            if (screen != Screen.WALLETS || out == null) return@backgroundBounded
            var activeSolAddress: String? = null
            var activeOrienAddress: String? = null
            for (entry in entriesSnapshot) {
                val st = out.optJSONObject(entry.address) ?: continue
                if (!st.optBoolean("ok")) continue
                val key = "solbal@${entry.address}"
                if (!st.optBoolean("linked")) {
                    prefs().edit()
                        .putString(key, JSONObject().put("linked", false).toString())
                        .apply()
                } else {
                    val solAddress = st.optString("address")
                    if (solAddress.isEmpty()) continue
                    val cached = prefs().getString(key, null)?.let {
                        try { JSONObject(it) } catch (_: Exception) { null }
                    }
                    if (cached == null || !cached.optBoolean("linked") ||
                        cached.optString("address") != solAddress
                    ) {
                        prefs().edit()
                            .putString(key, JSONObject()
                                .put("linked", true).put("address", solAddress).toString())
                            .apply()
                    }
                    if (entry.id == activeWalletId) {
                        activeSolAddress = solAddress
                        activeOrienAddress = entry.address
                    }
                }
            }
            paintWalletSolana()
            val solAddress = activeSolAddress ?: return@backgroundBounded
            val orienAddress = activeOrienAddress ?: return@backgroundBounded
            background({ fetchSolanaBalancesSync(solAddress) }) { balances ->
                if (screen != Screen.WALLETS || walletAddress != orienAddress ||
                    balances == null
                ) return@background
                val stored = JSONObject(balances.toString())
                    .put("linked", true).put("address", solAddress)
                prefs().edit()
                    .putString("solbal@$orienAddress", stored.toString())
                    .apply()
                paintWalletSolana()
            }
        }
    }

    private fun showWalletEdit() {
        val entry = walletEntries.firstOrNull { it.id == walletTargetId }
        if (entry == null) {
            showWallets()
            return
        }
        show(Screen.WALLET_EDIT, secure = false) { col ->
            title(col, tr("rename_title"))
            body(col, entry.address, MUTED, 13.5f)
            val nameField = textField(col, tr("wallet_name"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            nameField.setText(entry.label)
            button(col, tr("save_name"), filled = true) {
                walletEntries = Wallets.rename(walletEntries, entry.id, nameField.text.toString())
                saveRegistry()
                showWallets()
            }
        }
    }

    // ------------------------------------------------------------ mini apps + exchanges (§43, v0.9.8)

    /** §43 state: the running app (its WebView is kept across the
     * sign-in detour, like the Browser's), the prompt overlay an
     * app's ask is waiting on, and the leaderboard account ask
     * parked while the person signs in to Orien Network. */
    private var appRunId: String? = null
    private var appManifest: MiniApps.Manifest? = null
    private var appWebView: WebView? = null
    private var appFullscreenView: View? = null
    private var appPromptOverlay: FrameLayout? = null
    private var appPromptOutcome: AskOutcome? = null
    private var pendingAppAccount: AskOutcome? = null
    private val appIconCache = HashMap<String, android.graphics.Bitmap>()

    /** One app ask's answer slot: the Java bridge thread waits on
     * the latch while the person reads the prompt. */
    private class AskOutcome {
        val latch = CountDownLatch(1)
        @Volatile var envelope: String? = null
    }

    private fun askEnvelope(status: Int, body: JSONObject): String =
        JSONObject().put("status", status).put("body", body).toString()

    private fun askOk(body: JSONObject): String = askEnvelope(200, body)

    private fun askRefused(message: String): String =
        askEnvelope(400, JSONObject().put("error", message))

    // ---- the local store: filesDir/miniapps, the desktop's layout

    private fun appsRoot(): File = File(filesDir, "miniapps")

    private fun appDir(id: String): File = File(appsRoot(), id)

    private fun appFilesDir(id: String): File = File(appDir(id), "files")

    private fun readAppText(id: String, name: String): String? =
        try { File(appDir(id), name).readText() } catch (_: Exception) { null }

    private fun writeAppText(id: String, name: String, text: String) {
        try {
            val dir = appDir(id)
            dir.mkdirs()
            File(dir, name).writeText(text)
        } catch (_: Exception) { }
    }

    /** The apps actually on this phone: a folder with its kept
     * record and its files. */
    private fun installedAppIds(): List<String> {
        val root = appsRoot()
        val dirs = root.listFiles() ?: return emptyList()
        return dirs.filter { it.isDirectory }
            .map { it.name }
            .filter { MiniApps.cleanId(it) == it && File(it.let { id -> appDir(id) }, "kept.json").exists()
                && appFilesDir(it).isDirectory }
            .sorted()
    }

    private fun keptApp(id: String): JSONObject? =
        readAppText(id, "kept.json")?.let { try { JSONObject(it) } catch (_: Exception) { null } }

    private fun manifestOf(id: String): MiniApps.Manifest? =
        try {
            val text = File(appFilesDir(id), "orien-app.json").readText()
            MiniApps.parseManifest(text)?.takeIf { it.id == id }
        } catch (_: Exception) { null }

    private fun appsOrder(): MiniApps.Order =
        MiniApps.parseOrder(try { File(appsRoot(), "order.json").readText() } catch (_: Exception) { null })

    private fun saveAppsOrder(order: MiniApps.Order) {
        try {
            appsRoot().mkdirs()
            File(appsRoot(), "order.json").writeText(MiniApps.serializeOrder(order))
        } catch (_: Exception) { }
    }

    private fun appsLines(): Map<String, MiniApps.Line> =
        MiniApps.parseLines(try { File(appsRoot(), "sync.json").readText() } catch (_: Exception) { null })

    private fun saveAppsLines(lines: Map<String, MiniApps.Line>) {
        try {
            appsRoot().mkdirs()
            File(appsRoot(), "sync.json").writeText(MiniApps.serializeLines(lines))
        } catch (_: Exception) { }
    }

    /** Installed apps in the person's order (the desktop's
     * `ordered`: their order first, the rest by name). */
    private fun orderedInstalled(): List<String> {
        val installed = installedAppIds()
        val order = appsOrder().apps
        val first = order.filter { installed.contains(it) }
        val rest = installed.filter { !first.contains(it) }
            .sortedBy { manifestOf(it)?.name?.lowercase() ?: it }
        return first + rest
    }

    /** Note an add/remove in the sync lines (the desktop's
     * `note_change`). */
    private fun noteAppChange(id: String, added: Boolean) {
        val lines = appsLines().toMutableMap()
        lines[id] = MiniApps.Line(added, System.currentTimeMillis())
        saveAppsLines(lines)
    }

    /** Push this device's lines + order and take the account's
     * merged answer: download apps added elsewhere, drop apps
     * removed elsewhere, adopt a strictly newer order (the
     * desktop's `sync_apps`). Runs off the UI thread; [done]
     * fires on it either way. */
    private fun syncApps(done: () -> Unit) {
        background({
            var changed = false
            val reply = parse(OrienBridge.nativeAppsSync(
                dir(), MiniApps.linesJson(appsLines()),
                MiniApps.serializeOrder(appsOrder())))
            if (reply.optBoolean("ok") && reply.optBoolean("signedIn")) {
                val sync = reply.optJSONObject("sync")
                val appsArray = sync?.optJSONArray("apps")
                if (sync != null && appsArray != null) {
                    // The bridge answers with the array form;
                    // fold it back into the lines shape.
                    val obj = JSONObject()
                    for (i in 0 until appsArray.length()) {
                        val line = appsArray.optJSONObject(i) ?: continue
                        val id = line.optString("id")
                        if (id.isEmpty()) continue
                        obj.put(id, JSONObject()
                            .put("added", line.optBoolean("added"))
                            .put("changed", line.optLong("changed")))
                    }
                    val merged = MiniApps.parseLines(obj.toString())
                    val installed = installedAppIds()
                    for ((id, line) in merged) {
                        if (line.added && !installed.contains(id)) {
                            if (fetchAppPackage(id) == null) changed = true
                        } else if (!line.added && installed.contains(id)) {
                            appDir(id).deleteRecursively()
                            changed = true
                        }
                    }
                    saveAppsLines(merged)
                    val remoteOrder = sync.optJSONObject("order")
                    if (remoteOrder != null) {
                        val theirs = MiniApps.parseOrder(remoteOrder.toString())
                        if (theirs.changed > appsOrder().changed) {
                            saveAppsOrder(theirs)
                            changed = true
                        }
                    }
                }
            }
            changed
        }) { changed ->
            if (changed && screen == Screen.APPS) showApps()
            done()
        }
    }

    /** Download + check + unpack one app version (the bridge
     * checks the hash and Orien's approval; the unpack here
     * follows the desktop's safety rules). Null when the app
     * landed, else the refusal's text. Runs off the UI thread. */
    private fun fetchAppPackage(id: String): String? {
        val zipFile = File(cacheDir, "app-$id.zip")
        val reply = parse(OrienBridge.nativeAppFetch(id, zipFile.absolutePath))
        if (!reply.optBoolean("ok")) {
            zipFile.delete()
            return reply.optString("error", "The app could not be fetched.")
        }
        val version = reply.optString("version")
        val hash = reply.optString("hash")
        val staging = File(appsRoot(), ".staging-$id")
        staging.deleteRecursively()
        var ok = false
        var failure: String? = null
        try {
            staging.mkdirs()
            var files = 0
            var bytes = 0L
            ZipInputStream(FileInputStream(zipFile)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory) continue
                    if (!MiniApps.safeEntryName(name)) return "The app's files are not in the shape Orien's rules allow."
                    files++
                    if (files > MiniApps.MOST_FILES) return "The app has too many files."
                    val out = File(staging, name)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { stream ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            bytes += read
                            if (bytes > MiniApps.MOST_UNPACKED) return "The app is too large."
                            stream.write(buffer, 0, read)
                        }
                    }
                    zip.closeEntry()
                }
            }
            val manifestText = File(staging, "orien-app.json").readText()
            val manifest = MiniApps.parseManifest(manifestText)
            if (manifest == null || manifest.id != id) return "The app's manifest does not name this app."
            val target = appDir(id)
            target.deleteRecursively()
            target.mkdirs()
            staging.renameTo(File(target, "files"))
            writeAppText(id, "kept.json", JSONObject()
                .put("version", version).put("hash", hash).toString())
            ok = true
        } catch (e: Exception) {
            ok = false
            failure = e.message ?: "The app could not be unpacked."
        } finally {
            staging.deleteRecursively()
            zipFile.delete()
        }
        return if (ok) null else (failure ?: "The app could not be fetched.")
    }

    /** Load an image (an app icon, an exchange logo) into a view,
     * off the UI thread, capped at [most] bytes. */
    private fun loadImageInto(view: ImageView, url: String, most: Int) {
        appIconCache[url]?.let { view.setImageBitmap(it); return }
        background({
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                val bytes = conn.inputStream.readBytes()
                conn.disconnect()
                if (bytes.size > most) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) { null }
        }) { bitmap ->
            if (bitmap != null) {
                appIconCache[url] = bitmap
                view.setImageBitmap(bitmap)
            }
        }
    }

    // ---- the Apps screen: My Apps + Discover

    private fun showApps() {
        // A parked leaderboard ask dies with the screen it left.
        pendingAppAccount?.let {
            it.envelope = askOk(JSONObject().put("signedIn", false))
            it.latch.countDown()
            pendingAppAccount = null
        }
        // Arriving here leaves any running app behind (Back from
        // APP_RUN routes here): flush its data and drop its
        // WebView. The sign-in detour does NOT pass through here.
        if (appWebView != null) {
            flushAppData()
            destroyAppWebView()
            appRunId = null
            appManifest = null
        }
        show(Screen.APPS, secure = false) { col ->
            title(col, tr("apps"))
            body(col, tr("apps_intro"), SECONDARY, 15f)
            val mineSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(mineSlot)
            paintMyApps(mineSlot)
            body(col, tr("discover"), PRIMARY, 19f)
            val discoverSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(discoverSlot)
            body(discoverSlot, tr("loading"), MUTED, 15f)
            // The account's other devices first (their adds and
            // removes land here), then the catalog.
            syncApps {
                background({ parse(OrienBridge.nativeAppsCatalog("")) }) { reply ->
                    if (screen != Screen.APPS) return@background
                    paintDiscover(discoverSlot, reply)
                }
            }
        }
    }

    /** My Apps: large-icon tiles in the person's order, with the
     * hold-and-drag arrange the desktop has (§43). */
    private fun paintMyApps(slot: LinearLayout) {
        slot.removeAllViews()
        body(slot, tr("my_apps"), PRIMARY, 19f)
        val ids = orderedInstalled()
        if (ids.isEmpty()) {
            body(slot, tr("apps_none"), MUTED, 15f)
            return
        }
        body(slot, tr("apps_arrange_hint"), MUTED, 13.5f)
        val width = resources.displayMetrics.widthPixels
        val cols = 4
        val tileW = (width - dp(40) - dp(8) * (cols - 1)) / cols
        val grid = GridLayout(this).apply { columnCount = cols }
        slot.addView(grid)
        val working = ids.toMutableList()
        for ((index, id) in working.withIndex()) {
            val manifest = manifestOf(id)
            val tile = appTile(id, manifest, tileW)
            grid.addView(tile)
            attachAppDrag(tile, grid, working, index, tileW, cols)
        }
        // Removal sits in its own list under the grid (a phone
        // long-press already means "arrange" here): one row per
        // app, its name and a full-height Remove button.
        val removeCard = card(slot)
        for (id in working) {
            val manifest = manifestOf(id)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val name = TextView(this).apply {
                text = manifest?.name ?: id
                setTextColor(PRIMARY)
                textSize = 15f
            }
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val remove = Button(this).apply {
                text = tr("remove")
                minHeight = dp(48)
                setOnClickListener { confirmRemoveApp(id, manifest?.name ?: id) }
            }
            row.addView(remove)
            removeCard.addView(row)
        }
    }

    /** One My Apps tile: the app's own icon, large, over its
     * name. A tap opens the app. */
    private fun appTile(id: String, manifest: MiniApps.Manifest?, size: Int): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            layoutParams = GridLayout.LayoutParams().apply {
                width = size
                height = GridLayout.LayoutParams.WRAP_CONTENT
            }
        }
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
            setImageResource(R.drawable.orien_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        tile.addView(icon)
        val iconName = manifest?.icon
        if (iconName != null) {
            val iconFile = File(appFilesDir(id), iconName)
            if (iconFile.exists()) {
                background({ BitmapFactory.decodeFile(iconFile.absolutePath) }) { bitmap ->
                    if (bitmap != null) icon.setImageBitmap(bitmap)
                }
            }
        }
        val label = TextView(this).apply {
            text = manifest?.name ?: id
            setTextColor(PRIMARY)
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 2
        }
        tile.addView(label)
        tile.setOnClickListener { openApp(id) }
        return tile
    }

    /** Hold-and-drag rearranging: a long press picks the tile up,
     * the finger carries it, and letting go drops it at the cell
     * it hovers — the order saves and syncs (the desktop's
     * 1.11.0 arrange). */
    private fun attachAppDrag(
        tile: View, grid: GridLayout, working: MutableList<String>,
        startIndex: Int, tileW: Int, cols: Int
    ) {
        var dragging = false
        var downX = 0f
        var downY = 0f
        var current = startIndex
        val longPress = Runnable {
            dragging = true
            tile.elevation = dp(8).toFloat()
            tile.alpha = 0.85f
        }
        tile.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    current = working.indexOf(tile.tag as? String ?: "")
                    tile.postDelayed(longPress, 450)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return@setOnTouchListener false
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    view.translationX = dx
                    view.translationY = dy
                    val pitchX = tileW + dp(8)
                    val pitchY = view.height + dp(8)
                    if (pitchX > 0 && pitchY > 0) {
                        val startCol = current % cols
                        val startRow = current / cols
                        val targetCol = (startCol + Math.round(dx / pitchX)).coerceIn(0, cols - 1)
                        val targetRow = (startRow + Math.round(dy / pitchY)).coerceAtLeast(0)
                        val target = (targetRow * cols + targetCol).coerceIn(0, working.size - 1)
                        if (target != current && current >= 0) {
                            val moved = working.removeAt(current)
                            working.add(target, moved)
                            current = target
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tile.removeCallbacks(longPress)
                    if (!dragging) return@setOnTouchListener false
                    dragging = false
                    view.translationX = 0f
                    view.translationY = 0f
                    view.elevation = 0f
                    view.alpha = 1f
                    val order = appsOrder()
                    saveAppsOrder(MiniApps.Order(working.toList(), System.currentTimeMillis()))
                    if (order.apps != working) syncApps { }
                    // Repaint so every tile sits at its new cell.
                    (grid.parent as? LinearLayout)?.let { paintMyApps(it) }
                    true
                }
                else -> false
            }
        }
        tile.tag = working[startIndex]
    }

    private fun confirmRemoveApp(id: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle(trf("app_remove_title", name))
            .setMessage(tr("app_remove_body"))
            .setNegativeButton(tr("cancel"), null)
            .setPositiveButton(tr("remove")) { _, _ ->
                background({ appDir(id).deleteRecursively(); true }) {
                    noteAppChange(id, false)
                    val order = appsOrder()
                    saveAppsOrder(MiniApps.Order(
                        order.apps.filter { it != id }, System.currentTimeMillis()))
                    syncApps { }
                    if (screen == Screen.APPS) showApps()
                }
            }
            .show()
    }

    /** Discover: the catalog's apps with their own icons, their
     * developer, and an Add / Update / Open button — gated by
     * minWallet exactly as the desktop gates it. */
    private fun paintDiscover(slot: LinearLayout, reply: JSONObject) {
        slot.removeAllViews()
        if (!reply.optBoolean("ok")) {
            body(slot, tr("apps_load_failed"), MUTED, 15f)
            return
        }
        val catalog = try { JSONObject(reply.optString("catalog")) } catch (_: Exception) { null }
        val apps = catalog?.optJSONArray("apps")
        if (apps == null) {
            body(slot, tr("apps_load_failed"), MUTED, 15f)
            return
        }
        val installed = installedAppIds()
        for (i in 0 until apps.length()) {
            val entry = apps.optJSONObject(i) ?: continue
            val id = MiniApps.cleanId(entry.optString("id")) ?: continue
            val name = entry.optString("name", id)
            val version = entry.optString("version")
            val minWallet = entry.optString("minWallet")
            val tooOld = MiniApps.walletTooOld(minWallet.takeIf { it.isNotEmpty() })
            val kept = if (installed.contains(id)) keptApp(id) else null
            val c = card(slot)
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                setImageResource(R.drawable.orien_logo)
            }
            head.addView(icon)
            val iconPath = entry.optString("icon")
            if (iconPath.isNotEmpty()) {
                loadImageInto(icon, MiniApps.MARKET_BASE + iconPath, 1 shl 20)
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            texts.addView(TextView(this).apply {
                text = name
                setTextColor(PRIMARY)
                textSize = 16.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            val developer = entry.optJSONObject("developer")?.optString("name") ?: ""
            if (developer.isNotEmpty()) {
                texts.addView(TextView(this).apply {
                    text = trf("app_by", developer)
                    setTextColor(MUTED)
                    textSize = 13.5f
                })
            }
            head.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(head)
            val about = entry.optString("description").ifEmpty { entry.optString("about") }
            if (about.isNotEmpty()) body(c, about, SECONDARY, 14.5f)
            when {
                tooOld -> body(c, tr("app_needs_wallet_update_add"), MUTED, 14.5f)
                kept == null -> button(c, tr("add_btn"), filled = true) { btn ->
                    busyButton(btn, {
                        val failure = fetchAppPackage(id)
                        JSONObject().put("done", failure == null).put("error", failure ?: "")
                    }) { result ->
                        if (result.optBoolean("done")) {
                            noteAppChange(id, true)
                            val order = appsOrder()
                            if (!order.apps.contains(id)) {
                                saveAppsOrder(MiniApps.Order(
                                    order.apps + id, System.currentTimeMillis()))
                            }
                            syncApps { }
                            toast("$name ${tr("app_added")}")
                            if (screen == Screen.APPS) showApps()
                        } else {
                            toast(result.optString("error"))
                        }
                    }
                }
                kept.optString("version") != version -> button(c, tr("update_btn"), filled = true) { btn ->
                    busyButton(btn, {
                        val failure = fetchAppPackage(id)
                        JSONObject().put("done", failure == null).put("error", failure ?: "")
                    }) { result ->
                        if (result.optBoolean("done")) {
                            if (screen == Screen.APPS) showApps()
                        } else {
                            toast(result.optString("error"))
                        }
                    }
                }
                else -> {
                    body(c, tr("app_added"), MUTED, 13.5f)
                    button(c, tr("open_btn"), filled = false) { openApp(id) }
                }
            }
        }
    }

    // ---- the signed exchange list, inside Swap (§43)

    /** Paint Orien's exchange list from the last verified copy.
     * Nothing paints at all when no list has ever verified —
     * an unverified list is never shown (the desktop's rule). */
    private fun paintExchanges() {
        val slot = exchangesSlot ?: return
        slot.removeAllViews()
        val raw = prefs().getString("exchangesList", null) ?: return
        val list = try { JSONObject(raw) } catch (_: Exception) { return }
        if (list.optLong("expires") in 1..(System.currentTimeMillis() / 1000)) return
        val exchanges = list.optJSONArray("exchanges") ?: return
        if (exchanges.length() == 0) return
        val c = card(slot)
        body(c, tr("exchanges_title"), PRIMARY, 17f)
        body(c, tr("exchanges_intro"), MUTED, 14f)
        for (i in 0 until exchanges.length()) {
            val exchange = exchanges.optJSONObject(i) ?: continue
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(2))
            }
            val logoUrl = exchange.optString("logo")
            val logoHash = exchange.optString("logoHash")
            if (logoUrl.isNotEmpty() && logoHash.isNotEmpty()) {
                val logo = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                }
                head.addView(logo)
                loadVerifiedLogo(logo, logoUrl, logoHash)
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            texts.addView(TextView(this).apply {
                text = exchange.optString("name")
                setTextColor(PRIMARY)
                textSize = 16.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            val about = exchange.optString("about")
            if (about.isNotEmpty()) {
                texts.addView(TextView(this).apply {
                    text = about
                    setTextColor(MUTED)
                    textSize = 13.5f
                })
            }
            head.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(head)
            val pairs = exchange.optJSONArray("pairs") ?: continue
            for (j in 0 until pairs.length()) {
                val pair = pairs.optJSONObject(j) ?: continue
                val url = pair.optString("url")
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(2), 0, dp(2))
                }
                val pairName = TextView(this).apply {
                    text = pair.optString("pair")
                    setTextColor(PRIMARY)
                    textSize = 15.5f
                }
                row.addView(pairName, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (MiniApps.isHttpsUrl(url)) {
                    val open = Button(this).apply {
                        text = tr("open_btn")
                        minHeight = dp(48)
                        setOnClickListener {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            } catch (_: Exception) { }
                        }
                    }
                    row.addView(open)
                }
                c.addView(row)
            }
        }
    }

    /** Fetch the list, verify Orien's signature in the bridge,
     * and only then cache + repaint. Any failure keeps the last
     * verified list (or nothing). */
    private fun refreshExchanges() {
        background({
            try {
                val conn = URL("https://orien.network/exchanges.json")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                parse(OrienBridge.nativeVerifyExchanges(text))
            } catch (_: Exception) {
                JSONObject().put("ok", false)
            }
        }) { reply ->
            if (!reply.optBoolean("ok")) return@background
            val list = reply.optJSONObject("list") ?: return@background
            prefs().edit().putString("exchangesList", list.toString()).apply()
            if (screen == Screen.SWAP) paintExchanges()
        }
    }

    /** An exchange's logo, shown only when its BLAKE3 matches
     * the hash in Orien's signed list (the desktop's check). */
    private fun loadVerifiedLogo(view: ImageView, url: String, logoHash: String) {
        appIconCache[url]?.let { view.setImageBitmap(it); return }
        background({
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                val bytes = conn.inputStream.readBytes()
                conn.disconnect()
                if (bytes.size > 2 * 1024 * 1024) return@background null
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val hex = parse(OrienBridge.nativeBlake3Hex(b64)).optString("hex")
                if (!hex.equals(logoHash, ignoreCase = true)) return@background null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) { null }
        }) { bitmap ->
            if (bitmap != null) {
                appIconCache[url] = bitmap
                view.setImageBitmap(bitmap)
            }
        }
    }

    /** Open an installed app, with the minWallet gate the
     * desktop shows. The account's saved data for the app is
     * fetched first (signed in only), as the desktop fetches it
     * before the page loads. */
    private fun openApp(id: String) {
        val manifest = manifestOf(id)
        if (manifest == null) {
            toast(tr("app_gone"))
            if (screen == Screen.APPS) showApps()
            return
        }
        if (MiniApps.walletTooOld(manifest.minWallet)) {
            toast(tr("app_needs_wallet_update_open"))
            return
        }
        background({ parse(OrienBridge.nativeAppDataGet(dir(), id)) }) { reply ->
            val kept = if (reply.optBoolean("ok") && reply.optBoolean("signedIn")
                && !reply.isNull("kept")) reply.optJSONObject("kept") else null
            appSyncedJson = kept?.toString()
            if (kept != null) writeAppText(id, "data.json", kept.toString())
            showAppRun(id, resume = false)
        }
    }

    /** The account's kept copy for the running app, handed to
     * its storage script at load ("null" = no sync script). */
    private var appSyncedJson: String? = null

    // ---- running an app: the Orien bar over its WebView

    private fun showAppRun(id: String, resume: Boolean) {
        val manifest = manifestOf(id)
        if (manifest == null) {
            toast(tr("app_gone"))
            showApps()
            return
        }
        appRunId = id
        appManifest = manifest
        show(Screen.APP_RUN, secure = false) { col ->
            col.setPadding(0, 0, 0, 0)
            // The Orien bar: the app's icon and name, and the
            // way out — the desktop's bar over every app.
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(8), dp(8))
            }
            val iconFile = manifest.icon?.let { File(appFilesDir(id), it) }
            val barIcon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                setImageResource(R.drawable.orien_logo)
                if (iconFile != null && iconFile.exists()) {
                    setImageBitmap(BitmapFactory.decodeFile(iconFile.absolutePath))
                }
            }
            bar.addView(barIcon)
            val name = TextView(this).apply {
                text = manifest.name
                setTextColor(PRIMARY)
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(10), 0, 0, 0)
            }
            bar.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val close = Button(this).apply {
                text = tr("close_btn")
                minHeight = dp(48)
                minWidth = dp(48)
                setOnClickListener { closeAppRun() }
            }
            bar.addView(close)
            col.addView(bar)
            val web = if (resume && appWebView != null) {
                appWebView!!
            } else {
                appWebView?.let { old ->
                    (old.parent as? ViewGroup)?.removeView(old)
                    old.destroy()
                }
                createAppWebView(id, manifest)
            }
            (web.parent as? ViewGroup)?.removeView(web)
            col.addView(web, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    /** Leave the app: flush its saved data, drop its WebView,
     * back to My Apps. */
    private fun closeAppRun() {
        flushAppData()
        destroyAppWebView()
        appRunId = null
        appManifest = null
        showApps()
    }

    private fun flushAppData() {
        try {
            appWebView?.evaluateJavascript(
                "window.__orienFlush && window.__orienFlush()", null)
        } catch (_: Exception) { }
    }

    private fun destroyAppWebView() {
        appWebView?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        appWebView = null
        hideAppFullscreen()
    }

    private fun createAppWebView(id: String, manifest: MiniApps.Manifest): WebView {
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.addJavascriptInterface(AppJsBridge(id), "__OrienBridge")
        web.webViewClient = AppWebViewClient(id, manifest)
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                appFullscreenView = view
                (window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }

            override fun onHideCustomView() {
                hideAppFullscreen()
            }
        }
        appWebView = web
        web.loadUrl(MiniApps.origin(id) + "/index.html")
        return web
    }

    private fun hideAppFullscreen() {
        appFullscreenView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        appFullscreenView = null
    }

    /** The app's own pages, served from its folder on this
     * phone under its own origin — with the bridge script in
     * every page and the desktop's content policy on it. */
    private inner class AppWebViewClient(
        val appId: String,
        val manifest: MiniApps.Manifest
    ) : WebViewClient() {

        private fun emptyResponse(status: Int): WebResourceResponse {
            val response = WebResourceResponse("text/plain", "UTF-8",
                ByteArrayInputStream(ByteArray(0)))
            if (status != 200) response.setStatusCodeAndReasonPhrase(status, "Not Found")
            return response
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            // Navigation stays on the app's own pages (desktop).
            return !(url.scheme == "https" && url.host == "$appId.apps.orien.network")
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            val url = request.url
            if (url.scheme != "https" || url.host != "$appId.apps.orien.network") return null
            var path = url.path ?: "/"
            if (path.startsWith("/__orien/folder/")) return emptyResponse(404)
            if (path.isEmpty() || path == "/") path = "/index.html"
            val root = appFilesDir(appId).canonicalFile
            val target = File(root, path.trimStart('/')).canonicalFile
            if (!target.path.startsWith(root.path) || !target.isFile) return emptyResponse(404)
            val mime = mimeFor(target.name)
            val length = target.length()
            var start = 0L
            var end = length - 1
            var partial = false
            val range = request.requestHeaders["Range"]
            if (range != null && range.startsWith("bytes=")) {
                val parts = range.substring(6).split("-")
                start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                end = parts.getOrNull(1)?.toLongOrNull() ?: (length - 1)
                if (start in 0..end && end < length) partial = true else {
                    start = 0L; end = length - 1
                }
            }
            val stream: java.io.InputStream = if (mime == "text/html" && !partial) {
                val text = target.readText()
                ByteArrayInputStream(
                    injectAppScripts(text, manifest).toByteArray(Charsets.UTF_8))
            } else {
                val input = FileInputStream(target)
                var toSkip = start
                while (toSkip > 0) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0) break
                    toSkip -= skipped
                }
                input
            }
            val response = WebResourceResponse(mime, if (mime == "text/html") "UTF-8" else null, stream)
            val headers = HashMap<String, String>()
            if (mime == "text/html") {
                headers["Content-Security-Policy"] = MiniApps.policy(manifest)
            }
            if (partial) {
                response.setStatusCodeAndReasonPhrase(206, "Partial Content")
                headers["Content-Range"] = "bytes $start-$end/$length"
                headers["Accept-Ranges"] = "bytes"
            }
            if (headers.isNotEmpty()) response.setResponseHeaders(headers)
            return response
        }
    }

    /** The desktop's `mime`, for the files an app ships. */
    private fun mimeFor(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "wasm" -> "application/wasm"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ico" -> "image/x-icon"
            "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "ttf" -> "font/ttf"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }

    /** Put the wallet's page script into an app's page, right
     * after its <head> — the desktop's injection point. */
    private fun injectAppScripts(html: String, manifest: MiniApps.Manifest): String {
        val script = "<script>" + MiniApps.bridgeScript(
            manifest, appSyncedJson ?: "null", manifest.bestWithController) + "</script>"
        val head = html.indexOf("<head", ignoreCase = true)
        if (head >= 0) {
            val close = html.indexOf('>', head)
            if (close >= 0) {
                return html.substring(0, close + 1) + script + html.substring(close + 1)
            }
        }
        return script + html
    }

    /** The Java side of `window.orien`: `ask` is the desktop's
     * synchronous question (its answer envelope comes back as
     * text); `post` carries the app's saved data and its ready
     * note. */
    private inner class AppJsBridge(val appId: String) {
        @android.webkit.JavascriptInterface
        fun ask(body: String): String = handleAppAsk(appId, body)

        @android.webkit.JavascriptInterface
        fun post(path: String, body: String) {
            if (path == "/__orien/data") saveAppData(appId, body)
            // "/__orien/ready" needs nothing here: the app is
            // already on screen (the desktop hides its webview
            // until ready; Android shows it from the first paint).
        }
    }

    /** Keep one app's saved data: on this phone always, and
     * with the account when signed in (the bridge answers
     * signedIn=false otherwise and nothing is sent). */
    private fun saveAppData(id: String, body: String) {
        if (body.length > MiniApps.MOST_SAVED) return
        val kept = try { JSONObject(body) } catch (_: Exception) { return }
        val data = kept.optJSONObject("data") ?: return
        val changed = kept.optLong("changed")
        writeAppText(id, "data.json", kept.toString())
        background({
            parse(OrienBridge.nativeAppDataSave(dir(), id, data.toString(), changed))
        }) { }
    }

    // ---- the asks: what an app may ask, and the prompts

    private fun handleAppAsk(appId: String, body: String): String {
        val manifest = manifestOf(appId) ?: return askRefused("This app is not installed.")
        val question = try { JSONObject(body) } catch (_: Exception) {
            return askRefused("Orien Wallet does not know that question.")
        }
        return when {
            question.has("signIn") -> {
                if (!manifest.may("signIn")) {
                    askRefused("This app does not have the \"signIn\" permission.")
                } else {
                    appAskSignIn(manifest, question.optString("signIn"))
                }
            }
            question.has("pay") -> {
                val pay = question.optJSONObject("pay")
                    ?: return askRefused("Orien Wallet does not know that question.")
                if (!manifest.may("pay")) {
                    askRefused("This app does not have the \"pay\" permission.")
                } else {
                    appAskPay(manifest, pay)
                }
            }
            question.has("score") -> {
                val score = question.optJSONObject("score")
                    ?: return askRefused("Orien Wallet does not know that question.")
                if (!manifest.may("leaderboard")) {
                    askRefused("This app does not have the \"leaderboard\" permission.")
                } else {
                    appAskScore(manifest, score)
                }
            }
            question.has("board") -> {
                val board = question.optJSONObject("board")
                    ?: return askRefused("Orien Wallet does not know that question.")
                if (!manifest.may("leaderboard")) {
                    askRefused("This app does not have the \"leaderboard\" permission.")
                } else {
                    appAskBoard(manifest, board)
                }
            }
            question.has("account") -> {
                if (!manifest.may("leaderboard")) {
                    askRefused("This app does not have the \"leaderboard\" permission.")
                } else {
                    appAskAccount(manifest)
                }
            }
            // The folder permission is the one desktop feature
            // this wallet does not carry (PROTOCOL §43): the
            // answer is an honest no, never a fake folder.
            question.has("folder") -> askRefused(tr("app_folder_unsupported"))
            else -> askRefused("Orien Wallet does not know that question.")
        }
    }

    /** Show a question over the running app and wait for the
     * person's answer (the desktop's `aside`, on the bridge
     * thread). [build] fills the card and answers through the
     * lambda it is given. */
    private fun appPrompt(
        manifest: MiniApps.Manifest,
        build: (LinearLayout, (String) -> Unit) -> Unit
    ): String {
        val outcome = AskOutcome()
        runOnUiThread {
            if (screen != Screen.APP_RUN) {
                outcome.envelope = askRefused("The app is not open.")
                outcome.latch.countDown()
                return@runOnUiThread
            }
            appPromptOutcome = outcome
            showAppPromptCard(manifest) { col ->
                build(col) { envelope ->
                    if (appPromptOutcome == outcome) appPromptOutcome = null
                    closeAppPrompt()
                    outcome.envelope = envelope
                    outcome.latch.countDown()
                }
            }
        }
        val answered = outcome.latch.await(10, TimeUnit.MINUTES)
        if (!answered || outcome.envelope == null) {
            runOnUiThread {
                if (appPromptOutcome == outcome) {
                    appPromptOutcome = null
                    closeAppPrompt()
                }
            }
            return askRefused("The person did not answer.")
        }
        return outcome.envelope!!
    }

    /** The prompt card over the app: dimmed app behind, the
     * app's name on top, [build]'s rows under it. UI thread. */
    private fun showAppPromptCard(manifest: MiniApps.Manifest, build: (LinearLayout) -> Unit) {
        closeAppPrompt()
        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(android.graphics.Color.argb(150, 0, 0, 0))
        val cardCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        val scroll = android.widget.ScrollView(this)
        scroll.addView(cardCol)
        overlay.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply { leftMargin = dp(20); rightMargin = dp(20) })
        title(cardCol, manifest.name, 20f)
        build(cardCol)
        (window.decorView as ViewGroup).addView(overlay, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        appPromptOverlay = overlay
    }

    private fun closeAppPrompt() {
        appPromptOverlay?.let { overlay ->
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        appPromptOverlay = null
    }

    private fun appAskSignIn(manifest: MiniApps.Manifest, nonce: String): String {
        if (nonce.isEmpty() || nonce.length > 200) {
            return askRefused("signIn needs a nonce from your server (up to 200 characters).")
        }
        val verdict = appPrompt(manifest) { col, answer ->
            body(col, trf("app_signin_body", manifest.name), SECONDARY, 15.5f)
            button(col, tr("sign_in"), filled = true) { answer(ASK_APPROVED) }
            button(col, tr("cancel"), filled = false) { answer(askRefused("The person said no.")) }
        }
        if (verdict != ASK_APPROVED) return verdict
        val reply = parse(OrienBridge.nativeSignInProof(dir(), MiniApps.origin(manifest.id), nonce))
        if (!reply.optBoolean("ok")) {
            return askRefused(reply.optString("error", "Sign-in failed."))
        }
        return askOk(JSONObject()
            .put("address", reply.optString("address"))
            .put("proof", reply.optString("proof")))
    }

    /** The sign-in proof a payment's nonce asks for, merged
     * into its answer (the desktop's pay-with-sign-in). */
    private fun signInPart(manifest: MiniApps.Manifest, nonce: String): JSONObject? {
        val reply = parse(OrienBridge.nativeSignInProof(dir(), MiniApps.origin(manifest.id), nonce))
        if (!reply.optBoolean("ok")) return null
        return JSONObject()
            .put("address", reply.optString("address"))
            .put("proof", reply.optString("proof"))
    }

    private fun appAskPay(manifest: MiniApps.Manifest, pay: JSONObject): String {
        val to = pay.optString("to")
        val amount = pay.optString("amount")
        val memo = pay.optString("memo")
        val nonce = if (pay.isNull("nonce")) null else pay.optString("nonce")
        val order = if (pay.isNull("order")) null else pay.optString("order")
        val currency = pay.optString("currency", "ORN").uppercase()
        if (nonce != null && !manifest.may("signIn")) {
            return askRefused("This app does not have the \"signIn\" permission.")
        }
        if (order != null && !MiniApps.validOrder(order)) {
            return askRefused("An order is up to 120 characters, on one line.")
        }
        if (!MiniApps.validMemo(memo)) {
            return askRefused("A memo is up to 120 characters.")
        }
        return when (currency) {
            "ORN" -> appPayOrn(manifest, to, amount, memo, nonce, order)
            "SOL", "USDC" -> appPaySolana(manifest, currency, to, amount, memo, nonce)
            else -> askRefused("currency is \"ORN\", \"SOL\" or \"USDC\".")
        }
    }

    /** An ORN app payment: prompt with the fee, send, wait for
     * final, then the receipt when the app named an order —
     * the desktop's pay, step for step. */
    private fun appPayOrn(
        manifest: MiniApps.Manifest,
        to: String,
        amount: String,
        memo: String,
        nonce: String?,
        order: String?
    ): String {
        if (!Regex("^[0-9a-fA-F]{64}$").matches(to)) {
            return askRefused("pay needs an Orien address (64 letters and digits).")
        }
        val units = ornToUnits(amount)
            ?: return askRefused("pay needs an amount, as a string such as \"12.5\".")
        val balance = parse(OrienBridge.nativeGetBalance())
        if (!balance.optBoolean("ok")) {
            return askRefused(balance.optString("error", "The balance could not be read."))
        }
        val seqBefore = balance.optLong("seq")
        val spendableBefore = balance.optString("spendableUnits", "0")
        val fee = FeeMath.feeUnits(BigInteger(units))
        if (BigInteger(spendableBefore) < BigInteger(units) + fee) {
            return askRefused("Not enough ORN for this payment and its fee.")
        }
        val verdict = appPrompt(manifest) { col, answer ->
            body(col, trf("app_pay_title", manifest.name), PRIMARY, 17f)
            body(col, tr("to_label"), MUTED, 14.5f)
            body(col, to.lowercase(), PRIMARY, 14.5f)
            body(col, tr("amount_row"), MUTED, 14.5f)
            body(col, trf("orn_fmt", formatOrn(units)), PRIMARY, 18f)
            if (memo.isNotEmpty()) {
                body(col, tr("memo_label"), MUTED, 14.5f)
                body(col, memo, PRIMARY, 15f)
            }
            if (order != null) {
                body(col, tr("order_label"), MUTED, 14.5f)
                body(col, order, PRIMARY, 15f)
            }
            body(col, tr("network_fee"), MUTED, 14.5f)
            body(col, trf("orn_fmt", formatOrn(fee.toString())), PRIMARY, 16f)
            if (nonce != null) body(col, tr("app_pay_signsin"), SECONDARY, 14.5f)
            button(col, tr("pay_btn"), filled = true) { answer(ASK_APPROVED) }
            button(col, tr("cancel"), filled = false) { answer(askRefused("The person said no.")) }
        }
        if (verdict != ASK_APPROVED) return verdict
        val sent = parse(OrienBridge.nativeSend(to.lowercase(), units))
        if (!sent.optBoolean("ok")) {
            return askRefused(sent.optString("error", "The payment did not go through."))
        }
        var seq = -1L
        var feeUnits = fee.toString()
        when (sent.optString("status")) {
            "final" -> {
                seq = sent.optLong("seq")
                feeUnits = sent.optString("feeUnits", feeUnits)
            }
            "blocked" -> return askRefused(
                "An earlier payment has to finish first; nothing was sent.")
            "pending" -> {
                // The Sending screen's own wait, on this thread:
                // poll the payment's state until it proves final.
                val address = walletAddress
                    ?: return askRefused("The payment is on its way.")
                var waited = 0L
                while (waited < 90_000) {
                    Thread.sleep(1_500)
                    waited += 1_500
                    val state = parse(OrienBridge.nativePaymentState(
                        address, seqBefore, units, spendableBefore))
                    if (!state.optBoolean("ok")) continue
                    when (state.optString("state")) {
                        "final" -> {
                            seq = seqBefore
                            break
                        }
                        "gone" -> return askRefused(
                            "A checkpoint cancelled the payment; nothing moved.")
                    }
                }
                if (seq < 0) {
                    return askRefused(
                        "The payment is still on its way; it is not final yet.")
                }
            }
            else -> return askRefused("The payment did not go through.")
        }
        // The receipt (1.12.0): this app, this order, this exact
        // payment — recorded on Orien Network once it is final.
        var receipt = false
        if (order != null) {
            var attempts = 0
            while (attempts < 3 && !receipt) {
                attempts++
                val proof = parse(OrienBridge.nativeSignInProof(
                    dir(), MiniApps.origin(manifest.id),
                    MiniApps.receiptNonce(seq, order)))
                if (!proof.optBoolean("ok")) break
                val bodyJson = JSONObject()
                    .put("proof", proof.optString("proof"))
                    .put("to", to.lowercase())
                    .put("amount", units)
                    .put("memo", memo)
                val posted = parse(OrienBridge.nativeAppReceipt(manifest.id, bodyJson.toString()))
                if (posted.optBoolean("ok")) {
                    receipt = true
                } else if (posted.optString("error").startsWith("refused:")) {
                    break
                } else if (attempts < 3) {
                    Thread.sleep(2_000)
                }
            }
        }
        val answer = JSONObject()
            .put("currency", "ORN")
            .put("from", walletAddress ?: "")
            .put("to", to.lowercase())
            .put("amount", formatOrn(units))
            .put("fee", formatOrn(feeUnits))
            .put("seq", seq)
        if (order != null) {
            answer.put("order", order)
            answer.put("receipt", receipt)
        }
        if (nonce != null) {
            val part = signInPart(manifest, nonce)
                ?: return askRefused("The payment went through, but sign-in failed.")
            answer.put("address", part.optString("address"))
            answer.put("proof", part.optString("proof"))
        }
        return askOk(answer)
    }

    /** A SOL or USDC app payment from the wallet's own Solana
     * account (1.11.0): quoted with its network fee (and the
     * one-time USDC-account rent when it applies) BEFORE the
     * prompt, the app's memo riding under Solana's Memo
     * program, answered once Solana confirms it. */
    private fun appPaySolana(
        manifest: MiniApps.Manifest,
        currency: String,
        to: String,
        amount: String,
        memo: String,
        nonce: String?
    ): String {
        val isWallet = parse(OrienBridge.nativeSolanaIsWallet(to))
        if (!isWallet.optBoolean("wallet")) {
            return askRefused("The app asked to pay an address that is not a Solana wallet.")
        }
        val status = parse(OrienBridge.nativeSolanaStatus(dir()))
        val from = status.optString("address")
        if (from.isEmpty()) return askRefused("This wallet has no Solana account.")
        val balances = fetchSolanaBalancesSync(from)
            ?: return askRefused("Solana could not be reached.")
        val lamports = BigInteger(balances.optString("lamports", "0"))
        val feeLamports = BigInteger.valueOf(5_000)
        var createAta = false
        var rentLamports = BigInteger.ZERO
        var destAccount: String? = null
        val amountUnits: BigInteger
        if (currency == "SOL") {
            amountUnits = Solana.parseSol(amount)
                ?: return askRefused("pay needs an amount, as a string such as \"12.5\".")
            if (lamports < amountUnits + feeLamports) {
                return askRefused("Not enough SOL for this payment and its fee.")
            }
        } else {
            amountUnits = Solana.parseUsdc(amount)
                ?: return askRefused("pay needs an amount, as a string such as \"12.5\".")
            val usdcMicro = BigInteger(balances.optString("usdcMicro", "0"))
            if (usdcMicro < amountUnits) {
                return askRefused("Not enough USDC for this payment.")
            }
            val account = fetchSolanaTokenAccountSync(to)
            if (account == null) {
                createAta = true
                rentLamports = BigInteger.valueOf(2_039_280)
            } else {
                destAccount = account.first
            }
            if (lamports < feeLamports + rentLamports) {
                return askRefused("Not enough SOL for the network fee.")
            }
        }
        val verdict = appPrompt(manifest) { col, answer ->
            body(col, trf("app_pay_title", manifest.name), PRIMARY, 17f)
            body(col, tr("to_label"), MUTED, 14.5f)
            body(col, to, PRIMARY, 14.5f)
            body(col, tr("amount_row"), MUTED, 14.5f)
            body(col, "$amount $currency", PRIMARY, 18f)
            body(col, tr("from_label"), MUTED, 14.5f)
            body(col, from, PRIMARY, 14.5f)
            if (memo.isNotEmpty()) {
                body(col, tr("memo_label"), MUTED, 14.5f)
                body(col, memo, PRIMARY, 15f)
            }
            body(col, tr("network_fee"), MUTED, 14.5f)
            body(col, "${Solana.formatSol(feeLamports)} SOL", PRIMARY, 16f)
            if (createAta) {
                body(col, trf("sol_ata_note", Solana.formatSol(rentLamports)), SECONDARY, 14f)
            }
            if (nonce != null) body(col, tr("app_pay_signsin"), SECONDARY, 14.5f)
            button(col, tr("pay_btn"), filled = true) { answer(ASK_APPROVED) }
            button(col, tr("cancel"), filled = false) { answer(askRefused("The person said no.")) }
        }
        if (verdict != ASK_APPROVED) return verdict
        val blockhashReply = solanaRpcSync(Solana.blockhashRequest())
        val blockhash = blockhashReply?.optJSONObject("result")
            ?.optJSONObject("value")?.optString("blockhash")
            ?: return askRefused("Solana could not be reached.")
        val built = if (currency == "SOL") {
            parse(OrienBridge.nativeSolanaBuildSolTxMemo(
                dir(), to, amountUnits.toString(), blockhash, memo))
        } else {
            parse(OrienBridge.nativeSolanaBuildUsdcTxMemo(
                dir(), to, amountUnits.toString(), blockhash,
                destAccount ?: "", createAta, memo))
        }
        if (!built.optBoolean("ok")) {
            return askRefused(solErrorText(built.optString("error")))
        }
        val sendReply = solanaRpcSync(Solana.sendRequest(built.optString("txBase64")))
        val sendError = sendReply?.optJSONObject("error")
        if (sendReply == null || sendError != null) {
            return askRefused(sendError?.optString("message") ?: "Solana could not be reached.")
        }
        val signature = sendReply.opt("result")?.toString()
            ?: return askRefused("Solana could not be reached.")
        // Wait for Solana's word on it (the desktop waits too):
        // finalized or confirmed answers the pay; the wait
        // giving up answers "pending", never a fake success.
        var state = "pending"
        var waited = 0L
        while (waited < 60_000) {
            val statusReply = solanaRpcSync(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"getSignatureStatuses\"," +
                    "\"params\":[[\"$signature\"],{\"searchTransactionHistory\":true}]}")
            val value = statusReply?.optJSONObject("result")
                ?.optJSONArray("value")?.optJSONObject(0)
            if (value != null) {
                if (!value.isNull("err")) {
                    return askRefused("The payment failed on Solana.")
                }
                val confirmation = value.optString("confirmationStatus")
                if (confirmation == "finalized" || confirmation == "confirmed") {
                    state = confirmation
                    break
                }
            }
            Thread.sleep(1_500)
            waited += 1_500
        }
        val answer = JSONObject()
            .put("currency", currency)
            .put("from", from)
            .put("to", to)
            .put("amount", if (currency == "SOL") {
                Solana.formatSol(amountUnits)
            } else {
                Solana.formatUsdc(amountUnits)
            })
            .put("fee", Solana.formatSol(feeLamports))
            .put("memo", memo)
            .put("signature", signature)
            .put("state", state)
        if (nonce != null) {
            val part = signInPart(manifest, nonce)
                ?: return askRefused("The payment went through, but sign-in failed.")
            answer.put("address", part.optString("address"))
            answer.put("proof", part.optString("proof"))
        }
        return askOk(answer)
    }

    private fun appAskScore(manifest: MiniApps.Manifest, ask: JSONObject): String {
        val board = ask.optString("board", "main")
        if (!MiniApps.validBoard(board)) {
            return askRefused("A board's name is 1 to 24 lowercase letters, digits and dashes.")
        }
        if (!boardSignedIn) {
            return askOk(JSONObject().put("posted", false).put("signedIn", false))
        }
        val reply = parse(OrienBridge.nativeAppScorePost(
            dir(), manifest.id, board, ask.optLong("score")))
        if (!reply.optBoolean("ok")) {
            return askRefused(reply.optString("error", "The score could not be posted."))
        }
        if (!reply.optBoolean("signedIn")) {
            return askOk(JSONObject().put("posted", false).put("signedIn", false))
        }
        val posted = reply.optJSONObject("posted") ?: JSONObject()
        return askOk(posted)
    }

    private fun appAskBoard(manifest: MiniApps.Manifest, ask: JSONObject): String {
        val board = ask.optString("board", "main")
        if (!MiniApps.validBoard(board)) {
            return askRefused("A board's name is 1 to 24 lowercase letters, digits and dashes.")
        }
        val limit = ask.optLong("limit", 10).coerceIn(1, 100)
        val reply = parse(OrienBridge.nativeAppScores(dir(), manifest.id, board, limit))
        if (!reply.optBoolean("ok")) {
            return askRefused(reply.optString("error", "The board could not be read."))
        }
        val boardJson = reply.optJSONObject("board") ?: JSONObject()
        return askOk(shownBoard(boardJson))
    }

    /** A board as an app is shown it (the desktop's
     * `shown_board`): pictures made whole, the account handle
     * kept back. */
    private fun shownBoard(board: JSONObject): JSONObject {
        val out = JSONObject(board.toString())
        fun fix(entry: JSONObject?) {
            if (entry == null) return
            entry.remove("handle")
            val picture = entry.optString("picture")
            if (picture.startsWith("/")) {
                entry.put("picture", MiniApps.MARKET_BASE + picture)
            }
        }
        val top = out.optJSONArray("top")
        if (top != null) {
            for (i in 0 until top.length()) fix(top.optJSONObject(i))
        }
        fix(out.optJSONObject("you"))
        return out
    }

    /** The leaderboard sign-in ask: signed in, it answers at
     * once; signed out, the prompt offers the sign-in screen —
     * and this ask waits across it, the app still open behind
     * (the WebView is kept, as the Browser's is). */
    private fun appAskAccount(manifest: MiniApps.Manifest): String {
        if (boardSignedIn) {
            return askOk(JSONObject().put("signedIn", true))
        }
        val outcome = AskOutcome()
        runOnUiThread {
            if (screen != Screen.APP_RUN) {
                outcome.envelope = askOk(JSONObject().put("signedIn", false))
                outcome.latch.countDown()
                return@runOnUiThread
            }
            showAppPromptCard(manifest) { col ->
                body(col, tr("board_signin_body"), SECONDARY, 15.5f)
                button(col, tr("sign_in"), filled = true) {
                    pendingAppAccount = outcome
                    closeAppPrompt()
                    signInReturnScreen = Screen.APP_RUN
                    showNetworkSignIn()
                }
                button(col, tr("cancel"), filled = false) {
                    closeAppPrompt()
                    outcome.envelope = askOk(JSONObject().put("signedIn", false))
                    outcome.latch.countDown()
                }
            }
        }
        outcome.latch.await(10, TimeUnit.MINUTES)
        return outcome.envelope ?: askOk(JSONObject().put("signedIn", false))
    }

    /** Back from the sign-in detour: the app is still there;
     * its waiting ask hears the person signed in. */
    private fun resumeAppAfterSignIn() {
        val id = appRunId
        if (id == null) {
            showNetworkAccount()
            return
        }
        showAppRun(id, resume = true)
        pendingAppAccount?.let { outcome ->
            outcome.envelope = askOk(JSONObject().put("signedIn", true))
            outcome.latch.countDown()
            pendingAppAccount = null
        }
    }

    /** The prompt's "yes" — not an envelope; the caller does
     * the work, then answers. */
    private val ASK_APPROVED = "approved"

    // ------------------------------------------------------------ browser (§21)

    // ------------------------------------------------------------ browser (§21)

    /** The one WebView, kept for the app's whole lifetime so its
     * page and history survive the screen rebuilds every
     * navigation causes in this app. A viewer for the official
     * site ONLY: JavaScript is on (the site needs it), but there
     * is deliberately NO JavaScript bridge and no wallet access —
     * pages get no handle on the app at all. */
    private fun browser(): WebView {
        browserView?.let { return it }
        val web = WebView(this)
        configureBrowserWebView(web)
        web.loadUrl("https://orien.network")
        browserView = web
        return web
    }

    /** The settings + clients every browser WebView gets — the
     * main view and any popup (§24) behave identically: the site
     * stays a viewer (NO JavaScript bridge, no wallet access),
     * links route through [routeBrowserUrl], and the chrome
     * client below supplies the platform services a plain
     * WebViewClient never did — file choosers, JS dialogs and
     * popup windows. Before §24 there was no WebChromeClient at
     * all, so the site's file inputs did nothing (the owner's
     * "Tambah banner gabisa diklik"), its confirm dialogs never
     * appeared ("hapus pesan ga jalan" — the delete flow waits
     * on a confirm that never came) and window.open went
     * nowhere. */
    private fun configureBrowserWebView(web: WebView) {
        @Suppress("SetJavaScriptEnabled")
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.setSupportMultipleWindows(true)
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.webViewClient = browserClient()
        web.webChromeClient = browserChromeClient()
    }

    private fun browserClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            routeBrowserUrl(request.url)

        @Deprecated("The pre-API-24 callback; the request overload covers current devices.")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            routeBrowserUrl(Uri.parse(url))

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            paintBrowserChrome()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            paintBrowserChrome()
        }
    }

    private fun browserChromeClient(): WebChromeClient = object : WebChromeClient() {

        // ---- file uploads: the page's <input type=file> ----
        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams
        ): Boolean {
            // A new request supersedes a pending one — the page
            // has moved on, so the old callback is cancelled,
            // never left hanging.
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = filePathCallback
            // The page asked for the camera itself (capture):
            // honour that first; if no camera route exists, fall
            // through to the picker rather than failing silently.
            if (fileChooserParams.isCaptureEnabled && launchCapture()) {
                return true
            }
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = ChooserFiles.pickerMime(fileChooserParams.acceptTypes)
                putExtra(
                    Intent.EXTRA_ALLOW_MULTIPLE,
                    ChooserFiles.wantsMultiple(fileChooserParams.mode)
                )
            }
            return try {
                expectingInternalReturn = true
                startActivityForResult(intent, REQ_FILE)
                true
            } catch (_: Exception) {
                fileChooserCallback = null
                false
            }
        }

        // ---- JS dialogs: alert / confirm / prompt ----
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            if (isFinishing) return false
            val dialog = AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton(tr("ok")) { _, _ -> result.confirm() }
                .setOnCancelListener { result.confirm() }
                .create()
            dialog.show()
            themeJsDialog(dialog)
            return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            if (isFinishing) return false
            val dialog = AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton(tr("ok")) { _, _ -> result.confirm() }
                .setNegativeButton(tr("cancel")) { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .create()
            dialog.show()
            themeJsDialog(dialog)
            return true
        }

        override fun onJsPrompt(
            view: WebView, url: String, message: String,
            defaultValue: String?, result: JsPromptResult
        ): Boolean {
            if (isFinishing) return false
            val input = EditText(this@MainActivity).apply {
                setText(defaultValue ?: "")
                setTextColor(PRIMARY)
                setHintTextColor(MUTED)
                setSelection(text.length)
            }
            val dialog = AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setView(input)
                .setPositiveButton(tr("ok")) { _, _ -> result.confirm(input.text.toString()) }
                .setNegativeButton(tr("cancel")) { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .create()
            dialog.show()
            themeJsDialog(dialog)
            return true
        }

        // ---- popup windows: window.open inside the Browser ----
        override fun onCreateWindow(
            view: WebView, isDialog: Boolean, isUserGesture: Boolean,
            resultMsg: Message
        ): Boolean {
            val popup = WebView(this@MainActivity)
            configureBrowserWebView(popup)
            browserPopups.add(popup)
            browserWebSlot?.addView(
                popup,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: run {
                closeBrowserPopup(popup)
                return false
            }
            transport.webView = popup
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            closeBrowserPopup(window)
        }
    }

    /** The JS dialogs wear the app theme's button colours (§24)
     * — the dialog frame itself is the platform's. */
    private fun themeJsDialog(dialog: AlertDialog) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(ACCENT)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(SECONDARY)
    }

    /** Camera capture for a page file input that asked for it
     * (§24): the photo lands in a MediaStore row this app
     * created, so no storage permission and no FileProvider are
     * needed — the camera app writes through the granted
     * content URI, and the same URI is what the page's input
     * receives. Returns false when no capture route exists
     * (insert refused, no camera app); the caller falls back to
     * the document picker. */
    private fun launchCapture(): Boolean {
        val uri = try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "orien-${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Orien")
                }
            }
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (_: Exception) {
            null
        } ?: return false
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (intent.resolveActivity(packageManager) == null) {
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            return false
        }
        pendingCapture = uri
        return try {
            expectingInternalReturn = true
            startActivityForResult(intent, REQ_FILE)
            true
        } catch (_: Exception) {
            pendingCapture = null
            false
        }
    }

    /** Close one popup window (§24): off the stack, out of the
     * frame, destroyed. Closing the main view is not a thing —
     * it is not on the stack. */
    private fun closeBrowserPopup(popup: WebView) {
        if (!browserPopups.remove(popup)) return
        (popup.parent as? ViewGroup)?.removeView(popup)
        popup.destroy()
        paintBrowserChrome()
    }

    /** Where a tapped link goes (§21): orien.network and its
     * subdomains stay inside the WebView; anything else is handed
     * to the system browser. Returns the shouldOverrideUrlLoading
     * verdict — true when the WebView must NOT load the URL. */
    private fun routeBrowserUrl(uri: Uri): Boolean {
        val host = uri.host?.lowercase()
        if (host != null && (host == "orien.network" || host.endsWith(".orien.network"))) {
            return false
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            toast(tr("no_app_link"))
        }
        return true
    }

    private fun paintBrowserChrome() {
        val web = browserView ?: return
        browserHost?.text = try {
            Uri.parse(web.url ?: "").host
        } catch (_: Exception) {
            null
        } ?: "orien.network"
        browserBackBtn?.isEnabled = web.canGoBack()
        browserForwardBtn?.isEnabled = web.canGoForward()
    }

    /** The Browser tab: a URL bar (back / forward / reload + the
     * current host) over the WebView, with the tab bar pinned
     * below like every tab root. The in-app Back button walks the
     * WebView's own history first (onBackPressed). */
    private fun showBrowser() {
        loadTheme()
        loadLanguage()
        screen = Screen.BROWSER
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppBackground(appTheme)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        fun navBtn(label: String, action: () -> Unit): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 17f
            setTextColor(ACCENT)
            background = GradientDrawable().apply {
                setColor(INSET)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }
            setOnClickListener { action() }
        }
        browserBackBtn = navBtn("◀") {
            browser().goBack()
            paintBrowserChrome()
        }
        bar.addView(browserBackBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            rightMargin = dp(6)
        })
        browserForwardBtn = navBtn("▶") {
            browser().goForward()
            paintBrowserChrome()
        }
        bar.addView(browserForwardBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            rightMargin = dp(6)
        })
        bar.addView(navBtn("⟳") { browser().reload() }, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            rightMargin = dp(10)
        })
        browserHost = TextView(this).apply {
            text = "orien.network"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(SECONDARY)
        }
        bar.addView(browserHost, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        // §24: the WebView lives in a frame now — popup windows
        // the page opens stack on top of it in the same slot,
        // and a screen rebuild re-attaches both, main view first.
        val slot = FrameLayout(this)
        browserWebSlot = slot
        val web = browser()
        (web.parent as? ViewGroup)?.removeView(web)
        slot.addView(web, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        for (popup in browserPopups) {
            (popup.parent as? ViewGroup)?.removeView(popup)
            slot.addView(popup, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        root.addView(slot, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        // §23: no tab bar under the Browser any more — it is a
        // Home sub-screen now (Home's Browser entry opens it),
        // and system Back returns to Home (NavGraph unchanged).
        setContentView(root)
        paintBrowserChrome()
    }

    // §37 (v0.9.2): the §36 showBrowserAt helper is GONE with
    // its only caller — the Home menu's Articles button, which
    // the owner's correction took out of the menu. The Browser
    // itself is untouched: Home's Browser entry and the menu's
    // Apps item still open it exactly as before.

    // ------------------------------------------------------------ home (My PCoin layout)

    private fun showHome() {
        addingWallet = false
        show(Screen.HOME, secure = false) { col ->
            // Pull-to-refresh spinner (hidden unless a pull fired).
            homePullBar = ProgressBar(this).apply {
                isIndeterminate = true
                visibility = View.GONE
            }
            col.addView(homePullBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(6) })

            // Top row (§19, the owner's chosen layout): the wallet
            // pill on the left — the active wallet's label and a
            // truncated address; tapping it opens the Wallets
            // switcher (§21) — and compact buttons on the right.
            val address = walletAddress ?: ""
            val walletLabel = walletEntries.firstOrNull { it.id == activeWalletId }?.label ?: ""
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                // §23 touch pass: the pill is a primary tap
                // target — padded to a comfortable ~48dp tall.
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener { showWallets() }
            }
            if (walletLabel.isNotEmpty()) {
                pill.addView(TextView(this).apply {
                    text = walletLabel
                    textSize = 15.5f
                    setTextColor(PRIMARY)
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, 0, dp(8), 0)
                })
            }
            pill.addView(TextView(this).apply {
                text = if (address.length > 12) "${address.take(6)}…${address.takeLast(4)}" else address
                textSize = 15.5f
                typeface = Typeface.MONOSPACE
                setTextColor(PRIMARY)
            })
            pill.addView(TextView(this).apply {
                text = "▾"
                textSize = 12.5f
                setTextColor(ACCENT)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(8), 0, 0, 0)
            })
            topRow.addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            topRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            // §23: Activity no longer sits in this header — the
            // owner moved it into the Market section's header row
            // (Activity — Market — QR, below). The header keeps
            // the wallet pill and the Settings gear (now a full
            // 48dp touch target).
            val gear = Button(this).apply {
                text = "⚙"
                textSize = 19f
                setTextColor(SECONDARY)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                setOnClickListener { showSettings() }
            }
            topRow.addView(gear, LinearLayout.LayoutParams(dp(48), dp(48)))
            col.addView(topRow)

            // Status line: dot + text. §24: the Refresh button
            // that used to end this row is gone, and tapping the
            // status no longer refreshes either — pull-to-refresh
            // is the ONLY manual refresh gesture now, and the
            // hint line under "Updated …" below says so.
            val statusRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // §41: top padding 10→6dp — part of Home's
                // ride-higher pass (see show()).
                setPadding(0, dp(6), 0, dp(4))
            }
            homeStatusDot = TextView(this).apply {
                text = "●"
                textSize = 12f
                setTextColor(MUTED)
                setPadding(0, 0, dp(6), 0)
            }
            homeStatusText = TextView(this).apply {
                text = "…"
                textSize = 15f
                setTextColor(SECONDARY)
            }
            statusRow.addView(homeStatusDot)
            statusRow.addView(homeStatusText, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ))
            col.addView(statusRow)

            // Pending banner slot (filled by the background refresh).
            homePendingSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            homePendingSig = null // §25: fresh slot, nothing painted yet
            col.addView(homePendingSlot)
            // §28 (owner feedback on v0.5.6, 30 Nov 04:06 WIB:
            // "Kurang naik, belum proporsional"): this spacer
            // used to take a full equal share of Home's leftover
            // height, which left a large dead gap between the
            // status line and the tagline and pushed the whole
            // tagline + balance group too low on tall screens.
            // It now takes only a quarter share — the header
            // group (tagline → balance → fiat → last trade →
            // Updated → pull hint, internal paddings unchanged)
            // rides high and tight under the status line, and
            // the leftover height is absorbed by the spacers
            // further down. Spacing only: no text, order or
            // element changed.
            // §32 (v0.6.2, owner 30 Nov 08:57 WIB: "naikin
            // sedikit posisinya"): the whole column from the
            // tagline down to the Browser card rides a little
            // higher still — this spacer's share drops to a
            // tenth and the tagline's own top padding below
            // drops 10dp → 4dp, ≈13dp less space above the
            // motto on a typical screen. The header (wallet
            // pill + status line) does not move, and no spacing
            // BETWEEN the column's elements changes.
            flexSpacer(col, 0.1f)

            // Centre: the tagline, then the big balance and its
            // USD estimate. The big number is the EFFECTIVE
            // balance — the quorum-agreed figure (checkpoint +
            // in-hour final deltas), as the CLI headlines it.
            // §27 (owner order, 30 Nov 03:03 WIB): the tagline
            // "Built for the Quantum Age" moved from the bottom
            // of Home to directly ABOVE the balance amount; it
            // is a brand line and stays in English in every
            // language (Strings key "tagline").
            // §37 (v0.9.2): the header group speaks in the
            // desktop reference's serif — the tagline, the fiat
            // estimate, the last-trade line, the Updated line
            // and the pull hint in serif italic, the big balance
            // itself in bold serif. Home-only styling: these
            // views exist nowhere else.
            col.addView(TextView(this).apply {
                text = tr("tagline")
                textSize = 13f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            })
            homeBalance = TextView(this).apply {
                text = tr("orn_unknown")
                // §38 (v0.9.3): 33sp, down from 38 — on the
                // owner's phone the 38sp number dominated the
                // whole screen ("Bikin lebih proporsional",
                // 1 Dec 22:52 WIB); at 33 it balances with
                // the blocks below, as in the reference.
                textSize = 33f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            }
            col.addView(homeBalance)
            homeUsd = TextView(this).apply {
                textSize = 17f
                setTextColor(SECONDARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }
            col.addView(homeUsd)
            // The last-trade reference (§23): while the headline
            // follows the live best ask, the last completed swap's
            // price stays visible here, smaller and quieter.
            // paintFiat fills it (and hides it when the headline
            // already IS the last trade).
            homeLastTrade = TextView(this).apply {
                textSize = 13.5f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }
            col.addView(homeLastTrade)
            // §27 (owner order, 30 Nov 03:05 WIB): the pill that
            // sat here — "includes +X ORN arrived this hour ·
            // settles at the next checkpoint" and its sibling
            // states — is REMOVED entirely: the view, its wrapper
            // and the applyBalance paint block are all gone. The
            // outgoing-send pending banner above is a different
            // element and stays.
            homeUpdated = TextView(this).apply {
                textSize = 14f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }
            col.addView(homeUpdated)
            // §24: the pull hint — with the Refresh button gone,
            // this small muted line is how the gesture is
            // discovered. A label, not a button: no click
            // handler, no background, nothing to tap.
            col.addView(TextView(this).apply {
                text = tr("pull_hint")
                textSize = 13f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, dp(12))
            })

            // The three wide action pills (§37, v0.9.2): the
            // desktop reference's Receive / Send / Swap boxes
            // under the balance group — a gold glyph over its
            // label, centred in an equal-share card. §38
            // (v0.9.3): the pills stand ~63dp tall now, down
            // from ~88 — the owner's phone showed them
            // stretched ("Bikin lebih proporsional") — still
            // well past the 48dp touch minimum. They are the
            // ONLY Send / Receive / Swap doors on Home: the
            // action menu below (§38: Exchange / Apps only;
            // §40: Referrals / Apps) no longer repeats Send
            // and Receive — the owner
            // flagged the duplication on his real phone
            // (1 Dec 22:52 WIB: "Perbaiki send receive. Masa
            // ada 2 di home.").
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            // One wide pill in the reference's style (§37):
            // a gold glyph over its serif-italic label in an
            // equal-share card. Shared by the action row here
            // and the action menu below, so both affordance
            // groups are the same boxes.
            fun actionPill(row: LinearLayout, glyph: String, labelKey: String, action: () -> Unit) {
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(CARD)
                        cornerRadius = dp(18).toFloat()
                        setStroke(dp(1), CARD_STROKE)
                    }
                    // §38 (v0.9.3): vertical padding 7dp, down
                    // from 16 — with the 20sp glyph and the
                    // label the pill stands ~63dp tall, in
                    // the reference's tight proportion, and
                    // still far past the 48dp touch minimum.
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    contentDescription = tr(labelKey)
                    isClickable = true
                    setOnClickListener { action() }
                }
                cell.addView(TextView(this).apply {
                    text = glyph
                    textSize = 20f
                    setTextColor(ACCENT)
                    gravity = Gravity.CENTER
                })
                cell.addView(TextView(this).apply {
                    text = tr(labelKey)
                    textSize = 15f
                    setTextColor(PRIMARY)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, 0)
                })
                row.addView(cell, LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    if (row.childCount > 0) leftMargin = dp(10)
                })
            }
            actionPill(actionsRow, "↙", "receive") { showReceive() }
            actionPill(actionsRow, "↗", "send") { openSend() }
            actionPill(actionsRow, "⇄", "swap") { showSwap() }
            col.addView(actionsRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })

            // The Home action menu (§37, v0.9.2; §38,
            // v0.9.3): WIDE PILLS in the desktop reference's
            // style — the same boxes as the Receive / Send /
            // Swap row above (card fill, gold glyph over a
            // serif-italic label), built by the same
            // actionPill. The label is printed on the pill
            // and ONE tap navigates; there is no expansion
            // step.
            //
            // §38 (v0.9.3): the menu is ONE ROW OF TWO pills
            // (HomeMenu.ITEMS, destinations pinned by the
            // JVM check) — routed by menuNavigate below.
            // §40 (v0.9.5): the two pills are Referrals /
            // Apps — the Exchange pill duplicated the hero
            // row's Swap (one screen, two doors), so it is
            // gone and Referrals takes its place. §37
            // shipped a 2x2 grid of
            // four (Send / Receive / Exchange / Apps), which
            // put a second Send and a second Receive on Home
            // under the hero row's own; the owner flagged
            // exactly that on his real phone (1 Dec 22:52
            // WIB: "Perbaiki send receive. Masa ada 2 di
            // home."). Send and Receive live in the hero row
            // alone now; no destination was lost.
            //
            // History, so the shape makes sense: §36 (v0.9.0)
            // built this menu as a row of ROUND buttons whose
            // label expanded into a floating pill on the first
            // tap (the desktop expands on hover; a phone has
            // no hover). The owner's first §37 correction
            // (1 Dec 22:11 WIB) narrowed the round menu to
            // four items; his second (1 Dec 22:21 WIB —
            // "Tampilan menu bundar bikin jadi kaya gini" +
            // "Jadi gak bundar lagi") removed the round shape
            // altogether: the menu became pills, exactly like
            // the reference's action boxes. Articles and
            // Settings are not menu items — Settings stays on
            // the header gear above (top-right, as in the
            // reference) and the Browser row further down
            // remains the web door.
            //
            // Phone comfort (owner, 1 Dec 08:32 WIB: "Bikin ui
            // nya nyaman di hp"): each pill is half the
            // content width and ~63dp tall (§38 — past the
            // 48dp minimum), its label readable without any
            // interaction, and the row sits directly under
            // the action row, in one-thumb reach.
            fun menuNavigate(item: HomeMenuItem) {
                when (item) {
                    // §40 (v0.9.5): the Referrals pill opens
                    // the §35 Referrals screen itself — its
                    // built-in sign-in gate (the same flow as
                    // entering via Settings → Orien Network)
                    // handles a signed-out user.
                    // §41 (v0.9.6): record Home as the opener,
                    // so Back on Referrals returns here — not
                    // to Settings, its stale §35 parent.
                    HomeMenuItem.REFERRALS -> {
                        referralsFromHome = true
                        showReferrals()
                    }
                    HomeMenuItem.APPS -> showApps()
                }
            }
            val menuGrid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            var menuRow: LinearLayout? = null
            HomeMenu.ITEMS.forEachIndexed { i, item ->
                if (i % 2 == 0) {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    menuGrid.addView(row, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { if (i > 0) topMargin = dp(10) })
                    menuRow = row
                }
                actionPill(menuRow!!, item.glyph, item.labelKey) { menuNavigate(item) }
            }
            col.addView(menuGrid, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
            flexSpacer(col)

            // Market section (§23, the owner's layout order):
            // directly under the Home menu (§36; §37's wide
            // Receive/Send/Swap pills stand above the menu)
            // and above the Orien asset row. §24: the header row's
            // centred "Market" title is GONE on the owner's word
            // — the row is now just the two menus that flanked
            // it, Activity (left) and QR (right), rendered as
            // EQUAL buttons sharing the row evenly (same width,
            // same 48dp height, one symmetric gap). The section
            // shows the live market essentials inline (headline
            // price, last trade, open offers — unchanged below
            // the row), painted from cache and repainted in
            // place by the board fetches and the price poll;
            // tapping the card body opens the full Market screen.
            homeMarketSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(homeMarketSlot)
            val marketCard = card(homeMarketSlot!!)
            marketCard.setOnClickListener { showMarket() }
            val marketHead = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun marketHeadBtn(label: String, action: () -> Unit): Button =
                Button(this).apply {
                    text = label
                    isAllCaps = false
                    textSize = 14.5f
                    setTextColor(ACCENT)
                    // §37: the reference's Activity / QR pills
                    // speak in gold serif italic, like the rest
                    // of this card.
                    typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    minHeight = dp(48)
                    minWidth = dp(48)
                    setPadding(dp(14), 0, dp(14), 0)
                    background = GradientDrawable().apply {
                        setColor(INSET)
                        cornerRadius = dp(20).toFloat()
                        setStroke(dp(1), CARD_STROKE)
                    }
                    setOnClickListener { action() }
                }
            marketHead.addView(
                marketHeadBtn(tr("activity")) { showHistory() },
                LinearLayout.LayoutParams(0, dp(48), 1f)
            )
            marketHead.addView(
                marketHeadBtn(tr("qr_button")) { qrScanMode = false; showQr() },
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(8) }
            )
            marketCard.addView(marketHead)
            homeMarketPrice = TextView(this).apply {
                textSize = 17f
                setTextColor(PRIMARY)
                // §37: bold serif, as the reference's price line.
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            }
            marketCard.addView(homeMarketPrice)
            homeMarketTrade = TextView(this).apply {
                textSize = 13.5f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            marketCard.addView(homeMarketTrade)
            homeMarketOffers = TextView(this).apply {
                textSize = 13.5f
                setTextColor(SECONDARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            marketCard.addView(homeMarketOffers)
            paintHomeMarketTexts()

            // Asset list. Today it holds the one asset this wallet
            // has — ORN, tapping through to its activity; the SOL
            // row of the desktop-parity Solana phase slots into
            // this same list when it lands.
            val assets = card(col)
            val ornRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { showHistory() }
            }
            ornRow.addView(ImageView(this).apply {
                setImageResource(R.drawable.orien_logo)
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            val ornNames = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            ornNames.addView(TextView(this).apply {
                text = "Orien"
                textSize = 17.5f
                setTextColor(PRIMARY)
                // §37: the coin list speaks in the reference's
                // serif — names bold, tickers/addresses and the
                // fiat values italic, the balances upright.
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            })
            ornNames.addView(TextView(this).apply {
                text = "ORN"
                textSize = 14f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            })
            ornRow.addView(ornNames, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val ornValues = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            homeAssetBalance = TextView(this).apply {
                text = "—"
                textSize = 17.5f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                gravity = Gravity.END
            }
            ornValues.addView(homeAssetBalance)
            homeAssetUsd = TextView(this).apply {
                textSize = 14.5f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.END
            }
            ornValues.addView(homeAssetUsd)
            ornRow.addView(ornValues)
            assets.addView(ornRow)

            // The Solana row (§30, v0.6.0; unified in §39,
            // v0.9.4): the desktop-parity slot the asset list
            // always promised. It shows the ACTIVE wallet's
            // derived Solana account — its SOL balance and the
            // account's total fiat value. Since §39 the account
            // always exists (it is derived from the wallet's
            // phrase), so the row never invites a link any more.
            // Tapping opens the Solana screen. Painted
            // cache-first like everything on Home; the fetch
            // below repaints it in place.
            assets.addView(View(this).apply {
                setBackgroundColor(CARD_STROKE)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
            ).apply { topMargin = dp(8); bottomMargin = dp(8) })
            val solRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { showSolana() }
            }
            // §38 (v0.9.3): the row's icon is the REAL Solana
            // logo now — the official three-bar mark under its
            // purple → blue → green gradient, as a vector
            // drawable (res/drawable/solana_logo.xml) — in the
            // same 38dp slot the Orien row's real logo sits in.
            // The "☰" placeholder glyph that stood here since
            // §30 is gone (owner's order, 1 Dec 23:00 WIB:
            // "Logo solana juga dibikin logo aslinya kaya
            // orien").
            solRow.addView(ImageView(this).apply {
                setImageResource(R.drawable.solana_logo)
                setPadding(dp(3), dp(3), dp(3), dp(3))
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            val solNames = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            solNames.addView(TextView(this).apply {
                text = "Solana"
                textSize = 17.5f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            })
            homeSolSub = TextView(this).apply {
                text = ""
                textSize = 14f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            }
            solNames.addView(homeSolSub)
            solRow.addView(solNames, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val solValues = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            homeSolBalance = TextView(this).apply {
                text = "—"
                textSize = 17.5f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                gravity = Gravity.END
            }
            solValues.addView(homeSolBalance)
            homeSolFiat = TextView(this).apply {
                textSize = 14.5f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                gravity = Gravity.END
            }
            solValues.addView(homeSolFiat)
            solRow.addView(solValues)
            assets.addView(solRow)
            paintHomeSolFromCache()

            // Rigs card (§45, v0.9.10): Your rigs stands where
            // the §22 swap card stood — the owner's order
            // removed the offers preview ("Swap orn to sol
            // ilangin aja") and put the rigs card in its place
            // ("Yg ini taro di swap orn for sol"), with its own
            // icon, the live total over all machines in the
            // collapsed state, and the full machine list inside
            // the card when tapped ("Kalo di klik baru muncul
            // semua didalemnya"). Display only: nothing here
            // mines, pairs, renames or removes — the card reads
            // GET /rigs through the board session and paints
            // what the board answered.
            homeRigsSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            homeRigsSig = null // §25: fresh slot, nothing painted yet
            col.addView(homeRigsSlot)
            paintHomeRigs()
            fetchRigs()
            if (!rigsPollRunning) {
                rigsPollRunning = true
                swapHandler.postDelayed(rigsPoll, 10_000)
            }
            flexSpacer(col)

            // Browser entry (§23): the in-app browser lost its
            // tab when the tab bar was removed, so it lives here
            // now — a full-width entry card under the Swap card,
            // same card language, a comfortable full-row tap.
            val browserCard = card(col)
            browserCard.setOnClickListener { showBrowser() }
            val browserRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            browserRow.addView(TextView(this).apply {
                text = "◎"
                textSize = 22f
                setTextColor(ACCENT)
            })
            val browserNames = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            browserNames.addView(TextView(this).apply {
                text = tr("browser")
                textSize = 17f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            })
            browserNames.addView(TextView(this).apply {
                text = tr("browser_sub")
                textSize = 14f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            })
            browserRow.addView(browserNames, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ))
            browserRow.addView(TextView(this).apply {
                text = "›"
                textSize = 20f
                setTextColor(MUTED)
            })
            browserCard.addView(browserRow)
            flexSpacer(col)

            // Explorer entry (§34): the public network explorer
            // — validators, checkpoints, top wallets — in the
            // Browser card's exact shape, under it. Read-only
            // network data; the screen it opens starts nothing.
            val explorerCard = card(col)
            explorerCard.setOnClickListener { showExplorer() }
            val explorerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            explorerRow.addView(TextView(this).apply {
                text = "◉"
                textSize = 22f
                setTextColor(ACCENT)
            })
            val explorerNames = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            explorerNames.addView(TextView(this).apply {
                text = tr("explorer")
                textSize = 17f
                setTextColor(PRIMARY)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            })
            explorerNames.addView(TextView(this).apply {
                text = tr("explorer_sub")
                textSize = 14f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            })
            explorerRow.addView(explorerNames, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ))
            explorerRow.addView(TextView(this).apply {
                text = "›"
                textSize = 20f
                setTextColor(MUTED)
            })
            explorerCard.addView(explorerRow)
            flexSpacer(col)

            // §27 (owner orders, 30 Nov 03:05–03:07 WIB): the
            // footer that sat here is GONE in both its parts —
            // the "Epoch N · X of 5 validators answered" line
            // (its view and the applyBalance paint call are
            // removed; epoch data is still used internally
            // wherever the logic needs it) and the tagline,
            // which moved above the balance amount. The footer
            // now holds only the version line below.
            // The wallet's version (§23, the owner's companion
            // order: "Tambahin juga versi walletnya."): read from
            // the installed package at runtime — never a literal
            // in the source — so every future build labels itself
            // correctly with no code change.
            val versionName = try {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName ?: ""
            } catch (_: Exception) {
                ""
            }
            if (versionName.isNotEmpty()) {
                col.addView(TextView(this).apply {
                    text = trf("version_line", versionName)
                    textSize = 12f
                    setTextColor(MUTED)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(10), 0, dp(4))
                })
            }

            lastOrnUsd = prefs().getString("ornUsd", null)?.toDoubleOrNull()
            renderCachedHome()
            refreshHome()
            fetchSolanaHome()
            startPricePoll()
            if (!homeAutoRunning) {
                homeAutoRunning = true
                swapHandler.postDelayed(homeAutoRefresh, 20_000)
            }
        }
    }

    /** Paint the last-known public data instantly; refresh lands later. */
    private fun renderCachedHome() {
        val cached = prefs().getString(wkey("balance"), null)
        val cachedAt = prefs().getLong(wkey("balanceAt"), 0L)
        if (cached != null) {
            applyBalance(parse(cached), updatedAt = cachedAt)
        } else {
            homeUpdated?.text = tr("not_refreshed")
        }
        val pen = prefs().getString(wkey("pending"), null)
        if (pen != null) {
            paintPending(parse(pen))
        }
    }

    private fun applyBalance(result: JSONObject, updatedAt: Long) {
        if (!result.optBoolean("ok")) return
        if (!result.isNull("seq")) lastKnownSeq = result.optLong("seq")
        val proven = result.optString("provenUnits", "0")
        val spendable = optText(result, "spendableUnits")
        // The headline is the EFFECTIVE balance now — the
        // quorum-agreed current figure (checkpoint balance plus the
        // in-hour final deltas), exactly as the official CLI reports
        // it. v0.3.0 headlined the checkpoint figure alone, so a
        // payment sent minutes earlier looked as if nothing had
        // moved. Without an agreed spendable figure, fall back to
        // the checkpoint balance (§27 removed the pill that used
        // to say so underneath).
        setTextIfChanged(homeBalance, trf("orn_fmt", formatOrn(spendable ?: proven)))
        homeUnits = spendable ?: proven
        paintFiat()
        // §27: the delta pill and the Epoch footer line that
        // were painted here are REMOVED on the owner's orders
        // (the pill's arrival state was the named target; the
        // whole element went with it). Nothing else in this
        // function changes — the balance, fiat and updated
        // lines paint exactly as before.
        setTextIfChanged(homeUpdated, when {
            updatedAt == 0L -> tr("updated_just_now")
            System.currentTimeMillis() - updatedAt < 60_000 -> tr("updated_just_now")
            else -> trf("updated_at", SimpleDateFormat("HH:mm", Locale.US).format(Date(updatedAt)))
        })
    }

    /** The owner's display currency (§22): an app setting, read
     * from the plain prefs (never keyed per wallet, so it applies
     * to every wallet), defaulting to USD. */
    private fun displayCurrency(): Currency {
        val code = displayCurrencyCode
            ?: prefs().getString("displayCurrency", null)?.also { displayCurrencyCode = it }
            ?: "USD"
        return Currencies.byCode(code)
    }

    /** A currency's display name in the active language (§27):
     * the code stays data; the name comes from the Strings
     * tables (cur_usd, cur_idr, …). */
    private fun currencyName(cur: Currency): String = tr("cur_" + cur.code.lowercase())

    /** SOL's price in every supported currency plus the last
     * swap's amounts, lazily loaded from the prefs cache (§22);
     * the network refresh is [refreshSolRates]. */
    private fun solRates(): Map<String, Double> {
        if (!solRatesLoaded) {
            solRatesLoaded = true
            solRatesAt = prefs().getLong("solRatesAt", 0L)
            solRatesAttemptAt = solRatesAt
            lastSwapLamports = prefs().getString("swapLamports", null)
            lastSwapOrn = prefs().getString("swapOrn", null)
            if (boardSolUsd == null) {
                boardSolUsd = prefs().getString("boardSolUsd", null)
                    ?.toDoubleOrNull()?.takeIf { it > 0 }
            }
            val raw = prefs().getString("solRates", null)
            if (raw != null) {
                try {
                    val obj = JSONObject(raw)
                    val map = mutableMapOf<String, Double>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optDouble(k)
                        if (v > 0) map[k] = v
                    }
                    solRates = map
                } catch (_: Exception) {
                    solRates = emptyMap()
                }
            }
        }
        return solRates
    }

    /** Refresh SOL's multi-currency prices from CoinGecko — ONE
     * request for every supported currency — on the same triggers
     * as the board price derivation (Home refresh, board load),
     * at most one attempt per [SOL_RATES_TTL_MS] (the board price
     * is cache-first too, §19, and CoinGecko's free tier
     * rate-limits). A failure changes nothing: the cached rates —
     * or the USD fallback — keep painting. No rate is ever
     * hardcoded: if the fetch has never succeeded, non-USD
     * displays fall back to USD per Currencies.pickPrice. */
    private fun refreshSolRates() {
        solRates()
        val now = System.currentTimeMillis()
        if (now - solRatesAttemptAt < SOL_RATES_TTL_MS) return
        solRatesAttemptAt = now
        backgroundBounded({ fetchSolRates() }) { rates ->
            if (rates == null || rates.isEmpty()) return@backgroundBounded
            solRates = rates
            solRatesAt = System.currentTimeMillis()
            val obj = JSONObject()
            for ((k, v) in rates) obj.put(k, v)
            prefs().edit()
                .putString("solRates", obj.toString())
                .putLong("solRatesAt", solRatesAt)
                .apply()
            if (screen == Screen.HOME) paintFiat()
            if (screen == Screen.SWAP) paintSwap()
            // §26: the Wallets screen's fiat lines derive from
            // the same rates — a rates landing repaints them too.
            if (screen == Screen.WALLETS) paintWalletMoney()
        }
    }

    /** The CoinGecko simple/price call itself (blocking; runs on
     * the bounded fetch pool via backgroundBounded). Returns SOL's
     * price per lowercase currency code, or null on any failure —
     * HTTP error, timeout, nonsense reply. */
    private fun fetchSolRates(): Map<String, Double>? {
        return try {
            val vs = Currencies.ALL.joinToString(",") { it.code.lowercase() }
            val conn = URL(
                "https://api.coingecko.com/api/v3/simple/price?ids=solana&vs_currencies=$vs"
            ).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) {
                conn.disconnect()
                return null
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val sol = JSONObject(text).optJSONObject("solana") ?: return null
            val map = mutableMapOf<String, Double>()
            for (c in Currencies.ALL) {
                val v = sol.optDouble(c.code.lowercase())
                if (v > 0) map[c.code.lowercase()] = v
            }
            map.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    /** A USD amount (the board history's per-swap value) rendered
     * in the display currency (§22): converted through the SOL
     * rates — the ratio is the same whatever the underlying — or
     * shown in USD when the chosen currency has no rate. USD
     * itself keeps its exact pre-§22 format. */
    private fun fiatFromUsd(usdAmount: Double): String {
        val selected = displayCurrency()
        if (selected.code == "USD") return String.format(Locale.US, "$%.2f", usdAmount)
        val rates = solRates()
        val from = Currencies.rate(rates, "USD") ?: boardSolUsd
        val to = Currencies.rate(rates, selected.code)
        val converted = if (from != null && to != null) {
            Currencies.convert(usdAmount, from, to)
        } else {
            null
        }
        return if (converted != null) {
            Currencies.format(converted, selected)
        } else {
            String.format(Locale.US, "$%.2f", usdAmount)
        }
    }

    /** " · ≈ $0.040 · ≈ Rp620 per ORN" for an offer's rate
     * (§22): the offer's own SOL-per-ORN rate times SOL's price
     * — in USD always, and in the display currency too when it
     * differs and its rate is known. A currency with no rate
     * falls back to the USD figure alone rather than inventing
     * one; no SOL/USD at all → no fiat text. */
    private fun perOrnFiatText(lamports: Long, ornUnits: String): String {
        val perOrnSol = try {
            BigDecimal(lamports)
                .divide(BigDecimal(ornUnits), 6, java.math.RoundingMode.HALF_UP)
                .toDouble()
        } catch (_: Exception) {
            return ""
        }
        val parts = mutableListOf<String>()
        boardSolUsd?.let { parts.add(Currencies.formatUnitPrice(perOrnSol * it, Currencies.USD)) }
        val selected = displayCurrency()
        if (selected.code != "USD") {
            Currencies.rate(solRates(), selected.code)?.let {
                parts.add(Currencies.formatUnitPrice(perOrnSol * it, selected))
            }
        }
        if (parts.isEmpty()) return ""
        return if (parts.size == 1) {
            trf("per_orn_one", parts[0])
        } else {
            trf("per_orn_two", parts[0], parts[1])
        }
    }

    /** An offer's TOTAL value in fiat (§22): "$9.94", or
     * "$9.94 · ≈ Rp154,070" when the display currency differs
     * from USD and its rate is known — computed from the offer's
     * own lamports at the board's SOL/USD, display only. Empty
     * when no SOL/USD is known. */
    private fun totalFiatText(lamports: Long): String {
        val solUsd = boardSolUsd ?: return ""
        val usd = SwapMath.usdForLamports(lamports, solUsd)
        val usdText = String.format(Locale.US, "$%.2f", usd)
        val selected = displayCurrency()
        if (selected.code == "USD") return usdText
        val converted = Currencies.rate(solRates(), selected.code)
            ?.let { Currencies.convert(usd, solUsd, it) }
        return if (converted != null) {
            "$usdText · ≈ ${Currencies.format(converted, selected)}"
        } else {
            usdText
        }
    }

    /** The board's offers array (§25): the in-memory board
     * first; otherwise the prefs cache every board load keeps —
     * parsed ONCE and then held in memory. Before §25 each
     * caller re-read and re-parsed that cache on the main
     * thread on every paint that happened before a board fetch
     * had landed (the swap card, the price ladder and the
     * offer count all did). The cached reply's SOL/USD is
     * adopted the same way the swap card always did it. */
    private fun boardOffersCached(): JSONArray? {
        boardOffers?.let { return it }
        val raw = prefs().getString("boardOffers", null) ?: return null
        val board = parse(raw).optJSONObject("board") ?: return null
        if (boardSolUsd == null) {
            boardSolUsd = board.optJSONObject("solana")?.optDouble("usd")
                ?.takeIf { it > 0 }
        }
        val offers = board.optJSONArray("offers")
        if (offers != null) boardOffers = offers
        return offers
    }

    /** The board's offers as (lamports, ornUnits) pairs for the
     * price ladder (§23): the in-memory board first, then the
     * prefs cache every board load keeps — cache-first, like
     * everything on Home. Null when no board was ever read. */
    private fun boardOfferPairs(): List<Pair<Long, String>>? {
        val arr = boardOffersCached() ?: return null
        val out = mutableListOf<Pair<Long, String>>()
        for (i in 0 until arr.length()) {
            val offer = arr.optJSONObject(i) ?: continue
            if (offer.optString("state") != "open") continue
            if (offer.optString("side") != "sell") continue
            out.add(offer.optLong("lamports") to offer.optString("orn", "0"))
        }
        return out
    }

    /** How many offers are open on the board right now (either
     * side), from the same cache-first source. */
    private fun openOfferCount(): Int {
        val arr = boardOffersCached() ?: return 0
        var n = 0
        for (i in 0 until arr.length()) {
            if (arr.optJSONObject(i)?.optString("state") == "open") n++
        }
        return n
    }

    /** The headline price (§23): the ladder over the live board
     * — best open ask first (the board's own cheapest offer,
     * exactly the figure the website's board shows, converted
     * only by the live SOL rate), then the last completed swap,
     * then nothing. SOL/USD from the board reply OVERRIDES the
     * CoinGecko USD rate for the ask rung: the ask is a SOL
     * price, so its USD conversion must use the same SOL/USD
     * the board itself reports — mixing in a second source
     * would make the headline differ from the board's figure. */
    private fun headlinePrice(): Pair<Double, Currency>? {
        val rates = solRates().toMutableMap()
        boardSolUsd?.let { if (it > 0) rates["usd"] = it }
        return Currencies.pickHeadline(
            displayCurrency(),
            boardOfferPairs()?.let { Currencies.bestAskSolPerOrn(it) },
            lastOrnUsd, lastSwapLamports, lastSwapOrn, rates
        )
    }

    /** One price, formatted for its currency (USD keeps the
     * FeeMath formatting, as before §22). */
    private fun formatPriceText(price: Double, currency: Currency): String =
        if (currency.code == "USD") FeeMath.formatUsd(price) else Currencies.format(price, currency)

    /** The per-ORN price line shared by Home's Market section
     * and the Market screen (§23): "1 ORN ≈ $0.045 · ≈ Rp735" —
     * USD first, then the display currency when it differs;
     * an honest unavailable state when the ladder has nothing. */
    private fun marketPriceLine(): String {
        val headline = headlinePrice() ?: return tr("price_unavailable")
        val (price, currency) = headline
        val usdPart = if (currency.code == "USD") {
            formatPriceText(price, currency)
        } else {
            val rates = solRates().toMutableMap()
            boardSolUsd?.let { if (it > 0) rates["usd"] = it }
            val inUsd = Currencies.pickHeadline(
                Currencies.USD,
                boardOfferPairs()?.let { Currencies.bestAskSolPerOrn(it) },
                lastOrnUsd, lastSwapLamports, lastSwapOrn, rates
            )
            if (inUsd != null) FeeMath.formatUsd(inUsd.first)
            else formatPriceText(price, currency)
        }
        return if (currency.code == "USD") {
            trf("price_line", usdPart)
        } else {
            trf("price_line_two", usdPart, formatPriceText(price, currency))
        }
    }

    /** The last completed swap as a small reference line (§23),
     * shown only while the headline follows the live ask — when
     * the headline already IS the last trade, the line would
     * just repeat it. */
    private fun lastTradeLine(): String {
        if (boardOfferPairs()?.let { Currencies.bestAskSolPerOrn(it) } == null) return ""
        val picked = Currencies.pickPrice(
            displayCurrency(), lastOrnUsd, lastSwapLamports, lastSwapOrn, solRates()
        ) ?: return ""
        return trf("last_trade", formatPriceText(picked.first, picked.second))
    }

    /** Repaint Home's Market section texts in place (§23): the
     * card is built once in showHome; only these three lines
     * ever change, so a repaint can never flicker the layout. */
    private fun paintHomeMarketTexts() {
        if (screen != Screen.HOME) return
        setTextIfChanged(homeMarketPrice, marketPriceLine())
        setTextIfChanged(homeMarketTrade, lastTradeLine())
        val n = openOfferCount()
        setTextIfChanged(homeMarketOffers, when {
            n == 1 -> tr("offers_market_1")
            n > 1 -> trf("offers_market_n", n)
            else -> tr("offers_market_0")
        })
    }

    /** The Market screen's price lines, same texts as Home's
     * section (§23). */
    private fun paintMarketTexts() {
        if (screen != Screen.MARKET) return
        setTextIfChanged(marketPrice, marketPriceLine())
        setTextIfChanged(marketTrade, lastTradeLine())
        val n = openOfferCount()
        setTextIfChanged(marketOffers, when {
            n == 1 -> tr("offers_1")
            n > 1 -> trf("offers_n", n)
            else -> tr("offers_0")
        })
        paintChart()
    }

    /** The price chart's paint (§34): the latest line, the
     * change line in the owner's delta colours (plus #0e7a3d,
     * minus #c4000f — his standing convention), and the line
     * itself as a bitmap rendered off the UI thread at the
     * view's own size. An empty history says so in words; the
     * bitmap is only rebuilt when the points actually change,
     * so the 30 s poll never flickers an unchanged chart. */
    private var chartPaintedSig: String? = null

    private fun paintChart() {
        if (screen != Screen.MARKET) return
        val points = chartPoints
        if (points.isEmpty()) {
            setTextIfChanged(marketChartLatest, tr("chart_empty"))
            setTextIfChanged(marketChartChange, "")
            return
        }
        setTextIfChanged(
            marketChartLatest,
            trf("chart_latest", ChartMath.formatSolPerOrn(points.last().solPerOrn))
        )
        val change = ChartMath.changePercent(points)
        if (change == null) {
            setTextIfChanged(marketChartChange, "")
        } else {
            marketChartChange?.let { view ->
                setTextIfChanged(view, trf("chart_change", ChartMath.formatChange(change)))
                view.setTextColor(
                    android.graphics.Color.parseColor(if (change >= 0) "#0e7a3d" else "#c4000f")
                )
            }
        }
        val view = marketChart ?: return
        val sig = points.size.toString() + ":" + points.last().timeSeconds +
            ":" + points.last().solPerOrn
        if (sig == chartPaintedSig) return
        val width = if (view.width > 0) view.width else dp(320)
        val height = if (view.height > 0) view.height else dp(170)
        val lineColor = ACCENT
        val gridColor = CARD_STROKE
        background({
            renderChartBitmap(points, width, height, lineColor, gridColor)
        }) { bitmap ->
            if (screen != Screen.MARKET) return@background
            if (bitmap != null) {
                marketChart?.setImageBitmap(bitmap)
                chartPaintedSig = sig
            }
        }
    }

    /** Draw the chart: a faint min/max grid, the price line,
     * and the area under it at low alpha. All scaling is
     * ChartMath's (pinned by the JVM check); this is only ink. */
    private fun renderChartBitmap(
        points: List<ChartMath.Point>,
        width: Int,
        height: Int,
        lineColor: Int,
        gridColor: Int
    ): android.graphics.Bitmap? {
        if (width <= 0 || height <= 0) return null
        val bitmap = android.graphics.Bitmap.createBitmap(
            width, height, android.graphics.Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(bitmap)
        val scaled = ChartMath.scale(points, width.toFloat(), height.toFloat(), 10f)
        if (scaled.isEmpty()) return bitmap
        val grid = android.graphics.Paint().apply {
            color = gridColor
            strokeWidth = 1f
        }
        canvas.drawLine(10f, 10f, width - 10f, 10f, grid)
        canvas.drawLine(10f, height - 10f, width - 10f, height - 10f, grid)
        val path = android.graphics.Path()
        scaled.forEachIndexed { i, (x, y) ->
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (scaled.size > 1) {
            val fill = android.graphics.Path(path).apply {
                lineTo(scaled.last().first, height - 10f)
                lineTo(scaled.first().first, height - 10f)
                close()
            }
            canvas.drawPath(fill, android.graphics.Paint().apply {
                color = lineColor
                alpha = 36
                style = android.graphics.Paint.Style.FILL
            })
        }
        canvas.drawPath(path, android.graphics.Paint().apply {
            color = lineColor
            strokeWidth = 3f
            style = android.graphics.Paint.Style.STROKE
            strokeJoin = android.graphics.Paint.Join.ROUND
            strokeCap = android.graphics.Paint.Cap.ROUND
            isAntiAlias = true
        })
        val last = scaled.last()
        canvas.drawCircle(
            last.first, last.second, 5f,
            android.graphics.Paint().apply {
                color = lineColor
                style = android.graphics.Paint.Style.FILL
                isAntiAlias = true
            }
        )
        return bitmap
    }

    /** Arm the ~30 s price poll (§23) — idempotent; the
     * runnable itself stops when Home/Market leaves the screen. */
    private fun startPricePoll() {
        if (pricePollRunning) return
        pricePollRunning = true
        swapHandler.postDelayed(pricePoll, 30_000)
    }

    /** One price-poll tick (§23): re-read the board's public
     * replies (the LIVE part — offers appear, change and get
     * taken there), refresh SOL's fiat rates on their existing
     * 5-minute throttle, and repaint ONLY the price/fiat texts,
     * and only when the headline actually moved
     * (Currencies.priceChanged). Identical data ends the tick
     * silently — no flicker, no list rebuild, no layout pass
     * beyond the changed texts. */
    private fun pollBoardPrices() {
        val forDir = dir()
        backgroundBounded({
            val out = JSONObject()
            try { out.put("offers", OrienBridge.nativeBoardOffers(forDir)) } catch (_: Throwable) {}
            try { out.put("history", OrienBridge.nativeBoardHistory(forDir)) } catch (_: Throwable) {}
            out
        }) { out ->
            if (screen != Screen.HOME && screen != Screen.MARKET) return@backgroundBounded
            if (out != null && !out.isNull("offers")) {
                prefs().edit().putString("boardOffers", out.optString("offers")).apply()
                updatePriceFromBoard(
                    out.optString("offers"),
                    if (out.isNull("history")) null else out.optString("history"),
                    repaint = false
                )
            }
            refreshSolRates()
            val newHeadline = headlinePrice()
            if (Currencies.priceChanged(headlineUsd, newHeadline?.first)) {
                headlineUsd = newHeadline?.first
                if (screen == Screen.HOME) {
                    paintFiat()
                    paintHomeMarketTexts()
                }
                if (screen == Screen.MARKET) paintMarketTexts()
            }
        }
    }

    /** Paint the fiat estimate under the big balance and in the
     * asset row, in the owner's display currency (§22, ladder
     * §23). The HEADLINE price now comes from the ladder
     * ([headlinePrice]): the board's best open ask first — the
     * live market price, exactly as the website's board shows
     * it — with the last completed swap as fallback; the
     * last-trade price also stays visible as its own small line
     * under the estimate while an ask leads. Honest states, as
     * ever: no price known yet → "price unavailable"; a price in
     * the chosen currency → "≈ RpX"; a chosen currency with no
     * rate yet → the value in USD (shown AS USD, never as an
     * invented conversion). */
    private fun paintFiat() {
        val units = homeUnits ?: return
        setTextIfChanged(homeAssetBalance, trf("orn_fmt", formatOrn(units)))
        val selected = displayCurrency()
        val picked = headlinePrice()
        headlineUsd = picked?.first
        val value = picked?.let { (price, _) ->
            try {
                BigDecimal(units).divide(BigDecimal(1_000_000_000)).toDouble() * price
            } catch (_: Exception) {
                null
            }
        }
        if (picked == null || value == null) {
            setTextIfChanged(homeUsd,
                if (selected.code == "USD") tr("usd_price_unavailable") else tr("price_unavailable"))
            setTextIfChanged(homeAssetUsd, "")
            setTextIfChanged(homeLastTrade, "")
            paintHomeMarketTexts()
            paintMarketTexts()
            return
        }
        val text = if (picked.second.code == "USD") {
            trf("fiat_approx", FeeMath.formatUsd(value))
        } else {
            trf("fiat_approx", Currencies.format(value, picked.second))
        }
        setTextIfChanged(homeUsd, text)
        setTextIfChanged(homeAssetUsd, text)
        setTextIfChanged(homeLastTrade, lastTradeLine())
        paintHomeMarketTexts()
        paintMarketTexts()
    }

    /** Derive and cache the ORN/USD price from board replies (the
     * offers reply carries SOL/USD; the history's first entry is
     * the last completed swap) — the tracker convention (§19).
     * Public data only; a stale price simply stays in place when
     * the board can't be read. The swap's two amounts are cached
     * too (§22): every other currency's ORN price derives from
     * the same swap, times SOL's price in that currency. */
    private fun updatePriceFromBoard(offersRaw: String?, historyRaw: String?, repaint: Boolean = true) {
        // The offers reply also refreshes the in-memory board
        // (§22: the Home swap card painted from it; §45 removed
        // that card — the price ladder still reads it) and — a plain
        // bug fix — SOL/USD itself: before §22 boardSolUsd was
        // only ever set on the Swap tab, so a session that never
        // opened Swap had no SOL/USD rate for the per-ORN prices,
        // the fiat totals or the sell form's USD mode, even
        // though Home had already fetched this very reply.
        val offersReply = offersRaw?.let { parse(it) }
        val board = offersReply?.optJSONObject("board")
        board?.optJSONArray("offers")?.let { boardOffers = it }
        val solUsd = board?.optJSONObject("solana")?.optDouble("usd")
            ?.takeIf { it > 0 } ?: return
        boardSolUsd = solUsd
        val history = historyRaw?.let { parse(it) } ?: return
        val h = history.opt("history")
        val swaps = when (h) {
            is JSONArray -> h
            is JSONObject -> h.optJSONArray("swaps")
            else -> null
        } ?: return
        if (swaps.length() == 0) return
        // §34: the same history feeds the Market chart — every
        // row into ChartMath's raw form; it keeps the sol rows
        // with two positive legs and orders them oldest first.
        val rawSwaps = ArrayList<ChartMath.Swap>(swaps.length())
        for (i in 0 until swaps.length()) {
            val row = swaps.optJSONObject(i) ?: continue
            rawSwaps.add(
                ChartMath.Swap(
                    at = row.optLong("at", 0),
                    coin = row.optString("coin", ""),
                    lamports = row.optString("lamports", "0"),
                    ornUnits = row.optString("orn", "0")
                )
            )
        }
        chartPoints = ChartMath.points(rawSwaps)
        val latest = swaps.optJSONObject(0) ?: return
        val price = FeeMath.usdPerOrn(
            latest.optString("lamports", "0"), latest.optString("orn", "0"), solUsd
        ) ?: return
        lastOrnUsd = price
        lastSwapLamports = latest.optString("lamports", "0")
        lastSwapOrn = latest.optString("orn", "0")
        prefs().edit()
            .putString("ornUsd", price.toString())
            .putLong("ornUsdAt", System.currentTimeMillis())
            .putString("swapLamports", lastSwapLamports)
            .putString("swapOrn", lastSwapOrn)
            .putString("boardSolUsd", solUsd.toString())
            .apply()
        // §23: the price poll passes repaint = false — it
        // compares headlines itself and repaints only on a real
        // change, so an unchanged board never flickers Home.
        if (repaint && screen == Screen.HOME) paintFiat()
    }

    /** One rigs read (§45): GET /rigs through the board session,
     * bounded like every board read. The reply is wallet-scoped
     * (the session belongs to the signed-in account), so a late
     * reply after a wallet switch is dropped, exactly like
     * loadBoard's (§21). A failed read keeps any earlier reply
     * on screen — only a card that has never loaded shows the
     * error state. */
    private fun fetchRigs() {
        val forDir = dir()
        val forAddress = walletAddress
        backgroundBounded({ parse(OrienBridge.nativeBoardRigs(forDir)) }) { reply ->
            if (walletAddress != forAddress) return@backgroundBounded
            if (reply != null && reply.optBoolean("ok")) {
                rigsReply = reply
                rigsFailed = false
                boardSignedIn = reply.optBoolean("signed_in")
            } else if (rigsReply == null) {
                rigsFailed = true
            }
            if (screen == Screen.HOME) paintHomeRigs()
        }
    }

    /** A rig's status word (§45), the board's own logic: a rig
     * the board no longer hears from is Offline, with how long
     * ago it was last seen; an online rig is Mining or Not
     * mining, as it reports itself. */
    private fun rigStatusText(rig: JSONObject): String {
        if (!rig.optBoolean("online")) {
            return "${tr("rigs_offline")} · ${rigAgoText(rig.optLong("last_seen"))}"
        }
        return if (rig.optBoolean("mining")) tr("rigs_mining") else tr("rigs_not_mining")
    }

    /** "Last seen" as a relative line (§45): just now under a
     * minute, then whole minutes, hours, days. A last_seen in
     * the future (clock skew) reads as just now, never a
     * negative age. */
    private fun rigAgoText(lastSeen: Long): String {
        val age = System.currentTimeMillis() / 1000 - lastSeen
        return when {
            age < 60 -> tr("rigs_ago_now")
            age < 3600 -> trf("rigs_ago_min", age / 60)
            age < 86400 -> trf("rigs_ago_hours", age / 3600)
            else -> trf("rigs_ago_days", age / 86400)
        }
    }

    /** The Home rigs card (§45, v0.9.10): Your rigs, in the
     * slot the §22 swap card used to occupy — the owner removed
     * that card and put this one in its place, with its own
     * drawn icon. Collapsed, the card shows the icon, the
     * title, the TOTAL tries/second over every machine that is
     * online and mining, and how many machines are mining;
     * tapping it expands the full machine list INSIDE the card
     * (the owner's shape: "Kalo di klik baru muncul semua
     * didalemnya"), tapping again collapses it. Each machine
     * mirrors the official wallet's row: name; status (Mining /
     * Not mining / Offline · when it was last seen); cores ·
     * orien version · system; tries/s · shares/hr for the
     * current epoch. Signed out, the card is the sign-in
     * prompt; before the first reply it is a loading line; a
     * failed first load is an honest error that retries on
     * tap. No figure is ever painted from anything but the
     * board's own reply. DISPLAY ONLY: no mining controls, no
     * pairing code, no rename/remove — nothing here can start,
     * stop or change a machine. */
    private fun paintHomeRigs() {
        val slot = homeRigsSlot ?: return
        if (screen != Screen.HOME) return
        val reply = rigsReply
        val signedIn = reply != null && reply.optBoolean("signed_in")
        val rigs = if (signedIn) reply.optJSONArray("rigs") else null
        // §25 signature: everything the card's text derives
        // from — the reply itself, the failure flag, the
        // expansion, and the current minute (an offline rig's
        // "… ago" line must age even when the board's reply
        // stands still). An identical signature leaves the
        // subtree standing, so the 10 s poll costs no layout
        // pass over a card that did not move.
        val sig = StringBuilder()
            .append(reply?.toString() ?: "none")
            .append('|').append(rigsFailed)
            .append('|').append(rigsExpanded)
            .append('|').append(System.currentTimeMillis() / 60_000)
            .toString()
        if (sig == homeRigsSig) return
        homeRigsSig = sig
        slot.removeAllViews()
        val c = card(slot)
        // The header row: the card's own icon, the title over
        // its state line, and the fold chevron — the Browser
        // and Explorer entry rows' shape, with a drawn glyph
        // instead of a font one (no font is trusted to carry a
        // rig mark, §26's reasoning).
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val icon = View(this).apply { background = RigIconDrawable(ACCENT) }
        header.addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        names.addView(TextView(this).apply {
            text = tr("rigs_title")
            textSize = 17.5f
            setTextColor(PRIMARY)
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        })
        val sub = TextView(this).apply {
            textSize = 14f
            setTextColor(MUTED)
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        names.addView(sub)
        header.addView(names, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ))
        val chevron = TextView(this).apply {
            textSize = 20f
            setTextColor(MUTED)
        }
        header.addView(chevron)
        c.addView(header)
        when {
            reply == null && !rigsFailed -> {
                sub.text = tr("loading")
                c.setOnClickListener(null)
            }
            reply == null -> {
                // The first load failed: an honest error, and
                // the whole card is the retry.
                sub.text = tr("rigs_error")
                c.setOnClickListener {
                    rigsFailed = false
                    homeRigsSig = null
                    paintHomeRigs()
                    fetchRigs()
                }
            }
            !signedIn -> {
                sub.text = tr("rigs_signin_open")
                sub.setTextColor(ACCENT)
                body(c, tr("rigs_signin_body"), SECONDARY, 15f)
                c.setOnClickListener {
                    signInStep = 0
                    signInReturnScreen = Screen.NETWORK_ACCOUNT
                    showNetworkSignIn()
                }
            }
            else -> {
                val list = rigs ?: JSONArray()
                var total = 0L
                var mining = 0
                for (i in 0 until list.length()) {
                    val rig = list.optJSONObject(i) ?: continue
                    if (rig.optBoolean("online") && rig.optBoolean("mining")) {
                        total += Math.round(rig.optDouble("tries_per_second", 0.0))
                        mining++
                    }
                }
                sub.text = if (list.length() == 0) tr("rigs_empty")
                else trf(
                    "rigs_summary",
                    Explorer.formatCount(total), mining, list.length()
                )
                sub.setTextColor(SECONDARY)
                chevron.text = if (rigsExpanded) "▴" else "▾"
                c.setOnClickListener {
                    rigsExpanded = !rigsExpanded
                    homeRigsSig = null
                    paintHomeRigs()
                }
                if (rigsExpanded) {
                    for (i in 0 until list.length()) {
                        val rig = list.optJSONObject(i) ?: continue
                        c.addView(View(this).apply {
                            setBackgroundColor(CARD_STROKE)
                        }, LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                        ).apply { topMargin = dp(8); bottomMargin = dp(8) })
                        paintRigRow(c, rig)
                    }
                }
            }
        }
    }

    /** One machine inside the expanded rigs card (§45): name
     * and status on the first line, then the machine's shape
     * (cores · orien version · system — each part only when
     * the board sent it), then its rate and this epoch's
     * shares. An offline machine shows no rate line: its last
     * rate is history, not a live figure, and the card never
     * presents it as one. */
    private fun paintRigRow(c: LinearLayout, rig: JSONObject) {
        val online = rig.optBoolean("online")
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = rig.optString("name")
            textSize = 16f
            setTextColor(PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = rigStatusText(rig)
            textSize = 14f
            setTextColor(when {
                !online -> MUTED
                rig.optBoolean("mining") -> ACCENT
                else -> SECONDARY
            })
        })
        c.addView(top)
        val detail = mutableListOf<String>()
        val threads = rig.optInt("threads", 0)
        if (threads > 0) detail.add(trf("rigs_cores", threads))
        if (!rig.isNull("version")) {
            rig.optString("version").takeIf { it.isNotEmpty() }
                ?.let { detail.add("orien $it") }
        }
        if (!rig.isNull("system")) {
            rig.optString("system").takeIf { it.isNotEmpty() }
                ?.let { detail.add(it) }
        }
        if (detail.isNotEmpty()) {
            c.addView(TextView(this).apply {
                text = detail.joinToString(" · ")
                textSize = 14f
                setTextColor(MUTED)
                setPadding(0, dp(2), 0, dp(2))
            })
        }
        if (online) {
            val rate = Math.round(rig.optDouble("tries_per_second", 0.0))
            c.addView(TextView(this).apply {
                text = trf(
                    "rigs_rate_line",
                    Explorer.formatCount(rate),
                    Explorer.formatCount(rig.optLong("shares", 0))
                )
                textSize = 14f
                setTextColor(SECONDARY)
                setPadding(0, 0, 0, dp(6))
            })
        }
    }

    /** The Receive screen (§19): the address as text with Copy and
     * Share. (The QR that §20 removed from here returned in §23
     * as its own screen beside Market — see [showQr]; Receive
     * itself stays text-only.) */
    private fun showReceive() {
        show(Screen.RECEIVE, secure = false) { col ->
            title(col, tr("receive"))
            body(col, tr("receive_body"), MUTED, 15f)
            val address = walletAddress ?: ""
            val c = card(col)
            // §32 (v0.6.2): the wallet's own QR joins this screen
            // (the owner's order — it replaces the removed address
            // book as the way an address changes hands), drawn at
            // a modest size on the Solana receive screen's pattern:
            // a white tile, generated off the UI thread, ~172dp —
            // deliberately NOT full-width.
            val holder = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = GradientDrawable().apply {
                    setColor(0xFFFFFFFF.toInt())
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            val qrSize = dp(172)
            qrImage = ImageView(this)
            holder.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))
            val holderLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(4) }
            c.addView(holder, holderLp)
            qrNote = TextView(this).apply {
                text = tr("qr_preparing")
                textSize = 14f
                setTextColor(MUTED)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(10))
            }
            c.addView(qrNote)
            val addrView = TextView(this).apply {
                text = address
                textSize = 15f
                typeface = Typeface.MONOSPACE
                setTextColor(PRIMARY)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(10).toFloat()
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val addrLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            c.addView(addrView, addrLp)
            buttonRow(c,
                styledButton(tr("copy"), filled = false) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Orien address", address))
                    toast(tr("address_copied"))
                },
                styledButton(tr("share"), filled = false) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, address)
                    }
                    expectingInternalReturn = true
                    startActivity(Intent.createChooser(share, tr("share_address")))
                }
            )
            backgroundBounded({ QrPixels.argb(address, qrSize) }) { pixels ->
                if (screen != Screen.RECEIVE || walletAddress != address) {
                    return@backgroundBounded
                }
                if (pixels == null) {
                    qrNote?.text = tr("qr_unavailable_copy")
                } else {
                    qrImage?.setImageBitmap(
                        Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888)
                    )
                    qrNote?.text = tr("qr_anyone")
                }
            }
            // §32: scan someone else's code from here — a valid
            // Orien address lands on Send with the recipient
            // filled (onActivityResult's RECEIVE branch); anything
            // else is rejected there with qr_not_orien and this
            // screen stays up.
            button(col, tr("scan_qr"), filled = true) { scanQr() }
        }
    }

    /** The QR screen (§23): reached from the QR button in Home's
     * Market header row (Activity — Market — QR). Two modes in
     * one screen, as the owner ordered ("keluar qr nya" +
     * "tambahin juga scan qr didalamnya"):
     *
     *  - MY QR: a large QR of the ACTIVE wallet's address on a
     *    white card, with the address text and Copy/Share under
     *    it. The screen opens instantly — address and buttons
     *    paint synchronously; only the bitmap encodes async
     *    (QrPixels, off the UI thread), and an encode failure
     *    shows a visible "QR code unavailable" line instead of
     *    the v0.3.0 silent blank box.
     *  - SCAN: opens the existing camera scanner; the decoded
     *    text must pass FeeMath.canonicalAddress (in
     *    onActivityResult) before it appears here, and one tap
     *    on "Send to this address" hands it to Send prefilled.
     */
    private fun showQr() {
        show(Screen.QR, secure = false) { col ->
            title(col, tr("qr_title"))
            val address = walletAddress ?: ""
            val toggle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val lpA = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(4); bottomMargin = dp(14) }
            val lpB = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(4); bottomMargin = dp(14) }
            toggle.addView(styledButton(tr("my_qr"), filled = !qrScanMode) {
                if (qrScanMode) { qrScanMode = false; showQr() }
            }, lpA)
            toggle.addView(styledButton(tr("scan"), filled = qrScanMode) {
                if (!qrScanMode) { qrScanMode = true; showQr() }
            }, lpB)
            col.addView(toggle)

            if (!qrScanMode) {
                val c = card(col)
                // The QR card is white in EVERY theme (§24): a QR
                // code is black modules on white — theming this
                // surface would break scannability, so the literal
                // stays on purpose.
                val holder = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = GradientDrawable().apply {
                        setColor(0xFFFFFFFF.toInt())
                        cornerRadius = dp(16).toFloat()
                    }
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                }
                val qrSize = dp(264)
                qrImage = ImageView(this)
                holder.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))
                c.addView(holder)
                qrNote = TextView(this).apply {
                    text = tr("qr_preparing")
                    textSize = 14f
                    setTextColor(MUTED)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(10), 0, 0)
                }
                c.addView(qrNote)
                val addrView = TextView(this).apply {
                    text = address
                    textSize = 15f
                    typeface = Typeface.MONOSPACE
                    setTextColor(PRIMARY)
                    background = GradientDrawable().apply {
                        setColor(INSET)
                        cornerRadius = dp(10).toFloat()
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                }
                c.addView(addrView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12); bottomMargin = dp(12) })
                buttonRow(c,
                    styledButton(tr("copy"), filled = false) {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Orien address", address))
                        toast(tr("address_copied"))
                    },
                    styledButton(tr("share"), filled = false) {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, address)
                        }
                        expectingInternalReturn = true
                        startActivity(Intent.createChooser(share, tr("share_address")))
                    }
                )
                if (address.isNotEmpty()) {
                    val forAddress = address
                    backgroundBounded({ QrPixels.argb(forAddress, qrSize) }) { pixels ->
                        // Paint only into the screen and wallet the
                        // encode was started for — a switch or a
                        // navigation away drops the late bitmap.
                        if (screen != Screen.QR || qrScanMode) return@backgroundBounded
                        if (walletAddress != forAddress) return@backgroundBounded
                        if (pixels == null) {
                            qrNote?.text = tr("qr_unavailable_copy")
                        } else {
                            qrImage?.setImageBitmap(
                                Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888)
                            )
                            qrNote?.text = tr("qr_anyone")
                        }
                    }
                } else {
                    qrNote?.text = tr("qr_unavailable_nowallet")
                }
            } else {
                body(col, tr("qr_scan_body"), MUTED, 15f)
                val scanned = qrScannedAddress
                if (scanned != null) {
                    val c = card(col)
                    body(c, tr("scanned_address"), MUTED, 14.5f)
                    body(c, scanned, PRIMARY, 15f)
                    button(c, tr("send_to_this"), filled = true) {
                        sendPrefill = scanned
                        openSend()
                    }
                }
                button(col, tr("open_camera"), filled = true) { scanQr() }
            }
        }
    }

    /** Pull-to-refresh on Home: the bounded refresh below, with
     * the pull spinner shown while it runs (§24: the pull is the
     * only manual refresh — there is no Refresh button anymore).
     * A pull during an in-flight refresh does nothing. */
    private fun pullRefreshHome() {
        val address = walletAddress ?: return
        if (!RefreshGate.mayStart(homeRefreshStartedAt, address, System.currentTimeMillis())) return
        homePullBar?.visibility = View.VISIBLE
        refreshHome { homePullBar?.visibility = View.GONE }
    }

    /** Repaint the pending banner only when it changed (§25):
     * the banner is derived from the pending payment's seq,
     * amount and recipient alone, so an identical reply leaves
     * the slot untouched — before, every Home refresh settle
     * tore the banner down and rebuilt it even when the very
     * same payment was still pending. */
    private fun paintPending(pen: JSONObject) {
        val slot = homePendingSlot ?: return
        val pending = pen.optJSONObject("pending")
        val sig = if (pen.optBoolean("hasPending") && pending != null) {
            "p:${pending.optLong("seq")}:${pending.optString("amountUnits")}:${pending.optString("to")}"
        } else {
            "none"
        }
        if (sig == homePendingSig) return
        homePendingSig = sig
        if (sig == "none") {
            if (slot.childCount > 0) slot.removeAllViews()
        } else {
            renderPendingBanner(pen)
        }
    }

    private fun renderPendingBanner(pen: JSONObject) {
        val slot = homePendingSlot ?: return
        slot.removeAllViews()
        val pending = pen.optJSONObject("pending") ?: return
        val banner = card(slot, fill = appTheme.warnFill)
        body(
            banner,
            trf(
                "pending_banner",
                pending.optLong("seq"),
                formatOrn(pending.optString("amountUnits", "0")),
                shortAddress(pending.optString("to"))
            ),
            AMBER, 15.5f
        )
        button(banner, tr("finish_payment"), filled = true) { showPending() }
    }

    /** Home's status line, DERIVED from the data (§24):
     * "Up to date" is claimed only for a balance fetched within
     * RefreshGate's freshness window, with no fetch in flight
     * and no failure outstanding. v0.5.2 painted "Up to date"
     * whenever a cache existed — over a balance two hours old,
     * after the owner had already sent every coin out. While a
     * fetch runs the line honestly says "Updating…" (the cached
     * numbers stay painted; only the claim changed), and a
     * settled failure keeps the long-standing "can't reach"
     * wording. */
    private fun paintHomeStatus() {
        val at = prefs().getLong(wkey("balanceAt"), 0L)
        val age = if (at == 0L) null else System.currentTimeMillis() - at
        val inFlight = walletAddress?.let { homeRefreshStartedAt.containsKey(it) } ?: false
        // §25: repaint only what moved — the same status on a
        // later tick sets neither the dot's colour nor the text.
        when (RefreshGate.statusFor(age, inFlight, homeFetchFailed)) {
            RefreshGate.Status.UP_TO_DATE -> {
                if (homeStatusDot?.currentTextColor != ACCENT) homeStatusDot?.setTextColor(ACCENT)
                setTextIfChanged(homeStatusText, tr("up_to_date"))
            }
            RefreshGate.Status.UPDATING -> {
                if (homeStatusDot?.currentTextColor != AMBER) homeStatusDot?.setTextColor(AMBER)
                setTextIfChanged(homeStatusText, tr("updating"))
            }
            RefreshGate.Status.UNREACHABLE -> {
                if (homeStatusDot?.currentTextColor != DANGER) homeStatusDot?.setTextColor(DANGER)
                setTextIfChanged(homeStatusText, tr("cant_reach"))
            }
        }
    }

    private fun refreshHome(onSettled: () -> Unit = {}) {
        val address = walletAddress
        val now = System.currentTimeMillis()
        // §24 per-address dedupe: a fetch for ANOTHER wallet (or
        // an orphaned entry for this one) never blocks this
        // refresh — the switch and re-entry paths rely on it.
        if (address == null ||
            !RefreshGate.mayStart(homeRefreshStartedAt, address, now)
        ) {
            onSettled()
            return
        }
        homeRefreshStartedAt[address] = now
        paintHomeStatus()
        attemptHomeRefresh(address, now, 0, onSettled)
    }

    /** One Home refresh attempt (§19, split in §22): balance +
     * pending from the validators on a tight 10 s budget, and —
     * in PARALLEL, on its own bounded fetch — the board's public
     * reads for the USD price. Before §22
     * all four reads ran one after another inside a single 20 s
     * fetch, so the balance paint waited on the board's HTTP too;
     * now the balance lands as soon as its own quorum answer is
     * in, and the price/card follow when the board answers. A
     * failed balance attempt retries quietly (2 s, then 4 s)
     * before the refresh settles; the "can't reach" state is
     * shown only after every attempt failed, and even then the
     * last known balance stays on screen. A balance reply counts
     * as success only when at least one validator actually
     * answered (FeeMath.balanceUsable) — the bridge's own quorum
     * reconciliation does the rest. */
    private fun attemptHomeRefresh(
        forAddress: String, startedAt: Long, attempt: Int, onSettled: () -> Unit
    ) {
        // The wallet this fetch chain speaks for, pinned by
        // refreshHome (§21, tightened §24): if the user switches
        // wallets while it is in flight, its results are dropped
        // — never painted or cached under the new wallet — and
        // settling removes only THIS chain's in-flight entry
        // (matched by its start time), so a late landing can
        // never consume the new wallet's own fetch.
        val forDir = dir()
        val settle = {
            if (homeRefreshStartedAt[forAddress] == startedAt) {
                homeRefreshStartedAt.remove(forAddress)
            }
            onSettled()
        }
        // The board fetch: parallel and independent — it feeds
        // only the price and the rates, so it may land before or
        // after the balance without blocking it. Its data is
        // public and wallet-independent.
        backgroundBounded({
            val out = JSONObject()
            try { out.put("offers", OrienBridge.nativeBoardOffers(forDir)) } catch (_: Throwable) {}
            try { out.put("history", OrienBridge.nativeBoardHistory(forDir)) } catch (_: Throwable) {}
            out
        }) { out ->
            if (walletAddress != forAddress) return@backgroundBounded
            if (out != null) {
                if (!out.isNull("offers")) {
                    prefs().edit().putString("boardOffers", out.optString("offers")).apply()
                }
                updatePriceFromBoard(
                    if (out.isNull("offers")) null else out.optString("offers"),
                    if (out.isNull("history")) null else out.optString("history")
                )
            }
            // SOL's multi-currency rates ride the same trigger
            // (§22) — independently of the board, so a failed board
            // read never starves them.
            refreshSolRates()
        }
        backgroundBounded({
            if (!isLoaded()) parse(OrienBridge.nativeLoadWallet(forDir))
            val out = JSONObject()
            out.put("bal", OrienBridge.nativeGetBalance())
            out.put("pen", OrienBridge.nativePending())
            out
        }, BALANCE_TIMEOUT_SECONDS) { out ->
            if (walletAddress != forAddress) {
                settle()
                return@backgroundBounded
            }
            if (screen != Screen.HOME) {
                settle()
                return@backgroundBounded
            }
            val bal = out?.let { if (it.isNull("bal")) null else parse(it.optString("bal")) }
            // §23: a reply only counts when it is THIS wallet's —
            // the bridge holds one loaded wallet at a time, and
            // right after a switch a fetch can still read the
            // previous wallet until the new load lands. Its reply
            // carries the old address: drop it (the retry ladder
            // below covers the wait) rather than paint or cache
            // one wallet's balance under another's name. The
            // decision is RefreshGate.replyApplies (§24).
            val usable = bal != null &&
                FeeMath.balanceUsable(bal.optBoolean("ok"), bal.optLong("answered")) &&
                RefreshGate.replyApplies(forAddress, bal.optString("address"), walletAddress)
            if (!usable && attempt < 2) {
                swapHandler.postDelayed({
                    if (screen == Screen.HOME) {
                        attemptHomeRefresh(forAddress, startedAt, attempt + 1, onSettled)
                    } else {
                        settle()
                    }
                }, if (attempt == 0) 2_000 else 4_000)
                return@backgroundBounded
            }
            if (bal != null && usable) {
                homeFetchFailed = false
                prefs().edit()
                    .putString(wkey("balance"), out!!.optString("bal"))
                    .putLong(wkey("balanceAt"), System.currentTimeMillis())
                    .apply()
                applyBalance(bal, System.currentTimeMillis())
            } else {
                // Every attempt failed: honest stale state, cached
                // data still on screen — never an error wall. The
                // status line derives from homeFetchFailed (§24).
                homeFetchFailed = true
            }
            settle()
            paintHomeStatus()
            val pen = out?.let { if (it.isNull("pen")) null else parse(it.optString("pen")) }
            if (pen != null && pen.optBoolean("ok")) {
                lastPending = pen
                prefs().edit().putString(wkey("pending"), out!!.optString("pen")).apply()
                paintPending(pen)
            }
        }
    }

    // ------------------------------------------------------------ send

    private fun openSend() {
        val pen = lastPending
        if (pen != null && pen.optBoolean("hasPending")) {
            showPending()
            return
        }
        showSend()
    }

    private fun showSend() {
        // The freshest spendable figure known before this screen's
        // refresh lands: the smoothness cache from Home.
        sendSpendable = cachedBalance()?.let { spendableOf(it) }
        show(Screen.SEND, secure = false) { col ->
            title(col, tr("send_title"))
            body(col, tr("to_label"), PRIMARY, 16f)
            sendToField = textField(col, tr("recipient_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                typeface = Typeface.MONOSPACE
                textSize = 15f
            }
            // A recipient handed over by the QR scan (§23):
            // consumed once, here, so a later plain Send open
            // never inherits a stale address.
            sendPrefill?.let { prefill ->
                sendPrefill = null
                sendToField?.setText(prefill)
            }
            val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun pickBtn(text: String, action: () -> Unit): Button {
                val b = styledButton(text, filled = false) { action() }
                b.textSize = 15f
                return b
            }
            val lp1 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
            val lp2 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) }
            val lp3 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            pickRow.addView(pickBtn(tr("paste")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clip.isNullOrEmpty()) {
                    sendToField?.setText(clip)
                    updateQuote()
                } else {
                    toast(tr("clipboard_empty"))
                }
            }, lp1)
            pickRow.addView(pickBtn(tr("address_book")) { bookPicker = true; showAddressBook() }, lp2)
            pickRow.addView(pickBtn(tr("scan_qr")) { scanQr() }, lp3)
            col.addView(pickRow)

            // Recently used (§20): the recipients of submitted
            // sends, newest first — one tap fills the To field so
            // the amount is all that's left to type. An address
            // saved in the book shows its name (§34, the §20
            // labelling restored with the book). An empty list
            // renders nothing at all.
            val recents = loadRecents()
            if (recents.isNotEmpty()) {
                val book = loadBook()
                body(col, tr("recently_used"), PRIMARY, 16f)
                for (address in recents) {
                    val c = card(col)
                    c.setOnClickListener {
                        sendToField?.setText(address)
                        updateQuote()
                    }
                    val name = Contacts.nameFor(book, address)?.takeIf { it.isNotEmpty() }
                    if (name != null) {
                        body(c, name, PRIMARY, 17f)
                        body(c, shortAddress(address), MUTED, 14.5f)
                    } else {
                        body(c, shortAddress(address), PRIMARY, 17f)
                    }
                }
            }

            body(col, tr("amount_orn"), PRIMARY, 16f)
            sendBalanceLine = TextView(this).apply {
                textSize = 15f
                setTextColor(SECONDARY)
                setPadding(0, 0, 0, dp(6))
            }
            col.addView(sendBalanceLine)
            paintSendBalance(cachedBalance(), stale = false)
            val amountRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            sendAmountField = EditText(this).apply {
                hint = "0.0"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setTextColor(PRIMARY)
                setHintTextColor(MUTED)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            amountRow.addView(sendAmountField,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
            val maxBtn = styledButton(tr("max"), filled = false) { _ ->
                // Instant and local: MAX is the freshest known
                // spendable minus its own fee (FeeMath mirrors the
                // bridge's fixed point exactly). No network fetch, no
                // "Working…" — and the send itself still re-checks
                // the balance against the validators inside the
                // bridge before signing, so a stale figure here can
                // only ever produce a refusal, never a bad payment.
                val spendable = sendSpendable
                if (spendable == null) {
                    toast(tr("balance_unknown_max"))
                } else {
                    sendAmountField?.setText(formatOrn(FeeMath.maxSendableUnits(spendable).toString()))
                    updateQuote()
                }
            }
            amountRow.addView(maxBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            col.addView(amountRow)

            sendFeeLine = TextView(this).apply {
                textSize = 15f
                setTextColor(SECONDARY)
                setPadding(0, dp(4), 0, dp(10))
            }
            col.addView(sendFeeLine)
            val error = errorLabel(col)

            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { updateQuote() }
            }
            sendToField?.addTextChangedListener(watcher)
            sendAmountField?.addTextChangedListener(watcher)

            button(col, tr("continue_btn"), filled = true) {
                // Straight to the confirm screen, immediately: the
                // quote is local math — the pinned genesis fee rule,
                // mirrored in FeeMath, with the same validations the
                // bridge's (also local) nativeQuoteSend applied.
                // Nothing here waits on the network or queues behind
                // another bridge call, and nativeSend re-validates
                // everything before it signs.
                val to = sendToField?.text?.toString().orEmpty()
                val units = ornToUnits(sendAmountField?.text?.toString().orEmpty())
                val address = FeeMath.canonicalAddress(to)
                val amount = units?.let { try { BigInteger(it) } catch (_: Exception) { null } }
                when {
                    units == null ->
                        error.text = tr("amount_invalid")
                    address == null ->
                        error.text = tr("not_orien_address")
                    amount == null || amount.signum() <= 0 ->
                        error.text = tr("amount_zero")
                    amount > U64_MAX ->
                        error.text = tr("amount_large")
                    else -> {
                        val fee = FeeMath.feeUnits(amount)
                        sendQuote = JSONObject()
                            .put("address", address)
                            .put("amountUnits", amount.toString())
                            .put("feeUnits", fee.toString())
                            .put("totalUnits", (amount + fee).toString())
                        showSendConfirm()
                    }
                }
            }
            refreshSendBalance()
        }
    }

    /** The last cached balance reply (public data), if any. */
    private fun cachedBalance(): JSONObject? =
        prefs().getString(wkey("balance"), null)?.let { parse(it) }?.takeIf { it.optBoolean("ok") }

    /** Paint the send screen's "Available to spend" line with the
     * same effective figure Home headlines: the quorum-agreed
     * spendable when there is one, else the checkpoint balance
     * (marked as such). `stale` marks a value the latest refresh
     * failed to update. */
    private fun paintSendBalance(balance: JSONObject?, stale: Boolean) {
        val line = sendBalanceLine ?: return
        val spendable = balance?.let { spendableOf(it) }
        val proven = balance?.let { optText(it, "provenUnits") }
        line.text = when {
            spendable != null ->
                if (stale) trf("avail_stale", formatOrn(spendable.toString()))
                else trf("avail_line", formatOrn(spendable.toString()))
            proven != null ->
                if (stale) trf("avail_checkpoint_stale", formatOrn(proven))
                else trf("avail_checkpoint", formatOrn(proven))
            stale -> tr("avail_unknown")
            else -> tr("avail_dash")
        }
    }

    /** Bounded balance refresh for the send screen: updates the
     * shared cache, the available line, and the figure MAX computes
     * from. Failure lands as the stale state, never a spinner. */
    private fun refreshSendBalance() {
        val forAddress = walletAddress
        val forDir = dir()
        backgroundBounded({
            if (!isLoaded()) parse(OrienBridge.nativeLoadWallet(forDir))
            OrienBridge.nativeGetBalance()
        }) { raw ->
            if (screen != Screen.SEND) return@backgroundBounded
            if (walletAddress != forAddress) return@backgroundBounded
            val bal = raw?.let { parse(it) }
            if (bal != null &&
                FeeMath.balanceUsable(bal.optBoolean("ok"), bal.optLong("answered")) &&
                (forAddress == null || bal.optString("address") == forAddress)) {
                prefs().edit()
                    .putString(wkey("balance"), raw)
                    .putLong(wkey("balanceAt"), System.currentTimeMillis())
                    .apply()
                spendableOf(bal)?.let { sendSpendable = it }
                paintSendBalance(bal, stale = false)
            } else {
                paintSendBalance(cachedBalance(), stale = true)
            }
        }
    }

    /** Live fee hint while typing: synchronous local math only
     * (FeeMath mirrors the pinned genesis fee rule) — no network, no
     * queueing behind other bridge calls, so the hint is instant. */
    private fun updateQuote() {
        val to = sendToField?.text?.toString().orEmpty()
        val units = ornToUnits(sendAmountField?.text?.toString().orEmpty())
        val amount = units?.let { try { BigInteger(it) } catch (_: Exception) { null } }
        sendFeeLine?.text = when {
            amount == null -> ""
            !FeeMath.isAddress(to) -> tr("not_orien_address")
            else -> {
                val fee = FeeMath.feeUnits(amount)
                trf(
                    "fee_total",
                    formatOrn(fee.toString()),
                    formatOrn((amount + fee).toString())
                )
            }
        }
    }

    private fun scanQr() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            expectingInternalReturn = true
            startActivityForResult(Intent(this, ScanActivity::class.java), REQ_SCAN)
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            expectingInternalReturn = true
            startActivityForResult(Intent(this, ScanActivity::class.java), REQ_SCAN)
        } else if (requestCode == REQ_CAMERA) {
            toast(tr("camera_permission"))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PROFILE_IMAGE) {
            // The profile picture/banner pick (§35): read the
            // picked image's bytes (capped at the board's own
            // 10 MB) and upload them through the bridge; the
            // edit screen then rebuilds with the new picture.
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                val bytes = try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val buffer = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val n = stream.read(chunk)
                            if (n < 0) break
                            total += n
                            if (total > 10 * 1024 * 1024) break
                            buffer.write(chunk, 0, n)
                        }
                        if (total > 10 * 1024 * 1024) null else buffer.toByteArray()
                    }
                } catch (_: Exception) { null }
                if (bytes == null) {
                    toast(tr("net_picture_too_big"))
                } else {
                    val banner = pendingProfileImageBanner
                    backgroundBounded({
                        parse(OrienBridge.nativeNetworkUploadImage(dir(), bytes, banner))
                    }) { result ->
                        if (result?.optBoolean("ok") == true) {
                            networkImageCache.clear()
                            if (screen == Screen.NETWORK_EDIT) showNetworkEdit()
                        } else {
                            toast(result?.optString("error")?.takeIf { it.isNotEmpty() }
                                ?: tr("net_unreachable"))
                        }
                    }
                }
            }
            return
        }
        if (requestCode == REQ_FILE) {
            // The Browser's file chooser (§24): whatever the
            // picker or the camera produced goes back to the
            // page's file input — the site's own upload then
            // runs. A cancelled pick delivers null, which is how
            // the page learns the input was cleared.
            val callback = fileChooserCallback ?: return
            fileChooserCallback = null
            val capture = pendingCapture
            pendingCapture = null
            if (resultCode != RESULT_OK) {
                callback.onReceiveValue(null)
                return
            }
            val uris = mutableListOf<Uri>()
            val clip = data?.clipData
            when {
                clip != null -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                data?.data != null -> uris.add(data.data!!)
                capture != null -> uris.add(capture)
            }
            callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
            return
        }
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK) {
            val text = data?.getStringExtra("text")?.trim()
            if (!text.isNullOrEmpty() && screen == Screen.SEND) {
                sendToField?.setText(text)
                updateQuote()
            } else if (!text.isNullOrEmpty() && screen == Screen.RECEIVE) {
                // §32 (v0.6.2): Receive's own Scan button — the
                // decoded text must BE an Orien address (the same
                // canonical check the QR screen uses) before it is
                // handed on: a valid scan lands on Send with the
                // recipient filled; anything else is rejected
                // here and the Receive screen stays up.
                val scanned = FeeMath.canonicalAddress(text)
                if (scanned != null) {
                    showSend()
                    sendToField?.setText(scanned)
                    updateQuote()
                } else {
                    toast(tr("qr_not_orien"))
                }
            } else if (!text.isNullOrEmpty() && screen == Screen.QR) {
                // The QR screen's scan mode (§23): the decoded
                // text must BE an Orien address (the same
                // canonical check Send uses) before it is shown
                // or handed on — anything else is rejected here,
                // never passed to Send.
                val scanned = FeeMath.canonicalAddress(text)
                if (scanned != null) {
                    qrScannedAddress = scanned
                    qrScanMode = true
                    showQr()
                } else {
                    toast(tr("qr_not_orien"))
                }
            }
        }
    }

    private fun showSendConfirm() {
        val quote = sendQuote ?: return showSend()
        show(Screen.SEND_CONFIRM, secure = false) { col ->
            title(col, tr("check_send"))
            val c = card(col)
            body(c, tr("to_label"), MUTED, 14.5f)
            body(c, quote.optString("address"), PRIMARY, 15f)
            body(c, tr("amount_row"), MUTED, 14.5f)
            body(c, trf("orn_fmt", formatOrn(quote.optString("amountUnits"))), PRIMARY, 18f)
            body(c, tr("network_fee"), MUTED, 14.5f)
            body(c, trf("orn_fmt", formatOrn(quote.optString("feeUnits"))), PRIMARY, 18f)
            body(c, tr("total_row"), MUTED, 14.5f)
            body(c, trf("orn_fmt", formatOrn(quote.optString("totalUnits"))), PRIMARY, 20f)
            button(col, tr("send_now"), filled = true) {
                // The payment starts with this tap and the user lands
                // on a status screen immediately — no button sits at
                // "Working…" while the network decides. Exactly one
                // payment is created, by this one nativeSend call
                // (persist-before-sign inside the bridge, unchanged).
                // Its outcome is routed by whichever proves it first:
                // nativeSend's own return, or the Sending screen's
                // parallel poll of the payment's state (§18.6). The
                // poll only reads — it can never sign, finish, or
                // duplicate anything — and success is never claimed
                // before a quorum-backed final.
                sendResolved = false
                sendGeneration++
                sendingSeq = lastKnownSeq
                sendingBefore = sendSpendable
                sendingStartedAt = System.currentTimeMillis()
                noteRecentRecipient(quote.optString("address"))
                showSending(quote)
                val generation = sendGeneration
                background({
                    parse(OrienBridge.nativeSend(quote.optString("address"), quote.optString("amountUnits")))
                }) { result ->
                    if (sendResolved) {
                        // The poll proved the outcome first; just
                        // keep the caches honest and stay put.
                        refreshPendingCache()
                        return@background
                    }
                    sendResolved = true
                    if (screen == Screen.SENDING) {
                        routeSendOutcome(result, null)
                    } else {
                        // The user left for Home while it settled: a
                        // payment that is not final waits behind the
                        // Home pending banner; a toast carries the
                        // outcome itself.
                        refreshPendingCache()
                        if (!result.optBoolean("ok")) {
                            toast(result.optString("error", tr("payment_refused")))
                        } else when (result.optString("status")) {
                            "final" -> toast(tr("sent_check"))
                            "pending" -> toast(tr("not_final_banner"))
                            "blocked" -> toast(tr("blocked_banner"))
                        }
                        if (screen == Screen.HOME) refreshHome()
                    }
                }
                pollSendOutcome(generation, quote)
            }
        }
    }

    /** The status screen shown the moment a send starts. It is
     * replaced by the real outcome (Sent / Not final yet / A payment
     * is waiting) when the bridge reports it — it never claims
     * success early. The user can leave for Home at any time. */
    private fun showSending(quote: JSONObject) {
        show(Screen.SENDING, secure = false) { col ->
            title(col, tr("sending"))
            val c = card(col)
            body(c, trf("amount_to", formatOrn(quote.optString("amountUnits")), shortAddress(quote.optString("address"))), PRIMARY, 18f)
            body(c, tr("sending_body"), SECONDARY, 15.5f)
            val bar = ProgressBar(this).apply { isIndeterminate = true }
            col.addView(bar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(8) })
            button(col, tr("back_home")) { showHome() }
        }
    }

    /** The Sending screen's parallel poll (§18.6; interval
     * tightened 3 s → 1.5 s in §22): every poll it reads the
     * payment's own state from the validators —
     * a bridge read that takes no wallet lock, so it truly runs
     * alongside the send — and routes the outcome the moment one is
     * proven: final (the payment's number consumed on a
     * certificate-backed proof and the agreed balance down by the
     * payment), gone (a checkpoint cancelled it; nothing moved), or,
     * after a bounded minute-plus of proven waiting, the pending
     * outcome the resume flow owns. */
    private fun pollSendOutcome(generation: Int, quote: JSONObject) {
        swapHandler.postDelayed({
            if (generation != sendGeneration || sendResolved || screen != Screen.SENDING) {
                return@postDelayed
            }
            val seq = sendingSeq
            val address = walletAddress
            if (seq == null || address == null) return@postDelayed
            backgroundBounded({
                OrienBridge.nativePaymentState(
                    address, seq,
                    quote.optString("amountUnits"),
                    sendingBefore?.toString() ?: ""
                )
            }) { raw ->
                if (generation != sendGeneration || sendResolved || screen != Screen.SENDING) {
                    return@backgroundBounded
                }
                val state = raw?.let { parse(it) }
                val waited = System.currentTimeMillis() - sendingStartedAt
                when {
                    state == null || !state.optBoolean("ok") ->
                        pollSendOutcome(generation, quote)
                    state.optString("state") == "final" -> {
                        sendResolved = true
                        routeSendOutcome(
                            JSONObject()
                                .put("ok", true)
                                .put("status", "final")
                                .put("seq", seq)
                                .put("to", quote.optString("address"))
                                .put("amountUnits", quote.optString("amountUnits"))
                                .put("feeUnits", quote.optString("feeUnits")),
                            null
                        )
                    }
                    state.optString("state") == "gone" -> {
                        sendResolved = true
                        routeSendOutcome(
                            JSONObject()
                                .put("ok", true)
                                .put("status", "gone")
                                .put("to", quote.optString("address"))
                                .put("amountUnits", quote.optString("amountUnits")),
                            null
                        )
                    }
                    waited > 75_000 && state.optString("state") == "waiting" -> {
                        // Proven pending: the payment's number is
                        // still the account's current one, so the
                        // signed payment demonstrably exists and is
                        // unfinished. The resume flow owns it now.
                        sendResolved = true
                        routeSendOutcome(
                            JSONObject()
                                .put("ok", true)
                                .put("status", "pending")
                                .put("seq", seq)
                                .put("to", quote.optString("address"))
                                .put("amountUnits", quote.optString("amountUnits"))
                                .put("error", tr("network_slow")),
                            null
                        )
                    }
                    waited > 300_000 -> {
                        // Stop polling; nativeSend's own return (or
                        // the Home pending banner) remains the path.
                    }
                    else -> pollSendOutcome(generation, quote)
                }
            }
        }, 1_500)
    }

    /** Refresh the cached pending state (the Home banner's data). */
    private fun refreshPendingCache() {
        val forAddress = walletAddress
        background({ parse(OrienBridge.nativePending()) }) { pen ->
            if (walletAddress != forAddress) return@background
            if (pen.optBoolean("ok")) {
                lastPending = pen
                prefs().edit().putString(wkey("pending"), pen.toString()).apply()
            }
        }
    }

    /** Route a nativeSend / nativeResume reply. Refusals (ok:false)
     * happened BEFORE signing — safe to show as an error and retry. */
    private fun routeSendOutcome(result: JSONObject, error: TextView?) {
        if (!result.optBoolean("ok")) {
            if (error != null) {
                error.text = result.optString("error", tr("payment_refused"))
            } else {
                toast(result.optString("error", tr("payment_refused")))
                showHome()
            }
            return
        }
        // §24 send write-through: every ok outcome here is a
        // SIGNED payment (final, still pending, blocked behind
        // an earlier one, or already gone) — the sender's cached
        // balance predates it by construction. Drop the cache
        // the moment the outcome routes, so Home can never paint
        // the pre-send balance as current; returning Home then
        // fetches the real balance behind an honest "Updating…".
        // (Refusals returned above, before signing, keep the
        // cache — it is still true for them.)
        if (RefreshGate.sendInvalidates(walletAddress, walletAddress)) {
            val edit = prefs().edit()
            for (name in RefreshGate.SEND_INVALIDATED_KEYS) edit.remove(wkey(name))
            edit.apply()
            homeFetchFailed = false
        }
        when (result.optString("status")) {
            "final", "pending", "blocked", "gone" -> showSendResult(result)
            else -> showHome()
        }
    }

    private fun showSendResult(result: JSONObject) {
        // Keep the pending state fresh for the home banner.
        refreshPendingCache()
        show(Screen.SEND_RESULT, secure = false) { col ->
            when (result.optString("status")) {
                "final" -> {
                    title(col, tr("sent_check"))
                    val c = card(col)
                    body(c, trf("amount_to", formatOrn(result.optString("amountUnits")), shortAddress(result.optString("to"))), PRIMARY, 18f)
                    // A payment's identifier on Orien is its number
                    // under the sender's account — the bridge returns
                    // it as "seq". (The network is blockless: there
                    // is no transaction hash.) Detail lines below use
                    // only fields that are really present; an absent
                    // field is hidden, never rendered as "null".
                    if (!result.isNull("seq")) {
                        body(c, trf("payment_n", result.optLong("seq")), SECONDARY, 15.5f)
                    }
                    val note = optText(result, "note")
                    val detail = when {
                        note != null -> note
                        !result.isNull("inCheckpoint") ->
                            trf("final_checkpoint", result.optLong("inCheckpoint"))
                        !result.isNull("votes") ->
                            trf("final_votes", result.optLong("votes"), result.optLong("confirmations"))
                        else -> tr("final_plain")
                    }
                    body(c, detail, SECONDARY, 15.5f)
                    // Offer to save a new recipient, one tap
                    // (§20, restored §34 with the book — now on
                    // Contacts' desktop rules: a name that
                    // breaks them is refused with its reason,
                    // never saved silently wrong).
                    val to = result.optString("to")
                    if (to.isNotEmpty() && to != walletAddress && !bookContains(to)) {
                        body(col, tr("save_address_q"), SECONDARY, 15.5f)
                        val nameField = textField(col, tr("name_for_address"),
                            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
                        val saveError = errorLabel(col)
                        button(col, tr("save_address"), filled = false) {
                            val name = nameField.text.toString().trim()
                            val book = loadBook()
                            val refusal = Contacts.validate(book, name, to)
                            if (refusal != null) {
                                saveError.text = bookRefusalText(refusal)
                            } else {
                                saveBook(Contacts.upsert(
                                    book, name, to,
                                    nowSeconds = System.currentTimeMillis() / 1000
                                ))
                                toast(tr("saved_book"))
                                showHome()
                            }
                        }
                    }
                }
                "pending" -> {
                    title(col, tr("not_final_yet"))
                    val c = card(col)
                    body(
                        c,
                        trf(
                            "not_final_body",
                            result.optLong("seq"),
                            formatOrn(result.optString("amountUnits")),
                            shortAddress(result.optString("to"))
                        ),
                        PRIMARY, 16.5f
                    )
                    body(c, result.optString("error", ""), MUTED, 14.5f)
                    button(col, tr("try_finish"), filled = true) { btn ->
                        busyButton(btn, { parse(OrienBridge.nativeResume()) }) { r ->
                            routeSendOutcome(r, null)
                        }
                    }
                }
                "blocked" -> {
                    val pending = result.optJSONObject("pending")
                    title(col, tr("waiting_title"))
                    val c = card(col)
                    if (pending != null) {
                        body(
                            c,
                            trf(
                                "waiting_body",
                                pending.optLong("seq"),
                                formatOrn(pending.optString("amountUnits")),
                                shortAddress(pending.optString("to"))
                            ),
                            PRIMARY, 16.5f
                        )
                    }
                    if (result.optBoolean("locked")) {
                        body(c, tr("locked_body"), SECONDARY, 15.5f)
                    } else {
                        button(col, tr("finish_waiting"), filled = true) { btn ->
                            busyButton(btn, { parse(OrienBridge.nativeResume()) }) { r ->
                                routeSendOutcome(r, null)
                            }
                        }
                    }
                }
                "gone" -> {
                    // Only the parallel poll reports this (§18.6): a
                    // checkpoint closed over the payment's number and
                    // cancelled it before it could finish. Nothing
                    // moved, the account is free, and sending again —
                    // a NEW payment — is safe.
                    title(col, tr("didnt_go"))
                    val c = card(col)
                    body(
                        c,
                        trf(
                            "gone_body",
                            formatOrn(result.optString("amountUnits")),
                            shortAddress(result.optString("to"))
                        ),
                        PRIMARY, 16.5f
                    )
                    button(col, tr("send_again"), filled = true) { showSend() }
                }
            }
            button(col, tr("back_home")) { showHome() }
        }
    }

    // ------------------------------------------------------------ pending

    private fun showPending() {
        show(Screen.PENDING, secure = false) { col ->
            title(col, tr("pending_title"))
            val pen = lastPending
            val pending = pen?.optJSONObject("pending")
            val c = card(col)
            if (pending != null) {
                body(
                    c,
                    trf(
                        "pending_line",
                        pending.optLong("seq"),
                        formatOrn(pending.optString("amountUnits", "0")),
                        shortAddress(pending.optString("to")),
                        formatOrn(pending.optString("feeUnits", "0"))
                    ),
                    PRIMARY, 16.5f
                )
            } else {
                body(c, tr("checking_state"), PRIMARY, 16.5f)
            }
            body(c, tr("pending_body"), SECONDARY, 15.5f)
            if (pen != null && pen.optBoolean("locked")) {
                body(c, tr("locked_body2"), SECONDARY, 15.5f)
            } else {
                val error = errorLabel(col)
                button(col, tr("finish_payment"), filled = true) { btn ->
                    busyButton(btn, { parse(OrienBridge.nativeResume()) }) { result ->
                        routeSendOutcome(result, error)
                    }
                }
            }
            // Refresh the state in the background and repaint if it changed.
            val forAddress = walletAddress
            background({ parse(OrienBridge.nativePending()) }) { fresh ->
                if (screen != Screen.PENDING) return@background
                if (walletAddress != forAddress) return@background
                if (fresh.optBoolean("ok")) {
                    lastPending = fresh
                    prefs().edit().putString(wkey("pending"), fresh.toString()).apply()
                    if (!fresh.optBoolean("hasPending")) {
                        toast(tr("final_now"))
                        showHome()
                    } else {
                        showPending()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ history (PCoin "Activity" layout)

    private fun kindLabel(kind: String): String = when (kind) {
        "received" -> tr("kind_received")
        "sent" -> tr("kind_sent")
        "mined" -> tr("kind_mined")
        "fees" -> tr("kind_fees")
        "claimed" -> tr("kind_claimed")
        "refunded" -> tr("kind_refunded")
        "unstaked" -> tr("kind_unstaked")
        else -> kind
    }

    private fun entriesFrom(json: JSONObject): List<HEntry> {
        val arr = json.optJSONArray("entries") ?: return emptyList()
        val list = mutableListOf<HEntry>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            list.add(
                HEntry(
                    kind = e.optString("kind"),
                    incoming = e.optBoolean("incoming"),
                    amountUnits = e.optString("amountUnits", "0"),
                    epoch = e.optLong("epoch"),
                    time = if (e.isNull("time")) null else e.optLong("time"),
                    counterparty = if (e.isNull("counterparty")) null else e.optString("counterparty"),
                    payment = if (e.isNull("payment")) null else e.optString("payment")
                )
            )
        }
        return list.reversed() // bridge returns oldest first; UI is newest first
    }

    private fun showHistory() {
        // §23: the history slot view is rebuilt with this screen,
        // so the render signature must reset — otherwise the
        // diff-skip in renderHistory would leave the fresh slot
        // blank when the data happens to be unchanged.
        historyRenderedSig = null
        showFixed(Screen.HISTORY) { root ->
            // Header row: the title alone. §24: the Refresh
            // button that sat at its end is gone — pull-to-
            // refresh is the only manual refresh on Activity
            // too (refreshHistory is reached from the pull
            // path, the screen open and the auto-refresh loop).
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = tr("activity")
                textSize = 25f
                setTextColor(PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(10))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(header)
            historySubtitle = TextView(this).apply {
                textSize = 15f
                setTextColor(SECONDARY)
                setPadding(0, 0, 0, dp(10))
            }
            root.addView(historySubtitle)

            historyPullBar = ProgressBar(this).apply {
                isIndeterminate = true
                visibility = View.GONE
            }
            root.addView(historyPullBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(6) })

            val search = EditText(this).apply {
                hint = tr("search_hint")
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setTextColor(PRIMARY)
                setHintTextColor(MUTED)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        historyQuery = s?.toString()?.trim()?.lowercase().orEmpty()
                        renderHistory()
                    }
                })
            }
            val searchLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            root.addView(search, searchLp)

            // Filter chips: All / Sent / Received.
            val chips = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(6))
            }
            historyChips = mutableMapOf()
            for ((key, label) in listOf("all" to tr("filter_all"), "sent" to tr("kind_sent"), "received" to tr("kind_received"))) {
                val chip = Button(this).apply {
                    text = label
                    isAllCaps = false
                    textSize = 15.5f
                    setOnClickListener {
                        historyFilter = key
                        paintChips()
                        renderHistory()
                    }
                }
                historyChips[key] = chip
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
                chips.addView(chip, lp)
            }
            root.addView(chips)
            paintChips()

            val scroll = PullScrollView(this)
            scroll.applyTheme(appTheme)
            historySlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            scroll.addView(historySlot)
            scroll.onRefresh = { pullRefreshHistory() }
            root.addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))

            // Instant paint from cache, then a background refresh.
            val cached = prefs().getString(wkey("history"), null)
            if (cached != null) {
                val parsed = parse(cached)
                if (parsed.optBoolean("ok")) {
                    historyAll = entriesFrom(parsed)
                    historyLoaded = true
                }
            }
            renderHistory()
            refreshHistory(showError = false)
            if (!historyAutoRunning) {
                historyAutoRunning = true
                swapHandler.postDelayed(historyAutoRefresh, 20_000)
            }
        }
    }

    /** One Activity fetch, INCREMENTAL against the per-address
     * cache (§22): with a cache on disk, only epochs from the
     * newest cached epoch on are requested (the bridge's
     * nativeGetHistorySince) and merged — cached entries older
     * than that epoch are kept, the fetched epoch replaces its
     * cached copy wholesale (a page carries whole epochs), and
     * anything newer appends. The first-ever fetch for an
     * address is the full read, exactly as before. Runs on the
     * bounded fetch pool; persists the merged reply as the new
     * cache and returns it, or null on any failure (the cache
     * then stays exactly as it was). */
    private fun fetchHistoryMerged(): String? {
        val cachedRaw = prefs().getString(wkey("history"), null)
        val cached = cachedRaw?.let { parse(it) }
        val cachedEntries = if (cached != null && cached.optBoolean("ok")) {
            cached.optJSONArray("entries")
        } else {
            null
        }
        if (cachedEntries == null) {
            val raw = OrienBridge.nativeGetHistory()
            val fresh = parse(raw)
            if (!fresh.optBoolean("ok")) return null
            prefs().edit().putString(wkey("history"), raw).apply()
            return raw
        }
        var from = 0L
        for (i in 0 until cachedEntries.length()) {
            val e = cachedEntries.optJSONObject(i) ?: continue
            if (e.optLong("epoch") > from) from = e.optLong("epoch")
        }
        val fresh = parse(OrienBridge.nativeGetHistorySince(from))
        if (!fresh.optBoolean("ok")) return null
        val merged = JSONArray()
        for (i in 0 until cachedEntries.length()) {
            val e = cachedEntries.optJSONObject(i) ?: continue
            if (e.optLong("epoch") < from) merged.put(e)
        }
        val freshEntries = fresh.optJSONArray("entries") ?: JSONArray()
        for (i in 0 until freshEntries.length()) {
            freshEntries.optJSONObject(i)?.let { merged.put(it) }
        }
        val raw = JSONObject()
            .put("ok", true)
            .put("epoch", fresh.optLong("epoch"))
            .put("since", cached!!.optLong("since"))
            .put("entries", merged)
            .toString()
        prefs().edit().putString(wkey("history"), raw).apply()
        return raw
    }

    /** The one Activity refresh path — screen open, pull-to-
     * refresh (§24: no Refresh button anymore) and the
     * auto-refresh loop all land here.
     * Bounded like the balance fetch (backgroundBounded) and
     * deduped: a call while one is in flight is dropped, never
     * stacked. A failed attempt retries once quietly (§19) before
     * anything is said about it; the cached entries stay painted
     * throughout. */
    private fun refreshHistory(showError: Boolean, onSettled: () -> Unit = {}) {
        if (historyRefreshing) {
            onSettled()
            return
        }
        historyRefreshing = true
        attemptHistoryRefresh(showError, retry = true, onSettled)
    }

    private fun attemptHistoryRefresh(showError: Boolean, retry: Boolean, onSettled: () -> Unit) {
        val forAddress = walletAddress
        backgroundBounded({ fetchHistoryMerged() }, HISTORY_TIMEOUT_SECONDS) { raw ->
            if (walletAddress != forAddress) {
                historyRefreshing = false
                onSettled()
                return@backgroundBounded
            }
            if (screen != Screen.HISTORY) {
                historyRefreshing = false
                onSettled()
                return@backgroundBounded
            }
            val result = raw?.let { parse(it) }
            if (result != null && result.optBoolean("ok")) {
                historyRefreshing = false
                onSettled()
                historyAll = entriesFrom(result)
                historyLoaded = true
                renderHistory()
            } else if (retry) {
                swapHandler.postDelayed({
                    if (screen == Screen.HISTORY) {
                        attemptHistoryRefresh(showError, retry = false, onSettled)
                    } else {
                        historyRefreshing = false
                        onSettled()
                    }
                }, 2_500)
            } else {
                historyRefreshing = false
                onSettled()
                if (showError) {
                    toast(result?.optString("error", tr("load_failed"))
                        ?: tr("load_failed_time"))
                }
            }
        }
    }

    /** Pull-to-refresh on Activity: refreshHistory with the pull
     * spinner shown while it runs. */
    private fun pullRefreshHistory() {
        if (historyRefreshing) return
        historyPullBar?.visibility = View.VISIBLE
        refreshHistory(showError = true) { historyPullBar?.visibility = View.GONE }
    }

    private fun paintChips() {
        for ((key, chip) in historyChips) {
            val active = key == historyFilter
            chip.background = GradientDrawable().apply {
                if (active) setColor(ACCENT) else setColor(0x00000000)
                cornerRadius = dp(20).toFloat()
                if (!active) setStroke(dp(1), ACCENT)
            }
            chip.setTextColor(if (active) ACCENT_INK else ACCENT)
        }
    }

    private fun renderHistory() {
        val slot = historySlot ?: return
        // §34: the book's names label counterparties again (the
        // §20 labelling, restored with the book) — and a name is
        // a search haystack too, so a person can be found by the
        // name the owner gave them.
        val book = loadBook()
        val filtered = historyAll.filter { entry ->
            val directionOk = when (historyFilter) {
                "sent" -> !entry.incoming
                "received" -> entry.incoming
                else -> true
            }
            if (!directionOk) return@filter false
            if (historyQuery.isEmpty()) return@filter true
            val haystacks = listOfNotNull(
                entry.counterparty, entry.payment, kindLabel(entry.kind),
                entry.counterparty?.let { Contacts.nameFor(book, it) }
            )
            haystacks.any { it.lowercase().contains(historyQuery) }
        }
        // §23 smoothness: if exactly this list was painted last
        // time, end quietly — a refresh that returns identical
        // entries must not rebuild the list (no flicker, no
        // scroll jump, no re-measure of unchanged rows).
        val sig = buildString {
            append(historyLoaded).append('|').append(historyFilter).append('|').append(historyQuery)
            for (e in filtered) {
                append('|').append(e.kind).append(',').append(e.incoming).append(',')
                    .append(e.amountUnits).append(',').append(e.epoch).append(',')
                    .append(e.time).append(',').append(e.counterparty).append(',')
                    .append(e.payment).append(',')
                    .append(e.counterparty?.let { Contacts.nameFor(book, it) })
            }
        }
        if (sig == historyRenderedSig) return
        historyRenderedSig = sig
        slot.removeAllViews()
        historySubtitle?.text = trf("count_so_far", filtered.size)
        if (filtered.isEmpty()) {
            // An empty list before the first successful fetch means
            // "still loading", not "nothing ever happened" (§19).
            body(slot, if (historyLoaded) tr("nothing_yet") else tr("loading_activity"), MUTED, 15.5f)
            return
        }
        for (entry in filtered) {
            val c = card(slot)
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(this).apply {
                text = kindLabel(entry.kind)
                textSize = 17f
                setTextColor(PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(TextView(this).apply {
                text = (if (entry.incoming) "+" else "−") + formatOrn(entry.amountUnits)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (entry.incoming) ACCENT else PRIMARY)
            })
            c.addView(top)
            // Detail line: the closest true equivalent of PCoin's
            // confirmations line — the checkpoint that settled it, or
            // "Final" for the epoch under way.
            body(c, if (entry.time != null) trf("checkpoint_n", entry.epoch) else tr("final_word"), SECONDARY, 15f)
            if (entry.time != null) {
                body(
                    c,
                    SimpleDateFormat("d MMM yyyy, HH:mm", uiLocale()).format(Date(entry.time * 1000)),
                    MUTED, 14.5f
                )
            }
            val other = entry.counterparty
            if (other != null) {
                val name = Contacts.nameFor(book, other)
                val who = if (name != null) trf("name_addr", name, shortAddress(other)) else shortAddress(other)
                body(c, if (entry.incoming) trf("from_who", who) else trf("to_who", who), SECONDARY, 15f)
            } else if (entry.kind == "mined" || entry.kind == "fees") {
                body(c, tr("orien_network"), SECONDARY, 15f)
            }
            if (entry.payment != null) {
                val idView = TextView(this).apply {
                    text = entry.payment
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                    setTextColor(MUTED)
                }
                c.addView(idView)
            }
        }
    }

    // ------------------------------------------------------------ address book (§20, restored §34)

    private fun bookFile(): File = File(filesDir, "address-book.json")

    /** The book, in Contacts' list order. The file is read on
     * demand (it is small and screens are rebuilt per show);
     * a missing or unreadable file is an empty book. */
    private fun loadBook(): List<Contacts.Contact> {
        return try {
            val file = bookFile()
            if (file.isFile) Contacts.parse(file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveBook(book: List<Contacts.Contact>) {
        try { bookFile().writeText(Contacts.serialize(book)) } catch (_: Exception) {}
    }

    private fun bookContains(address: String): Boolean =
        Contacts.contains(loadBook(), address)

    /** A save refusal as the screen shows it: Contacts' problem
     * in the tables' words, naming the other contact where the
     * desktop's wording does. */
    private fun bookRefusalText(refusal: Contacts.Refusal): String = when (refusal.problem) {
        Contacts.Problem.NAME_EMPTY -> tr("book_name_empty")
        Contacts.Problem.NAME_LONG -> tr("book_name_long")
        Contacts.Problem.ADDRESS_INVALID -> tr("address_invalid")
        Contacts.Problem.DUP_ADDRESS -> trf("book_dup_address", refusal.otherName ?: "")
        Contacts.Problem.DUP_NAME -> trf("book_dup_name", refusal.otherName ?: "")
    }

    private fun showAddressBook() {
        // One screen in both its lives (§20, restored §34): the
        // Send flow's recipient picker, and the book itself,
        // reached from Settings. System Back — via NavGraph —
        // returns to Send for the picker and to Home otherwise
        // (§32: there is no in-app Back button). A search field
        // filters by name or address: in the picker that is how
        // a recipient is found by name.
        show(Screen.ADDRESS_BOOK, secure = false) { col ->
            title(col, tr("address_book"))
            body(col, tr("book_body"), MUTED, 15f)
            val searchField = textField(col, tr("book_search_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            if (bookQuery.isNotEmpty()) searchField.setText(bookQuery)
            val listSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(listSlot)
            fun paintList() {
                listSlot.removeAllViews()
                val book = Contacts.search(loadBook(), bookQuery)
                // Orien Network members (§35): a saved member
                // shows as one card carrying all their verified
                // wallets, and a saved address that belongs to a
                // member (the board lookup, cached) groups under
                // that member instead of standing loose — the
                // desktop's Contacts grouping. Blocked people are
                // hidden, by id and by name (the desktop's rule).
                val query = bookQuery.trim().lowercase()
                val groupedIds = LinkedHashSet<Long>()
                for (entry in book) {
                    val profile = bookLookup[entry.address] ?: continue
                    val id = profile.optLong("id", -1)
                    if (id > 0 && id !in networkBlockedIds) groupedIds.add(id)
                }
                val memberIds = LinkedHashSet<Long>()
                for (member in loadMembers()) {
                    if (member.id in networkBlockedIds) continue
                    if (Network.isBlockedName(member.name, networkBlockedNames)) continue
                    if (query.isNotEmpty() &&
                        !member.name.lowercase().contains(query)) continue
                    memberIds.add(member.id)
                }
                memberIds.addAll(groupedIds.filter { id ->
                    query.isEmpty() || (bookLookup.values.firstOrNull { it.optLong("id") == id }
                        ?.optString("name")?.lowercase()?.contains(query) == true)
                })
                for (id in memberIds) {
                    val saved = loadMembers().firstOrNull { it.id == id }
                    val info = memberInfoCache[id]
                    val fetched = memberInfoCache.containsKey(id)
                    val name = info?.optString("name")?.ifEmpty { null }
                        ?: saved?.name
                        ?: bookLookup.values.firstOrNull { it.optLong("id") == id }
                            ?.optString("name")
                        ?: continue
                    val count = info?.optJSONArray("wallets")?.length()
                    val c = card(listSlot)
                    c.setOnClickListener {
                        profileTargetId = id
                        showMemberProfile(Screen.MEMBER_DETAIL)
                    }
                    body(c, name, PRIMARY, 17f)
                    body(c, when (Network.memberSubtitle(count, fetched && info == null)) {
                        "gone" -> tr("net_profile_unavailable")
                        "none" -> tr("net_no_wallets")
                        "one" -> tr("net_linked_one")
                        "many" -> trf("net_linked_many", (count ?: 0).toString())
                        else -> tr("net_member_sub")
                    }, MUTED, 14.5f)
                }
                val loose = book.filter { entry ->
                    val profile = bookLookup[entry.address]
                    val grouped = profile != null && profile.optLong("id", -1) > 0 &&
                        profile.optLong("id") !in networkBlockedIds
                    !grouped && !Network.isBlockedName(entry.name, networkBlockedNames)
                }
                if (book.isEmpty() && memberIds.isEmpty()) {
                    body(listSlot, tr("book_empty"), SECONDARY, 16f)
                }
                for (entry in loose) {
                    val c = card(listSlot)
                    c.setOnClickListener {
                        if (bookPicker) {
                            bookPicker = false
                            showSend()
                            sendToField?.setText(entry.address)
                            updateQuote()
                        } else {
                            // The edit screen works on the FULL
                            // book's indices, not the filter's.
                            bookEditIndex = loadBook().indexOfFirst {
                                it.address == entry.address
                            }
                            if (bookEditIndex >= 0) showAddressEdit()
                        }
                    }
                    body(c, entry.name.ifEmpty { tr("no_name") }, PRIMARY, 17f)
                    body(c, shortAddress(entry.address), MUTED, 14.5f)
                }
            }
            paintList()
            // §35 enrichment: with a Network session, fetch the
            // blocked list, each saved member's profile, and the
            // profile behind every saved address, then repaint
            // with the grouping applied. Quiet when signed out.
            if (boardSignedIn) {
                refreshBlocked {
                    if (screen != Screen.ADDRESS_BOOK) return@refreshBlocked
                    val members = loadMembers()
                    val addresses = loadBook().map { it.address }
                    backgroundBounded({
                        val infos = members.map { member ->
                            member.id to parse(
                                OrienBridge.nativeNetworkProfile(dir(), member.id))
                        }
                        val lookup = if (addresses.isEmpty()) null else parse(
                            OrienBridge.nativeNetworkLookup(dir(), addresses.joinToString(",")))
                        infos to lookup
                    }) { fetched ->
                        if (screen != Screen.ADDRESS_BOOK || fetched == null) {
                            return@backgroundBounded
                        }
                        val (infos, lookup) = fetched
                        for ((id, result) in infos) {
                            memberInfoCache[id] =
                                if (result.optBoolean("ok")) result.optJSONObject("profile") else null
                        }
                        val lookupObj = lookup?.optJSONObject("lookup")
                        if (lookupObj != null) {
                            val keys = lookupObj.keys()
                            while (keys.hasNext()) {
                                val address = keys.next()
                                lookupObj.optJSONObject(address)
                                    ?.let { bookLookup[address] = it }
                            }
                        }
                        paintList()
                    }
                }
            }
            searchField.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    bookQuery = s?.toString().orEmpty()
                    paintList()
                }
            })
            button(col, tr("add_contact"), filled = true) {
                bookEditIndex = -1
                showAddressEdit()
            }
        }
    }

    private fun showAddressEdit() {
        val book = loadBook()
        val existing = if (bookEditIndex >= 0) book.getOrNull(bookEditIndex) else null
        show(Screen.ADDRESS_EDIT, secure = false) { col ->
            title(col, if (existing != null) tr("edit_contact") else tr("add_contact"))
            val nameField = textField(col, tr("name_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            val addressField = textField(col, tr("book_address_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                typeface = Typeface.MONOSPACE
                textSize = 15f
            }
            if (existing != null) {
                nameField.setText(existing.name)
                addressField.setText(existing.address)
            }
            button(col, tr("paste_address")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clip.isNullOrEmpty()) addressField.setText(clip) else toast(tr("clipboard_empty"))
            }
            val error = errorLabel(col)
            button(col, tr("save"), filled = true) { btn ->
                val typed = addressField.text.toString()
                busyButton(btn, { parse(OrienBridge.nativeValidateAddress(typed)) }) { result ->
                    if (!result.optBoolean("ok")) {
                        error.text = result.optString("error", tr("address_invalid"))
                    } else {
                        val name = nameField.text.toString().trim()
                        val address = result.optString("address")
                        val refusal = Contacts.validate(book, name, address, existing?.address)
                        if (refusal != null) {
                            error.text = bookRefusalText(refusal)
                        } else {
                            saveBook(Contacts.upsert(
                                book, name, address, existing?.address,
                                nowSeconds = System.currentTimeMillis() / 1000
                            ))
                            showAddressBook()
                        }
                    }
                }
            }
            if (existing != null) {
                button(col, tr("delete_contact")) {
                    saveBook(Contacts.delete(book, existing.address))
                    showAddressBook()
                }
            }
        }
    }

    // ------------------------------------------------------------ recently used (§20)

    /** The Send screen's recent recipients: addresses only (public
     * data), most recent first, kept in
     * recent-recipients.json in the ACTIVE WALLET's directory
     * (§21 — the list belongs to the wallet that sent). The list
     * logic — dedupe, cap, tolerant parse — is Recents', pinned by
     * the JVM check; this is only its file wiring. */
    private fun recentsFile(): File = File(dir(), "recent-recipients.json")

    private fun loadRecents(): List<String> =
        try {
            val file = recentsFile()
            if (file.isFile) Recents.parse(file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }

    /** Record a submitted send's recipient. Called at submission
     * time — attempted sends count, not only final ones: the point
     * is re-sending to the same address without re-typing it. */
    private fun noteRecentRecipient(address: String) {
        try {
            recentsFile().writeText(Recents.serialize(Recents.push(loadRecents(), address)))
        } catch (_: Exception) {
        }
    }


    // ------------------------------------------------------------ swap (§18)

    /** SOL amounts use the same 1e9 scale as ORN billionths. */
    private fun solToLamports(text: String): String? = ornToUnits(text)

    private fun formatSol(lamports: String): String = formatOrn(lamports)

    /** "0.004 SOL per ORN" for an offer's two raw amounts. */
    private fun rateText(ornUnits: String, lamports: Long): String {
        val orn = try { BigDecimal(ornUnits) } catch (_: Exception) { return "" }
        if (orn.signum() <= 0) return ""
        val rate = BigDecimal(lamports).divide(orn, 6, java.math.RoundingMode.HALF_UP)
        return trf("rate_fmt", rate.stripTrailingZeros().toPlainString())
    }

    private fun timeText(unixSeconds: Long): String =
        SimpleDateFormat("d MMM HH:mm", uiLocale()).format(Date(unixSeconds * 1000))

    private fun pasteInto(field: EditText) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if (!clip.isNullOrEmpty()) field.setText(clip) else toast(tr("clipboard_empty"))
    }

    private fun copyText(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        toast(tr("copied"))
    }

    /** A bridge action from a button, without any "Working…" label:
     * the button simply disables while the call runs (§17's rule). */
    private fun runSwapAction(btn: Button, work: () -> JSONObject, done: (JSONObject) -> Unit) {
        btn.isEnabled = false
        background(work) { result ->
            btn.isEnabled = true
            done(result)
        }
    }

    private fun findSwapView(id: String): JSONObject? {
        val views = swapViews ?: return null
        for (i in 0 until views.length()) {
            val view = views.optJSONObject(i) ?: continue
            if (view.optString("id") == id) return view
        }
        return null
    }

    private fun showSwap() {
        show(Screen.SWAP, secure = false) { col ->
            // §44 (v0.9.9, owner's reorder): Orien's signed
            // exchange list (§43) sits at the VERY TOP of Swap,
            // above the intro, "Your swaps", the action buttons
            // and the board — the owner asked for "Other
            // exchanges" first (5 Dec 04:02 WIB, from his
            // screenshot of v0.9.8). Only its position changed:
            // cache-first like the board, the last VERIFIED list
            // paints instantly and the fresh fetch below
            // replaces it only if it verifies too.
            exchangesSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(exchangesSlot)
            paintExchanges()
            refreshExchanges()
            body(col, tr("swap_intro"), MUTED, 15f)
            swapStatusLine = TextView(this).apply {
                textSize = 15f
                setTextColor(AMBER)
                setPadding(0, 0, 0, dp(10))
            }
            col.addView(swapStatusLine)
            swapMySlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(swapMySlot)
            // §30 (v0.6.0, owner's reorder): the four action
            // buttons sit directly under "Your swaps" — the two
            // form one unit at the TOP of the screen now. They
            // used to be added after the board slot, at the very
            // bottom; only their position changed, nothing else.
            button(col, tr("post_sell_btn")) { showSwapPostSell() }
            button(col, tr("post_buy_btn")) { showSwapPostBuy() }
            button(col, tr("sell_code_btn")) { showSwapManualSell() }
            button(col, tr("buy_code_btn")) { showSwapManualBuy() }
            swapBoardSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(swapBoardSlot)
            // §44: the exchange list moved to the top of this
            // screen (above) — it is no longer painted here.
            // Cache-first (§19): the board's last known offers and
            // history paint instantly from the smoothness cache; the
            // live reads below replace them when they land.
            if (boardOffers == null) {
                prefs().getString("boardOffers", null)?.let { raw ->
                    val parsed = parse(raw)
                    if (parsed.optBoolean("ok")) {
                        val board = parsed.optJSONObject("board")
                        boardOffers = board?.optJSONArray("offers")
                        boardSolUsd = board?.optJSONObject("solana")?.optDouble("usd")
                            ?.takeIf { it > 0 }
                    }
                }
            }
            if (boardHistory == null) {
                prefs().getString("boardHistory", null)?.let { raw ->
                    val parsed = parse(raw)
                    if (parsed.optBoolean("ok")) {
                        val h = parsed.opt("history")
                        boardHistory = when (h) {
                            is JSONArray -> h
                            is JSONObject -> h.optJSONArray("swaps")
                            else -> null
                        }
                    }
                }
            }
            // §24: the manual "Refresh swaps" button is gone —
            // pull is the only manual refresh gesture in the app,
            // and this screen never had it; the board still loads
            // on open (below) and the 15 s poll keeps it fresh.
            paintSwap()
            val listDir = dir()
            val listAddress = walletAddress
            background({ parse(OrienBridge.nativeSwapList(listDir)) }) { result ->
                if (walletAddress != listAddress) return@background
                if (result.optBoolean("ok")) {
                    swapViews = result.optJSONArray("swaps")
                    if (screen == Screen.SWAP) paintSwap()
                }
            }
            syncSwaps()
            loadBoard()
            startSwapPolling()
        }
    }

    /** One board sync (drive + step) on the swap executor, then a
     * repaint of whichever swap screen is showing. The directory
     * (and the wallet it names) is captured at call time (§21):
     * a sync that lands after a wallet switch must not paint the
     * old wallet's swaps over the new one's screen. */
    private fun syncSwaps(done: () -> Unit = {}) {
        val forDir = dir()
        val forAddress = walletAddress
        swapIo.execute {
            val raw = try {
                if (!isLoaded()) parse(OrienBridge.nativeLoadWallet(forDir))
                OrienBridge.nativeSwapSync(forDir)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (walletAddress != forAddress) {
                    done()
                    return@runOnUiThread
                }
                if (raw != null) {
                    val result = parse(raw)
                    if (result.optBoolean("ok")) {
                        swapViews = result.optJSONArray("swaps")
                        boardMine = result.optJSONArray("mine")
                        boardSignedIn = result.optBoolean("signed_in")
                        boardNote = optText(result, "note")
                    }
                }
                if (screen == Screen.SWAP) paintSwap()
                if (screen == Screen.SWAP_DETAIL) maybeRepaintDetail()
                done()
            }
        }
    }

    /** The board's public reads (offers, history) and this device's
     * sign-in state + links, bounded like every read (§17). The
     * sign-in state and links belong to the wallet whose directory
     * the reads used (§21), so a late reply after a switch is
     * dropped; the public offers/history and the price are
     * wallet-independent and always apply. */
    private fun loadBoard() {
        val forDir = dir()
        val forAddress = walletAddress
        backgroundBounded({
            val offers = OrienBridge.nativeBoardOffers(forDir)
            val history = OrienBridge.nativeBoardHistory(forDir)
            val me = OrienBridge.nativeBoardMe(forDir)
            val mine = OrienBridge.nativeBoardMine(forDir)
            listOf(offers, history, me, mine)
        }) { raws ->
            // SWAP_TAKE counts too (§22): a failed take refreshes
            // the board so a stale offer disappears; paintSwap
            // no-ops off the Swap screen.
            if (screen != Screen.SWAP && screen != Screen.SWAP_TAKE) return@backgroundBounded
            if (raws != null) {
                val offers = parse(raws[0])
                if (offers.optBoolean("ok")) {
                    val board = offers.optJSONObject("board")
                    boardOffers = board?.optJSONArray("offers")
                    boardSolUsd = board?.optJSONObject("solana")?.optDouble("usd")
                        ?.takeIf { it > 0 }
                    // Cache for the next cache-first paint (§19) and
                    // for Home's USD price.
                    prefs().edit().putString("boardOffers", raws[0]).apply()
                    updatePriceFromBoard(raws[0], raws[1])
                    refreshSolRates()
                }
                val history = parse(raws[1])
                if (history.optBoolean("ok")) {
                    val h = history.opt("history")
                    boardHistory = when (h) {
                        is JSONArray -> h
                        is JSONObject -> h.optJSONArray("swaps")
                        else -> null
                    }
                    prefs().edit().putString("boardHistory", raws[1]).apply()
                }
                if (walletAddress == forAddress) {
                    val me = parse(raws[2])
                    if (me.optBoolean("ok")) {
                        boardSignedIn = me.optBoolean("signed_in")
                        boardName = optText(me, "name")
                    }
                    val mine = parse(raws[3])
                    if (mine.optBoolean("ok")) {
                        boardMine = mine.optJSONArray("swaps")
                        boardLinks = mine.optJSONArray("links")
                    }
                }
            }
            paintSwap()
        }
    }

    private val swapPoll = object : Runnable {
        override fun run() {
            if (screen != Screen.SWAP && screen != Screen.SWAP_DETAIL) {
                swapPolling = false
                return
            }
            syncSwaps()
            swapHandler.postDelayed(this, 15_000)
        }
    }

    private fun startSwapPolling() {
        if (swapPolling) return
        swapPolling = true
        swapHandler.postDelayed(swapPoll, 15_000)
    }

    /** Repaint the two dynamic slots of the Swap screen from the
     * cached views — the chrome (buttons, tab bar) is untouched, so
     * polling never rebuilds the screen under the user's fingers. */
    private fun paintSwap() {
        val status = swapStatusLine ?: return
        val note = boardNote
        status.text = note ?: ""
        status.visibility = if (note.isNullOrEmpty()) View.GONE else View.VISIBLE

        val my = swapMySlot ?: return
        my.removeAllViews()
        body(my, tr("your_swaps"), PRIMARY, 17f)
        val views = swapViews
        when {
            views == null -> body(my, tr("your_swaps_here"), MUTED, 15f)
            views.length() == 0 ->
                body(my, tr("no_swaps"), MUTED, 15f)
            else -> for (i in 0 until views.length()) {
                val view = views.optJSONObject(i) ?: continue
                swapRow(my, view)
            }
        }

        val slot = swapBoardSlot ?: return
        slot.removeAllViews()
        val board = card(slot)
        body(board, tr("swap_board"), PRIMARY, 17f)
        if (boardSignedIn) {
            body(
                board,
                trf("signed_in_line", boardName?.let { trf("as_name", it) } ?: ""),
                MUTED, 14.5f
            )
            button(board, tr("sign_out")) { btn ->
                runSwapAction(btn, { parse(OrienBridge.nativeBoardSignOut(dir())) }) {
                    boardSignedIn = false
                    boardName = null
                    // §45: the rigs reply was the signed-in
                    // account's — it goes with the session.
                    rigsReply = null
                    rigsFailed = false
                    toast(tr("signed_out"))
                    paintSwap()
                }
            }
        } else {
            body(board, tr("signin_blurb"), MUTED, 14.5f)
            button(board, tr("sign_in_board")) { showBoardSignIn() }
        }
        paintBoardMine(board)
        // §30 (v0.6.0, owner's reorder): inside the board card,
        // "Recently completed" now paints BEFORE "Open offers" —
        // the offers list is the LAST thing on the screen. The
        // board's own furniture above (header, sign-in, your
        // offers & takes) did not move.
        val history = boardHistory
        if (history != null && history.length() > 0) {
            body(board, tr("recently_completed"), PRIMARY, 16f)
            val shown = minOf(history.length(), 8)
            for (i in 0 until shown) {
                val item = history.optJSONObject(i) ?: continue
                val usd = item.optDouble("usd")
                body(
                    board,
                    trf("orn_sol", formatOrn(item.optString("orn", "0")), formatSol(item.optString("lamports", "0"))) +
                        (if (usd > 0) " · ${fiatFromUsd(usd)}" else "") +
                        (if (!item.isNull("at")) " · ${timeText(item.optLong("at"))}" else ""),
                    SECONDARY, 14.5f
                )
            }
        }
        body(board, tr("open_offers"), PRIMARY, 16f)
        val offers = boardOffers
        when {
            offers == null -> body(board, tr("offers_appear"), MUTED, 15f)
            offers.length() == 0 -> body(board, tr("board_empty"), MUTED, 15f)
            else -> for (i in 0 until offers.length()) {
                val offer = offers.optJSONObject(i) ?: continue
                if (offer.optString("state") != "open") continue
                offerRow(board, offer)
            }
        }
    }

    private fun swapRow(parent: LinearLayout, view: JSONObject) {
        val c = card(parent)
        c.setOnClickListener { showSwapDetail(view.optString("id")) }
        val role = if (view.optString("role") == "sell") tr("sell_word") else tr("buy_word")
        body(c, view.optString("status"), PRIMARY, 16.5f)
        body(
            c,
            trf(
                "role_line", role, view.optString("orn"), view.optString("sol"),
                if (view.optBoolean("board")) tr("on_board") else tr("with_code")
            ),
            SECONDARY, 15f
        )
        optText(view, "problem")?.let { body(c, it, DANGER_TEXT, 14.5f) }
    }

    /** One open offer (§30, v0.6.0, owner's compacting orders —
     * "Ukuran open offer diperkecil", then "Ini terlalu
     * renggang"): this card is built compact ON PURPOSE, at
     * roughly half the height of the standard card — thin
     * padding (5dp against card()'s 16), tight text lines (2dp
     * under each, against body()'s 12), a step smaller type, a
     * 6dp gap between cards, and above all a 36dp Take button
     * (the standard button is 48dp + margins and was the tallest
     * element in the card). Every line the roomy card carried is
     * still here — heading, rate with its USD/IDR equivalents,
     * seller name, and the full-width Take button, still a sane
     * tap target. ONLY the open-offers list uses this: "Your
     * swaps" cards, the board's other cards and Home's swap card
     * keep the standard card. */
    private fun offerRow(parent: LinearLayout, offer: JSONObject) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), CARD_STROKE)
            }
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        parent.addView(c, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })
        fun line(text: String, color: Int, size: Float, bold: Boolean = false) {
            c.addView(TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(1), 0, dp(1))
            })
        }
        val sell = offer.optString("side") == "sell"
        val orn = offer.optString("orn", "0")
        val lamports = offer.optLong("lamports")
        val heading = trf(
            "offer_line",
            if (sell) tr("sell_word") else tr("buy_word"),
            formatOrn(orn), formatSol(lamports.toString()), ""
        )
        line(heading, PRIMARY, 14.5f, bold = true)
        val rate = rateText(orn, lamports)
        val usdRate = perOrnFiatText(lamports, orn)
        line(
            (if (rate.isEmpty()) "" else "$rate$usdRate") +
                (if (sell && !offer.isNull("seller_name")) trf("by_name", offer.optString("seller_name")) else ""),
            MUTED, 13f
        )
        if (boardSignedIn) {
            val take = styledButton(tr("take_offer"), filled = false) {
                takeOfferJson = offer
                showSwapTake()
            }
            take.textSize = 14f
            take.minHeight = dp(36)
            c.addView(take, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) })
        } else {
            line(tr("signin_to_take"), MUTED, 12.5f)
        }
    }

    /** This account's own board items (posted and taken), joined
     * with this app's links: state lines, a way into the swap, and
     * taking an open offer down. */
    private fun paintBoardMine(parent: LinearLayout) {
        val mine = boardMine ?: return
        if (mine.length() == 0) return
        body(parent, tr("your_offers_takes"), PRIMARY, 16f)
        for (i in 0 until mine.length()) {
            val item = mine.optJSONObject(i) ?: continue
            val offer = item.optJSONObject("offer") ?: continue
            val id = offer.optLong("id")
            val state = offer.optString("state")
            val link = findLink(id)
            val sell = link?.optBoolean("selling") ?: (offer.optString("side") == "sell")
            val c = card(parent)
            body(
                c,
                trf(
                    "mine_line",
                    if (sell) tr("sell_word") else tr("buy_word"),
                    formatOrn(offer.optString("orn", "0")),
                    formatSol(offer.optString("lamports", "0")),
                    state
                ),
                PRIMARY, 15.5f
            )
            val swapId = link?.let { optText(it, "swap") }
            if (swapId != null) {
                button(c, tr("open_swap"), filled = false) { showSwapDetail(swapId) }
            }
            if (state == "open" && link != null && !link.optBoolean("finished")) {
                button(c, tr("take_down"), filled = false) { btn ->
                    runSwapAction(btn, { parse(OrienBridge.nativeBoardClose(dir(), id)) }) { result ->
                        if (result.optBoolean("ok")) {
                            toast(tr("offer_down"))
                            syncSwaps()
                            loadBoard()
                        } else {
                            toast(result.optString("error", tr("board_refused")))
                        }
                    }
                }
            }
        }
    }

    private fun findLink(offerId: Long): JSONObject? {
        val links = boardLinks ?: return null
        for (i in 0 until links.length()) {
            val link = links.optJSONObject(i) ?: continue
            if (link.optLong("offer") == offerId) return link
        }
        return null
    }

    private fun maybeRepaintDetail() {
        val id = swapDetailId ?: return
        val view = findSwapView(id) ?: return
        val key = "${view.optString("stage")}|${view.optString("status")}|${optText(view, "problem") ?: ""}"
        if (key == swapDetailPaintedKey) return
        if (swapReplyField?.text?.toString()?.isNotEmpty() == true) return
        showSwapDetail(id)
    }

    private fun showSwapDetail(id: String) {
        val view = findSwapView(id)
        if (view == null) {
            syncSwaps { if (screen == Screen.SWAP_DETAIL) showSwapDetail(id) }
        }
        swapDetailId = id
        show(Screen.SWAP_DETAIL, secure = false) { col ->
            title(col, tr("swap"))
            if (view == null) {
                body(col, tr("swap_fetching"), SECONDARY, 16f)
                return@show
            }
            swapDetailPaintedKey =
                "${view.optString("stage")}|${view.optString("status")}|${optText(view, "problem") ?: ""}"
            swapReplyField = null
            val sell = view.optString("role") == "sell"
            val c = card(col)
            body(c, view.optString("status"), PRIMARY, 18f)
            body(
                c,
                trf(
                    "detail_line",
                    if (sell) tr("you_sell_word") else tr("you_buy_word"),
                    view.optString("orn"), view.optString("sol"),
                    if (view.optBoolean("board")) tr("on_board") else tr("with_code")
                ),
                SECONDARY, 15.5f
            )
            optText(view, "problem")?.let { body(c, it, DANGER_TEXT, 15f) }

            // Buyer, waiting to pay: the exact amount and the
            // one-time address, as text with a copy button. (v0.4.0
            // also rendered the pay link as a QR; the QR is gone
            // from the whole app by the owner's order, §19 — the
            // address + exact amount are what the payer needs.)
            if (view.optString("stage") == "pay") {
                val payCard = card(col)
                body(payCard, tr("pay_stage"), PRIMARY, 17f)
                body(
                    payCard,
                    trf("pay_exact", optText(view, "pay_amount") ?: view.optString("sol")),
                    SECONDARY, 15.5f
                )
                val payTo = optText(view, "pay_to")
                if (payTo != null) {
                    body(payCard, payTo, PRIMARY, 14.5f)
                    button(payCard, tr("copy_address"), filled = false) { copyText("SOL address", payTo) }
                }
                optText(view, "arrived")?.let {
                    body(payCard, trf("arrived_so_far", it), SECONDARY, 15f)
                }
            }

            // Seller with a locked sale (manual flow): the offer code
            // is the buyer's invitation; the reply field takes theirs.
            val offerCode = optText(view, "offer_code")
            if (sell && offerCode != null && !view.optBoolean("board")) {
                val codeCard = card(col)
                body(codeCard, tr("your_offer_code"), PRIMARY, 17f)
                body(codeCard, tr("offer_code_body"), SECONDARY, 15f)
                body(codeCard, offerCode, PRIMARY, 14f)
                buttonRow(codeCard,
                    styledButton(tr("copy"), filled = false) { copyText("Orien offer code", offerCode) },
                    styledButton(tr("share"), filled = false) {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, offerCode)
                        }
                        expectingInternalReturn = true
                        startActivity(Intent.createChooser(share, tr("share_offer_code")))
                    }
                )
                if (view.optString("stage") == "reply") {
                    body(codeCard, tr("buyer_reply"), PRIMARY, 16f)
                    swapReplyField = textField(codeCard, tr("reply_hint"),
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                    val replyError = errorLabel(codeCard)
                    button(codeCard, tr("accept_reply"), filled = true) { btn ->
                        val code = swapReplyField?.text?.toString().orEmpty()
                        runSwapAction(btn, { parse(OrienBridge.nativeSwapAccept(dir(), id, code)) }) { result ->
                            if (result.optBoolean("ok")) {
                                toast(tr("reply_accepted"))
                                syncSwaps { if (screen == Screen.SWAP_DETAIL) showSwapDetail(id) }
                            } else {
                                replyError.text = result.optString("error", tr("reply_wrong"))
                            }
                        }
                    }
                }
            }

            // Buyer (manual flow): the reply code goes to the seller.
            val replyCode = optText(view, "reply_code")
            if (!sell && replyCode != null && !view.optBoolean("board")) {
                val codeCard = card(col)
                body(codeCard, tr("your_reply_code"), PRIMARY, 17f)
                body(codeCard, tr("reply_code_body"), SECONDARY, 15f)
                body(codeCard, replyCode, PRIMARY, 14f)
                buttonRow(codeCard,
                    styledButton(tr("copy"), filled = false) { copyText("Orien reply code", replyCode) },
                    styledButton(tr("share"), filled = false) {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, replyCode)
                        }
                        expectingInternalReturn = true
                        startActivity(Intent.createChooser(share, tr("share_reply_code")))
                    }
                )
            }

            // Deadlines and refund paths, stated plainly.
            val info = card(col)
            val lockName = optText(view, "lock_name")
            if (lockName != null) {
                body(
                    info,
                    trf("locked_until", lockName, view.optLong("until_epoch")),
                    SECONDARY, 15f
                )
            }
            if (!sell && !view.isNull("sol_deadline")) {
                body(
                    info,
                    trf(
                        "sol_locked_until",
                        timeText(view.optLong("sol_deadline")),
                        shortAddress(view.optString("refund"))
                    ),
                    SECONDARY, 15f
                )
            }
            if (sell) {
                optText(view, "payout")?.let {
                    body(info, trf("paid_to", it), SECONDARY, 15f)
                }
            }
            if (!view.optBoolean("finished")) {
                // A live swap can't be removed — and shouldn't
                // be (§22): say so plainly, with how it ends.
                body(info, tr("swap_finishes"), SECONDARY, 15f)
            }
            button(col, tr("check_again"), filled = true) {
                syncSwaps { if (screen == Screen.SWAP_DETAIL) showSwapDetail(id) }
            }
            if (view.optBoolean("finished")) {
                button(col, tr("remove_swap")) { btn ->
                    runSwapAction(btn, { parse(OrienBridge.nativeSwapDiscard(dir(), id)) }) { result ->
                        if (result.optBoolean("ok")) {
                            swapViews = result.optJSONArray("swaps")
                            showSwap()
                        } else {
                            toast(result.optString("error", tr("swap_remove_failed")))
                        }
                    }
                }
            }
        }
    }

    /** The plain summary card's lines (§22), shared by the post
     * and take flows: what goes out, what comes in, what it is
     * worth in USD and the display currency, and the price per
     * ORN. Display only — the caller posts/takes exactly the
     * amounts it passed in, computed once. */
    private fun fillOfferSummary(parent: LinearLayout, ornUnits: String, lamports: Long, selling: Boolean) {
        body(
            parent,
            if (selling) trf("summary_sell", formatOrn(ornUnits))
            else trf("summary_receive_orn", formatOrn(ornUnits)),
            SECONDARY, 15.5f
        )
        body(
            parent,
            if (selling) trf("summary_receive_sol", formatSol(lamports.toString()))
            else trf("summary_pay_sol", formatSol(lamports.toString())),
            SECONDARY, 15.5f
        )
        val total = totalFiatText(lamports)
        if (total.isNotEmpty()) {
            body(parent, trf("worth", total), SECONDARY, 15.5f)
        }
        val perOrn = perOrnFiatText(lamports, ornUnits)
        if (perOrn.isNotEmpty()) {
            body(parent, trf("price_per_orn", perOrn.removePrefix(" · ")), SECONDARY, 15.5f)
        } else {
            val rate = rateText(ornUnits, lamports)
            if (rate.isNotEmpty()) body(parent, trf("price_rate", rate), SECONDARY, 15.5f)
        }
    }

    private fun showSwapPostSell() {
        if (!boardSignedIn) {
            showBoardSignIn()
            return
        }
        solRates() // a persisted board SOL/USD counts for USD mode (§22)
        show(Screen.SWAP_POST_SELL, secure = false) { col ->
            title(col, tr("post_sell_title"))
            body(col, tr("post_sell_body"), SECONDARY, 15.5f)
            // Input mode (§22): native SOL amounts, or USD
            // amounts converted at the board's live SOL/USD.
            val modeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(8))
            }
            val modeLp = { first: Boolean ->
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!first) leftMargin = dp(8)
                }
            }
            modeRow.addView(styledButton(tr("sol_amounts"), filled = !sellUsdMode) {
                if (sellUsdMode) {
                    sellUsdMode = false
                    showSwapPostSell()
                }
            }, modeLp(true))
            modeRow.addView(styledButton(tr("usd_amounts"), filled = sellUsdMode) {
                if (!sellUsdMode) {
                    sellUsdMode = true
                    showSwapPostSell()
                }
            }, modeLp(false))
            col.addView(modeRow)

            body(col, tr("you_sell_orn"), PRIMARY, 16f)
            val ornField = textField(col, "0.0",
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            var solField: EditText? = null
            var usdTotalField: EditText? = null
            var usdPriceField: EditText? = null
            val rate = boardSolUsd
            if (sellUsdMode) {
                if (rate == null) {
                    body(col, tr("usd_no_price"), AMBER, 15f)
                } else {
                    body(col, tr("you_want_usd"), PRIMARY, 16f)
                    usdTotalField = textField(col, "0.00",
                        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                    body(col, tr("or_price_per_orn"), PRIMARY, 16f)
                    usdPriceField = textField(col, "0.00",
                        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                    body(
                        col,
                        trf("rate_from_board", String.format(Locale.US, "$%.2f", rate)),
                        MUTED, 14f
                    )
                }
            } else {
                body(col, tr("you_receive_sol"), PRIMARY, 16f)
                solField = textField(col, "0.0",
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            }
            body(col, tr("your_sol_address"), PRIMARY, 16f)
            val payoutField = textField(col, tr("solana_address"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            button(col, tr("paste_address"), filled = false) { pasteInto(payoutField) }
            val error = errorLabel(col)
            val summarySlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(summarySlot)
            // The reviewed offer, computed ONCE (§22): the post
            // button posts exactly these amounts, and only while
            // the form still says what was reviewed — no
            // re-conversion drift between display and submission.
            var reviewedOrn: String? = null
            var reviewedLamports: Long? = null
            var reviewedKey: String? = null
            fun fieldKey(): String = listOf(
                ornField.text.toString(),
                solField?.text?.toString() ?: "",
                usdTotalField?.text?.toString() ?: "",
                usdPriceField?.text?.toString() ?: "",
                payoutField.text.toString(),
                sellUsdMode.toString()
            ).joinToString("|")
            button(col, tr("review_offer"), filled = true) {
                val orn = ornToUnits(ornField.text.toString())
                val payout = payoutField.text.toString().trim()
                val lamports: Long? = when {
                    orn == null -> null
                    !sellUsdMode -> solToLamports(solField?.text?.toString() ?: "")?.toLongOrNull()
                    rate == null -> null
                    !usdTotalField?.text.isNullOrEmpty() -> SwapMath.lamportsForUsd(
                        usdTotalField!!.text.toString().toDoubleOrNull() ?: -1.0, rate
                    )
                    !usdPriceField?.text.isNullOrEmpty() -> SwapMath.lamportsForPerOrnUsd(
                        usdPriceField!!.text.toString().toDoubleOrNull() ?: -1.0,
                        orn.toLongOrNull() ?: -1L, rate
                    )
                    else -> null
                }
                when {
                    orn == null ->
                        error.text = tr("err_sell_amount")
                    sellUsdMode && rate == null ->
                        error.text = tr("err_usd_unavailable")
                    sellUsdMode && usdTotalField?.text.isNullOrEmpty() && usdPriceField?.text.isNullOrEmpty() ->
                        error.text = tr("err_usd_figures")
                    lamports == null ->
                        error.text = if (sellUsdMode) {
                            tr("err_usd_invalid")
                        } else {
                            tr("err_sol_price")
                        }
                    lamports < 10_000_000 -> error.text = tr("err_min_swap")
                    payout.isEmpty() -> error.text = tr("err_sol_address")
                    else -> {
                        error.text = ""
                        reviewedOrn = orn
                        reviewedLamports = lamports
                        reviewedKey = fieldKey()
                        summarySlot.removeAllViews()
                        val c = card(summarySlot)
                        body(c, tr("check_offer"), PRIMARY, 17f)
                        fillOfferSummary(c, orn, lamports, selling = true)
                        if (sellUsdMode) {
                            body(
                                c,
                                tr("worth_note"),
                                MUTED, 14f
                            )
                        }
                        button(c, tr("post_sell_offer"), filled = true) { btn ->
                            if (fieldKey() != reviewedKey) {
                                error.text = tr("form_changed")
                            } else {
                                runSwapAction(btn, {
                                    parse(OrienBridge.nativeBoardPostSell(
                                        dir(), reviewedOrn!!, reviewedLamports!!.toString(),
                                        payoutField.text.toString().trim()
                                    ))
                                }) { result ->
                                    if (result.optBoolean("ok")) {
                                        toast(tr("offer_posted"))
                                        showSwap()
                                    } else {
                                        error.text = result.optString("error", tr("offer_refused"))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showSwapPostBuy() {
        if (!boardSignedIn) {
            showBoardSignIn()
            return
        }
        solRates() // a persisted board SOL/USD counts for USD mode (§22)
        show(Screen.SWAP_POST_BUY, secure = false) { col ->
            title(col, tr("post_buy_title"))
            body(col, tr("post_buy_body"), SECONDARY, 15.5f)
            // Input mode (§40, v0.9.5): the buy form carries
            // the sell form's switch, exactly — native SOL
            // amounts, or USD amounts converted at the board's
            // live SOL/USD. Before §40 the buy form had no USD
            // mode at all; the owner ordered parity with Sell
            // (2 Dec 04:42 WIB).
            val modeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(8))
            }
            val modeLp = { first: Boolean ->
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (!first) leftMargin = dp(8)
                }
            }
            modeRow.addView(styledButton(tr("sol_amounts"), filled = !buyUsdMode) {
                if (buyUsdMode) {
                    buyUsdMode = false
                    showSwapPostBuy()
                }
            }, modeLp(true))
            modeRow.addView(styledButton(tr("usd_amounts"), filled = buyUsdMode) {
                if (!buyUsdMode) {
                    buyUsdMode = true
                    showSwapPostBuy()
                }
            }, modeLp(false))
            col.addView(modeRow)

            body(col, tr("you_buy_orn"), PRIMARY, 16f)
            val ornField = textField(col, "0.0",
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            var solField: EditText? = null
            var usdTotalField: EditText? = null
            var usdPriceField: EditText? = null
            val rate = boardSolUsd
            if (buyUsdMode) {
                if (rate == null) {
                    body(col, tr("usd_no_price"), AMBER, 15f)
                } else {
                    body(col, tr("you_pay_usd"), PRIMARY, 16f)
                    usdTotalField = textField(col, "0.00",
                        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                    body(col, tr("or_price_per_orn"), PRIMARY, 16f)
                    usdPriceField = textField(col, "0.00",
                        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                    body(
                        col,
                        trf("rate_from_board_buy", String.format(Locale.US, "$%.2f", rate)),
                        MUTED, 14f
                    )
                }
            } else {
                body(col, tr("you_pay_sol"), PRIMARY, 16f)
                solField = textField(col, "0.0",
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            }
            body(col, tr("refund_label"), PRIMARY, 16f)
            val refundField = textField(col, tr("solana_address"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            button(col, tr("paste_address"), filled = false) { pasteInto(refundField) }
            val error = errorLabel(col)
            val summarySlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(summarySlot)
            // The reviewed offer, computed ONCE (the sell
            // form's §22 rule, unchanged): the post button
            // posts exactly these amounts, and only while the
            // form still says what was reviewed — the USD
            // figures go through the SAME SwapMath as Sell,
            // lamports rounded DOWN, so a posted buy never
            // pays more than the USD figure says.
            var reviewedOrn: String? = null
            var reviewedLamports: Long? = null
            var reviewedKey: String? = null
            fun fieldKey(): String = listOf(
                ornField.text.toString(),
                solField?.text?.toString() ?: "",
                usdTotalField?.text?.toString() ?: "",
                usdPriceField?.text?.toString() ?: "",
                refundField.text.toString(),
                buyUsdMode.toString()
            ).joinToString("|")
            button(col, tr("review_offer"), filled = true) {
                val orn = ornToUnits(ornField.text.toString())
                val refund = refundField.text.toString().trim()
                val lamports: Long? = when {
                    orn == null -> null
                    !buyUsdMode -> solToLamports(solField?.text?.toString() ?: "")?.toLongOrNull()
                    rate == null -> null
                    !usdTotalField?.text.isNullOrEmpty() -> SwapMath.lamportsForUsd(
                        usdTotalField!!.text.toString().toDoubleOrNull() ?: -1.0, rate
                    )
                    !usdPriceField?.text.isNullOrEmpty() -> SwapMath.lamportsForPerOrnUsd(
                        usdPriceField!!.text.toString().toDoubleOrNull() ?: -1.0,
                        orn.toLongOrNull() ?: -1L, rate
                    )
                    else -> null
                }
                when {
                    orn == null ->
                        error.text = tr("err_buy_amount")
                    buyUsdMode && rate == null ->
                        error.text = tr("err_usd_unavailable")
                    buyUsdMode && usdTotalField?.text.isNullOrEmpty() && usdPriceField?.text.isNullOrEmpty() ->
                        error.text = tr("err_usd_figures_buy")
                    lamports == null ->
                        error.text = if (buyUsdMode) {
                            tr("err_usd_invalid")
                        } else {
                            tr("err_sol_price")
                        }
                    lamports < 10_000_000 -> error.text = tr("err_min_swap")
                    refund.isEmpty() -> error.text = tr("err_refund")
                    else -> {
                        error.text = ""
                        reviewedOrn = orn
                        reviewedLamports = lamports
                        reviewedKey = fieldKey()
                        summarySlot.removeAllViews()
                        val c = card(summarySlot)
                        body(c, tr("check_offer"), PRIMARY, 17f)
                        fillOfferSummary(c, orn, lamports, selling = false)
                        if (buyUsdMode) {
                            body(
                                c,
                                tr("worth_note"),
                                MUTED, 14f
                            )
                        }
                        button(c, tr("post_buy_offer"), filled = true) { btn ->
                            if (fieldKey() != reviewedKey) {
                                error.text = tr("form_changed")
                            } else {
                                runSwapAction(btn, {
                                    parse(OrienBridge.nativeBoardPostBuy(
                                        dir(), reviewedOrn!!, reviewedLamports!!.toString(),
                                        refundField.text.toString().trim()
                                    ))
                                }) { result ->
                                    if (result.optBoolean("ok")) {
                                        toast(tr("offer_posted"))
                                        showSwap()
                                    } else {
                                        error.text = result.optString("error", tr("offer_refused"))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showSwapTake() {
        val offer = takeOfferJson ?: return showSwap()
        solRates() // a persisted board SOL/USD counts for the fiat lines (§22)
        val sell = offer.optString("side") == "sell"
        val fullOrn = offer.optString("orn", "0")
        val lamports = offer.optLong("lamports")
        show(Screen.SWAP_TAKE, secure = false) { col ->
            title(col, if (sell) tr("take_sell_title") else tr("take_buy_title"))
            val c = card(col)
            body(
                c,
                trf(
                    "offer_line",
                    if (sell) tr("sell_word") else tr("buy_word"),
                    formatOrn(fullOrn), formatSol(lamports.toString()),
                    " · ${rateText(fullOrn, lamports)}"
                ),
                PRIMARY, 17f
            )
            // The same plain summary as the post forms (§22):
            // what you pay, what you receive, what it's worth.
            // Display only — the offer's own amounts never change.
            fillOfferSummary(c, fullOrn, lamports, selling = !sell)
            if (sell) {
                body(c, tr("take_note_sell"), SECONDARY, 15f)
                body(col, tr("how_many"), PRIMARY, 16f)
                val ornField = textField(col, "0.0",
                    InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                ornField.setText(formatOrn(fullOrn))
                body(col, tr("refund_label"), PRIMARY, 16f)
                val refundField = textField(col, tr("solana_address"),
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                button(col, tr("paste_address"), filled = false) { pasteInto(refundField) }
                val error = errorLabel(col)
                button(col, tr("take_offer"), filled = true) { btn ->
                    val orn = ornToUnits(ornField.text.toString())
                    val refund = refundField.text.toString().trim()
                    when {
                        orn == null -> error.text = tr("err_take_amount")
                        refund.isEmpty() ->
                            error.text = tr("err_refund_give")
                        else -> runSwapAction(btn, {
                            parse(OrienBridge.nativeBoardTakeSell(dir(), offer.optLong("id"), orn, refund))
                        }) { result ->
                            if (result.optBoolean("ok")) {
                                toast(tr("taken_ok"))
                                showSwap()
                            } else {
                                error.text = result.optString("error", tr("take_refused"))
                                // A refused take is often a stale
                                // offer (§22): refresh the board so
                                // it is gone when the user goes back.
                                loadBoard()
                            }
                        }
                    }
                }
            } else {
                body(c, tr("take_note_buy"), SECONDARY, 15f)
                body(col, tr("your_sol_address"), PRIMARY, 16f)
                val payoutField = textField(col, tr("solana_address"),
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                button(col, tr("paste_address"), filled = false) { pasteInto(payoutField) }
                val error = errorLabel(col)
                button(col, tr("take_offer"), filled = true) { btn ->
                    val payout = payoutField.text.toString().trim()
                    if (payout.isEmpty()) {
                        error.text = tr("err_sol_address")
                    } else {
                        runSwapAction(btn, {
                            parse(OrienBridge.nativeBoardTakeBuy(dir(), offer.optLong("id"), payout))
                        }) { result ->
                            if (result.optBoolean("ok")) {
                                toast(tr("taken_ok"))
                                showSwap()
                            } else {
                                error.text = result.optString("error", tr("take_refused"))
                                // A refused take is often a stale
                                // offer (§22): refresh the board so
                                // it is gone when the user goes back.
                                loadBoard()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showSwapManualSell() {
        show(Screen.SWAP_MANUAL_SELL, secure = false) { col ->
            title(col, tr("sell_code_btn"))
            body(col, tr("manual_sell_body"), SECONDARY, 15.5f)
            body(col, tr("buyer_address"), PRIMARY, 16f)
            val buyerField = textField(col, tr("recipient_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            button(col, tr("paste_address"), filled = false) { pasteInto(buyerField) }
            body(col, tr("you_sell_orn"), PRIMARY, 16f)
            val ornField = textField(col, "0.0",
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            body(col, tr("you_receive_sol"), PRIMARY, 16f)
            val solField = textField(col, "0.0",
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            body(col, tr("your_sol_address"), PRIMARY, 16f)
            val payoutField = textField(col, tr("solana_address"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            val error = errorLabel(col)
            button(col, tr("lock_btn"), filled = true) { btn ->
                val orn = ornToUnits(ornField.text.toString())
                val lamports = solToLamports(solField.text.toString())
                val buyer = buyerField.text.toString().trim()
                val payout = payoutField.text.toString().trim()
                when {
                    orn == null -> error.text = tr("err_sell_how_many")
                    lamports == null -> error.text = tr("err_sol_price_short")
                    lamports.toLongOrNull()?.let { it < 10_000_000 } == true ->
                        error.text = tr("err_min_swap")
                    buyer.isEmpty() -> error.text = tr("err_buyer_address")
                    payout.isEmpty() -> error.text = tr("err_sol_address")
                    else -> runSwapAction(btn, {
                        parse(OrienBridge.nativeSwapSell(dir(), buyer, orn, lamports, payout))
                    }) { result ->
                        if (result.optBoolean("ok")) {
                            val id = result.optJSONObject("swap")?.optString("id") ?: ""
                            syncSwaps { showSwapDetail(id) }
                        } else {
                            error.text = result.optString("error", tr("sale_start_failed"))
                        }
                    }
                }
            }
        }
    }

    private fun showSwapManualBuy() {
        show(Screen.SWAP_MANUAL_BUY, secure = false) { col ->
            title(col, tr("buy_code_btn"))
            body(col, tr("manual_buy_body"), SECONDARY, 15.5f)
            body(col, tr("seller_code"), PRIMARY, 16f)
            val codeField = textField(col, tr("offer_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            button(col, tr("paste_code"), filled = false) { pasteInto(codeField) }
            body(col, tr("refund_label"), PRIMARY, 16f)
            val refundField = textField(col, tr("solana_address"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            button(col, tr("paste_address"), filled = false) { pasteInto(refundField) }
            val error = errorLabel(col)
            button(col, tr("check_offer_btn"), filled = true) { btn ->
                val code = codeField.text.toString().trim()
                val refund = refundField.text.toString().trim()
                when {
                    code.isEmpty() -> error.text = tr("err_paste_code")
                    refund.isEmpty() ->
                        error.text = tr("err_refund_give")
                    else -> runSwapAction(btn, {
                        parse(OrienBridge.nativeSwapBuy(dir(), code, refund))
                    }) { result ->
                        if (result.optBoolean("ok")) {
                            val id = result.optJSONObject("swap")?.optString("id") ?: ""
                            syncSwaps { showSwapDetail(id) }
                        } else {
                            error.text = result.optString("error", tr("offer_bad"))
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ Orien Network (§35)

    /** The saved-members file (the desktop's members.json) and
     * the deleted-contacts tombstones, in this app's files dir —
     * shared by every wallet, like the address book itself. */
    private fun membersFile(): File = File(filesDir, "members.json")
    private fun memberDeletedFile(): File = File(filesDir, "contacts-deleted.json")

    private fun loadMembers(): List<Network.Member> =
        Network.parseMembers(try { membersFile().readText() } catch (_: Exception) { null })

    private fun storeMembers(members: List<Network.Member>) {
        try { membersFile().writeText(Network.serializeMembers(members)) } catch (_: Exception) {}
    }

    private fun loadMemberDeleted(): Map<String, Long> =
        Network.parseTombstones(try { memberDeletedFile().readText() } catch (_: Exception) { null })

    private fun storeMemberDeleted(tombstones: Map<String, Long>) {
        try { memberDeletedFile().writeText(Network.serializeTombstones(tombstones)) }
        catch (_: Exception) {}
    }

    /** Save (or refresh) a member in the book, clearing any
     * tombstone — the desktop's save_member. */
    private fun saveMemberContact(id: Long, name: String) {
        val now = System.currentTimeMillis() / 1000
        Network.saveMember(loadMembers(), id, name, now)?.let { storeMembers(it) }
        storeMemberDeleted(Network.withoutTombstone(loadMemberDeleted(), id))
    }

    /** Remove a member from the book and tombstone them, so a
     * saved address of theirs doesn't quietly bring them back. */
    private fun deleteMemberContact(id: Long) {
        storeMembers(Network.deleteMember(loadMembers(), id))
        storeMemberDeleted(
            Network.withTombstone(loadMemberDeleted(), id, System.currentTimeMillis() / 1000)
        )
        memberInfoCache.remove(id)
    }

    private fun isMemberSaved(id: Long): Boolean = loadMembers().any { it.id == id }

    /** A profile picture into an ImageView, decoded once and
     * cached (the bridge caches the bytes on disk too). */
    private fun loadNetworkImage(name: String, into: ImageView) {
        if (name.isEmpty()) return
        networkImageCache[name]?.let { into.setImageBitmap(it); return }
        backgroundBounded({ parse(OrienBridge.nativeNetworkImage(dir(), name)) }) { result ->
            val b64 = result?.optString("base64")?.takeIf { it.isNotEmpty() } ?: return@backgroundBounded
            try {
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    networkImageCache[name] = bmp
                    into.setImageBitmap(bmp)
                }
            } catch (_: Exception) {}
        }
    }

    /** Fetch the blocked list once per screen that needs it; the
     * Contacts/Send hiding rule reads the cached names. */
    private fun refreshBlocked(done: () -> Unit) {
        backgroundBounded({ parse(OrienBridge.nativeNetworkBlocked(dir())) }) { result ->
            val blocked = result?.optJSONArray("blocked")
            if (result?.optBoolean("ok") == true && blocked != null) {
                val ids = mutableSetOf<Long>()
                val names = mutableListOf<String>()
                for (i in 0 until blocked.length()) {
                    val entry = blocked.optJSONObject(i) ?: continue
                    val id = entry.optLong("id", -1)
                    if (id > 0) ids.add(id)
                    entry.optString("name").takeIf { it.isNotEmpty() }?.let { names.add(it) }
                }
                networkBlockedIds = ids
                networkBlockedNames = names
            }
            done()
        }
    }

    /** Hand an address to Send (the member cards' Send buttons):
     * the recipient filled, the quote refreshed. */
    private fun sendToAddress(address: String) {
        bookPicker = false
        showSend()
        sendToField?.setText(address)
        updateQuote()
    }

    /**
     * The Orien Network account screen: the signed-in profile,
     * its wallets and where each link stands, and people search.
     * The session is the board session (one cookie in the
     * bridge); signing in here signs the board in too, as on
     * desktop. Phone comfort (§35): every action is a full-width
     * 48dp+ button, cards pad 16dp, body text 15.5dp+.
     */
    private fun showNetworkAccount() {
        show(Screen.NETWORK_ACCOUNT, secure = false) { col ->
            title(col, tr("net_title"))
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("loading"), SECONDARY, 15.5f)
            backgroundBounded({ parse(OrienBridge.nativeNetworkMe(dir())) }) { me ->
                if (screen != Screen.NETWORK_ACCOUNT) return@backgroundBounded
                slot.removeAllViews()
                if (me == null || !me.optBoolean("ok")) {
                    body(slot, tr("net_unreachable"), SECONDARY, 15.5f)
                    button(slot, tr("net_retry"), filled = true) { showNetworkAccount() }
                    return@backgroundBounded
                }
                if (!me.optBoolean("signed_in")) {
                    boardSignedIn = false
                    body(slot, tr("net_signin_body"), SECONDARY, 15.5f)
                    button(slot, tr("sign_in"), filled = true) {
                        signInStep = 0
                        signInReturnScreen = Screen.NETWORK_ACCOUNT
                        showNetworkSignIn()
                    }
                    return@backgroundBounded
                }
                boardSignedIn = true
                networkMe = me
                networkAccountId = me.optLong("id", -1)
                paintNetworkAccount(slot, me)
            }
        }
    }

    private fun paintNetworkAccount(slot: LinearLayout, me: JSONObject) {
        // The profile card: picture, name, bio, socials.
        val card = card(slot)
        val picture = me.optString("picture")
        if (picture.isNotEmpty()) {
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
                    .apply { bottomMargin = dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            card.addView(img)
            loadNetworkImage(picture, img)
        }
        body(card, me.optString("name"), PRIMARY, 20f, bold = true)
        me.optString("email").takeIf { it.isNotEmpty() }
            ?.let { body(card, trf("net_email_line", it), MUTED, 14.5f) }
        me.optString("bio").takeIf { it.isNotEmpty() }
            ?.let { body(card, it, SECONDARY, 15.5f) }
        val contact = me.optJSONObject("contact")
        if (contact != null) {
            contact.optString("telegram").takeIf { it.isNotEmpty() }
                ?.let { body(card, "Telegram: @$it", MUTED, 14.5f) }
            contact.optString("x").takeIf { it.isNotEmpty() }
                ?.let { body(card, "X: @$it", MUTED, 14.5f) }
            contact.optString("discord").takeIf { it.isNotEmpty() }
                ?.let { body(card, "Discord: $it", MUTED, 14.5f) }
        }
        val fromKey = when (Network.messagesFrom(me.optString("messages_from"))) {
            "talked" -> "net_dm_talked"
            "nobody" -> "net_dm_nobody"
            else -> "net_dm_everyone"
        }
        body(card, "${tr("net_messages_from")}: ${tr(fromKey)}", MUTED, 14.5f)
        me.optString("wallet").takeIf { it.isNotEmpty() }
            ?.let { body(card, trf("net_paid_line", shortAddress(it)), MUTED, 14.5f) }

        button(slot, tr("net_edit_profile"), filled = true) { showNetworkEdit() }
        buttonRow(slot,
            // §41: this button is Referrals' other door —
            // record the account screen as the opener, so
            // Back on Referrals returns here.
            styledButton(tr("ref_title"), filled = false) {
                referralsFromHome = false
                showReferrals()
            },
            styledButton(tr("net_blocked_title"), filled = false) { showNetworkBlocked() })

        // Wallets and their links.
        body(slot, tr("net_wallets_title"), PRIMARY, 17f, bold = true)
        body(slot, tr("net_wallets_body"), SECONDARY, 15.5f)
        val walletSlot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        slot.addView(walletSlot)
        body(walletSlot, tr("loading"), SECONDARY, 15.5f)
        backgroundBounded({ parse(OrienBridge.nativeNetworkWalletStates(dir())) }) { result ->
            if (screen != Screen.NETWORK_ACCOUNT) return@backgroundBounded
            walletSlot.removeAllViews()
            val states = result?.optJSONArray("wallets")
            if (result?.optBoolean("ok") != true || states == null) {
                body(walletSlot, tr("net_unreachable"), SECONDARY, 15.5f)
                return@backgroundBounded
            }
            paintNetworkWallets(walletSlot, me, states)
        }

        // Find people.
        body(slot, tr("net_search_title"), PRIMARY, 17f, bold = true)
        val searchField = textField(slot, tr("net_search_hint"),
            InputType.TYPE_CLASS_TEXT)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        slot.addView(results)
        button(slot, tr("explorer_search"), filled = true) { btn ->
            val query = searchField.text.toString().trim()
            if (query.isEmpty()) return@button
            results.removeAllViews()
            runSwapAction(btn, { parse(OrienBridge.nativeNetworkSearch(dir(), query)) }) { result ->
                if (screen != Screen.NETWORK_ACCOUNT) return@runSwapAction
                results.removeAllViews()
                val profiles = result.optJSONArray("profiles")
                if (!result.optBoolean("ok") || profiles == null || profiles.length() == 0) {
                    body(results, tr("net_search_empty"), SECONDARY, 15.5f)
                    return@runSwapAction
                }
                for (i in 0 until profiles.length()) {
                    val profile = profiles.optJSONObject(i) ?: continue
                    val id = profile.optLong("id", -1)
                    if (id <= 0 || id == networkAccountId) continue
                    val row = card(results)
                    body(row, profile.optString("name"), PRIMARY, 16.5f, bold = true)
                    val count = profile.optJSONArray("wallets")?.length() ?: 0
                    body(row, when (Network.memberSubtitle(count, false)) {
                        "none" -> tr("net_no_wallets")
                        "one" -> tr("net_linked_one")
                        else -> trf("net_linked_many", count.toString())
                    }, MUTED, 14.5f)
                    button(row, tr("net_member_view"), filled = false) {
                        profileTargetId = id
                        showMemberProfile(Screen.NETWORK_PROFILE)
                    }
                }
            }
        }

        button(slot, tr("net_sign_out"), filled = false) { btn ->
            busyButton(btn, { parse(OrienBridge.nativeNetworkSignOut(dir())) }) { result ->
                if (result.optBoolean("ok")) {
                    boardSignedIn = false
                    networkMe = null
                    networkAccountId = -1
                    // §45: the rigs reply goes with the session.
                    rigsReply = null
                    rigsFailed = false
                    showNetworkAccount()
                } else {
                    toast(result.optString("error", tr("net_unreachable")))
                }
            }
        }
        button(slot, tr("net_delete_account"), filled = false) { showNetworkDelete() }
    }

    /** One card per wallet on the profile: its link state and
     * the actions that state allows (the desktop's rows). */
    private fun paintNetworkWallets(slot: LinearLayout, me: JSONObject, states: JSONArray) {
        val rows = mutableListOf<JSONObject>()
        var activePresent = false
        for (i in 0 until states.length()) {
            val state = states.optJSONObject(i) ?: continue
            if (state.optString("address") == walletAddress) activePresent = true
            rows.add(state)
        }
        if (!activePresent && !walletAddress.isNullOrEmpty()) {
            rows.add(JSONObject()
                .put("address", walletAddress)
                .put("verified", false))
        }
        val paidWallet = me.optString("wallet")
        for (state in rows) {
            val address = state.optString("address")
            if (address.isEmpty()) continue
            val verified = state.optBoolean("verified")
            val devnet = optText(state, "solana_devnet")
            val linked = verified && devnet != null
            val isActive = address == walletAddress
            val row = card(slot)
            val label = state.optString("name").ifEmpty {
                walletEntries.firstOrNull { it.address == address }?.label
                    ?: if (isActive) tr("net_active_wallet") else tr("net_wallet_label")
            }
            body(row, label, PRIMARY, 16.5f, bold = true)
            body(row, "ORN ${shortAddress(address)}", MUTED, 14.5f, mono = true)
            if (devnet != null) body(row, "SOL ${shortAddress(devnet)}", MUTED, 14.5f, mono = true)
            body(row, tr(when {
                linked -> "net_status_linked"
                verified -> "net_status_orn_linked"
                else -> "net_status_not_linked"
            }), if (linked) android.graphics.Color.parseColor("#0e7a3d") else SECONDARY, 15f)
            if (address == paidWallet) body(row, tr("net_paid_badge"), android.graphics.Color.parseColor("#0e7a3d"), 14.5f)
            // Link actions only for the loaded wallet: signing a
            // proof needs its keys in hand (the bridge enforces
            // the same rule).
            if (isActive && !linked) {
                button(row, tr(if (verified) "net_finish_linking" else "net_link_wallet"),
                    filled = true) { btn ->
                    runSwapAction(btn, {
                        parse(OrienBridge.nativeNetworkVerifyQuote(dir(), networkAccountId, address))
                    }) { quote ->
                        if (!quote.optBoolean("ok")) {
                            toast(quote.optString("error", tr("net_unreachable")))
                            return@runSwapAction
                        }
                        if (quote.optBoolean("linked")) {
                            toast(tr("net_link_done"))
                            showNetworkAccount()
                            return@runSwapAction
                        }
                        // The quote is the ONLY way onto the
                        // confirm screen: nothing is sent from
                        // here, ever.
                        linkQuote = quote
                        linkTargetAddress = address
                        showLinkConfirm()
                    }
                }
            }
            if (verified && address != paidWallet) {
                button(row, tr("net_set_paid"), filled = false) { btn ->
                    busyButton(btn, {
                        parse(OrienBridge.nativeNetworkSetPaidWallet(dir(), address))
                    }) { result ->
                        if (result.optBoolean("ok")) showNetworkAccount()
                        else toast(result.optString("error", tr("net_unreachable")))
                    }
                }
            }
            if (state.has("to") || verified) {
                var armed = false
                lateinit var unlinkBtn: Button
                unlinkBtn = button(row, tr("net_unlink"), filled = false) { btn ->
                    if (!armed) {
                        armed = true
                        btn.text = trf("net_unlink_arm", label)
                        return@button
                    }
                    busyButton(btn, {
                        parse(OrienBridge.nativeNetworkRemoveWallet(dir(), networkAccountId, address))
                    }) { result ->
                        if (result.optBoolean("ok")) showNetworkAccount()
                        else {
                            toast(result.optString("error", tr("net_unreachable")))
                            armed = false
                            unlinkBtn.text = tr("net_unlink")
                        }
                    }
                }
            }
        }
    }

    /**
     * The wallet-link confirm — the ONLY screen that can start a
     * link payment, reached only with a fresh quote in hand. It
     * shows the exact amount and destination the quote returned
     * plus the desktop's public-profile warning, and its confirm
     * button is the only caller of nativeNetworkLinkConfirm in
     * the app: nothing sends without this tap. The bridge
     * re-reads the proof and refuses a quote that went stale.
     */
    private fun showLinkConfirm() {
        val quote = linkQuote ?: run { showNetworkAccount(); return }
        val address = linkTargetAddress ?: walletAddress ?: ""
        show(Screen.NETWORK_LINK_CONFIRM, secure = false) { col ->
            title(col, trf("net_link_title",
                walletEntries.firstOrNull { it.address == address }?.label
                    ?: tr("net_active_wallet")))
            body(col, tr("net_link_public"), SECONDARY, 15.5f)
            val payment = optText(quote, "payment")
            val to = quote.optString("to")
            val card = card(col)
            body(card, trf("net_link_to_line", shortAddress(to)), PRIMARY, 16f, mono = true)
            if (payment != null) {
                val units = Network.parseOrnUnits(payment) ?: BigInteger.ZERO
                val fee = FeeMath.feeUnits(units)
                body(card, trf("net_link_amount_line", payment), PRIMARY, 16f)
                body(card, trf("net_link_fee_line", formatOrn(fee.toString())), SECONDARY, 15f)
                body(card, trf("net_link_total_line",
                    formatOrn(units.add(fee).toString())), PRIMARY, 16f, bold = true)
            } else {
                body(card, tr("net_link_no_payment"), PRIMARY, 16f)
            }
            val error = errorLabel(col)
            val confirmBtn = button(col,
                if (payment != null) trf("net_link_send_btn", payment!!) else tr("net_link_finish_btn"),
                filled = true) { btn ->
                busyButton(btn, {
                    parse(OrienBridge.nativeNetworkLinkConfirm(
                        dir(), networkAccountId, address, to, payment ?: ""))
                }) { result ->
                    if (result.optBoolean("ok")) {
                        linkQuote = null
                        linkTargetAddress = null
                        toast(tr("net_link_done"))
                        showNetworkAccount()
                    } else {
                        error.text = result.optString("error", tr("net_unreachable"))
                    }
                }
            }
            if (payment != null) {
                // The desktop's short-balance check, shown before
                // the user can tap: the link needs the amount plus
                // its fee in hand.
                val units = Network.parseOrnUnits(payment) ?: BigInteger.ZERO
                val total = units.add(FeeMath.feeUnits(units))
                backgroundBounded({ parse(OrienBridge.nativeGetBalance()) }) { balance ->
                    if (screen != Screen.NETWORK_LINK_CONFIRM) return@backgroundBounded
                    val spendable = try {
                        BigInteger(balance?.optString("spendableUnits") ?: "0")
                    } catch (_: Exception) { BigInteger.ZERO }
                    if (balance?.optBoolean("ok") == true && spendable < total) {
                        error.text = tr("net_link_short")
                        confirmBtn.isEnabled = false
                    }
                }
            }
            button(col, tr("cancel"), filled = false) {
                linkQuote = null
                linkTargetAddress = null
                showNetworkAccount()
            }
        }
    }

    /**
     * A member's public profile — the same view from a search
     * (NETWORK_PROFILE) and from the address book (MEMBER_DETAIL):
     * their linked wallets with Send buttons, save/remove as a
     * contact, block and report. Desktop: "people are paid from
     * Send, found by name" — there is no profile tip, and none is
     * invented here.
     */
    private fun showMemberProfile(asScreen: Screen) {
        val id = profileTargetId
        show(asScreen, secure = false) { col ->
            title(col, tr("net_member_title"))
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("loading"), SECONDARY, 15.5f)
            backgroundBounded({ parse(OrienBridge.nativeNetworkProfile(dir(), id)) }) { result ->
                if (screen != asScreen) return@backgroundBounded
                slot.removeAllViews()
                val profile = result?.optJSONObject("profile")
                if (result?.optBoolean("ok") != true || profile == null) {
                    body(slot, tr("net_profile_unavailable"), SECONDARY, 15.5f)
                    return@backgroundBounded
                }
                paintMemberProfile(slot, asScreen, profile)
            }
        }
    }

    private fun paintMemberProfile(slot: LinearLayout, asScreen: Screen, profile: JSONObject) {
        val id = profile.optLong("id", profileTargetId)
        val name = profile.optString("name")
        if (name.isNotEmpty()) saveMemberContact(id, name)
        val card = card(slot)
        val picture = profile.optString("picture")
        if (picture.isNotEmpty()) {
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
                    .apply { bottomMargin = dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            card.addView(img)
            loadNetworkImage(picture, img)
        }
        body(card, name, PRIMARY, 20f, bold = true)
        profile.optString("bio").takeIf { it.isNotEmpty() }
            ?.let { body(card, it, SECONDARY, 15.5f) }
        val contact = profile.optJSONObject("contact")
        if (contact != null) {
            contact.optString("telegram").takeIf { it.isNotEmpty() }
                ?.let { body(card, "Telegram: @$it", MUTED, 14.5f) }
            contact.optString("x").takeIf { it.isNotEmpty() }
                ?.let { body(card, "X: @$it", MUTED, 14.5f) }
            contact.optString("discord").takeIf { it.isNotEmpty() }
                ?.let { body(card, "Discord: $it", MUTED, 14.5f) }
        }
        val wallets = profile.optJSONArray("wallets")
        body(slot, tr("net_wallets_title"), PRIMARY, 17f, bold = true)
        if (wallets == null || wallets.length() == 0) {
            body(slot, tr("net_no_wallets"), SECONDARY, 15.5f)
        } else {
            for (i in 0 until wallets.length()) {
                val wallet = wallets.optJSONObject(i) ?: continue
                val address = wallet.optString("address")
                if (address.isEmpty()) continue
                val row = card(slot)
                body(row, wallet.optString("name").ifEmpty { tr("net_wallet_label") },
                    PRIMARY, 16.5f, bold = true)
                body(row, "ORN ${shortAddress(address)}", MUTED, 14.5f, mono = true)
                optText(wallet, "solana_devnet")
                    ?.let { body(row, "SOL ${shortAddress(it)}", MUTED, 14.5f, mono = true) }
                button(row, tr("net_send_orn"), filled = true) { sendToAddress(address) }
            }
        }
        // Save/remove as a contact. Viewing a profile saves the
        // member (the desktop's rule); removal is explicit and
        // tombstones them.
        if (isMemberSaved(id)) {
            var armed = false
            button(slot, tr("net_remove_contact"), filled = false) { btn ->
                if (!armed) {
                    armed = true
                    btn.text = trf("net_remove_contact_arm", name)
                    return@button
                }
                deleteMemberContact(id)
                toast(tr("net_removed"))
                if (asScreen == Screen.MEMBER_DETAIL) showAddressBook() else showMemberProfile(asScreen)
            }
        }
        // Block / unblock / report.
        if (profile.optBoolean("blocked")) {
            button(slot, tr("net_unblock"), filled = false) { btn ->
                busyButton(btn, { parse(OrienBridge.nativeNetworkBlock(dir(), id, false)) }) { result ->
                    if (result.optBoolean("ok")) showMemberProfile(asScreen)
                    else toast(result.optString("error", tr("net_unreachable")))
                }
            }
        } else if (networkAccountId > 0 && id != networkAccountId) {
            var armed = false
            button(slot, tr("net_block"), filled = false) { btn ->
                if (!armed) {
                    armed = true
                    btn.text = trf("net_block_arm", name)
                    return@button
                }
                busyButton(btn, { parse(OrienBridge.nativeNetworkBlock(dir(), id, true)) }) { result ->
                    if (result.optBoolean("ok")) {
                        networkBlockedIds = networkBlockedIds + id
                        if (name.isNotEmpty()) networkBlockedNames = networkBlockedNames + name
                        toast(tr("net_blocked_done"))
                        if (asScreen == Screen.MEMBER_DETAIL) showAddressBook()
                        else showNetworkAccount()
                    } else toast(result.optString("error", tr("net_unreachable")))
                }
            }
            body(slot, tr("net_report"), PRIMARY, 15.5f, bold = true)
            val reasonField = textField(slot, tr("net_report_hint"), InputType.TYPE_CLASS_TEXT)
            val error = errorLabel(slot)
            button(slot, tr("net_report_send"), filled = false) { btn ->
                val reason = reasonField.text.toString().trim()
                if (reason.isEmpty()) {
                    error.text = tr("net_report_hint")
                    return@button
                }
                busyButton(btn, { parse(OrienBridge.nativeNetworkReport(dir(), id, reason)) }) { result ->
                    if (result.optBoolean("ok")) toast(tr("net_report_done"))
                    else error.text = result.optString("error", tr("net_unreachable"))
                }
            }
        }
    }

    /** The blocked list, with an Unblock per person. */
    private fun showNetworkBlocked() {
        show(Screen.NETWORK_BLOCKED, secure = false) { col ->
            title(col, tr("net_blocked_title"))
            body(col, tr("net_blocked_body"), SECONDARY, 15.5f)
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("loading"), SECONDARY, 15.5f)
            backgroundBounded({ parse(OrienBridge.nativeNetworkBlocked(dir())) }) { result ->
                if (screen != Screen.NETWORK_BLOCKED) return@backgroundBounded
                slot.removeAllViews()
                val blocked = result?.optJSONArray("blocked")
                if (result?.optBoolean("ok") != true || blocked == null) {
                    body(slot, tr("net_unreachable"), SECONDARY, 15.5f)
                    return@backgroundBounded
                }
                if (blocked.length() == 0) {
                    body(slot, tr("net_blocked_empty"), SECONDARY, 15.5f)
                    return@backgroundBounded
                }
                for (i in 0 until blocked.length()) {
                    val entry = blocked.optJSONObject(i) ?: continue
                    val id = entry.optLong("id", -1)
                    if (id <= 0) continue
                    val row = card(slot)
                    body(row, entry.optString("name"), PRIMARY, 16.5f, bold = true)
                    button(row, tr("net_unblock"), filled = false) { btn ->
                        busyButton(btn, {
                            parse(OrienBridge.nativeNetworkBlock(dir(), id, false))
                        }) { unblocked ->
                            if (unblocked.optBoolean("ok")) showNetworkBlocked()
                            else toast(unblocked.optString("error", tr("net_unreachable")))
                        }
                    }
                }
            }
        }
    }

    /** Delete the Network account: type the account name to be
     * sure (the bridge sends it as the board's confirm). */
    private fun showNetworkDelete() {
        val me = networkMe
        if (me == null) { showNetworkAccount(); return }
        show(Screen.NETWORK_DELETE, secure = false) { col ->
            title(col, tr("net_delete_title"))
            body(col, tr("net_delete_body"), SECONDARY, 15.5f)
            val nameField = textField(col, tr("net_delete_name_hint"), InputType.TYPE_CLASS_TEXT)
            val error = errorLabel(col)
            button(col, tr("net_delete_go"), filled = true) { btn ->
                val typed = nameField.text.toString().trim()
                if (typed != me.optString("name")) {
                    error.text = tr("net_delete_name_hint")
                    return@button
                }
                busyButton(btn, { parse(OrienBridge.nativeNetworkDeleteAccount(dir(), typed)) }) { result ->
                    if (result.optBoolean("ok")) {
                        boardSignedIn = false
                        networkMe = null
                        networkAccountId = -1
                        // §45: the rigs reply goes with the account.
                        rigsReply = null
                        rigsFailed = false
                        toast(tr("net_deleted"))
                        showHome()
                    } else {
                        error.text = result.optString("error", tr("net_unreachable"))
                    }
                }
            }
        }
    }

    /**
     * Referrals — the desktop's two tabs and its rules verbatim:
     * 7 ORN each side, at most 5 friends, the code applies within
     * 12 hours of the friend's account being created, and the
     * friend earns mining rewards in 10 separate hours. Mining
     * itself is NOT in this app (the owner's standing order): the
     * claim states say so, exactly as the desktop says on a phone.
     */
    private fun showReferrals() {
        show(Screen.REFERRALS, secure = false) { col ->
            title(col, tr("ref_title"))
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("loading"), SECONDARY, 15.5f)
            backgroundBounded({ parse(OrienBridge.nativeNetworkMe(dir())) }) { me ->
                if (screen != Screen.REFERRALS) return@backgroundBounded
                slot.removeAllViews()
                if (me == null || !me.optBoolean("ok")) {
                    body(slot, tr("net_unreachable"), SECONDARY, 15.5f)
                    button(slot, tr("net_retry"), filled = true) { showReferrals() }
                    return@backgroundBounded
                }
                if (!me.optBoolean("signed_in")) {
                    boardSignedIn = false
                    body(slot, tr("ref_signin"), SECONDARY, 15.5f)
                    button(slot, tr("sign_in"), filled = true) {
                        signInStep = 0
                        signInReturnScreen = Screen.REFERRALS
                        showNetworkSignIn()
                    }
                    return@backgroundBounded
                }
                boardSignedIn = true
                networkMe = me
                networkAccountId = me.optLong("id", networkAccountId)
                // Tabs: two big buttons, the current one marked.
                val tabRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(14) }
                }
                slot.addView(tabRow)
                for (invite in listOf(true, false)) {
                    val btn = styledButton(
                        (if (referralInviteTab == invite) "● " else "○ ") +
                            tr(if (invite) "ref_invite_tab" else "ref_code_tab"),
                        filled = referralInviteTab == invite
                    ) { referralInviteTab = invite; showReferrals() }
                    btn.textSize = 15.5f
                    btn.minHeight = dp(52)
                    btn.layoutParams = LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginEnd = dp(6) }
                    tabRow.addView(btn)
                }
                val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                slot.addView(content)
                backgroundBounded({ parse(OrienBridge.nativeNetworkReferrals(dir())) }) { result ->
                    if (screen != Screen.REFERRALS) return@backgroundBounded
                    content.removeAllViews()
                    val referrals = result?.optJSONObject("referrals")
                    if (result?.optBoolean("ok") != true || referrals == null) {
                        body(content, tr("net_unreachable"), SECONDARY, 15.5f)
                        return@backgroundBounded
                    }
                    if (referralInviteTab) paintReferralInvite(content, referrals)
                    else paintReferralCode(content, referrals)
                }
            }
        }
    }

    private fun paintReferralInvite(slot: LinearLayout, referrals: JSONObject) {
        body(slot, tr("ref_invite_heading"), PRIMARY, 17f, bold = true)
        val active = referrals.optBoolean("active")
        val open = referrals.optBoolean("open")
        val completed = referrals.optLong("completed")
        val limit = referrals.optLong("invite_limit", 5)
        val status = Network.inviteStatus(active, open,
            referrals.optBoolean("can_invite"), completed, limit)
        when (status) {
            "not_opened" -> body(slot, tr("ref_not_opened"), SECONDARY, 15.5f)
            "reserved" -> body(slot, tr("ref_reserved"), SECONDARY, 15.5f)
            "limit" -> body(slot, tr("ref_limit"), SECONDARY, 15.5f)
            "link_for_code" -> {
                body(slot, tr("ref_link_first"), SECONDARY, 15.5f)
                button(slot, tr("net_link_wallet"), filled = true) { showNetworkAccount() }
            }
        }
        val code = referrals.optString("code")
        if (code.isNotEmpty()) {
            val codeCard = card(slot)
            body(codeCard, tr("ref_your_code"), MUTED, 14.5f)
            body(codeCard, code, PRIMARY, 24f, bold = true, mono = true)
            button(codeCard, tr("copy"), filled = false) { copyText("Orien referral code", code) }
            val link = referrals.optString("link")
            if (link.isNotEmpty()) {
                button(codeCard, tr("ref_copy_link"), filled = false) {
                    copyText("Orien referral link", link)
                }
            }
        }
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        slot.addView(stats)
        fun stat(label: String, value: String) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(6) }
                setPadding(dp(6), dp(8), dp(6), dp(8))
            }
            val valueView = TextView(this).apply {
                text = value
                textSize = 19f
                setTextColor(PRIMARY)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 13.5f
                setTextColor(MUTED)
            }
            cell.addView(valueView)
            cell.addView(labelView)
            stats.addView(cell)
        }
        stat(tr("ref_qualified"), "$completed/$limit")
        stat(tr("ref_in_progress"),
            Network.inProgress(referrals.optLong("invited"), completed, open).toString())
        stat(tr("ref_orn_paid"), referrals.opt("paid")?.toString() ?: "0")
        body(slot, "1. ${tr("ref_step_share")}", SECONDARY, 15f)
        body(slot, "2. ${tr("ref_step_apply")}", SECONDARY, 15f)
        body(slot, "3. ${tr("ref_step_mine")}", SECONDARY, 15f)
        body(slot, "4. ${tr("ref_step_earn")}", SECONDARY, 15f)
    }

    private fun paintReferralCode(slot: LinearLayout, referrals: JSONObject) {
        val claim = referrals.optJSONObject("claim")
        if (claim != null) {
            body(slot, tr("ref_progress_heading"), PRIMARY, 17f, bold = true)
            val required = if (referrals.has("hours_required"))
                referrals.optLong("hours_required") else claim.optLong("hours_required", 10)
            val hours = claim.optLong("hours")
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = required.toInt().coerceAtLeast(1)
                progress = hours.toInt().coerceIn(0, max)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(14)
                ).apply { bottomMargin = dp(10) }
            }
            slot.addView(bar)
            body(slot, trf("ref_hours_line", hours.toString(), required.toString()),
                PRIMARY, 16f)
            when (Network.claimState(claim.optString("status"),
                claim.optBoolean("verified"), hours, required)) {
                "paid" -> body(slot, tr("ref_claim_paid"), android.graphics.Color.parseColor("#0e7a3d"), 15.5f)
                "qualified" -> body(slot, tr("ref_claim_qualified"), SECONDARY, 15.5f)
                "closed" -> body(slot, tr("ref_claim_closed"), SECONDARY, 15.5f)
                "link_wallet" -> {
                    body(slot, tr("ref_claim_link"), SECONDARY, 15.5f)
                    button(slot, tr("net_link_wallet"), filled = true) { showNetworkAccount() }
                }
                "reserve_pending" -> body(slot, tr("ref_claim_pending_reserve"), SECONDARY, 15.5f)
                "mine" -> {
                    val miningWallet = optText(claim, "mining_wallet")
                    if (miningWallet == null || miningWallet == walletAddress) {
                        body(slot, tr("ref_claim_mine_phone"), SECONDARY, 15.5f)
                    } else {
                        body(slot, trf("ref_claim_mine_wallet", shortAddress(miningWallet)),
                            SECONDARY, 15.5f)
                    }
                }
            }
        } else if (referrals.optBoolean("can_claim")) {
            body(slot, tr("ref_code_heading"), PRIMARY, 17f, bold = true)
            val codeField = textField(slot, tr("ref_code_hint"), InputType.TYPE_CLASS_TEXT)
            codeField.setText(referralCodeText)
            codeField.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    referralCodeText = s?.toString() ?: ""
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            val error = errorLabel(slot)
            button(slot, tr("ref_apply"), filled = true) { btn ->
                val code = Network.referralCode(codeField.text.toString())
                if (code == null) {
                    error.text = tr("ref_code_bad")
                    return@button
                }
                runSwapAction(btn, {
                    parse(OrienBridge.nativeNetworkApplyReferral(dir(), code))
                }) { result ->
                    if (result.optBoolean("ok")) {
                        referralCodeText = ""
                        showReferrals()
                    } else {
                        error.text = result.optString("error", tr("net_unreachable"))
                    }
                }
            }
        } else if (referrals.optBoolean("open")) {
            val closedCard = card(slot)
            body(closedCard, tr("ref_window_closed_title"), PRIMARY, 16.5f, bold = true)
            body(closedCard, tr("ref_window_closed_body"), SECONDARY, 15f)
        }
        body(slot, "1. ${tr("ref_step_signin")}", SECONDARY, 15f)
        body(slot, "2. ${tr("ref_step_enter")}", SECONDARY, 15f)
        body(slot, "3. ${tr("ref_step_link")}", SECONDARY, 15f)
        body(slot, "4. ${tr("ref_step_rewards")}", SECONDARY, 15f)
        body(slot, "5. ${tr("ref_step_each")}", SECONDARY, 15f)
    }

    /** The Network sign-in: the board's email → code → name
     * steps, returning to the screen that asked. */
    private fun showNetworkSignIn() {
        show(Screen.NETWORK_SIGNIN, secure = false) { col ->
            title(col, tr("sign_in_board"))
            when (signInStep) {
                0 -> {
                    body(col, tr("board_signin_body"), SECONDARY, 15.5f)
                    val emailField = textField(col, tr("email_hint"),
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                    val error = errorLabel(col)
                    button(col, tr("email_code_btn"), filled = true) { btn ->
                        val email = emailField.text.toString().trim()
                        if (email.isEmpty()) {
                            error.text = tr("err_email")
                            return@button
                        }
                        busyButton(btn, {
                            parse(OrienBridge.nativeBoardEmailStart(dir(), email))
                        }) { result ->
                            if (result.optBoolean("ok")) {
                                signInEmail = email
                                signInStep = 1
                                showNetworkSignIn()
                            } else {
                                error.text = result.optString("error", tr("code_sent_failed"))
                            }
                        }
                    }
                }
                1 -> {
                    body(col, trf("code_emailed", signInEmail), SECONDARY, 15.5f)
                    val codeField = textField(col, tr("signin_code_hint"),
                        InputType.TYPE_CLASS_NUMBER)
                    val error = errorLabel(col)
                    button(col, tr("sign_in"), filled = true) { btn ->
                        val code = codeField.text.toString().trim()
                        if (code.isEmpty()) {
                            error.text = tr("err_code")
                            return@button
                        }
                        busyButton(btn, {
                            parse(OrienBridge.nativeBoardEmailFinish(dir(), signInEmail ?: "", code, ""))
                        }) { result ->
                            when {
                                result.optBoolean("ok") && result.optBoolean("needs_name") -> {
                                    signInStep = 2
                                    showNetworkSignIn()
                                }
                                result.optBoolean("ok") -> finishNetworkSignIn()
                                else -> error.text = result.optString("error", tr("code_wrong"))
                            }
                        }
                    }
                    button(col, tr("different_email"), filled = false) {
                        signInStep = 0
                        showNetworkSignIn()
                    }
                }
                else -> {
                    body(col, tr("no_account_body"), SECONDARY, 15.5f)
                    val nameField = textField(col, tr("board_name_hint"),
                        InputType.TYPE_CLASS_TEXT)
                    val error = errorLabel(col)
                    button(col, tr("create_account_btn"), filled = true) { btn ->
                        val name = nameField.text.toString().trim()
                        if (name.isEmpty()) {
                            error.text = tr("err_name")
                            return@button
                        }
                        busyButton(btn, {
                            parse(OrienBridge.nativeBoardEmailFinish(dir(), signInEmail ?: "", "", name))
                        }) { result ->
                            if (result.optBoolean("ok")) finishNetworkSignIn()
                            else error.text = result.optString("error", tr("account_failed"))
                        }
                    }
                }
            }
        }
    }

    private fun finishNetworkSignIn() {
        boardSignedIn = true
        signInStep = 0
        when (signInReturnScreen) {
            Screen.REFERRALS -> showReferrals()
            // §43: a mini app's leaderboard ask is waiting.
            Screen.APP_RUN -> resumeAppAfterSignIn()
            else -> showNetworkAccount()
        }
        signInReturnScreen = Screen.NETWORK_ACCOUNT
    }

    /** Edit the profile: username, bio, socials, who can message,
     * picture and banner — the fields the desktop edits. */
    private fun showNetworkEdit() {
        val me = networkMe
        if (me == null) { showNetworkAccount(); return }
        show(Screen.NETWORK_EDIT, secure = false) { col ->
            title(col, tr("net_edit_title"))
            val picture = me.optString("picture")
            val banner = me.optString("banner")
            if (banner.isNotEmpty()) {
                val img = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(110))
                        .apply { bottomMargin = dp(10) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                col.addView(img)
                loadNetworkImage(banner, img)
            }
            if (picture.isNotEmpty()) {
                val img = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
                        .apply { bottomMargin = dp(10) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                col.addView(img)
                loadNetworkImage(picture, img)
            }
            buttonRow(col,
                styledButton(tr("net_change_picture"), filled = false) { pickProfileImage(false) },
                styledButton(tr("net_change_banner"), filled = false) { pickProfileImage(true) })
            if (banner.isNotEmpty()) {
                button(col, tr("net_remove_banner"), filled = false) { btn ->
                    busyButton(btn, { parse(OrienBridge.nativeNetworkRemoveBanner(dir())) }) { result ->
                        if (result.optBoolean("ok")) {
                            networkImageCache.clear()
                            backgroundBounded({ parse(OrienBridge.nativeNetworkMe(dir())) }) { fresh ->
                                if (fresh?.optBoolean("ok") == true) networkMe = fresh
                                showNetworkEdit()
                            }
                        } else toast(result.optString("error", tr("net_unreachable")))
                    }
                }
            }
            body(col, tr("net_username"), PRIMARY, 15.5f, bold = true)
            val nameField = textField(col, tr("net_username_hint"), InputType.TYPE_CLASS_TEXT)
            nameField.setText(me.optString("name"))
            body(col, tr("net_username_hint"), MUTED, 14f)
            body(col, tr("net_bio"), PRIMARY, 15.5f, bold = true)
            val bioField = textField(col, tr("net_bio"), InputType.TYPE_CLASS_TEXT)
            bioField.setText(me.optString("bio"))
            body(col, tr("net_socials"), PRIMARY, 15.5f, bold = true)
            body(col, tr("net_socials_note"), MUTED, 14.5f)
            val contact = me.optJSONObject("contact")
            val telegramField = textField(col, "Telegram", InputType.TYPE_CLASS_TEXT)
            telegramField.setText(contact?.optString("telegram") ?: "")
            val xField = textField(col, "X", InputType.TYPE_CLASS_TEXT)
            xField.setText(contact?.optString("x") ?: "")
            val discordField = textField(col, "Discord", InputType.TYPE_CLASS_TEXT)
            discordField.setText(contact?.optString("discord") ?: "")
            body(col, tr("net_messages_from"), PRIMARY, 15.5f, bold = true)
            var dmChoice = Network.messagesFrom(me.optString("messages_from"))
            val dmButtons = mutableMapOf<String, Button>()
            fun paintDm() {
                for ((value, btn) in dmButtons) {
                    btn.text = (if (value == dmChoice) "● " else "○ ") + tr(when (value) {
                        "talked" -> "net_dm_talked"
                        "nobody" -> "net_dm_nobody"
                        else -> "net_dm_everyone"
                    })
                }
            }
            val dmRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }
            col.addView(dmRow)
            for (value in listOf("everyone", "talked", "nobody")) {
                val btn = styledButton("", filled = false) { dmChoice = value; paintDm() }
                btn.textSize = 15f
                btn.minHeight = dp(52)
                btn.layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(6) }
                dmRow.addView(btn)
                dmButtons[value] = btn
            }
            paintDm()
            val error = errorLabel(col)
            button(col, tr("net_save_profile"), filled = true) { btn ->
                val name = nameField.text.toString().trim()
                if (!Network.validUsername(name)) {
                    error.text = tr("net_username_bad")
                    return@button
                }
                busyButton(btn, {
                    parse(OrienBridge.nativeNetworkSaveProfile(
                        dir(), name, bioField.text.toString().trim(),
                        telegramField.text.toString().trim().removePrefix("@"),
                        xField.text.toString().trim().removePrefix("@"),
                        discordField.text.toString().trim(), dmChoice))
                }) { result ->
                    if (result.optBoolean("ok")) {
                        toast(tr("net_profile_saved"))
                        backgroundBounded({ parse(OrienBridge.nativeNetworkMe(dir())) }) { fresh ->
                            if (fresh?.optBoolean("ok") == true) {
                                networkMe = fresh
                                networkAccountId = fresh.optLong("id", networkAccountId)
                            }
                            showNetworkAccount()
                        }
                    } else {
                        error.text = result.optString("error", tr("net_unreachable"))
                    }
                }
            }
        }
    }

    /** Launch the system picture pick for the profile picture or
     * banner; onActivityResult does the upload. */
    private fun pickProfileImage(banner: Boolean) {
        pendingProfileImageBanner = banner
        expectingInternalReturn = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_PROFILE_IMAGE)
        } catch (_: Exception) {
            expectingInternalReturn = false
            toast(tr("net_unreachable"))
        }
    }

    /** Board sign-in: email → emailed code → (a name, the first
     * time). The session lives in the bridge's board store. */
    private fun showBoardSignIn() {
        show(Screen.BOARD_SIGNIN, secure = false) { col ->
            title(col, tr("sign_in_board"))
            when (signInStep) {
                0 -> {
                    body(col, tr("board_signin_body"), SECONDARY, 15.5f)
                    val emailField = textField(col, tr("email_hint"),
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                    val error = errorLabel(col)
                    button(col, tr("email_code_btn"), filled = true) { btn ->
                        val email = emailField.text.toString().trim()
                        if (email.isEmpty()) {
                            error.text = tr("err_email")
                        } else {
                            runSwapAction(btn, {
                                parse(OrienBridge.nativeBoardEmailStart(dir(), email))
                            }) { result ->
                                if (result.optBoolean("ok")) {
                                    signInEmail = email
                                    signInStep = 1
                                    showBoardSignIn()
                                } else {
                                    error.text = result.optString("error", tr("code_sent_failed"))
                                }
                            }
                        }
                    }
                }
                1 -> {
                    body(col, trf("code_emailed", signInEmail ?: tr("your_email")), SECONDARY, 15.5f)
                    val codeField = textField(col, tr("signin_code_hint"),
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                    val error = errorLabel(col)
                    button(col, tr("sign_in"), filled = true) { btn ->
                        val code = codeField.text.toString().trim()
                        val email = signInEmail ?: ""
                        if (code.isEmpty()) {
                            error.text = tr("err_code")
                        } else {
                            runSwapAction(btn, {
                                parse(OrienBridge.nativeBoardEmailFinish(dir(), email, code, ""))
                            }) { result ->
                                when {
                                    result.optBoolean("signed_in") -> {
                                        signInStep = 0
                                        boardSignedIn = true
                                        toast(tr("signed_in_board"))
                                        showSwap()
                                    }
                                    result.optBoolean("needs_name") -> {
                                        signInCode = code
                                        signInStep = 2
                                        showBoardSignIn()
                                    }
                                    else -> error.text = result.optString("error", tr("code_wrong"))
                                }
                            }
                        }
                    }
                    button(col, tr("different_email")) {
                        signInStep = 0
                        showBoardSignIn()
                    }
                }
                else -> {
                    body(col, tr("no_account_body"), SECONDARY, 15.5f)
                    val nameField = textField(col, tr("board_name_hint"),
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
                    val error = errorLabel(col)
                    button(col, tr("create_account_btn"), filled = true) { btn ->
                        val name = nameField.text.toString().trim()
                        val email = signInEmail ?: ""
                        val code = signInCode ?: ""
                        if (name.isEmpty()) {
                            error.text = tr("err_name")
                        } else {
                            runSwapAction(btn, {
                                parse(OrienBridge.nativeBoardEmailFinish(dir(), email, code, name))
                            }) { result ->
                                if (result.optBoolean("signed_in")) {
                                    signInStep = 0
                                    signInCode = null
                                    boardSignedIn = true
                                    toast(tr("signed_in_board"))
                                    showSwap()
                                } else {
                                    error.text = result.optString("error", tr("account_failed"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ settings / phrase

    private fun showSettings() {
        show(Screen.SETTINGS, secure = false) { col ->
            title(col, tr("settings"))
            // §33 (v0.6.3, owner's order): the Wallets row leaves
            // Settings — the list starts with Currency now. The
            // Wallets screen itself is untouched and is still
            // reached from Home's header wallet pill.
            button(col, trf("currency_row", displayCurrency().code)) { showCurrency() }
            button(col, trf("theme_row", tr(appTheme.nameKey))) { showTheme() }
            button(col, trf("language_row", appLanguage.label)) { showLanguage() }
            // §33: the PIN row returns with the restored gate
            // (§30's row, in its old place in the list).
            button(col, trf("pin_row", if (pinIsSet()) tr("pin_on") else tr("pin_off"))) {
                pinFlowStage = 0
                pinCandidate = null
                showPin()
            }
            // §34: the address book's row returns under the PIN
            // row — its §20 place in this list — with the book.
            button(col, tr("address_book")) { bookPicker = false; showAddressBook() }
            // Orien Network (§35): the account — Settings is
            // its desktop home too.
            button(col, tr("net_title")) { showNetworkAccount() }
            // §40 (v0.9.5, owner's order): the standalone
            // Referrals row that stood here is GONE —
            // Referrals moved to the Home menu. The screen
            // itself is untouched, and its door inside the
            // Orien Network account screen above stays.
            val about = card(col)
            body(about, trf("wallet_version", versionText()), PRIMARY, 16f)
            val activeEntry = walletEntries.firstOrNull { it.id == activeWalletId }
            if (activeEntry != null) {
                body(
                    about,
                    trf("active_wallet_line", activeEntry.label, shortAddress(activeEntry.address)),
                    SECONDARY, 15f
                )
            }
            // §41 (v0.9.6, owner's explicit decision, 2 Dec
            // 2026 05:16 WIB): the settings_about paragraph
            // (the test-wallet / no-lock warning that stood
            // here) is GONE, by his word — in its place the
            // card carries the Home tagline, in Home's own
            // styling (serif italic, muted). The version and
            // Active wallet lines above are unchanged. The
            // settings_about key stays in the catalogues,
            // uncalled (the §40 "exchange" precedent).
            about.addView(TextView(this).apply {
                text = tr("tagline")
                textSize = 13f
                setTextColor(MUTED)
                typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                setPadding(0, dp(4), 0, 0)
            })
            button(col, tr("remove_wallet")) {
                deleteFromMigration = false
                deleteTargetId = activeWalletId
                showDeleteConfirm()
            }
        }
    }

    /** The display-currency picker (§22): every supported
     * currency, the chosen one marked; tapping another makes it
     * the app's currency everywhere, at once. The setting lives
     * in the plain prefs — it is the app's, not any wallet's, so
     * it survives restarts and wallet switches alike. USD is the
     * default; IDR sits second in the list, easy to find. */
    private fun showCurrency() {
        show(Screen.CURRENCY, secure = false) { col ->
            title(col, tr("currency_title"))
            body(col, tr("currency_body"), MUTED, 15f)
            val current = displayCurrency()
            for (cur in Currencies.ALL) {
                val selected = cur.code == current.code
                val c = card(col)
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(TextView(this).apply {
                    text = "${cur.code} — ${currencyName(cur)}"
                    textSize = 17f
                    setTextColor(PRIMARY)
                    setTypeface(typeface, Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (selected) {
                    head.addView(TextView(this).apply {
                        text = tr("selected_tag")
                        textSize = 13f
                        setTextColor(ACCENT)
                        setTypeface(typeface, Typeface.BOLD)
                    })
                }
                c.addView(head)
                body(c, trf("symbol_line", cur.symbol.trim()), MUTED, 14f)
                if (!selected) {
                    button(c, trf("use_fmt", cur.code), filled = true) {
                        displayCurrencyCode = cur.code
                        prefs().edit().putString("displayCurrency", cur.code).apply()
                        toast(trf("currency_set", cur.code))
                        refreshSolRates()
                        showSettings()
                    }
                }
            }
        }
    }

    /** The theme picker (§24; ten palettes and localized names
     * since §29): the palettes of Themes.kt, the active one
     * marked; tapping another applies it AT ONCE — the choice
     * lands in the plain prefs (an app setting like the
     * currency: it survives restarts and wallet switches),
     * and the Settings screen it returns to is already rebuilt in
     * the new colours, as is every screen after it. Each row
     * carries a swatch of the palette's own accent so the choice
     * is visible before it is made, and each row's name is the
     * active language's translation of the theme's name key —
     * the picker speaks the chosen language (§29). The website
     * inside the Browser keeps its own colours; only the app's
     * chrome follows the theme. */
    private fun showTheme() {
        show(Screen.THEME, secure = false) { col ->
            title(col, tr("theme_title"))
            body(col, tr("theme_body"), MUTED, 15f)
            val current = appTheme
            for (t in Themes.ALL) {
                val selected = t.id == current.id
                val c = card(col)
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(t.accent)
                        setStroke(dp(1), t.cardStroke)
                    }
                }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { rightMargin = dp(12) })
                head.addView(TextView(this).apply {
                    text = tr(t.nameKey)
                    textSize = 17f
                    setTextColor(PRIMARY)
                    setTypeface(typeface, Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (selected) {
                    head.addView(TextView(this).apply {
                        text = tr("selected_tag")
                        textSize = 13f
                        setTextColor(ACCENT)
                        setTypeface(typeface, Typeface.BOLD)
                    })
                }
                c.addView(head)
                if (!selected) {
                    button(c, trf("use_fmt", tr(t.nameKey)), filled = true) {
                        prefs().edit().putString(Themes.PREF_KEY, t.id).apply()
                        appTheme = t
                        toast(trf("theme_set", tr(t.nameKey)))
                        showSettings()
                    }
                }
            }
        }
    }

    /** The language picker (§27): the sixteen languages of
     * Strings.kt, each under its own native name, the active one
     * marked; tapping another applies it AT ONCE — the choice
     * lands in the plain prefs (an app setting like the theme:
     * it survives restarts and wallet switches), Strings.current
     * flips immediately, and the Settings screen it returns to
     * is already rebuilt in the new language, as is every screen
     * after it. */
    private fun showLanguage() {
        show(Screen.LANGUAGE, secure = false) { col ->
            title(col, tr("language_title"))
            body(col, tr("language_body"), MUTED, 15f)
            val current = appLanguage
            for (lang in Strings.ALL) {
                val selected = lang.id == current.id
                val c = card(col)
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(TextView(this).apply {
                    text = lang.label
                    textSize = 17f
                    setTextColor(PRIMARY)
                    setTypeface(typeface, Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (selected) {
                    head.addView(TextView(this).apply {
                        text = tr("selected_tag")
                        textSize = 13f
                        setTextColor(ACCENT)
                        setTypeface(typeface, Typeface.BOLD)
                    })
                }
                c.addView(head)
                if (!selected) {
                    button(c, trf("use_fmt", lang.label), filled = true) {
                        prefs().edit().putString(Strings.PREF_KEY, lang.id).apply()
                        appLanguage = lang
                        Strings.current = lang
                        toast(trf("language_set", lang.label))
                        showSettings()
                    }
                }
            }
        }
    }

    /** One wallet's recovery phrase (§22: moved off Home into
     * Settings → Wallets, per wallet). The phrase is read from
     * THAT wallet's own directory via the bridge — the active
     * wallet is never switched to look at another's words. Still
     * the FLAG_SECURE screen it always was. */
    private fun showViewPhrase(entry: WalletEntry) {
        phraseEntryId = entry.id
        show(Screen.VIEW_PHRASE, secure = true) { col ->
            title(col, tr("view_phrase_title"))
            body(col, trf("view_phrase_body", entry.label, shortAddress(entry.address)))
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            var loadedPhrase: String? = null
            background({ parse(OrienBridge.nativePhraseFor(walletDirPath(entry.id))) }) { result ->
                if (screen != Screen.VIEW_PHRASE) return@background
                if (result.optBoolean("ok")) {
                    loadedPhrase = result.optString("phrase")
                    val words = result.optString("phrase").split(" ").filter { it.isNotEmpty() }
                    val c = card(slot)
                    phraseGrid(c, words)
                } else {
                    body(slot, result.optString("error", tr("phrase_read_failed")), SECONDARY, 16f)
                }
            }
            button(col, tr("copy_phrase"), filled = false) {
                val phrase = loadedPhrase
                if (phrase.isNullOrEmpty()) {
                    toast(tr("phrase_loading"))
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Orien recovery phrase", phrase))
                    toast(tr("phrase_copied"))
                }
            }
        }
    }

    // ------------------------------------------------------------ app PIN (§30, restored §33)

    // The PIN screens' FIXED palette (§33, the owner's reference):
    // a very dark navy that ignores the selected theme — the
    // reference lock screen is the same dark in every app that
    // uses this style, and the pad must read identically in all
    // ten themes.
    private val PIN_BG = 0xFF0B1622.toInt()
    private val PIN_INK = 0xFFFFFFFF.toInt()
    private val PIN_MUTED = 0xFF8FA6BC.toInt()
    private val PIN_DOT_OFF = 0xFF1B2C40.toInt()
    private val PIN_PRESS = 0xFF1E344C.toInt()
    private val PIN_LINE = 0xFF33506E.toInt()
    private val PIN_ERROR = 0xFFFF9E94.toInt()

    private fun pinRecord(): String? = prefs().getString(PinLock.PREF_KEY, null)

    private fun pinIsSet(): Boolean = PinLock.hasPin(pinRecord())

    /** Seconds left of an earned wrong-PIN delay (0 = none). */
    private fun pinWaitSeconds(): Long {
        val fails = prefs().getInt(PinLock.FAILS_KEY, 0)
        val failAt = prefs().getLong(PinLock.FAIL_AT_KEY, 0L)
        val until = failAt + PinLock.delaySeconds(fails) * 1000
        val remaining = until - System.currentTimeMillis()
        return if (remaining > 0) (remaining + 999) / 1000 else 0
    }

    private fun notePinFailure() {
        val fails = prefs().getInt(PinLock.FAILS_KEY, 0) + 1
        prefs().edit()
            .putInt(PinLock.FAILS_KEY, fails)
            .putLong(PinLock.FAIL_AT_KEY, System.currentTimeMillis())
            .apply()
    }

    private fun resetPinFailures() {
        prefs().edit()
            .remove(PinLock.FAILS_KEY)
            .remove(PinLock.FAIL_AT_KEY)
            .apply()
    }

    private fun savePin(pin: String) {
        val salt = ByteArray(PinLock.SALT_BYTES)
        java.security.SecureRandom().nextBytes(salt)
        prefs().edit().putString(PinLock.PREF_KEY, PinLock.newRecord(pin, salt)).apply()
        resetPinFailures()
    }

    /** The PIN screens' root (§33): an opaque, FLAG_SECURE,
     * full-screen surface in the fixed dark navy — deliberately
     * NOT built by show(), whose palette follows the theme. Like
     * show(), it replaces the whole content view, so while the
     * lock pad is up no wallet view survives behind it. */
    private fun showPinRoot(screen: Screen, build: (LinearLayout) -> Unit) {
        loadTheme()
        loadLanguage()
        this.screen = screen
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(PIN_BG) }
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }
        build(root)
        setContentView(root)
    }

    /** Title + subtitle, centered in the upper-middle of the PIN
     * screen (the reference's arrangement): a bold white title
     * over a smaller muted line — both from the string tables, in
     * the user's selected language, like every other PIN text. */
    private fun pinTitleBlock(root: LinearLayout, titleText: String, subtitleText: String) {
        flexSpacer(root, 0.9f)
        root.addView(TextView(this).apply {
            text = titleText
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(PIN_INK)
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = subtitleText
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(PIN_MUTED)
            setPadding(0, dp(8), 0, 0)
        })
    }

    /** The PIN screens' error line: centered, soft red on the
     * navy, with its height reserved so a message appearing or
     * clearing never shifts the pad. */
    private fun pinErrorLabel(root: LinearLayout): TextView {
        val label = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(PIN_ERROR)
            minHeight = dp(24)
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(label)
        return label
    }

    /** A full-width button in the PIN screens' fixed style:
     * filled = white on navy ink; plain = navy outline, white
     * text. Used by the Settings → PIN menu stage and the flow's
     * Cancel — the pad keys are buildPinPad's own. */
    private fun pinButton(parent: LinearLayout, text: String, filled: Boolean, onClick: () -> Unit) {
        val b = Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 16.5f
            minHeight = dp(52)
            background = GradientDrawable().apply {
                if (filled) setColor(PIN_INK) else setColor(0x00000000)
                cornerRadius = dp(14).toFloat()
                if (!filled) setStroke(dp(1), PIN_LINE)
            }
            setTextColor(if (filled) PIN_BG else PIN_INK)
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
        parent.addView(b, lp)
    }

    /** The numeric PIN pad in the reference style (§33): exactly
     * four dots over a large, bare keypad — 1–9 in a 3×3 grid,
     * 0 centered in the last row, a quiet ⌫ at its right. Digits
     * are plain white numerals with no circles or boxes; a press
     * shows a subtle navy highlight. There is no submit key:
     * entry COMPLETES at the 4th digit and [onSubmit] fires at
     * once, receiving the PIN and a clear action — a rejected
     * PIN clears the pad, an accepted one navigates away. A 5th
     * digit cannot be entered: the buffer caps at four and the
     * submit has already fired. */
    private fun buildPinPad(
        root: LinearLayout,
        onSubmit: (String, () -> Unit) -> Unit
    ) {
        val entered = StringBuilder()
        val dotsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val dotsLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(22)
        }
        root.addView(dotsRow, dotsLp)
        val dots = Array(PinLock.PIN_LENGTH) {
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(13), dp(13)).apply {
                    leftMargin = dp(7)
                    rightMargin = dp(7)
                }
            }
        }
        dots.forEach { dotsRow.addView(it) }
        fun dotDrawable(filled: Boolean) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (filled) {
                setColor(PIN_INK)
            } else {
                setColor(PIN_DOT_OFF)
                setStroke(dp(1), PIN_MUTED)
            }
        }
        fun paintDots() {
            dots.forEachIndexed { i, v -> v.background = dotDrawable(i < entered.length) }
        }
        paintDots()
        flexSpacer(root, 1.1f)
        val grid = GridLayout(this).apply { columnCount = 3 }
        val gridLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        root.addView(grid, gridLp)
        fun keyLp() = GridLayout.LayoutParams().apply {
            width = dp(88)
            height = dp(70)
            setMargins(dp(5), dp(5), dp(5), dp(5))
        }
        fun padKey(label: String, sizeSp: Float, color: Int, action: () -> Unit) {
            val k = TextView(this).apply {
                text = label
                textSize = sizeSp
                gravity = Gravity.CENTER
                setTextColor(color)
                isClickable = true
                background = StateListDrawable().apply {
                    addState(
                        intArrayOf(android.R.attr.state_pressed),
                        GradientDrawable().apply {
                            setColor(PIN_PRESS)
                            cornerRadius = dp(35).toFloat()
                        }
                    )
                    addState(intArrayOf(), GradientDrawable().apply { setColor(0x00000000) })
                }
                setOnClickListener { action() }
            }
            grid.addView(k, keyLp())
        }
        val clear: () -> Unit = { entered.setLength(0); paintDots() }
        fun digit(d: Char) {
            if (entered.length >= PinLock.PIN_LENGTH) return
            entered.append(d)
            paintDots()
            if (entered.length == PinLock.PIN_LENGTH) onSubmit(entered.toString(), clear)
        }
        for (d in '1'..'9') {
            padKey(d.toString(), 30f, PIN_INK) { digit(d) }
        }
        // Last row: an empty cell, 0 centered, the quiet ⌫.
        grid.addView(View(this), keyLp())
        padKey("0", 30f, PIN_INK) { digit('0') }
        padKey("⌫", 23f, PIN_MUTED) {
            if (entered.isNotEmpty()) {
                entered.deleteCharAt(entered.length - 1)
                paintDots()
            }
        }
    }

    /** The lock screen itself: the pad is ALL that exists while
     * it shows (showPinRoot replaces the whole content view),
     * opaque and FLAG_SECURE. A correct PIN is an instant hash
     * compare (PinLock) — no unsealing, no lag — and lands on
     * the startup routing. */
    private fun showLock() {
        appLocked = true
        showPinRoot(Screen.LOCK) { root ->
            pinTitleBlock(root, tr("pin_enter"), tr("pin_locked_body"))
            val error = pinErrorLabel(root)
            val wait = pinWaitSeconds()
            if (wait > 0) error.text = trf("pin_wait", wait)
            buildPinPad(root) { entered, clear ->
                val w = pinWaitSeconds()
                when {
                    w > 0 -> {
                        error.text = trf("pin_wait", w)
                        clear()
                    }
                    PinLock.verify(entered, pinRecord()) -> {
                        resetPinFailures()
                        appLocked = false
                        backgroundedSinceStop = false
                        routeStartup()
                    }
                    else -> {
                        notePinFailure()
                        val w2 = pinWaitSeconds()
                        error.text = if (w2 > 0) trf("pin_wait", w2) else tr("pin_wrong")
                        clear()
                    }
                }
            }
        }
    }

    /** Settings → PIN (§30, restored §33): set / change / remove,
     * staged inside this one screen by [pinFlowStage] — 0 menu,
     * 1 set:enter, 2 set:confirm, 3 change:current,
     * 4 change:enter, 5 change:confirm, 6 remove:current. The
     * whole screen wears the reference dark style; its pads are
     * buildPinPad's. The honest line (pin_honest) is on the menu
     * stage, before any PIN exists: the PIN locks the screen, it
     * does not encrypt the wallet, and a forgotten PIN means
     * clearing the app data and restoring from the phrases.
     * Changing or removing first proves the current PIN under
     * the same delay rules as the lock screen. No in-app Back
     * button (§32 stands): the system Back routes to Settings
     * via NavGraph, and the flow's own Cancel returns to the
     * menu stage. */
    private fun showPin() {
        showPinRoot(Screen.PIN) { root ->
            lateinit var error: TextView
            fun currentPad() = buildPinPad(root) { entered, clear ->
                val w = pinWaitSeconds()
                when {
                    w > 0 -> {
                        error.text = trf("pin_wait", w)
                        clear()
                    }
                    PinLock.verify(entered, pinRecord()) -> {
                        resetPinFailures()
                        pinFlowStage = if (pinFlowStage == 3) 4 else 0
                        if (pinFlowStage == 0) {
                            // Remove flow finished its proof.
                            prefs().edit().remove(PinLock.PREF_KEY).apply()
                            toast(tr("pin_removed"))
                            showSettings()
                        } else {
                            showPin()
                        }
                    }
                    else -> {
                        notePinFailure()
                        val w2 = pinWaitSeconds()
                        error.text = if (w2 > 0) trf("pin_wait", w2) else tr("pin_wrong")
                        clear()
                    }
                }
            }
            fun newPad(confirmStage: Int, doneToast: String) =
                buildPinPad(root) { entered, _ ->
                    if (pinCandidate == null) {
                        pinCandidate = entered
                        pinFlowStage = confirmStage
                        showPin()
                    } else if (entered == pinCandidate) {
                        savePin(entered)
                        pinCandidate = null
                        pinFlowStage = 0
                        toast(tr(doneToast))
                        showSettings()
                    } else {
                        pinCandidate = null
                        pinFlowStage = if (confirmStage == 2) 1 else 4
                        toast(tr("pin_mismatch"))
                        showPin()
                    }
                }
            when (pinFlowStage) {
                1 -> {
                    pinTitleBlock(root, tr("pin_title"), tr("pin_enter_new"))
                    error = pinErrorLabel(root)
                    newPad(2, "pin_set_done")
                }
                2, 5 -> {
                    pinTitleBlock(root, tr("pin_title"), tr("pin_confirm_new"))
                    error = pinErrorLabel(root)
                    newPad(if (pinFlowStage == 2) 2 else 5, if (pinFlowStage == 2) "pin_set_done" else "pin_changed")
                }
                3, 6 -> {
                    pinTitleBlock(root, tr("pin_title"), tr("pin_enter_current"))
                    error = pinErrorLabel(root)
                    currentPad()
                }
                4 -> {
                    pinTitleBlock(root, tr("pin_title"), tr("pin_enter_new"))
                    error = pinErrorLabel(root)
                    newPad(5, "pin_changed")
                }
                else -> {
                    pinTitleBlock(
                        root, tr("pin_title"),
                        if (pinIsSet()) tr("pin_body_on") else tr("pin_body_off")
                    )
                    error = pinErrorLabel(root)
                    root.addView(View(this), LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(18)
                    ))
                    if (pinIsSet()) {
                        pinButton(root, tr("pin_change"), filled = true) {
                            pinFlowStage = 3
                            showPin()
                        }
                        pinButton(root, tr("pin_remove"), filled = false) {
                            pinFlowStage = 6
                            showPin()
                        }
                    } else {
                        pinButton(root, tr("pin_set"), filled = true) {
                            pinFlowStage = 1
                            pinCandidate = null
                            showPin()
                        }
                    }
                    root.addView(TextView(this).apply {
                        text = tr("pin_honest")
                        textSize = 14.5f
                        gravity = Gravity.CENTER
                        setTextColor(PIN_MUTED)
                        setPadding(dp(8), dp(8), dp(8), 0)
                    })
                    flexSpacer(root, 1.1f)
                }
            }
            if (pinFlowStage != 0) {
                root.addView(View(this), LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(14)
                ))
                pinButton(root, tr("cancel"), filled = false) {
                    pinFlowStage = 0
                    pinCandidate = null
                    showPin()
                }
            }
        }
    }

    // ------------------------------------------------------------ solana (§30)

    /** Bridge Solana error CODES → localized lines. Since §39
     * the bridge's Solana errors are the wallet-load codes
     * (no_wallet / wallet_sealed / wallet_error) and the send
     * input codes (bad_address / bad_amount); everything maps
     * through the generic line except the two input codes,
     * which the send screens show verbatim. */
    private fun solErrorText(code: String?): String = when (code) {
        "bad_address" -> tr("sol_err_bad_address")
        "bad_amount" -> tr("sol_err_bad_amount")
        else -> tr("sol_err_generic")
    }

    private fun solCheckText(check: Solana.SendCheck): String = when (check) {
        Solana.SendCheck.BAD_ADDRESS -> tr("sol_err_bad_address")
        Solana.SendCheck.BAD_AMOUNT -> tr("sol_err_bad_amount")
        Solana.SendCheck.INSUFFICIENT_SOL -> tr("sol_err_insufficient_sol")
        Solana.SendCheck.INSUFFICIENT_USDC -> tr("sol_err_insufficient_usdc")
        Solana.SendCheck.INSUFFICIENT_FEE -> tr("sol_err_insufficient_fee")
        Solana.SendCheck.OK -> ""
    }

    /** One synchronous JSON-RPC round trip, endpoints in order;
     * the first HTTP-200 reply wins (its "error" object, when
     * present, is the caller's to read). Null = every endpoint
     * unreachable. Runs on a background executor only. */
    private fun solanaRpcSync(body: String): JSONObject? {
        for (endpoint in Solana.RPC_ENDPOINTS) {
            try {
                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    continue
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                return JSONObject(text)
            } catch (_: Exception) {
                // Next endpoint.
            }
        }
        return null
    }

    /** The two balance reads as one JSON snapshot:
     * {lamports, usdcMicro, usdcAccount?} — amounts as decimal
     * strings. Null when the SOL read itself failed. */
    private fun fetchSolanaBalancesSync(address: String): JSONObject? {
        val balReply = solanaRpcSync(Solana.balanceRequest(address)) ?: return null
        val balResult = balReply.optJSONObject("result") ?: return null
        val lamports = balResult.opt("value")?.toString() ?: return null
        val out = JSONObject().put("lamports", lamports).put("usdcMicro", "0")
        val account = fetchSolanaTokenAccountSync(address)
        if (account != null) {
            out.put("usdcAccount", account.first)
            out.put("usdcMicro", account.second)
        }
        return out
    }

    /** An owner's USDC token account (address, micro balance) —
     * the first the RPC reports — or null when they have none. */
    private fun fetchSolanaTokenAccountSync(owner: String): Pair<String, String>? {
        val reply = solanaRpcSync(Solana.tokenAccountsRequest(owner)) ?: return null
        val values = reply.optJSONObject("result")?.optJSONArray("value") ?: return null
        if (values.length() == 0) return null
        val first = values.optJSONObject(0) ?: return null
        val pubkey = optText(first, "pubkey") ?: return null
        val amount = first.optJSONObject("account")?.optJSONObject("data")
            ?.optJSONObject("parsed")?.optJSONObject("info")
            ?.optJSONObject("tokenAmount")?.optString("amount")
        return pubkey to (amount?.takeIf { it.isNotEmpty() } ?: "0")
    }

    private fun cachedSolana(): JSONObject? {
        val raw = prefs().getString(wkey("solbal"), null) ?: return null
        return try { JSONObject(raw) } catch (_: Exception) { null }
    }

    /** The account's fiat total (SOL at the live rate + USDC at
     * par), in the display currency; "" when no SOL rate is known. */
    private fun solanaFiatText(lamports: BigInteger, usdcMicro: BigInteger): String {
        val solUsd = solRates()["usd"] ?: return ""
        val totalUsd = lamports.toDouble() / 1e9 * solUsd + usdcMicro.toDouble() / 1e6
        return "≈ ${fiatFromUsd(totalUsd)}"
    }

    /** Paint the Home Solana row from the per-wallet cache.
     * Since §39 every wallet HAS its derived Solana account, so
     * a cache without the account is only the not-yet-fetched
     * state: the row waits quietly (no link invitation — there
     * is nothing left to link) until fetchSolanaHome lands. */
    private fun paintHomeSol() {
        val sub = homeSolSub ?: return
        val cached = cachedSolana()
        if (cached == null || !cached.optBoolean("linked")) {
            setTextIfChanged(sub, "")
            setTextIfChanged(homeSolBalance, "—")
            setTextIfChanged(homeSolFiat, "")
            return
        }
        val address = cached.optString("address")
        setTextIfChanged(
            sub,
            if (address.length > 13) Wallets.truncatedAddress(address) else address
        )
        if (cached.has("lamports")) {
            val lamports = try { BigInteger(cached.optString("lamports")) } catch (_: Exception) { null }
            val micro = try { BigInteger(cached.optString("usdcMicro", "0")) } catch (_: Exception) { BigInteger.ZERO }
            if (lamports != null) {
                setTextIfChanged(homeSolBalance, "${Solana.formatSol(lamports)} SOL")
                setTextIfChanged(homeSolFiat, solanaFiatText(lamports, micro))
            }
        }
    }

    private fun paintHomeSolFromCache() = paintHomeSol()

    /** Refresh the Home row's data: bridge status (a local read),
     * then the RPC balances when linked. Lands in the cache and
     * repaints the row if Home is still showing this wallet. */
    private fun fetchSolanaHome() {
        val forDir = dir()
        val forWallet = walletAddress
        background({
            val status = parse(OrienBridge.nativeSolanaStatus(forDir))
            if (!status.optBoolean("linked")) {
                JSONObject().put("linked", false)
            } else {
                val address = status.optString("address")
                val out = JSONObject().put("linked", true).put("address", address)
                fetchSolanaBalancesSync(address)?.let { balances ->
                    out.put("lamports", balances.optString("lamports"))
                    out.put("usdcMicro", balances.optString("usdcMicro"))
                }
                out
            }
        }) { result ->
            if (walletAddress != forWallet) return@background
            prefs().edit().putString(wkey("solbal"), result.toString()).apply()
            if (result.optBoolean("linked")) solanaAddress = result.optString("address")
            if (screen == Screen.HOME) paintHomeSol()
        }
    }

    /** The Solana account screen: status first (cache-free —
     * the bridge derives the address from the wallet file on
     * every read), then the account paint with its own balance
     * refresh. Since §39 the account is the wallet's derived
     * one and always exists while the wallet does, so there is
     * no link invitation and no create/restore flow any more;
     * a status that does not resolve to the account paints the
     * generic error line. */
    private fun showSolana() {
        show(Screen.SOLANA, secure = false) { col ->
            title(col, tr("sol_title"))
            val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(slot)
            body(slot, tr("loading"), MUTED, 15f)
            val forDir = dir()
            val forWallet = walletAddress
            background({ parse(OrienBridge.nativeSolanaStatus(forDir)) }) { status ->
                if (screen != Screen.SOLANA || walletAddress != forWallet) return@background
                slot.removeAllViews()
                when {
                    !status.optBoolean("ok") ->
                        body(slot, solErrorText(status.optString("error")), SECONDARY, 16f)
                    !status.optBoolean("linked") -> {
                        solanaAddress = null
                        body(slot, tr("sol_err_generic"), SECONDARY, 16f)
                    }
                    else -> {
                        val address = status.optString("address")
                        solanaAddress = address
                        paintSolanaLinked(slot, address)
                    }
                }
            }
        }
    }

    private fun paintSolanaLinked(slot: LinearLayout, address: String) {
        val c = card(slot)
        // §39 (v0.9.4): the account card carries the REAL Solana
        // logo (res/drawable/solana_logo.xml, the §38 asset) at
        // the address's left — the same mark Home's coin row
        // shows, so the account reads as Solana's own everywhere
        // it appears.
        val addrRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addrRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.solana_logo)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(10) })
        val addrView = TextView(this).apply {
            text = address
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(PRIMARY)
            background = GradientDrawable().apply {
                setColor(INSET)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        addrRow.addView(addrView, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ))
        c.addView(addrRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
        buttonRow(c,
            styledButton(tr("copy"), filled = false) {
                copyText("Solana address", address)
                toast(tr("address_copied"))
            },
            styledButton(tr("share"), filled = false) {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, address)
                }
                expectingInternalReturn = true
                startActivity(Intent.createChooser(share, tr("share_address")))
            }
        )
        val balCard = card(slot)
        solBalSolLine = TextView(this).apply {
            text = "… SOL"
            textSize = 21f
            setTextColor(PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        }
        balCard.addView(solBalSolLine)
        solBalUsdcLine = TextView(this).apply {
            text = "… USDC"
            textSize = 17f
            setTextColor(PRIMARY)
            setPadding(0, 0, 0, dp(4))
        }
        balCard.addView(solBalUsdcLine)
        solBalFiatLine = TextView(this).apply {
            textSize = 14.5f
            setTextColor(MUTED)
        }
        balCard.addView(solBalFiatLine)
        // Cache-first paint, then the live refresh.
        cachedSolana()?.let { cached ->
            if (cached.optBoolean("linked") && cached.optString("address") == address &&
                cached.has("lamports")
            ) {
                paintSolanaBalanceLines(cached)
            }
        }
        refreshSolanaScreenBalances(address)
        // §39: the honest note — this account is derived from
        // the wallet's Orien phrase (the same words restore
        // both, here and on desktop); there is no separate
        // Solana phrase to show, so the §30 show-phrase button
        // is gone with the flow it belonged to.
        body(slot, tr("sol_derived_body"), MUTED, 14.5f)
        button(slot, tr("receive"), filled = true) { showSolanaReceive() }
        button(slot, tr("send")) {
            solSendAssetUsdc = false
            solSendToText = ""
            solSendAmountText = ""
            showSolanaSend()
        }
    }

    private fun paintSolanaBalanceLines(balances: JSONObject) {
        val lamports = try { BigInteger(balances.optString("lamports")) } catch (_: Exception) { return }
        val micro = try { BigInteger(balances.optString("usdcMicro", "0")) } catch (_: Exception) { BigInteger.ZERO }
        setTextIfChanged(solBalSolLine, "${Solana.formatSol(lamports)} SOL")
        setTextIfChanged(solBalUsdcLine, "${Solana.formatUsdc(micro)} USDC")
        setTextIfChanged(solBalFiatLine, solanaFiatText(lamports, micro))
    }

    private fun refreshSolanaScreenBalances(address: String) {
        background({ fetchSolanaBalancesSync(address) }) { balances ->
            if (screen != Screen.SOLANA || solanaAddress != address) return@background
            if (balances == null) {
                setTextIfChanged(solBalSolLine, tr("sol_err_rpc"))
                return@background
            }
            val stored = JSONObject(balances.toString())
                .put("linked", true).put("address", address)
            prefs().edit().putString(wkey("solbal"), stored.toString()).apply()
            paintSolanaBalanceLines(balances)
        }
    }

    /** Receive for the Solana account: the QR screen's pattern —
     * a white card with the address as a QR, the address itself,
     * and Copy/Share. */
    private fun showSolanaReceive() {
        val address = solanaAddress
        if (address == null) {
            showSolana()
            return
        }
        show(Screen.SOLANA_RECEIVE, secure = false) { col ->
            title(col, tr("receive"))
            body(col, tr("sol_receive_body"), MUTED, 15f)
            val c = card(col)
            val holder = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = GradientDrawable().apply {
                    setColor(0xFFFFFFFF.toInt())
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            val qrSize = dp(264)
            qrImage = ImageView(this)
            holder.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))
            c.addView(holder)
            qrNote = TextView(this).apply {
                text = tr("qr_preparing")
                textSize = 14f
                setTextColor(MUTED)
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            }
            c.addView(qrNote)
            val addrView = TextView(this).apply {
                text = address
                textSize = 15f
                typeface = Typeface.MONOSPACE
                setTextColor(PRIMARY)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(10).toFloat()
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            c.addView(addrView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12); bottomMargin = dp(12) })
            buttonRow(c,
                styledButton(tr("copy"), filled = false) {
                    copyText("Solana address", address)
                    toast(tr("address_copied"))
                },
                styledButton(tr("share"), filled = false) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, address)
                    }
                    expectingInternalReturn = true
                    startActivity(Intent.createChooser(share, tr("share_address")))
                }
            )
            backgroundBounded({ QrPixels.argb(address, qrSize) }) { pixels ->
                if (screen != Screen.SOLANA_RECEIVE || solanaAddress != address) {
                    return@backgroundBounded
                }
                if (pixels == null) {
                    qrNote?.text = tr("qr_unavailable_copy")
                } else {
                    qrImage?.setImageBitmap(
                        Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888)
                    )
                    qrNote?.text = tr("qr_anyone")
                }
            }
        }
    }

    /** The Solana send form: an asset toggle (SOL / USDC), the
     * recipient, the amount, and a Review step that re-reads
     * every balance fresh before anything is signed. */
    private fun showSolanaSend() {
        val address = solanaAddress
        if (address == null) {
            showSolana()
            return
        }
        show(Screen.SOLANA_SEND, secure = false) { col ->
            title(col, tr("sol_send_title"))
            val toggle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val lpA = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(4); bottomMargin = dp(14) }
            val lpB = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(4); bottomMargin = dp(14) }
            var toFieldRef: EditText? = null
            var amountFieldRef: EditText? = null
            toggle.addView(styledButton("SOL", filled = !solSendAssetUsdc) {
                if (solSendAssetUsdc) {
                    solSendToText = toFieldRef?.text?.toString() ?: solSendToText
                    solSendAmountText = amountFieldRef?.text?.toString() ?: solSendAmountText
                    solSendAssetUsdc = false
                    showSolanaSend()
                }
            }, lpA)
            toggle.addView(styledButton("USDC", filled = solSendAssetUsdc) {
                if (!solSendAssetUsdc) {
                    solSendToText = toFieldRef?.text?.toString() ?: solSendToText
                    solSendAmountText = amountFieldRef?.text?.toString() ?: solSendAmountText
                    solSendAssetUsdc = true
                    showSolanaSend()
                }
            }, lpB)
            col.addView(toggle)

            body(col, tr("to_label"), PRIMARY, 16f)
            val toField = textField(col, tr("recipient_hint"),
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
                typeface = Typeface.MONOSPACE
                textSize = 15f
                setText(solSendToText)
            }
            toFieldRef = toField
            val pasteBtn = styledButton(tr("paste"), filled = false) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clip.isNullOrEmpty()) {
                    toField.setText(clip)
                } else {
                    toast(tr("clipboard_empty"))
                }
            }
            pasteBtn.textSize = 15f
            col.addView(pasteBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })

            body(col, if (solSendAssetUsdc) tr("sol_amount_usdc") else tr("sol_amount_sol"), PRIMARY, 16f)
            val balanceLine = TextView(this).apply {
                textSize = 15f
                setTextColor(SECONDARY)
                setPadding(0, 0, 0, dp(6))
            }
            col.addView(balanceLine)
            var balances: JSONObject? = cachedSolana()?.takeIf {
                it.optBoolean("linked") && it.optString("address") == address && it.has("lamports")
            }
            fun paintBalance() {
                val b = balances
                balanceLine.text = if (b == null) {
                    tr("loading")
                } else if (solSendAssetUsdc) {
                    trf("sol_balance_fmt", Solana.formatUsdc(
                        try { BigInteger(b.optString("usdcMicro", "0")) } catch (_: Exception) { BigInteger.ZERO }
                    ), "USDC")
                } else {
                    trf("sol_balance_fmt", Solana.formatSol(
                        try { BigInteger(b.optString("lamports")) } catch (_: Exception) { BigInteger.ZERO }
                    ), "SOL")
                }
            }
            paintBalance()
            val amountRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val amountField = EditText(this).apply {
                hint = "0.0"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setTextColor(PRIMARY)
                setHintTextColor(MUTED)
                background = GradientDrawable().apply {
                    setColor(INSET)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), CARD_STROKE)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                setText(solSendAmountText)
            }
            amountFieldRef = amountField
            amountRow.addView(amountField,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
            val maxBtn = styledButton(tr("max"), filled = false) { _ ->
                val b = balances
                if (b == null) {
                    toast(tr("balance_unknown_max"))
                } else if (solSendAssetUsdc) {
                    val micro = try { BigInteger(b.optString("usdcMicro", "0")) } catch (_: Exception) { BigInteger.ZERO }
                    amountField.setText(Solana.formatUsdc(micro))
                } else {
                    val lamports = try { BigInteger(b.optString("lamports")) } catch (_: Exception) { BigInteger.ZERO }
                    val max = lamports - Solana.FEE_LAMPORTS
                    amountField.setText(Solana.formatSol(if (max < BigInteger.ZERO) BigInteger.ZERO else max))
                }
            }
            amountRow.addView(maxBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            col.addView(amountRow)
            val error = errorLabel(col)
            button(col, tr("check_send"), filled = true) { btn ->
                val to = toField.text.toString().trim()
                val amountText = amountField.text.toString()
                val amount = if (solSendAssetUsdc) Solana.parseUsdc(amountText) else Solana.parseSol(amountText)
                when {
                    !Solana.isValidAddress(to) -> error.text = tr("sol_err_bad_address")
                    amount == null || amount <= BigInteger.ZERO -> error.text = tr("sol_err_bad_amount")
                    else -> {
                        val usdc = solSendAssetUsdc
                        busyButton(btn, {
                            val fresh = fetchSolanaBalancesSync(address)
                                ?: return@busyButton JSONObject().put("ok", false).put("error", "rpc")
                            val lamports = BigInteger(fresh.optString("lamports"))
                            val micro = BigInteger(fresh.optString("usdcMicro", "0"))
                            var destAccount = ""
                            var createAta = false
                            if (usdc) {
                                val recipient = fetchSolanaTokenAccountSync(to)
                                if (recipient != null) {
                                    destAccount = recipient.first
                                } else {
                                    createAta = true
                                }
                            }
                            val check = if (usdc) {
                                Solana.checkUsdcSend(micro, lamports, to, amount, createAta)
                            } else {
                                Solana.checkSolSend(lamports, to, amount)
                            }
                            if (check != Solana.SendCheck.OK) {
                                return@busyButton JSONObject().put("ok", false).put("error", "check:$check")
                            }
                            JSONObject().put("ok", true)
                                .put("to", to)
                                .put("usdc", usdc)
                                .put("amountUnits", amount.toString())
                                .put("feeLamports", Solana.FEE_LAMPORTS.toString())
                                .put("ataRentLamports",
                                    (if (createAta) Solana.ATA_RENT_LAMPORTS else BigInteger.ZERO).toString())
                                .put("createAta", createAta)
                                .put("destTokenAccount", destAccount)
                        }) { result ->
                            if (result.optBoolean("ok")) {
                                solSendQuote = result
                                showSolanaSendConfirm()
                            } else {
                                val e = result.optString("error")
                                error.text = when {
                                    e == "rpc" -> tr("sol_err_rpc")
                                    e.startsWith("check:") ->
                                        solCheckText(Solana.SendCheck.valueOf(e.removePrefix("check:")))
                                    else -> tr("sol_err_generic")
                                }
                            }
                        }
                    }
                }
            }
            background({ fetchSolanaBalancesSync(address) }) { fresh ->
                if (screen != Screen.SOLANA_SEND || solanaAddress != address) return@background
                if (fresh != null) {
                    balances = fresh
                    val stored = JSONObject(fresh.toString())
                        .put("linked", true).put("address", address)
                    prefs().edit().putString(wkey("solbal"), stored.toString()).apply()
                    paintBalance()
                }
            }
        }
    }

    /** The review screen for a Solana send, and the send itself:
     * blockhash → bridge builds + signs → sendTransaction. The
     * bridge re-validates every input it is handed; nothing is
     * signed before this screen's tap. */
    private fun showSolanaSendConfirm() {
        val quote = solSendQuote ?: return showSolanaSend()
        val usdc = quote.optBoolean("usdc")
        val amount = try { BigInteger(quote.optString("amountUnits")) } catch (_: Exception) { BigInteger.ZERO }
        val fee = try { BigInteger(quote.optString("feeLamports")) } catch (_: Exception) { Solana.FEE_LAMPORTS }
        val rent = try { BigInteger(quote.optString("ataRentLamports", "0")) } catch (_: Exception) { BigInteger.ZERO }
        show(Screen.SOLANA_SEND_CONFIRM, secure = false) { col ->
            title(col, tr("check_send"))
            val c = card(col)
            body(c, tr("to_label"), MUTED, 14.5f)
            body(c, quote.optString("to"), PRIMARY, 15f)
            body(c, tr("amount_row"), MUTED, 14.5f)
            body(c, if (usdc) "${Solana.formatUsdc(amount)} USDC" else "${Solana.formatSol(amount)} SOL", PRIMARY, 18f)
            body(c, tr("network_fee"), MUTED, 14.5f)
            body(c, "${Solana.formatSol(fee)} SOL", PRIMARY, 18f)
            if (quote.optBoolean("createAta")) {
                body(c, trf("sol_ata_note", Solana.formatSol(rent)), SECONDARY, 15f)
            }
            if (!usdc) {
                body(c, tr("total_row"), MUTED, 14.5f)
                body(c, "${Solana.formatSol(amount + fee)} SOL", PRIMARY, 20f)
            }
            val error = errorLabel(col)
            button(col, tr("send_now"), filled = true) { btn ->
                busyButton(btn, { executeSolanaSend(quote) }) { outcome ->
                    if (outcome.optBoolean("ok")) {
                        solSendResultSig = outcome.optString("signature")
                        // The cached Solana balances predate this
                        // send by construction — drop them so Home
                        // and the account screen refetch.
                        prefs().edit().remove(wkey("solbal")).apply()
                        showSolanaSendResult()
                    } else {
                        val e = outcome.optString("error")
                        error.text = when (e) {
                            "rpc" -> tr("sol_err_rpc")
                            "rejected" -> tr("sol_err_rejected") +
                                (outcome.optString("detail").takeIf { it.isNotEmpty() }?.let { ": $it" } ?: "")
                            else -> solErrorText(e)
                        }
                    }
                }
            }
        }
    }

    /** The send chain, synchronous (runs on the busyButton
     * executor): fresh blockhash, bridge build+sign, submit. */
    private fun executeSolanaSend(quote: JSONObject): JSONObject {
        val bhReply = solanaRpcSync(Solana.blockhashRequest())
        val blockhash = bhReply?.optJSONObject("result")?.optJSONObject("value")
            ?.optString("blockhash")
        if (blockhash.isNullOrEmpty()) {
            return JSONObject().put("ok", false).put("error", "rpc")
        }
        val built = if (quote.optBoolean("usdc")) {
            parse(OrienBridge.nativeSolanaBuildUsdcTx(
                dir(), quote.optString("to"), quote.optString("amountUnits"), blockhash,
                quote.optString("destTokenAccount"), quote.optBoolean("createAta")
            ))
        } else {
            parse(OrienBridge.nativeSolanaBuildSolTx(
                dir(), quote.optString("to"), quote.optString("amountUnits"), blockhash
            ))
        }
        if (!built.optBoolean("ok")) {
            return JSONObject().put("ok", false).put("error", built.optString("error"))
        }
        val sendReply = solanaRpcSync(Solana.sendRequest(built.optString("txBase64")))
            ?: return JSONObject().put("ok", false).put("error", "rpc")
        val signature = if (sendReply.isNull("result")) null else sendReply.optString("result")
        if (signature.isNullOrEmpty()) {
            val detail = sendReply.optJSONObject("error")?.optString("message") ?: ""
            return JSONObject().put("ok", false).put("error", "rejected").put("detail", detail)
        }
        return JSONObject().put("ok", true).put("signature", signature)
    }

    private fun showSolanaSendResult() {
        val quote = solSendQuote
        val signature = solSendResultSig
        if (quote == null || signature == null) {
            showSolana()
            return
        }
        val usdc = quote.optBoolean("usdc")
        val amount = try { BigInteger(quote.optString("amountUnits")) } catch (_: Exception) { BigInteger.ZERO }
        show(Screen.SOLANA_SEND_RESULT, secure = false) { col ->
            title(col, tr("sent_check"))
            val c = card(col)
            body(c, trf(
                "sol_sent_fmt",
                if (usdc) Solana.formatUsdc(amount) else Solana.formatSol(amount),
                if (usdc) "USDC" else "SOL",
                shortAddress(quote.optString("to"))
            ), PRIMARY, 18f)
            body(c, tr("sol_signature"), MUTED, 14.5f)
            body(c, signature, PRIMARY, 13.5f)
            button(col, tr("copy"), filled = false) {
                copyText("Solana signature", signature)
                toast(tr("copied"))
            }
        }
    }

    // ------------------------------------------------------------ misc

}

/**
 * The app backdrop (decoration only), drawn in code — no bitmap
 * asset, so it costs no APK size. Since v0.3.1 its palette is the
 * Orien logo's own, sampled programmatically from the official
 * icon.png (512×512, the same asset as the launcher/header):
 * the artwork sits on a blue-charcoal near-black (dominant dark
 * clusters #202030 / #101020 / #1B1B1F), its sun disc is lavender
 * (#D0B9FD at the centre pixel; bright mean #C8C0F8), and its
 * horizontal bands run violet #CABBFC → periwinkle #BACAE5 →
 * blue-grey #A1BAC7 → mint-teal #AADCD2. The backdrop keeps those
 * hues as soft glows over a deepened version of the logo's base, so
 * the existing dark cards and light text stay clearly legible.
 *
 * §24: the colours are the ACTIVE THEME's now — the gradient
 * stops and the three glow hues come from the AppTheme handed
 * in (for Ungu Orien they are exactly the values above); only
 * the glow alpha falloffs (0x30 / 0x14 / 0x1C → 0) are fixed,
 * composed onto the theme's glow RGBs.
 */
private class AppBackground(private val theme: AppTheme) : Drawable() {
    private val paint = Paint()

    /** A glow colour stop: the theme's RGB at a fixed alpha. */
    private fun glow(rgb: Int, alpha: Int): Int = (alpha shl 24) or (rgb and 0x00FFFFFF)

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        // Base: the theme's vertical gradient.
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(theme.bgTop, theme.bgMid, theme.bgBottom),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        // The sun: the theme's first glow, upper right.
        paint.shader = RadialGradient(
            w * 0.88f, h * 0.05f, w * 0.85f,
            glow(theme.glowA, 0x30), glow(theme.glowA, 0x00), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        // The second band: a whisper down the left side.
        paint.shader = RadialGradient(
            w * 0.02f, h * 0.45f, w * 0.75f,
            glow(theme.glowB, 0x14), glow(theme.glowB, 0x00), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        // The third band along the bottom.
        paint.shader = RadialGradient(
            w * 0.10f, h * 0.99f, w * 0.8f,
            glow(theme.glowC, 0x1C), glow(theme.glowC, 0x00), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * The copy glyph on a Wallets row (§26), drawn in code like
 * the app backdrop: two overlapping rounded squares — the
 * universal "copy" mark — in the theme's secondary colour.
 * No font glyph is trusted to exist for it, so the row's copy
 * target renders identically on every device. The view that
 * carries it is the 48dp touch target; the glyph itself
 * occupies the middle ~40% of its bounds. The front square is
 * filled with the row's card colour so it occludes the back
 * square's corner, the way the mark is drawn everywhere.
 */
private class CopyIconDrawable(
    private val strokeColor: Int,
    private val fillColor: Int
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = minOf(b.width(), b.height()).toFloat()
        if (size <= 0f) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val half = size * 0.20f
        val radius = half * 0.35f
        paint.strokeWidth = size * 0.035f
        // The back square, up and to the right.
        paint.style = Paint.Style.STROKE
        paint.color = strokeColor
        canvas.drawRoundRect(
            cx - half * 0.30f, cy - half, cx + half, cy + half * 0.30f,
            radius, radius, paint
        )
        // The front square, down and to the left: filled first
        // (covering the back square's lower-left corner), then
        // stroked in the same colour.
        paint.style = Paint.Style.FILL
        paint.color = fillColor
        canvas.drawRoundRect(
            cx - half, cy - half * 0.30f, cx + half * 0.30f, cy + half,
            radius, radius, paint
        )
        paint.style = Paint.Style.STROKE
        paint.color = strokeColor
        canvas.drawRoundRect(
            cx - half, cy - half * 0.30f, cx + half * 0.30f, cy + half,
            radius, radius, paint
        )
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The rigs card's own icon (§45), drawn in code like the copy
 * glyph (§26): a pick — the mining mark — struck diagonally
 * over a ground line, in the theme's accent. No font glyph is
 * trusted to exist for it, so the card renders identically on
 * every device. The glyph occupies the middle ~64% of its
 * bounds: the pick's arc runs from the upper left to the lower
 * right, its handle crosses the arc's middle down to the lower
 * left, and the ground line sits under both. Pure decoration:
 * the card it marks can only LOOK at machines — it mines
 * nothing, and the icon starts nothing either.
 */
private class RigIconDrawable(private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = minOf(b.width(), b.height()).toFloat()
        if (size <= 0f) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val u = size / 24f // the glyph is laid out on a 24 grid
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        // The pick's arc: a shallow crescent from upper left,
        // over the top, down to the lower right point.
        paint.strokeWidth = u * 1.9f
        path.reset()
        path.moveTo(cx - 8.5f * u, cy - 5.5f * u)
        path.quadTo(
            cx + 1.5f * u, cy - 8.5f * u,
            cx + 8.5f * u, cy + 4.5f * u
        )
        canvas.drawPath(path, paint)
        // The handle: from the arc's middle down to the lower
        // left, a touch thinner than the arc.
        paint.strokeWidth = u * 1.6f
        canvas.drawLine(
            cx - 0.5f * u, cy - 3.5f * u,
            cx - 6.5f * u, cy + 5.5f * u, paint
        )
        // The ground line both strike at.
        paint.strokeWidth = u * 1.4f
        canvas.drawLine(
            cx - 8.5f * u, cy + 8f * u,
            cx + 8.5f * u, cy + 8f * u, paint
        )
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
