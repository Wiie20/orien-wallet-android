package id.wiie.orienwallet

/**
 * The address book (§34, v0.7.0 — restored on the owner's
 * desktop-parity order of 1 Dec 2026, after §32 removed the
 * §20 book and §33 kept it out). Pure Kotlin, no android.*
 * imports, so the standalone JVM check in app/ui-check/ can
 * pin the rules off-device.
 *
 * The rules are the DESKTOP wallet's (orien-src
 * apps/wallet/src/contacts.rs), because parity is the point:
 * a contact is a name (trimmed, non-empty, at most [MAX_NAME]
 * characters) for one Orien address (canonical 64-hex —
 * [FeeMath.canonicalAddress] is the same check the desktop's
 * `is_orien` + canonicalisation applies); no two contacts
 * share an address; no two share a name, case-insensitively;
 * the list is kept sorted by name, case-insensitively; every
 * entry carries the `updated` seconds stamp of its last
 * change, so a later phase can merge books across devices
 * exactly the way the desktop's Book does (newest wins) and
 * can hang Orien Network members off the same store without
 * reshaping it. This phase is the LOCAL book only: no member
 * enrichment, no vault sync — the desktop keeps those in the
 * same file family, and so can a later phase here.
 *
 * The store on disk is address-book.json in the app's private
 * files dir (the §20 book's own file; §32 deleted it with the
 * feature, so an upgrading phone starts this book empty —
 * nothing of the old book survives to resurrect). The form is
 * a JSON array of {"name","address","updated"} objects,
 * written by [serialize] and read back by [parse]'s tolerant
 * scan (the Recents pattern): a torn or hand-edited file
 * degrades to the entries that still scan, never to a crash,
 * and no JSON library is needed on the JVM check's classpath.
 */
object Contacts {
    const val MAX_NAME = 40

    data class Contact(val name: String, val address: String, val updated: Long)

    /** Why a save was refused; the UI maps each to its line. */
    enum class Problem { NAME_EMPTY, NAME_LONG, ADDRESS_INVALID, DUP_ADDRESS, DUP_NAME }

    /** The refusal, with the OTHER contact's name where the
     * desktop's wording names it (the duplicate cases). */
    data class Refusal(val problem: Problem, val otherName: String? = null)

    private val OBJECT = Regex(
        """\{\s*"name"\s*:\s*"((?:[^"\\]|\\.)*)"\s*,\s*"address"\s*:\s*"([0-9a-fA-F]{64})"\s*(?:,\s*"updated"\s*:\s*(\d+))?\s*\}"""
    )

    private fun unescape(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                out.append(raw[i + 1])
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun escape(name: String): String = buildString(name.length) {
        for (c in name) {
            if (c == '"' || c == '\\') append('\\')
            append(c)
        }
    }

    private fun sorted(list: List<Contact>): List<Contact> =
        list.sortedBy { it.name.lowercase() }

    /** Read the stored book back; anything unreadable is empty.
     * Entries come back in the desktop's list order (by name). */
    fun parse(stored: String?): List<Contact> {
        if (stored.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Contact>()
        for (match in OBJECT.findAll(stored)) {
            val address = FeeMath.canonicalAddress(match.groupValues[2]) ?: continue
            if (out.any { it.address == address }) continue
            out.add(
                Contact(
                    name = unescape(match.groupValues[1]),
                    address = address,
                    updated = match.groupValues[3].toLongOrNull() ?: 0L
                )
            )
        }
        return sorted(out)
    }

    /** The on-disk form: a JSON array of contact objects. */
    fun serialize(book: List<Contact>): String =
        sorted(book).joinToString(prefix = "[", postfix = "]", separator = ",") {
            "{\"name\":\"${escape(it.name)}\",\"address\":\"${it.address}\",\"updated\":${it.updated}}"
        }

    /**
     * The desktop's save rules, checked before anything is
     * written. [previous] is the address being edited, when the
     * edit changes it: that entry is set aside first, so keeping
     * your own name/address is never a "duplicate". Returns null
     * when the save may proceed.
     */
    fun validate(
        book: List<Contact>,
        name: String,
        address: String,
        previous: String? = null
    ): Refusal? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return Refusal(Problem.NAME_EMPTY)
        if (trimmed.length > MAX_NAME) return Refusal(Problem.NAME_LONG)
        val canonical = FeeMath.canonicalAddress(address)
            ?: return Refusal(Problem.ADDRESS_INVALID)
        val others = book.filter { it.address != previous }
        others.firstOrNull { it.address == canonical }
            ?.let { return Refusal(Problem.DUP_ADDRESS, it.name) }
        others.firstOrNull { it.name.lowercase() == trimmed.lowercase() }
            ?.let { return Refusal(Problem.DUP_NAME, it.name) }
        return null
    }

    /**
     * Add a contact, or replace the one at [previous] (the
     * desktop's save-with-previous). Assumes [validate] passed.
     * The result is in list order.
     */
    fun upsert(
        book: List<Contact>,
        name: String,
        address: String,
        previous: String? = null,
        nowSeconds: Long
    ): List<Contact> {
        val canonical = FeeMath.canonicalAddress(address) ?: return book
        val out = book.filter { it.address != previous && it.address != canonical }
            .toMutableList()
        out.add(Contact(name.trim(), canonical, nowSeconds))
        return sorted(out)
    }

    /** Remove the contact with [address], if it exists. */
    fun delete(book: List<Contact>, address: String): List<Contact> {
        val canonical = FeeMath.canonicalAddress(address) ?: return book
        return book.filter { it.address != canonical }
    }

    /** The book filtered by a search text: name or address,
     * case-insensitive substring — the Send picker's search. */
    fun search(book: List<Contact>, query: String): List<Contact> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return book
        return book.filter {
            it.name.lowercase().contains(q) || it.address.contains(q)
        }
    }

    /** The saved name for [address], for labelling lists. */
    fun nameFor(book: List<Contact>, address: String): String? {
        val canonical = FeeMath.canonicalAddress(address) ?: return null
        return book.firstOrNull { it.address == canonical }?.name
    }

    /** Whether [address] is in the book. */
    fun contains(book: List<Contact>, address: String): Boolean =
        nameFor(book, address) != null
}
