package id.wiie.orienwallet

import java.math.BigDecimal
import java.util.Locale
import kotlin.math.max
import kotlin.math.pow

/**
 * World-currency support for the app's fiat displays (§22,
 * v0.5.1) — pure Kotlin, no android.* imports, so the standalone
 * JVM check in app/ui-check/ can pin it off-device, exactly like
 * FeeMath, Wallets and the rest.
 *
 * The owner (29 Nov): "Tambahkan mata uang dunia termasuk idr" —
 * add world currencies, IDR included. The app used to show every
 * fiat estimate in USD only. Now Settings holds a display
 * currency (default USD, an APP setting — it survives restarts
 * and wallet switches because it is not wallet data), and every
 * fiat figure the app paints is rendered in it.
 *
 * Where the numbers come from (no invented rates, ever): ORN has
 * no exchange price; the app derives one from the last COMPLETED
 * swap on the board — the same convention as FeeMath.usdPerOrn
 * (§19). That swap paid a known amount of SOL for a known amount
 * of ORN, so ORN's price in currency X is
 *
 *     (SOL paid / ORN paid) × SOL's price in X
 *
 * SOL's price in every supported currency comes from ONE
 * CoinGecko simple/price request (MainActivity fetches and caches
 * it). USD keeps its existing FeeMath path (the board's own
 * SOL/USD figure); the other currencies take the CoinGecko rate
 * for the same swap.
 *
 * The fallback rule ([pickPrice], pinned by the JVM check): if
 * the selected currency has no usable rate, the value is shown
 * in USD instead — never in a made-up conversion — and if there
 * is no price at all, the screens keep their existing "price
 * unavailable" state.
 *
 * §23 (v0.5.2) adds the LIVE headline ladder on top: the swap
 * price can sit unchanged for a day when no swap completes,
 * while the live board's open asks move — so the headline price
 * is now the BEST OPEN ASK when the board has one
 * ([bestAskSolPerOrn] + [pickHeadline]), the last completed
 * swap only as its fallback, and [priceChanged] decides whether
 * a polled price is worth repainting for.
 */
data class Currency(val code: String, val name: String, val symbol: String, val decimals: Int)

object Currencies {

    val USD = Currency("USD", "US Dollar", "$", 2)

    /** The supported set. USD first (the default), IDR second —
     * the owner's own currency must be easy to find — then the
     * rest alphabetically by code. Zero-decimal currencies (IDR,
     * JPY, KRW, VND) carry decimals = 0; everything else 2. */
    val ALL: List<Currency> = listOf(
        USD,
        Currency("IDR", "Indonesian Rupiah", "Rp", 0),
        Currency("AED", "UAE Dirham", "AED ", 2),
        Currency("AUD", "Australian Dollar", "A$", 2),
        Currency("CAD", "Canadian Dollar", "C$", 2),
        Currency("CHF", "Swiss Franc", "CHF ", 2),
        Currency("CNY", "Chinese Yuan", "CN¥", 2),
        Currency("EUR", "Euro", "€", 2),
        Currency("GBP", "British Pound", "£", 2),
        Currency("HKD", "Hong Kong Dollar", "HK$", 2),
        Currency("INR", "Indian Rupee", "₹", 2),
        Currency("JPY", "Japanese Yen", "¥", 0),
        Currency("KRW", "South Korean Won", "₩", 0),
        Currency("MYR", "Malaysian Ringgit", "RM", 2),
        Currency("PHP", "Philippine Peso", "₱", 2),
        Currency("SGD", "Singapore Dollar", "S$", 2),
        Currency("THB", "Thai Baht", "฿", 2),
        Currency("VND", "Vietnamese Dong", "₫", 0)
    )

    private val BY_CODE: Map<String, Currency> = ALL.associateBy { it.code }

    /** The currency for a stored code, case-insensitive; an
     * unknown or missing code is USD (the default), never a
     * crash and never a guess at some other currency. */
    fun byCode(code: String?): Currency =
        code?.trim()?.uppercase()?.let { BY_CODE[it] } ?: USD

    /** SOL's price in [code] from a rate map keyed by lowercase
     * currency code (CoinGecko's shape). Null when the map has no
     * usable (positive) rate — callers fall back, never invent. */
    fun rate(rates: Map<String, Double>, code: String): Double? =
        rates[code.lowercase()]?.takeIf { it > 0.0 && it.isFinite() }

    /**
     * The price of one ORN in the currency whose SOL rate is
     * [solRate], implied by a completed swap of [lamports] for
     * [ornUnits] — the exact mirror of FeeMath.usdPerOrn (the
     * amounts share the 1e9 scale, so it cancels), generalised to
     * any currency's SOL rate. Null on any missing or
     * non-positive input.
     */
    fun pricePerOrn(lamports: String, ornUnits: String, solRate: Double): Double? {
        val lam = lamports.toDoubleOrNull() ?: return null
        val orn = ornUnits.toDoubleOrNull() ?: return null
        if (lam <= 0.0 || orn <= 0.0 || solRate <= 0.0) return null
        return lam / orn * solRate
    }

    /**
     * Convert an amount known in one SOL-rated currency into
     * another: amount × toRate / fromRate, where both rates are
     * prices of the SAME underlying (SOL, or ORN itself — the
     * ratio is identical). Null when either rate is unusable.
     */
    fun convert(amount: Double, fromRate: Double, toRate: Double): Double? {
        if (fromRate <= 0.0 || toRate <= 0.0) return null
        if (!fromRate.isFinite() || !toRate.isFinite()) return null
        return amount * toRate / fromRate
    }

    /**
     * Which price a fiat display should use, and in which
     * currency it should be rendered — the §22 fallback rule:
     *
     * - USD selected → the existing FeeMath USD price, or null.
     * - Another currency selected → its own price from the last
     *   swap + its SOL rate, when both are known.
     * - Otherwise, when only the USD price is known → the USD
     *   price, rendered AS USD (the caller formats it with
     *   FeeMath.formatUsd): the value is shown in USD rather
     *   than in an invented conversion.
     * - No price at all → null; the screens show their existing
     *   "price unavailable" state.
     */
    fun pickPrice(
        selected: Currency,
        usdPrice: Double?,
        lamports: String?,
        ornUnits: String?,
        rates: Map<String, Double>
    ): Pair<Double, Currency>? {
        if (selected.code == USD.code) {
            return usdPrice?.takeIf { it > 0.0 }?.let { it to USD }
        }
        val r = rate(rates, selected.code)
        if (r != null && lamports != null && ornUnits != null) {
            pricePerOrn(lamports, ornUnits, r)?.let { return it to selected }
        }
        return usdPrice?.takeIf { it > 0.0 }?.let { it to USD }
    }

    /**
     * The SOL-per-ORN rate of the best (lowest) open SELL offer
     * — the live market price of §23 (owner: "Harga ikutin
     * update realtime"). [offers] are the open sell offers'
     * (lamports asked, ORN offered in billionths) pairs; both
     * amounts share the 1e9 scale, so lamports/ornUnits IS the
     * SOL-per-ORN rate. The minimum is chosen by exact
     * cross-multiplication (no float rounding can crown the
     * wrong offer), then returned as a Double for display math.
     * Offers with a non-positive or unparseable amount are not
     * offers; an empty or all-junk list gives null.
     */
    fun bestAskSolPerOrn(offers: List<Pair<Long, String>>): Double? {
        var bestLam: BigDecimal? = null
        var bestOrn: BigDecimal? = null
        for ((lamports, ornUnits) in offers) {
            if (lamports <= 0L) continue
            val orn = ornUnits.toBigDecimalOrNull() ?: continue
            if (orn.signum() <= 0) continue
            val lam = BigDecimal(lamports)
            val bl = bestLam
            val bo = bestOrn
            // lam/orn < bl/bo  ⟺  lam·bo < bl·orn (all positive).
            if (bl == null || bo == null || lam.multiply(bo) < bl.multiply(orn)) {
                bestLam = lam
                bestOrn = orn
            }
        }
        val lam = bestLam ?: return null
        val orn = bestOrn ?: return null
        return lam.toDouble() / orn.toDouble()
    }

    /**
     * The HEADLINE price ladder (§23): which per-ORN price a
     * headline display uses, and in which currency.
     *
     * 1. The best open ask ([bestAskSolPerOrn]), priced in the
     *    selected currency when its SOL rate is known, else in
     *    USD — the live market price, moving as offers appear,
     *    change or are taken.
     * 2. Otherwise the last completed swap, under the exact §22
     *    rule ([pickPrice]).
     * 3. Otherwise null — the screens keep their "price
     *    unavailable" state. No rung ever invents a number.
     */
    fun pickHeadline(
        selected: Currency,
        bestAskSolPerOrn: Double?,
        usdPrice: Double?,
        lamports: String?,
        ornUnits: String?,
        rates: Map<String, Double>
    ): Pair<Double, Currency>? {
        if (bestAskSolPerOrn != null && bestAskSolPerOrn > 0.0 && bestAskSolPerOrn.isFinite()) {
            rate(rates, selected.code)?.let { return bestAskSolPerOrn * it to selected }
            rate(rates, USD.code)?.let { return bestAskSolPerOrn * it to USD }
        }
        return pickPrice(selected, usdPrice, lamports, ornUnits, rates)
    }

    /**
     * Whether a freshly polled price differs from the one on
     * screen (§23): the ~30 s board poll repaints the price and
     * fiat texts only when this says so, so an unchanged board
     * never flickers the screen. A null ↔ value transition is a
     * change; two values are the same when they agree to within
     * a relative 1e-9 (float noise from re-deriving the same
     * price is not a market move).
     */
    fun priceChanged(old: Double?, new: Double?): Boolean {
        if (old == null || new == null) return old != new
        if (old == new) return false
        val scale = maxOf(kotlin.math.abs(old), kotlin.math.abs(new))
        return kotlin.math.abs(old - new) > scale * 1e-9
    }

    /**
     * Format an amount in [currency]: its symbol, thousands
     * separators, and its own decimal count — with the same
     * honesty rule as FeeMath.formatUsd: a real, positive amount
     * never renders as zero. Zero-decimal currencies show small
     * amounts (under 100) with 2 decimals rather than rounding
     * them away, and anything that would still round to zero
     * drops to 4 decimals.
     */
    fun format(amount: Double, currency: Currency): String =
        render(amount, currency, decimalsFor(amount, currency, unitPrice = false))

    /**
     * Format a per-ORN unit price in [currency]: finer than
     * [format] at small magnitudes (a price of €0.034 keeps 3
     * decimals; ¥6.2 keeps 1), so a price never reads as a whole
     * number it is not. Large prices format exactly like amounts.
     */
    fun formatUnitPrice(amount: Double, currency: Currency): String =
        render(amount, currency, decimalsFor(amount, currency, unitPrice = true))

    private fun decimalsFor(amount: Double, currency: Currency, unitPrice: Boolean): Int {
        val base = currency.decimals
        if (amount <= 0.0) return base
        var d = base
        if (unitPrice) {
            if (amount < 1.0) d = max(d, if (base == 0) 2 else 3)
            else if (base == 0 && amount < 10.0) d = 1
        } else if (base == 0 && amount < 100.0) {
            d = 2
        }
        // The never-zero rule: if the amount would round to zero
        // at the chosen precision, keep 4 decimals instead.
        if (amount < 0.5 * 10.0.pow(-d)) d = 4
        return d
    }

    private fun render(amount: Double, currency: Currency, decimals: Int): String =
        currency.symbol + String.format(Locale.US, "%,.${decimals}f", amount)
}
