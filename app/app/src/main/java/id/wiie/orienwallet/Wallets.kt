package id.wiie.orienwallet

import java.math.BigInteger

/**
 * The multi-wallet registry's pure logic (§21): the list of
 * wallets this phone holds, which one is active, and the rules
 * for adding, renaming, removing and re-choosing the active
 * wallet. No android.* imports, so the standalone JVM check in
 * app/ui-check/ can pin it off-device; the registry's JSON form
 * and its files live in MainActivity (org.json, like the address
 * book).
 *
 * Why a registry at all: up to v0.4.2 the app held exactly one
 * wallet — the bridge's wallet file sat directly in filesDir.
 * Since v0.5.0 every wallet lives in its OWN directory
 * (filesDir/wallets/<id>/), because everything the bridge keeps
 * per wallet is already scoped to the directory it is handed:
 * the wallet file itself, the followed-chain head (client-head),
 * the swap store (sol-swaps.json) and the board session
 * (board.json). Handing the bridge the active wallet's directory
 * is the whole of the switch — the bridge's one loaded wallet is
 * replaced by loading from the new directory.
 *
 * One safety rule shapes the flows around this list: two wallet
 * FILES for the same account must never both be used to sign —
 * each file tracks its own next payment number, and a stale copy
 * could re-use a one-time key (§4). So an address may appear in
 * the registry at most once; restoring a phrase whose address is
 * already registered activates the existing wallet instead of
 * keeping the duplicate file (MainActivity enforces this).
 *
 * §26 (v0.5.5) adds the Wallets screen's row model at the
 * bottom: how an address truncates for a slim row, which row
 * is active, and how the total over all wallets is summed
 * (known balances only — an unknown balance is reported, not
 * silently counted as zero).
 *
 * §31 (v0.6.1) extends the row model with the wallet's linked
 * Solana account (§30): whether one is linked, its address,
 * and its last-known SOL/USDC balances — the same honesty
 * rules as the ORN side. A wallet whose Solana state this
 * phone has never learned carries NO info object at all
 * (unknown — the row paints no Solana block until the
 * screen's background sweep learns it), which is a different
 * fact from a wallet KNOWN to have no Solana account.
 */
data class WalletEntry(val id: String, val label: String, val address: String)

/**
 * One row of the Wallets screen (§26, v0.5.5): the registry
 * entry, whether it is the active wallet, its last-known
 * effective balance in billionths (null = this phone has never
 * loaded a balance for it, so the row honestly says so instead
 * of inventing a figure), and its truncated address. Pure
 * data — MainActivity builds the list from the per-address
 * balance caches and paints it; the JVM check pins the rules.
 */
data class WalletRow(
    val entry: WalletEntry,
    val active: Boolean,
    val balanceUnits: BigInteger?,
    val shortAddress: String,
    val solana: WalletSolanaInfo? = null,
    val shortSolanaAddress: String? = null
)

/**
 * One wallet's Solana account as its Wallets-screen row
 * shows it (§31, v0.6.1): whether the account is known, its
 * address, and its last-known balances (lamports /
 * micro-USDC; null = never loaded, so the row shows the
 * address without inventing a figure). The object itself is
 * ABSENT from a row (WalletRow.solana == null) when this
 * phone has never learned the wallet's Solana state —
 * unknown, not "no account". MainActivity builds these from
 * the per-wallet Solana caches; the bridge status sweep keeps
 * the state and address current. Since §39 (v0.9.4) the
 * account is the wallet's DERIVED one (from its Orien
 * phrase), so a resolved state is the account, always; the
 * not-linked shape survives only as the cache's record for a
 * directory whose wallet file the bridge could not find.
 */
data class WalletSolanaInfo(
    val linked: Boolean,
    val address: String?,
    val lamports: BigInteger?,
    val usdcMicro: BigInteger?
)

object Wallets {

    /** Ids look like "w1", "w2", … The next id is one past the
     * largest number in use, so a removed wallet's id is never
     * recycled while its directory might still be disappearing. */
    fun nextId(ids: Collection<String>): String {
        var max = 0
        for (id in ids) {
            val n = id.removePrefix("w").toIntOrNull() ?: continue
            if (n > max) max = n
        }
        return "w${max + 1}"
    }

    /** The label a wallet gets until the user renames it. */
    fun defaultLabel(id: String): String = "Wallet ${id.removePrefix("w")}"

    /** Append a wallet; an id already present is left alone. */
    fun add(entries: List<WalletEntry>, entry: WalletEntry): List<WalletEntry> =
        if (entries.any { it.id == entry.id }) entries else entries + entry

    /** The entry for an address, if that account is already here. */
    fun byAddress(entries: List<WalletEntry>, address: String): WalletEntry? =
        entries.firstOrNull { it.address.equals(address, ignoreCase = true) }

    /** Rename; a blank label changes nothing (the field was left
     * empty, not cleared on purpose). */
    fun rename(entries: List<WalletEntry>, id: String, label: String): List<WalletEntry> {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return entries
        return entries.map { if (it.id == id) it.copy(label = trimmed) else it }
    }

    /** Remove a wallet from the list. */
    fun remove(entries: List<WalletEntry>, id: String): List<WalletEntry> =
        entries.filter { it.id != id }

    /**
     * Which wallet is active after [removedId] was removed from
     * the ORIGINAL [entries] list: unchanged when a different
     * wallet went away; the first remaining wallet when the
     * active one did; null when none remain (back to onboarding).
     */
    fun activeAfterRemoval(
        entries: List<WalletEntry>,
        removedId: String,
        activeId: String?
    ): String? {
        if (removedId != activeId) return activeId
        return entries.firstOrNull { it.id != removedId }?.id
    }

    // ---------------------------------------------------------------
    // The Wallets screen's row model (§26, v0.5.5)

    /** An address as a wallet row shows it: the first six and
     * the last six characters with an ellipsis between — the
     * shape Bitget's switch-wallet list uses. Anything too
     * short to truncate without hiding almost everything is
     * shown whole. The full address stays one tap away (the
     * row's copy button and overflow both carry it). */
    fun truncatedAddress(address: String): String =
        if (address.length > 13) "${address.take(6)}…${address.takeLast(6)}" else address

    /** The screen's rows, in registry order: each entry marked
     * active when it is [activeId] (an unknown id marks
     * nothing), carrying the balance known for ITS address
     * from [balances] (a missing key is an unknown balance,
     * never a zero) and the Solana info known for its address
     * from [solana] (a missing key is an unknown Solana state,
     * never "no account"; §31). */
    fun rows(
        entries: List<WalletEntry>,
        activeId: String?,
        balances: Map<String, BigInteger?>,
        solana: Map<String, WalletSolanaInfo?> = emptyMap()
    ): List<WalletRow> = entries.map { entry ->
        val sol = solana[entry.address]
        WalletRow(
            entry = entry,
            active = entry.id == activeId,
            balanceUnits = balances[entry.address],
            shortAddress = truncatedAddress(entry.address),
            solana = sol,
            shortSolanaAddress = sol?.address?.let { truncatedAddress(it) }
        )
    }

    /** The total over the rows: the sum of the KNOWN balances.
     * Unknown balances are excluded — never silently zeroed
     * into a total that would claim more certainty than the
     * phone has; [unknownBalances] says how many were left
     * out, so the screen can mark the total as a floor. */
    fun totalUnits(rows: List<WalletRow>): BigInteger =
        rows.fold(BigInteger.ZERO) { acc, row -> acc + (row.balanceUnits ?: BigInteger.ZERO) }

    /** How many rows have no known balance yet. */
    fun unknownBalances(rows: List<WalletRow>): Int = rows.count { it.balanceUnits == null }
}
