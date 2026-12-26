package dev.saveswap.core.parse

/**
 * Reader for the banner.bin in a Wii save's data folder: magic "WIBN", u32 flags, u16 animation speed, 22 unused
 * bytes, a UTF-16BE name of 32 characters at 0x20, a description of 32 at 0x60, then images from 0xA0
 * [LIKELY: design §5.8; layout as in Dolphin DiscIO/WiiSaveBanner.h].
 */
object WiiBanner {
    private val MAGIC = "WIBN".toByteArray(Charsets.US_ASCII)

    /** The game title: the name field cut at its first NUL and trimmed. Null when the magic is wrong, the 0xA0-byte header is incomplete or the name is blank. */
    fun title(bytes: ByteArray): String? {
        if (bytes.size < 0xA0 || !bytes.matchesAt(0, MAGIC)) return null
        var end = 0x20
        while (end < 0x60 && (bytes[end].toInt() or bytes[end + 1].toInt()) != 0) end += 2
        return String(bytes, 0x20, end - 0x20, Charsets.UTF_16BE).trim().ifEmpty { null }
    }
}
