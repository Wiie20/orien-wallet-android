package id.wiie.orienwallet

import java.math.BigInteger
import java.util.Locale

/**
 * Pure-JVM mirror of the pinned mainnet genesis fee rule and the
 * bridge's MAX math — no android.* imports, so the standalone JVM
 * check in app/qr-check/ can exercise this exact code off-device.
 *
 * The rule (orien-ledger `Fees::on`, Kind::Payment, genesis-mainnet
 * fee = { min: 1000, max: 1_000_000_000, rate: 1000 millionths }):
 * fee = amount * 1000 / 1_000_000 (integer floor), clamped to
 * [1_000 units, 1_000_000_000 units] — 0.1%, at least 0.000001 ORN,
 * at most 1 ORN. The bridge's own test `fee_schedule_edges` pins the
 * Rust side to the same numbers (§17); the JVM check here pins this
 * mirror (fee(0.1 ORN) = 0.0001 ORN, fee(1 ORN) = 0.001 ORN, MAX
 * tightness).
 *
 * Why a mirror at all: the UI quote and the MAX shortcut used to call
 * the bridge through the app's single-thread `io` executor, where a
 * slow validator fetch ahead in the queue made them sit at
 * "Working…" for minutes on Wiie's phone (v0.3.0). The quote is
 * local math by design in the bridge too (nativeQuoteSend does no
 * network); computing it in Kotlin makes Continue instant. This is
 * display/quote math only — nativeSend still validates, checks the
 * balance against the validators and signs exactly as upstream does,
 * and refuses anything this mirror got wrong.
 */
object FeeMath {
    private val MIN_FEE = BigInteger("1000")            // 0.000001 ORN
    private val MAX_FEE = BigInteger("1000000000")      // 1 ORN
    private val U64_MAX = BigInteger("18446744073709551615")

    /** The fee a payment of `amount` units will pay. */
    fun feeUnits(amount: BigInteger): BigInteger {
        val share = amount / BigInteger("1000") // amount * rate(1000) / 1_000_000, floor
        return share.coerceIn(MIN_FEE, MAX_FEE)
    }

    /**
     * The largest payment whose amount + its own fee fits in
     * `spendable` units — the same fixed-point iteration as the
     * bridge's `max_sendable` (jni-bridge core, §17).
     */
    fun maxSendableUnits(spendable: BigInteger): BigInteger {
        if (spendable.signum() <= 0) return BigInteger.ZERO
        val cap = spendable.min(U64_MAX)
        var amount = cap
        repeat(100) {
            val next = cap - feeUnits(amount)
            if (next == amount) {
                // Fixed point reached; the safety pass below is a
                // formality here but harmless.
                return finish(amount, cap)
            }
            amount = next
        }
        return finish(amount, cap)
    }

    /** Belt and braces, as in the bridge: the raw iteration can
     * oscillate by one unit around the fixed point (the fee steps at
     * 1000-unit boundaries), so never hand back an amount that does
     * not fit. */
    private fun finish(amount: BigInteger, cap: BigInteger): BigInteger {
        var a = amount
        while (a.signum() > 0 && a + feeUnits(a) > cap) {
            a -= BigInteger.ONE
        }
        return a
    }

    /** True for a well-formed Orien address: 64 hex characters
     * (surrounding whitespace ignored), as the bridge's
     * `parse_address` requires. */
    fun isAddress(text: String): Boolean {
        val t = text.trim()
        return t.length == 64 && t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    /** The canonical (lowercase, trimmed) address, or null. */
    fun canonicalAddress(text: String): String? =
        if (isAddress(text)) text.trim().lowercase() else null

    /**
     * The USD price of one ORN implied by the last completed swap on
     * the board — the same convention the owner's Orien tracker
     * uses: (SOL paid / ORN paid) × SOL's USD price. The board's
     * history carries the swap's two amounts (lamports and ORN
     * billionths — the same 1e9 scale, so the scale cancels), and
     * the board's offers reply carries SOL/USD. Null when any input
     * is missing or non-positive: the UI then says the price is
     * unavailable instead of inventing one (§19).
     */
    fun usdPerOrn(lamports: String, ornUnits: String, solUsd: Double): Double? {
        val lam = lamports.toDoubleOrNull() ?: return null
        val orn = ornUnits.toDoubleOrNull() ?: return null
        if (lam <= 0.0 || orn <= 0.0 || solUsd <= 0.0) return null
        return lam / orn * solUsd
    }

    /** "$2.75" for ordinary amounts; tiny values keep 4 decimals so
     * a real balance never displays as "$0.00". */
    fun formatUsd(usd: Double): String =
        if (usd >= 0.01) String.format(Locale.US, "$%.2f", usd)
        else String.format(Locale.US, "$%.4f", usd)

    /** Whether a balance reply is usable data: the bridge said ok
     * AND at least one validator actually answered. (A reply with
     * zero answers carries no quorum behind it; treating it as
     * success would paint a made-up balance.) */
    fun balanceUsable(ok: Boolean, answered: Long): Boolean = ok && answered > 0
}
