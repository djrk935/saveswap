package dev.saveswap.core.parse

import java.nio.charset.Charset

/**
 * The 0x40-byte big-endian DEntry that starts a GameCube .gci, plus the save's two comment lines
 * [VERIFIED: Dolphin GCMemcard.h DEntry, GCMemcardDirectory.cpp load checks, GCMemcard.cpp GetSaveComments].
 * Layout: game code[4] @0x00, maker code[2] @0x04, file name[0x20] @0x08, u16 block count @0x38, u32 comments
 * address @0x3C; the data blocks follow, and the two 0x20-byte comments sit at 0x40 + address.
 * [fileName] is the save's internal name, part of Dolphin's identity check with the two codes. [comment1] is usually
 * the game's title and [comment2] the save's description; both are null when the address is 0xFFFFFFFF or the
 * comments don't fit in the data.
 */
data class GciHeader(
    val gameCode: String,
    val makerCode: String,
    val fileName: String,
    val blockCount: Int,
    val comment1: String?,
    val comment2: String?,
) {
    /** The GameKeys key: game code + maker code ("GALE01"). */
    val gameKey: String get() = gameCode + makerCode

    /** The only size Dolphin loads: the 0x40-byte header plus [blockCount] blocks of 0x2000 bytes. */
    val expectedSize: Long get() = HEADER_SIZE + blockCount * BLOCK_SIZE

    companion object {
        /** Dolphin refuses larger saves: 2043 is the most free blocks a memory card has. */
        const val MAX_BLOCKS = 2043

        private const val HEADER_SIZE = 0x40L
        private const val BLOCK_SIZE = 0x2000L
        private val SHIFT_JIS: Charset = Charset.forName("Shift_JIS")
        private val WINDOWS_1252: Charset = Charset.forName("windows-1252")

        /**
         * Null unless both codes are upper-case letters or digits, the block count is 1..[MAX_BLOCKS] and [bytes] is
         * exactly [expectedSize] long. Text is Shift-JIS when the game code's region letter is 'J', else Windows-1252
         * [LIKELY: Dolphin decodes by the card's encoding, which follows the card's region].
         */
        fun parse(bytes: ByteArray): GciHeader? {
            if (bytes.size < HEADER_SIZE) return null
            val gameCode = String(bytes, 0, 4, Charsets.ISO_8859_1)
            val makerCode = String(bytes, 4, 2, Charsets.ISO_8859_1)
            if (!isCode(gameCode) || !isCode(makerCode)) return null
            val blocks = bytes.u16be(0x38)
            if (blocks !in 1..MAX_BLOCKS || bytes.size.toLong() != HEADER_SIZE + blocks * BLOCK_SIZE) return null
            val charset = if (gameCode[3] == 'J') SHIFT_JIS else WINDOWS_1252
            val address = bytes.u32be(0x3C)
            val comments = if (address != 0xFFFFFFFFL && address + 0x40 <= blocks * BLOCK_SIZE) {
                val at = (HEADER_SIZE + address).toInt()
                bytes.cString(at, 0x20, charset) to bytes.cString(at + 0x20, 0x20, charset)
            } else {
                null
            }
            return GciHeader(gameCode, makerCode, bytes.cString(0x08, 0x20, charset), blocks, comments?.first, comments?.second)
        }

        private fun isCode(s: String) = s.all { it in '0'..'9' || it in 'A'..'Z' }
    }
}
