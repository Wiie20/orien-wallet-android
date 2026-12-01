package id.wiie.orienwallet

import java.math.BigInteger

/**
 * The pure logic of the Orien Network phase (§35): the saved
 * member store the address book keeps (the desktop wallet's
 * `members.json`), the tombstones that stop a removed member
 * coming back through a saved address (`contacts-deleted.json`),
 * the referral rules, and the small profile helpers the screens
 * share.
 *
 * Everything here is pure and runs on the JVM harness; MainActivity
 * does the file IO and the bridge calls. The member rules are the
 * desktop wallet's (contacts.rs): a member is an account id plus
 * its latest known name plus when that was learned, newest wins,
 * the store is kept sorted by id, and removing a member writes a
 * tombstone that adding them again clears. Like Contacts.kt, the
 * JSON is read with a small tolerant scan rather than a JSON
 * library: the files are this app's own and the scan keeps the
 * logic testable off-device.
 */
object Network {

    /** One saved Orien Network member. `updated` is unix seconds
     * of when this name was learned (0 for a desktop-written file
     * that predates the stamp). */
    data class Member(val id: Long, val name: String, val updated: Long)

    private val MEMBER_OBJ =
        Regex("""\{\s*"id"\s*:\s*(\d+)\s*,\s*"name"\s*:\s*"((?:[^"\\]|\\.)*)"\s*(?:,\s*"updated"\s*:\s*(\d+))?\s*\}""")

    /** Escape one string for JSON output. Mirrors Contacts'. */
    private fun escape(text: String): String = buildString {
        for (c in text) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }

    /** Unescape what [escape] (or a plain writer) produced. */
    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> { append('\n'); i += 2 }
                    'r' -> { append('\r'); i += 2 }
                    't' -> { append('\t'); i += 2 }
                    '"' -> { append('"'); i += 2 }
                    '\\' -> { append('\\'); i += 2 }
                    '/' -> { append('/'); i += 2 }
                    'u' -> {
                        val hex = text.substring(i + 2, minOf(i + 6, text.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) { append(code.toChar()); i += 6 }
                        else { append(c); i++ }
                    }
                    else -> { append(text[i + 1]); i += 2 }
                }
            } else { append(c); i++ }
        }
    }

    /** Parse the members file. Damaged entries are skipped, not
     * fatal; on a repeated id the newest stamp wins (a tie keeps
     * the later entry, like the desktop's replace-on-save). */
    fun parseMembers(stored: String?): List<Member> {
        if (stored.isNullOrBlank()) return emptyList()
        val byId = LinkedHashMap<Long, Member>()
        for (m in MEMBER_OBJ.findAll(stored)) {
            val id = m.groupValues[1].toLongOrNull() ?: continue
            if (id <= 0) continue
            val member = Member(
                id,
                unescape(m.groupValues[2]),
                m.groupValues[3].toLongOrNull() ?: 0L
            )
            val old = byId[id]
            if (old == null || member.updated >= old.updated) byId[id] = member
        }
        return byId.values.sortedBy { it.id }
    }

    /** The members file text: a JSON array sorted by id. */
    fun serializeMembers(members: List<Member>): String =
        members.sortedBy { it.id }.joinToString(prefix = "[", postfix = "]", separator = ",") {
            """{"id":${it.id},"name":"${escape(it.name)}","updated":${it.updated}}"""
        }

    /**
     * Save a member under the desktop's rules: a bad id (0 or
     * negative) is refused (null), the name is trimmed and capped
     * at 40 characters, and the same id replaces the stored entry
     * only when the new stamp is at least as new (newest wins).
     * The result stays sorted by id.
     */
    fun saveMember(members: List<Member>, id: Long, name: String, nowSeconds: Long): List<Member>? {
        if (id <= 0) return null
        val cleaned = name.trim().take(40)
        val out = members.toMutableList()
        val at = out.indexOfFirst { it.id == id }
        if (at >= 0) {
            if (nowSeconds < out[at].updated) return out.sortedBy { it.id }
            out[at] = Member(id, cleaned, nowSeconds)
        } else {
            out.add(Member(id, cleaned, nowSeconds))
        }
        return out.sortedBy { it.id }
    }

    /** Remove a member from the store (the tombstone is separate). */
    fun deleteMember(members: List<Member>, id: Long): List<Member> =
        members.filter { it.id != id }

    /** The tombstone key a member is recorded under. */
    fun memberKey(id: Long): String = "member:$id"

    private val TOMBSTONE_OBJ =
        Regex(""""((?:[^"\\]|\\.)*)"\s*:\s*(\d+)""")

    /** Parse the deleted-contacts file: key -> unix seconds. */
    fun parseTombstones(stored: String?): Map<String, Long> {
        if (stored.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for (m in TOMBSTONE_OBJ.findAll(stored)) {
            out[unescape(m.groupValues[1])] = m.groupValues[2].toLongOrNull() ?: 0L
        }
        return out
    }

    /** The deleted-contacts file text: a JSON object, keys sorted
     * so the file is stable between saves. */
    fun serializeTombstones(tombstones: Map<String, Long>): String =
        tombstones.entries.sortedBy { it.key }
            .joinToString(prefix = "{", postfix = "}", separator = ",") {
                """"${escape(it.key)}":${it.value}"""
            }

    /** Record that a member was removed by hand. */
    fun withTombstone(tombstones: Map<String, Long>, id: Long, nowSeconds: Long): Map<String, Long> =
        tombstones + (memberKey(id) to nowSeconds)

    /** Saving a member again clears their tombstone (desktop). */
    fun withoutTombstone(tombstones: Map<String, Long>, id: Long): Map<String, Long> =
        tombstones - memberKey(id)

    // -----------------------------------------------------------
    // Referrals. The numbers are the desktop wallet's, verbatim:
    // 7 ORN each side, at most 5 friends, the code applies within
    // 12 hours of the account being created, and the invited
    // friend earns mining rewards in 10 separate hours.
    // -----------------------------------------------------------

    private val CODE = Regex("^[A-F0-9]{12}$")

    /** A referral code as the user typed it, cleaned (trimmed,
     * upper-cased), or null when it can't be one: 12 characters,
     * A–F and 0–9. */
    fun referralCode(raw: String): String? {
        val cleaned = raw.trim().uppercase()
        return if (CODE.matches(cleaned)) cleaned else null
    }

    /** Friends in progress on the invite tab: invited minus
     * qualified, only while the program is open (desktop). */
    fun inProgress(invited: Long, completed: Long, open: Boolean): Long =
        if (open) maxOf(0L, invited - completed) else 0L

    /** Where the program stands for the invite tab, as a token the
     * UI maps to words: "not_opened" | "reserved" | "limit" |
     * "link_for_code" | "" (nothing to say). */
    fun inviteStatus(
        active: Boolean, open: Boolean, canInvite: Boolean,
        completed: Long, inviteLimit: Long
    ): String = when {
        !active -> "not_opened"
        !open -> "reserved"
        completed >= inviteLimit -> "limit"
        !canInvite -> "link_for_code"
        else -> ""
    }

    /** Where the user's own entered-code claim stands, as a token:
     * "none" | "link_wallet" | "mine" | "reserve_pending" |
     * "qualified" | "paid" | "closed". */
    fun claimState(status: String?, verified: Boolean, hours: Long, required: Long): String =
        when (status) {
            "paid" -> "paid"
            "qualified" -> "qualified"
            "closed" -> "closed"
            "pending" -> when {
                !verified -> "link_wallet"
                hours >= required -> "reserve_pending"
                else -> "mine"
            }
            else -> "none"
        }

    // -----------------------------------------------------------
    // Profile helpers.
    // -----------------------------------------------------------

    /** The username rule the profile editor shows: 3 to 20
     * letters, numbers or _. */
    fun validUsername(name: String): Boolean =
        Regex("^[A-Za-z0-9_]{3,20}$").matches(name.trim())

    /** The who-can-message-you choice, normalised: anything the
     * server sends that isn't a known choice reads as everyone. */
    fun messagesFrom(value: String?): String = when (value) {
        "talked", "nobody" -> value
        else -> "everyone"
    }

    /**
     * Is this contact name a blocked person's? Mirrors the desktop
     * (profile-blocked names hide people in Contacts and Send):
     * equal, or the name with a " – note" / " - note" suffix the
     * user added. Case-insensitive.
     */
    fun isBlockedName(name: String, blockedNames: List<String>): Boolean {
        val n = name.trim().lowercase()
        if (n.isEmpty()) return false
        return blockedNames.any { raw ->
            val b = raw.trim().lowercase()
            b.isNotEmpty() && (n == b || n.startsWith("$b – ") || n.startsWith("$b - "))
        }
    }

    /** A member card's subtitle as a token: "gone" (the profile
     * isn't available) | "unknown" (not fetched yet) | "none" |
     * "one" | "many" (with the count). */
    fun memberSubtitle(walletCount: Int?, gone: Boolean): String = when {
        gone -> "gone"
        walletCount == null -> "unknown"
        walletCount == 0 -> "none"
        walletCount == 1 -> "one"
        else -> "many"
    }

    /** An ORN decimal (the proof amount's shape) as billionths, or
     * null when it isn't a plain decimal with at most 9 places. */
    fun parseOrnUnits(text: String): BigInteger? {
        val t = text.trim()
        if (t.isEmpty() || t.startsWith("-") || t.startsWith("+")) return null
        val parts = t.split(".")
        if (parts.size > 2) return null
        val whole = parts[0]
        val frac = if (parts.size == 2) parts[1] else ""
        if (whole.isEmpty() && frac.isEmpty()) return null
        if (whole.any { !it.isDigit() } || frac.any { !it.isDigit() }) return null
        if (frac.length > 9) return null
        val wholeUnits = (if (whole.isEmpty()) BigInteger.ZERO else BigInteger(whole))
            .multiply(BigInteger("1000000000"))
        val fracUnits = if (frac.isEmpty()) BigInteger.ZERO
            else BigInteger(frac.padEnd(9, '0'))
        return wholeUnits.add(fracUnits)
    }

    /** The link's money rule, as the bridge enforces it too: the
     * payment is positive and payment + fee stay under 0.001 ORN
     * (1,000,000 billionths). */
    fun linkTotalOk(amountUnits: BigInteger, feeUnits: BigInteger): Boolean =
        amountUnits.signum() > 0 &&
            amountUnits.add(feeUnits) < BigInteger("1000000")
}
