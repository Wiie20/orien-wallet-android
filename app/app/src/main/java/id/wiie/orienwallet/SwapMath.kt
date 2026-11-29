package id.wiie.orienwallet

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Pure-JVM math for the Swap screens' USD mode (§22): turning the
 * USD figures the owner types into the exact lamport amounts an
 * offer posts, at the board's live SOL/USD rate.
 *
 * The one rule that matters: the SOL amount is rounded DOWN to
 * whole lamports, so a posted offer never promises more than the
 * USD figure implies; the UI then shows the exact USD value of
 * the rounded amount ([usdForLamports]) — what is shown is what
 * is posted, computed once, never re-derived at post time.
 *
 * No rate is ever invented here: an unusable rate (null, zero,
 * negative, NaN, infinite) yields null, and the UI disables USD
 * mode rather than guessing.
 */
object SwapMath {

    private val LAMPORTS_PER_SOL: BigDecimal = BigDecimal(1_000_000_000)
    private val UNITS_PER_ORN: BigDecimal = BigDecimal(1_000_000_000)

    private fun usableRate(solUsd: Double?): Boolean =
        solUsd != null && solUsd > 0.0 && solUsd.isFinite()

    private fun usableAmount(value: Double): Boolean =
        value > 0.0 && value.isFinite()

    /**
     * Lamports whose value at [solUsd] is [usd] dollars, rounded
     * DOWN to a whole lamport. Null when either figure is
     * unusable or the result does not fit a positive Long.
     */
    fun lamportsForUsd(usd: Double, solUsd: Double?): Long? {
        if (!usableAmount(usd) || !usableRate(solUsd)) return null
        val sol = BigDecimal.valueOf(usd)
            .divide(BigDecimal.valueOf(solUsd!!), 18, RoundingMode.HALF_UP)
        val lamports = sol.multiply(LAMPORTS_PER_SOL).setScale(0, RoundingMode.FLOOR)
        return try {
            lamports.longValueExact().takeIf { it > 0 }
        } catch (_: ArithmeticException) {
            null
        }
    }

    /**
     * Lamports for selling [ornUnits] at [perOrnUsd] dollars per
     * ORN: the total USD (price × ORN) converted by
     * [lamportsForUsd], with the same round-DOWN rule.
     */
    fun lamportsForPerOrnUsd(perOrnUsd: Double, ornUnits: Long, solUsd: Double?): Long? {
        if (!usableAmount(perOrnUsd) || ornUnits <= 0 || !usableRate(solUsd)) return null
        val orn = BigDecimal(ornUnits).divide(UNITS_PER_ORN, 12, RoundingMode.HALF_UP)
        val totalUsd = BigDecimal.valueOf(perOrnUsd).multiply(orn)
        val sol = totalUsd.divide(BigDecimal.valueOf(solUsd!!), 18, RoundingMode.HALF_UP)
        val lamports = sol.multiply(LAMPORTS_PER_SOL).setScale(0, RoundingMode.FLOOR)
        return try {
            lamports.longValueExact().takeIf { it > 0 }
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** The exact USD value of [lamports] at [solUsd] — what the
     * summary card shows after rounding. */
    fun usdForLamports(lamports: Long, solUsd: Double): Double =
        lamports.toDouble() / 1_000_000_000.0 * solUsd
}
