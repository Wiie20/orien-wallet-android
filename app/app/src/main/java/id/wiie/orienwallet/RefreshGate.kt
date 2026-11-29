package id.wiie.orienwallet

/**
 * Pure decision logic for Home's balance freshness (§24, v0.5.3)
 * — no android.* imports, so the JVM check can pin the rules
 * off-device. Written for the owner's v0.5.2 report: he sent
 * ALL of Wallet 1's funds out, yet Home kept painting the
 * pre-send balance (1.295617259 ORN, "Updated 18:33") two hours
 * later, with the status line still claiming "Up to date".
 *
 * The v0.5.2 machinery had three weaknesses this module's rules
 * remove:
 *
 *  1. ONE global in-flight flag for every wallet. A fetch that
 *     never settled (its callback lost, or dropped by the §23
 *     reply-address guard without a follow-up) wedged the flag,
 *     and every later refresh — switch, re-entry, the 20 s loop,
 *     pull — deduped into a no-op forever. In-flight state is
 *     now PER ADDRESS (a map of address to start time), and an
 *     entry older than STALE_IN_FLIGHT_MS no longer blocks: the
 *     bounded fetch (10 s) plus its whole quiet-retry ladder
 *     (~6 s) settles far inside that, so an entry that old is
 *     provably orphaned.
 *  2. NO invalidation after a send. A completed send now drops
 *     the sender's cached balance/pending (SEND_INVALIDATED_KEYS)
 *     the moment its outcome routes, so Home can never paint
 *     the pre-send balance as current again.
 *  3. A status line that claimed "Up to date" whenever a cache
 *     existed, regardless of age. The status is now DERIVED
 *     from the data: up-to-date only for a fetch that completed
 *     within FRESH_WINDOW_MS, with nothing in flight and no
 *     failure outstanding.
 */
object RefreshGate {

    /** How old a painted balance may be while the status still
     * calls it "Up to date" (~2 minutes, the owner's bound). */
    const val FRESH_WINDOW_MS = 120_000L

    /** An in-flight entry older than this is orphaned (its
     * settle callback never ran) and stops blocking refreshes
     * for its address. The real chain — a 10 s bounded fetch
     * plus 2 s + 4 s of quiet retries — always settles in
     * roughly half of this. */
    const val STALE_IN_FLIGHT_MS = 45_000L

    /** The per-wallet cache entries (wkey names) a completed
     * send invalidates for its sender: the painted balance, its
     * timestamp, and the pending state the send just changed. */
    val SEND_INVALIDATED_KEYS = listOf("balance", "balanceAt", "pending")

    enum class Status { UP_TO_DATE, UPDATING, UNREACHABLE }

    /** A fetch for [address] may start when no fetch for THAT
     * address is in flight, or the in-flight one is orphaned.
     * A fetch for another address never blocks this one — the
     * switch-during-in-flight rule. */
    fun mayStart(startedAt: Map<String, Long>, address: String, now: Long): Boolean {
        val t = startedAt[address] ?: return true
        return now - t > STALE_IN_FLIGHT_MS
    }

    /** A balance reply counts only when it answers the fetch
     * that asked, for the wallet that is active NOW (§23's
     * guard, factored): right after a switch the bridge can
     * still read the previous wallet, and that reply — like a
     * late reply for a wallet the user has left — is dropped.
     * Dropping never touches the new wallet's in-flight entry. */
    fun replyApplies(fetchFor: String?, replyAddress: String?, activeAddress: String?): Boolean =
        fetchFor != null && fetchFor == activeAddress && replyAddress == fetchFor

    /** The honest status for a painted balance of age
     * [ageMillis] (null = never fetched): a fetch in flight or
     * a stale-but-unfailed cache reads as updating; a settled
     * failure reads as unreachable; "Up to date" is reserved
     * for fresh data, nothing running, nothing failed. */
    fun statusFor(ageMillis: Long?, inFlight: Boolean, failed: Boolean): Status = when {
        inFlight -> Status.UPDATING
        failed -> Status.UNREACHABLE
        ageMillis != null && ageMillis <= FRESH_WINDOW_MS -> Status.UP_TO_DATE
        else -> Status.UPDATING
    }

    /** A completed send invalidates the cache of ITS sender
     * only — every other wallet's cache is untouched. */
    fun sendInvalidates(cacheAddress: String?, senderAddress: String?): Boolean =
        cacheAddress != null && senderAddress != null && cacheAddress == senderAddress
}
