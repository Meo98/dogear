package app.liber.server.bild

/**
 * Ob [b] nach seiner Signatur (Magic Bytes) ein JPEG, PNG, GIF oder WebP ist (E5). SVG und
 * Unbekanntes fallen weg; gemeinsam für alle Leser (EPUB, Comic, Audio, Ordnerbild).
 */
fun istRasterbild(b: ByteArray): Boolean {
    fun ab(o: Int, vararg w: Int) = b.size >= o + w.size && w.indices.all { (b[o + it].toInt() and 0xFF) == w[it] }
    return ab(0, 0xFF, 0xD8, 0xFF) ||
        ab(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ||
        ab(0, 0x47, 0x49, 0x46, 0x38) ||
        (ab(0, 0x52, 0x49, 0x46, 0x46) && ab(8, 0x57, 0x45, 0x42, 0x50))
}
