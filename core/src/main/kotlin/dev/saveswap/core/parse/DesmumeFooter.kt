package dev.saveswap.core.parse

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The footer DeSmuME puts after the raw save in a .dsv, which DraStic writes too: an 82-byte text marker, six u32
 * little-endian fields (size, padSize, type, addr_size, mem_size, version = 0), then the 16-byte cookie
 * "|-DESMUME SAVE-|", 122 bytes in all [VERIFIED: desmume/src/mc.cpp ensure(), readFooter(), GetDSVFileInfo();
 * DraStic's field values LIKELY, from decompiled code].
 */
object DesmumeFooter {
    /** Length of the footer: 82 + 6 * 4 + 16. */
    const val SIZE = 122

    private val TEXT = "|<--Snip above here to create a raw sav by excluding this DeSmuME savedata footer:"
        .toByteArray(Charsets.US_ASCII)
    private val COOKIE = "|-DESMUME SAVE-|".toByteArray(Charsets.US_ASCII)

    /**
     * The footer's fields; version is always 0. [size] is how much data DeSmuME saw written, [padSize] the length of
     * the raw save in front of the footer, [type] the save type (DraStic writes 0), [addrSize] the chip's address
     * bytes and [memSize] the chip size.
     */
    data class Footer(val size: Int, val padSize: Int, val type: Int, val addrSize: Int, val memSize: Int)

    /**
     * The footer that ends [bytes], or null unless the text marker and cookie are in place, version is 0 and padSize
     * equals everything in front of the footer (DeSmuME's own check, plus the marker). A field above
     * [Int.MAX_VALUE] counts as malformed.
     */
    fun parse(bytes: ByteArray): Footer? {
        if (bytes.size < SIZE) return null
        val at = bytes.size - SIZE
        if (!bytes.matchesAt(at, TEXT) || !bytes.matchesAt(bytes.size - COOKIE.size, COOKIE)) return null
        val f = LongArray(6) { bytes.u32le(at + TEXT.size + it * 4) }
        if (f[5] != 0L || f[1] != at.toLong() || f.any { it > Int.MAX_VALUE }) return null
        return Footer(f[0].toInt(), f[1].toInt(), f[2].toInt(), f[3].toInt(), f[4].toInt())
    }

    /** Length of the raw save: everything before the text marker. Null when [bytes] has no valid footer ([parse]). */
    fun rawLength(bytes: ByteArray): Int? = parse(bytes)?.padSize

    /**
     * The 122-byte footer for [raw] (the footer only; the .dsv is raw followed by it), with DraStic's values:
     * size = padSize = mem_size = raw.size, the given [type] (DraStic writes 0), addr_size from [addrSizeFor] and
     * version 0.
     */
    fun build(raw: ByteArray, type: Int): ByteArray =
        ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .put(TEXT)
            .putInt(raw.size).putInt(raw.size).putInt(type).putInt(addrSizeFor(raw.size)).putInt(raw.size).putInt(0)
            .put(COOKIE)
            .array()

    /** Address bytes of the save chip: 1 up to 512 bytes, 2 up to 64 KiB (EEPROM, FRAM), 3 above (flash) [VERIFIED: mc.cpp save_types]. */
    fun addrSizeFor(size: Int): Int = when {
        size <= 512 -> 1
        size <= 64 * 1024 -> 2
        else -> 3
    }
}
