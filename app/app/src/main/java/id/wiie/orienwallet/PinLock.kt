package id.wiie.orienwallet

import java.security.MessageDigest

/**
 * The app PIN's pure logic (§30, v0.6.0; restored in v0.6.3,
 * §33): format, the salted-hash record, verification, the
 * wrong-PIN delay ladder, and the lock decision. No android.*
 * imports, so the JVM check can pin it.
 *
 * v0.6.3 (§33): the PIN is EXACTLY 4 digits (the owner's order —
 * the §30 4–6 range is gone). In practice no legacy record can
 * exist on an upgrading install: v0.6.2 cleared every stored
 * record on its first start (§32), and the owner's phone never
 * had a PIN set at all. A hypothetical 5/6-digit record written
 * by v0.6.0/v0.6.1 and carried past v0.6.2 could no longer
 * verify — [isValidFormat] rejects it before the hash compare —
 * and its recovery is the one the honest line has always
 * stated: clear the app data and restore from the phrases (the
 * PIN encrypts nothing, so nothing is lost but the record).
 *
 * SCOPE — the owner's words: "cuma buat diwal buka & layar
 * terkunci" (only for opening the app and the locked screen).
 * The PIN is a UI GATE ONLY. It never encrypts, seals, or keys
 * anything: the wallet files stay in the standing no-lock form
 * (§17), and this record proves nothing to anyone who can read
 * the phone's storage — it only keeps the app's own screens
 * behind a pad. The set-PIN screen says exactly that, in the
 * user's language (the `pin_honest` string).
 *
 * Storage: the record lives in the plain app prefs under
 * [PREF_KEY], as `v1:<iterations>:<salt hex>:<hash hex>`. The PIN
 * itself is never stored, never logged, never sent anywhere.
 * The hash is iterated SHA-256 (h0 = SHA256(salt‖PIN),
 * h_i = SHA256(h_{i-1}‖salt)) — a deliberate, dependency-free
 * construction: verification is a few milliseconds, so unlocking
 * is instant (the Argon2id unseal lag the owner rejected in §17
 * was seconds; this is not that). It is a screen lock's hash,
 * not a vault's, and is documented as such.
 */
object PinLock {

    const val PREF_KEY = "pinRecord"

    /** Consecutive-failure counter and when the last failure
     * happened (epoch millis) — both in the plain prefs, so a
     * kill-and-reopen cannot reset an earned delay. */
    const val FAILS_KEY = "pinFails"
    const val FAIL_AT_KEY = "pinFailAt"

    const val ITERATIONS = 20_000
    const val SALT_BYTES = 16

    /** A PIN is exactly 4 digits, nothing else (§33). */
    const val PIN_LENGTH = 4

    fun isValidFormat(pin: String): Boolean =
        pin.length == PIN_LENGTH && pin.all { it.isDigit() }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    /** The iterated hash construction, exactly as documented. */
    fun hash(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        var h = sha256(salt + pin.toByteArray(Charsets.UTF_8))
        var i = 1
        while (i < iterations) {
            h = sha256(h + salt)
            i++
        }
        return h
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        var i = 0
        while (i < out.size) {
            val hi = Character.digit(text[2 * i], 16)
            val lo = Character.digit(text[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
            i++
        }
        return out
    }

    /** A fresh record for [pin] under a caller-supplied salt
     * (SecureRandom in the app; fixed in the JVM check). */
    fun newRecord(pin: String, salt: ByteArray): String {
        require(isValidFormat(pin)) { "PIN format" }
        require(salt.size == SALT_BYTES) { "salt size" }
        return "v1:$ITERATIONS:${hex(salt)}:${hex(hash(pin, salt, ITERATIONS))}"
    }

    /** Parse a stored record: (iterations, salt, hash) or null
     * when the record is absent/corrupt — a corrupt record is
     * treated as NO PIN (the gate must never lock the owner out
     * forever over damaged prefs; the honest-line wording on the
     * set screen covers the recovery path). */
    fun parseRecord(record: String?): Triple<Int, ByteArray, ByteArray>? {
        if (record.isNullOrBlank()) return null
        val parts = record.split(":")
        if (parts.size != 4 || parts[0] != "v1") return null
        val iterations = parts[1].toIntOrNull() ?: return null
        if (iterations <= 0 || iterations > 1_000_000) return null
        val salt = unhex(parts[2]) ?: return null
        val hash = unhex(parts[3]) ?: return null
        if (salt.isEmpty() || hash.size != 32) return null
        return Triple(iterations, salt, hash)
    }

    fun hasPin(record: String?): Boolean = parseRecord(record) != null

    /** Instant verify: recompute and compare in constant time. */
    fun verify(pin: String, record: String?): Boolean {
        if (!isValidFormat(pin)) return false
        val (iterations, salt, expected) = parseRecord(record) ?: return false
        val actual = hash(pin, salt, iterations)
        return MessageDigest.isEqual(actual, expected)
    }

    /** The wrong-PIN delay ladder (owner's rule: no wipe, no
     * forever-lockout — a short escalating delay after 5
     * consecutive failures): 5th failure 5 s, then doubling,
     * capped at 60 s. */
    fun delaySeconds(consecutiveFailures: Int): Long {
        if (consecutiveFailures < 5) return 0
        var delay = 5L
        var step = 5
        while (step < consecutiveFailures && delay < 60L) {
            delay = minOf(60L, delay * 2)
            step++
        }
        return delay
    }

    /** When the pad must show: a PIN exists AND the app was
     * backgrounded (or is cold-starting). Pure decision; the
     * Activity only supplies the two facts. */
    fun shouldLock(pinSet: Boolean, backgrounded: Boolean): Boolean =
        pinSet && backgrounded
}
