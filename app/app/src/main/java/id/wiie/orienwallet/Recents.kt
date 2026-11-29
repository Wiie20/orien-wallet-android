package id.wiie.orienwallet

/**
 * The Send screen's "Recently used" recipients (§20): canonical
 * addresses, most recent first, deduplicated, capped at [MAX].
 * Pure Kotlin, no android.* imports, so the standalone JVM check in
 * app/ui-check/ can pin the list logic off-device.
 *
 * The store on disk is a JSON array of address strings
 * (recent-recipients.json in the app's private storage — addresses
 * are public data, the same class as the address book). Parsing is
 * a tolerant scan for 64-hex tokens rather than a JSON parse: it
 * reads back exactly what [serialize] wrote, shrugs off a torn or
 * hand-edited file, and needs no JSON library on the JVM check's
 * classpath.
 */
object Recents {
    const val MAX = 8

    private val ADDRESS = Regex("[0-9a-fA-F]{64}")

    /**
     * The list after a send to [address] was submitted: the address
     * moves to the front, duplicates collapse, the tail is cut at
     * [MAX]. A malformed address changes nothing.
     */
    fun push(current: List<String>, address: String): List<String> {
        val a = FeeMath.canonicalAddress(address) ?: return current
        val out = ArrayList<String>(MAX)
        out.add(a)
        for (entry in current) {
            val c = FeeMath.canonicalAddress(entry) ?: continue
            if (c != a && c !in out) {
                out.add(c)
                if (out.size >= MAX) break
            }
        }
        return out
    }

    /** Read the stored list back; anything unreadable is empty. */
    fun parse(stored: String?): List<String> {
        if (stored.isNullOrEmpty()) return emptyList()
        val out = ArrayList<String>(MAX)
        for (match in ADDRESS.findAll(stored)) {
            val a = match.value.lowercase()
            if (a !in out) {
                out.add(a)
                if (out.size >= MAX) break
            }
        }
        return out
    }

    /** The on-disk form: a JSON array of address strings. */
    fun serialize(list: List<String>): String =
        list.joinToString(prefix = "[", postfix = "]", separator = ",") { "\"$it\"" }
}
