package id.wiie.orienwallet

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * QR generation — pure JVM, no android.* imports, so the
 * standalone JVM check in app/ui-check/ can pin it off-device.
 *
 * This is the v0.3.1 design, restored in §23 (v0.5.2) when the
 * owner ordered the QR back ("Tambahin juga fitur qr"). The
 * v0.3.0 blank-QR bug was never the encoder — it was delivery:
 * the encode ran on the app's single shared executor behind
 * stuck validator fetches, converted the matrix with hundreds
 * of thousands of individual setPixel calls, swallowed every
 * failure to null, and painted whatever view happened to still
 * be attached. The rules that fixed it, kept here:
 *
 *  - the encode is a pure function of the text — a bulk
 *    [IntArray] of ARGB pixels, no per-pixel view calls;
 *  - failure returns null and the SCREEN shows a visible
 *    "QR code unavailable" line — a silent blank box is the
 *    one outcome this type makes impossible to ship quietly;
 *  - the JVM check asserts the matrix is non-blank (dark and
 *    light module counts, quiet-zone corners, finder-region
 *    darkness) and that the pixels decode back to the exact
 *    input with ZXing's own reader.
 *
 * ZXing core is the jar the app already carries for scanning
 * (ScanActivity); generation adds no new dependency.
 */
object QrPixels {

    private val BLACK = 0xFF000000.toInt()
    private val WHITE = 0xFFFFFFFF.toInt()

    /**
     * The QR module matrix for [text] at its natural size —
     * true is a dark module — with the standard quiet zone
     * included (ZXing's writer pads it). Null on empty input or
     * any encode failure.
     */
    fun matrix(text: String): Array<BooleanArray>? {
        if (text.isEmpty()) return null
        return try {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)
            Array(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) } }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * ARGB pixels for a [size]×[size] bitmap: the matrix scaled
     * by whole modules (never fractional — a blurred module edge
     * is an unscannable code) and centred on white. Null when
     * the encode fails or the size is unusable.
     */
    fun argb(text: String, size: Int): IntArray? {
        if (size <= 0) return null
        val m = matrix(text) ?: return null
        val mh = m.size
        val mw = m[0].size
        if (mw == 0 || mh == 0) return null
        val scale = maxOf(1, minOf(size / mw, size / mh))
        val drawnW = mw * scale
        val drawnH = mh * scale
        val offX = (size - drawnW) / 2
        val offY = (size - drawnH) / 2
        val out = IntArray(size * size) { WHITE }
        for (y in 0 until mh) {
            for (x in 0 until mw) {
                if (!m[y][x]) continue
                val px = offX + x * scale
                val py = offY + y * scale
                for (dy in 0 until scale) {
                    val rowStart = (py + dy) * size + px
                    for (dx in 0 until scale) {
                        out[rowStart + dx] = BLACK
                    }
                }
            }
        }
        return out
    }
}
