package id.wiie.orienwallet

/**
 * Pure logic for the Browser's file chooser (§24, v0.5.3) — no
 * android.* imports, so the JVM check can pin the accept-type
 * parsing off-device. The Android side (MainActivity's
 * WebChromeClient) does the intents; everything decidable about
 * the page's request is decided here.
 *
 * A page's <input type=file> reports its accept attribute to the
 * WebView as a list of entries — MIME types ("image/png",
 * "image/ *"), wildcards ("* / *"), or, from some sites, bare
 * extensions (".jpg"). The system document picker takes exactly
 * ONE MIME type, so the list has to collapse: a single concrete
 * type wins as-is; several types under one family collapse to
 * the family wildcard; anything mixed or unreadable collapses
 * to "* / *" (the page filters again on its side — the picker
 * being permissive never uploads the wrong file by itself,
 * because the user still picks it).
 */
object ChooserFiles {

    /** Mirrors of WebChromeClient.FileChooserParams modes. */
    const val MODE_OPEN = 0
    const val MODE_OPEN_MULTIPLE = 1

    fun wantsMultiple(mode: Int): Boolean = mode == MODE_OPEN_MULTIPLE

    private val EXT_MIME = mapOf(
        ".jpg" to "image/jpeg", ".jpeg" to "image/jpeg",
        ".png" to "image/png", ".webp" to "image/webp",
        ".gif" to "image/gif", ".bmp" to "image/bmp",
        ".svg" to "image/svg+xml",
        ".mp4" to "video/mp4", ".webm" to "video/webm",
        ".mp3" to "audio/mpeg", ".wav" to "audio/wav",
        ".pdf" to "application/pdf",
        ".txt" to "text/plain", ".json" to "application/json"
    )

    /** One entry → a MIME type, or null when it says nothing
     * usable (blank, a bare "*", an unknown extension). */
    private fun entryMime(entry: String): String? {
        val e = entry.trim().lowercase()
        if (e.isEmpty() || e == "*") return null
        if (e.startsWith(".")) return EXT_MIME[e]
        if (e.contains('/')) return e
        return null
    }

    /** The one MIME type the system picker should open with. */
    fun pickerMime(acceptTypes: Array<String>?): String {
        if (acceptTypes == null) return "*/*"
        val raw = acceptTypes.map { it.trim().lowercase() }
        if (raw.any { it == "*/*" }) return "*/*"
        val mimes = raw.mapNotNull { entryMime(it) }.distinct()
        if (mimes.isEmpty()) return "*/*"
        if (mimes.size == 1) return mimes[0]
        val tops = mimes.map { it.substringBefore('/') }.distinct()
        return if (tops.size == 1) "${tops[0]}/*" else "*/*"
    }

    /** True when the page's accept list is image-only — the
     * profile/banner case, where offering the camera as well as
     * the gallery makes sense. A "* / *" or empty list is NOT
     * image-only (the page takes anything). */
    fun imagesOnly(acceptTypes: Array<String>?): Boolean {
        if (acceptTypes == null) return false
        val mimes = acceptTypes.mapNotNull { entryMime(it) }
        return mimes.isNotEmpty() && mimes.all { it.startsWith("image/") }
    }
}
