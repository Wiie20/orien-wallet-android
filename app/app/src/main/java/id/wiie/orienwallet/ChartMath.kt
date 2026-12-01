package id.wiie.orienwallet

/**
 * The ORN/SOL price chart's math (§34, v0.7.0): completed-swap
 * prices over time, the desktop wallet's chart, drawn by the
 * Market screen from the board history the price poll already
 * fetches (GET /api/market/swaps/history, via the bridge's
 * nativeBoardHistory). Pure Kotlin, no android.* imports, so
 * the standalone JVM check in app/ui-check/ can pin it
 * off-device; MainActivity owns the Canvas.
 *
 * A point's price is SOL per ORN — lamports over ORN units,
 * the 1e9s cancelling — the pair the desktop chart is titled
 * by. Only `sol` swaps with both amounts positive make a
 * point; anything else in the history (a future coin, a zero
 * leg) is skipped, never plotted as a lie. Points come back
 * oldest first, capped at [MAX_POINTS] most recent: a chart
 * is a shape, not an archive.
 */
object ChartMath {
    const val MAX_POINTS = 120

    data class Point(val timeSeconds: Long, val solPerOrn: Double)

    /** One raw history row, as the board gives it: `at`
     * seconds, the coin, and the two amounts as strings. */
    data class Swap(val at: Long, val coin: String, val lamports: String, val ornUnits: String)

    /** The plottable points of a history, oldest first. */
    fun points(swaps: List<Swap>): List<Point> {
        val out = ArrayList<Point>()
        for (swap in swaps) {
            if (swap.coin != "sol") continue
            val lamports = swap.lamports.toDoubleOrNull() ?: continue
            val orn = swap.ornUnits.toDoubleOrNull() ?: continue
            if (lamports <= 0.0 || orn <= 0.0) continue
            out.add(Point(swap.at, lamports / orn))
        }
        out.sortBy { it.timeSeconds }
        return if (out.size > MAX_POINTS) out.takeLast(MAX_POINTS) else out
    }

    /** First-to-last change over the window, in percent;
     * null when there is nothing to compare. */
    fun changePercent(points: List<Point>): Double? {
        if (points.size < 2) return null
        val first = points.first().solPerOrn
        if (first <= 0.0) return null
        return (points.last().solPerOrn - first) / first * 100.0
    }

    /**
     * Map the points into a width × height box (y down, as
     * Canvas has it), with [pad] inside every edge. Time maps
     * linearly across the window, price linearly between the
     * window's min and max; a flat window (min == max) draws
     * at mid-height rather than dividing by zero, and a single
     * point sits at the centre.
     */
    fun scale(points: List<Point>, width: Float, height: Float, pad: Float): List<Pair<Float, Float>> {
        if (points.isEmpty() || width <= 2 * pad || height <= 2 * pad) return emptyList()
        val minT = points.first().timeSeconds
        val maxT = points.last().timeSeconds
        var minP = Double.POSITIVE_INFINITY
        var maxP = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (p.solPerOrn < minP) minP = p.solPerOrn
            if (p.solPerOrn > maxP) maxP = p.solPerOrn
        }
        val innerW = width - 2 * pad
        val innerH = height - 2 * pad
        return points.map { p ->
            val x = if (maxT > minT) {
                pad + innerW * ((p.timeSeconds - minT).toDouble() / (maxT - minT).toDouble()).toFloat()
            } else {
                width / 2f
            }
            val y = if (maxP > minP) {
                pad + innerH * (1.0 - (p.solPerOrn - minP) / (maxP - minP)).toFloat()
            } else {
                height / 2f
            }
            x to y
        }
    }

    /** SOL per ORN for the chart's latest line: enough
     * decimals to be true at ORN's price scale, no trailing
     * noise. */
    fun formatSolPerOrn(value: Double): String {
        if (!value.isFinite() || value <= 0.0) return "0"
        return String.format(java.util.Locale.US, "%.6f", value)
            .trimEnd('0').trimEnd('.')
    }

    /** A signed percent for the change line: "+2.5%", "-0.4%". */
    fun formatChange(percent: Double): String =
        String.format(java.util.Locale.US, "%+.1f%%", percent)
}
