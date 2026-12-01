package id.wiie.orienwallet

import java.math.BigInteger

/**
 * The built-in Solana account's pure logic (§30, v0.6.0): the
 * public constants, base58, amount parsing/formatting, the send
 * rules, and the JSON-RPC request shapes. No android.* imports,
 * so the JVM check in app/ui-check/ can pin it off-device.
 *
 * The split of labour mirrors the Orien side: Kotlin owns the
 * network (Solana JSON-RPC over HTTPS) and the screens; the Rust
 * bridge owns the key — derived from the wallet's Orien phrase
 * since §39 (v0.9.4), the desktop's model — and transaction
 * signing. This file owns everything that is neither — the
 * arithmetic and the wire shapes both sides must agree on. The
 * request bodies built here are byte-for-byte the ones the
 * read-path verification in §30 ran against mainnet.
 *
 * Amounts: SOL has 9 decimals (lamports), USDC 6 (micro-units).
 * Parsing is strict: a plain decimal with at most the asset's
 * decimals, no sign, no exponent, no thousands separators — the
 * same conservatism as FeeMath's ORN parsing.
 */
object Solana {

    const val USDC_MINT = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    const val SOL_DECIMALS = 9
    const val USDC_DECIMALS = 6

    /** The one-signature network fee, in lamports. */
    val FEE_LAMPORTS: BigInteger = BigInteger.valueOf(5_000)

    /** The rent-exempt minimum of a token account, in lamports —
     * what a send pays (once) when it must create the recipient's
     * USDC account. Mirrors the bridge's ATA_RENT_LAMPORTS. */
    val ATA_RENT_LAMPORTS: BigInteger = BigInteger.valueOf(2_039_280)

    /** Public mainnet endpoints, in try order (the same public
     * services orien-swap's reader uses). */
    val RPC_ENDPOINTS: List<String> = listOf(
        "https://api.mainnet-beta.solana.com",
        "https://solana-rpc.publicnode.com"
    )

    // ---------------------------------------------------------- base58

    private const val B58_ALPHABET =
        "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    /** Base58-decode, or null on any non-alphabet character. */
    fun base58Decode(text: String): ByteArray? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        var value = BigInteger.ZERO
        val base = BigInteger.valueOf(58)
        for (ch in trimmed) {
            val digit = B58_ALPHABET.indexOf(ch)
            if (digit < 0) return null
            value = value.multiply(base).add(BigInteger.valueOf(digit.toLong()))
        }
        var leadingZeros = 0
        while (leadingZeros < trimmed.length && trimmed[leadingZeros] == '1') leadingZeros++
        val body = if (value == BigInteger.ZERO) ByteArray(0) else value.toByteArray()
            .let { if (it.size > 1 && it[0].toInt() == 0) it.copyOfRange(1, it.size) else it }
        return ByteArray(leadingZeros) + body
    }

    /** A Solana address is base58 for exactly 32 bytes. (Whether
     * the point is ON the curve is not checked here: a program
     * address is a legal send target for SOL, and the bridge
     * derives token accounts itself.) */
    fun isValidAddress(text: String): Boolean =
        base58Decode(text)?.size == 32

    // ---------------------------------------------------------- amounts

    private fun parseDecimal(text: String, decimals: Int): BigInteger? {
        val t = text.trim()
        if (t.isEmpty() || t.startsWith("-") || t.startsWith("+")) return null
        val parts = t.split(".")
        if (parts.size > 2) return null
        val whole = parts[0]
        val frac = if (parts.size == 2) parts[1] else ""
        if (whole.isEmpty() && frac.isEmpty()) return null
        if (whole.any { !it.isDigit() } || frac.any { !it.isDigit() }) return null
        if (frac.length > decimals) return null
        val scale = BigInteger.TEN.pow(decimals)
        val wholeUnits = (if (whole.isEmpty()) BigInteger.ZERO else BigInteger(whole)).multiply(scale)
        val fracUnits = if (frac.isEmpty()) BigInteger.ZERO
            else BigInteger(frac.padEnd(decimals, '0'))
        return wholeUnits.add(fracUnits)
    }

    private fun formatDecimal(units: BigInteger, decimals: Int): String {
        val scale = BigInteger.TEN.pow(decimals)
        val whole = units.divide(scale)
        val frac = units.remainder(scale)
        if (frac == BigInteger.ZERO) return whole.toString()
        val fracText = frac.toString().padStart(decimals, '0').trimEnd('0')
        return "$whole.$fracText"
    }

    /** "1.5" → 1_500_000_000 lamports; null when malformed. */
    fun parseSol(text: String): BigInteger? = parseDecimal(text, SOL_DECIMALS)

    /** "2.25" → 2_250_000 micro-USDC; null when malformed. */
    fun parseUsdc(text: String): BigInteger? = parseDecimal(text, USDC_DECIMALS)

    fun formatSol(lamports: BigInteger): String = formatDecimal(lamports, SOL_DECIMALS)

    fun formatUsdc(micro: BigInteger): String = formatDecimal(micro, USDC_DECIMALS)

    // ---------------------------------------------------------- send rules

    /** Why a send may not proceed — MainActivity maps each to its
     * localized line; OK means the bridge may build the transaction. */
    enum class SendCheck {
        OK, BAD_ADDRESS, BAD_AMOUNT,
        INSUFFICIENT_SOL, INSUFFICIENT_USDC, INSUFFICIENT_FEE
    }

    /** A SOL send must cover amount + fee from the SOL balance. */
    fun checkSolSend(balanceLamports: BigInteger, to: String, amountLamports: BigInteger): SendCheck {
        if (!isValidAddress(to)) return SendCheck.BAD_ADDRESS
        if (amountLamports <= BigInteger.ZERO) return SendCheck.BAD_AMOUNT
        if (amountLamports + FEE_LAMPORTS > balanceLamports) return SendCheck.INSUFFICIENT_SOL
        return SendCheck.OK
    }

    /** A USDC send must cover the amount from the USDC balance AND
     * the fee (plus the one-time ATA rent when the recipient has
     * no USDC account yet) from the SOL balance. */
    fun checkUsdcSend(
        usdcMicro: BigInteger,
        solLamports: BigInteger,
        to: String,
        amountMicro: BigInteger,
        createAta: Boolean
    ): SendCheck {
        if (!isValidAddress(to)) return SendCheck.BAD_ADDRESS
        if (amountMicro <= BigInteger.ZERO) return SendCheck.BAD_AMOUNT
        if (amountMicro > usdcMicro) return SendCheck.INSUFFICIENT_USDC
        val solNeeded = FEE_LAMPORTS + if (createAta) ATA_RENT_LAMPORTS else BigInteger.ZERO
        if (solNeeded > solLamports) return SendCheck.INSUFFICIENT_FEE
        return SendCheck.OK
    }

    // ---------------------------------------------------------- JSON-RPC shapes

    private fun rpcBody(id: Int, method: String, paramsJson: String): String =
        """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$paramsJson}"""

    fun balanceRequest(address: String): String =
        rpcBody(1, "getBalance", """["$address"]""")

    fun tokenAccountsRequest(owner: String): String =
        rpcBody(1, "getTokenAccountsByOwner",
            """["$owner",{"mint":"$USDC_MINT"},{"encoding":"jsonParsed"}]""")

    fun blockhashRequest(): String =
        rpcBody(1, "getLatestBlockhash", """[{"commitment":"finalized"}]""")

    fun sendRequest(txBase64: String): String =
        rpcBody(1, "sendTransaction",
            """["$txBase64",{"encoding":"base64","maxRetries":3}]""")

    fun accountInfoRequest(address: String): String =
        rpcBody(1, "getAccountInfo", """["$address",{"encoding":"base64"}]""")
}
