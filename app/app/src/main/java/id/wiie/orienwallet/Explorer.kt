package id.wiie.orienwallet

/**
 * The Explorer / Network screen's formatting (§34, v0.7.0):
 * the public explorer's figures (the /api/explorer endpoints
 * on orien.network — the same read-only API the desktop
 * wallet's explorer pages use) turned into display text.
 * Pure Kotlin, no android.* imports, so the standalone JVM
 * check in app/ui-check/ can pin the formatting off-device;
 * MainActivity owns the HTTP and the JSON.
 *
 * Nothing here touches the wallet: the explorer is public
 * network data — validators, checkpoints, top wallets,
 * hashrate, released supply — displayed, never acted on.
 * (It is NOT a mining feature: no miner is started, no share
 * is submitted; the network's hashrate is a figure, like the
 * desktop's Network tab shows.)
 */
object Explorer {

    /** RandomX hashes per second, scaled to the unit a reader
     * expects: 1,452,730 → "1.45 MH/s". */
    fun formatHashrate(perSecond: Double): String {
        if (!perSecond.isFinite() || perSecond <= 0.0) return "0 H/s"
        val units = arrayOf("H/s", "kH/s", "MH/s", "GH/s", "TH/s", "PH/s")
        var value = perSecond
        var unit = 0
        while (value >= 1000.0 && unit < units.size - 1) {
            value /= 1000.0
            unit++
        }
        val text = if (unit == 0) {
            String.format(java.util.Locale.US, "%.0f", value)
        } else {
            String.format(java.util.Locale.US, "%.2f", value)
        }
        return "$text ${units[unit]}"
    }

    /** A holder's share of the released supply, as the
     * explorer gives it (a 0..1 fraction): 0.0951 → "9.51%". */
    fun formatShare(share: Double): String {
        if (!share.isFinite() || share <= 0.0) return "0%"
        return String.format(java.util.Locale.US, "%.2f%%", share * 100.0)
    }

    /** A whole count with thousands separators: the holding
     * wallets, the payments, the miners. */
    fun formatCount(value: Long): String =
        String.format(java.util.Locale.US, "%,d", value)

    /**
     * What a search text asks the explorer for: an Orien
     * address (canonical 64-hex) → its page; a bare number →
     * that checkpoint; anything else → a name, which the
     * explorer resolves as it does on its own pages (the
     * caller still validates the reply). Null for blank input.
     */
    fun searchTarget(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        FeeMath.canonicalAddress(text)?.let { return "address/$it" }
        if (text.all { it.isDigit() }) {
            val epoch = text.toLongOrNull() ?: return null
            return "checkpoints/$epoch"
        }
        return "address/" + java.net.URLEncoder.encode(text, "UTF-8")
    }
}
