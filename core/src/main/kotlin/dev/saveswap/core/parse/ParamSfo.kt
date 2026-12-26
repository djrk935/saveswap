package dev.saveswap.core.parse

/**
 * A PSF file (PARAM.SFO): the one in a PS3 or PSP save folder, or a Vita game's sce_sys/param.sfo
 * [VERIFIED layout: RPCS3 Loader/PSF.cpp, PPSSPP Core/ELF/ParamSFO.cpp].
 *
 * Little-endian. Magic 00 50 53 46 ("\0PSF"), u32 key-table offset @8, data-table offset @12, entry count @16, then one
 * 16-byte entry per key from 0x14: u16 key offset, u16 format, u32 length, u32 max length, u32 data offset.
 * Formats: 0x0004 (UTF-8 "special"), 0x0204 (UTF-8, NUL-terminated), 0x0404 (u32). Entries in any other format are
 * skipped, as both emulators do; the header version is not checked (PPSSPP only warns about it).
 * Keys used by SaveSwap: PS3 SAVEDATA_DIRECTORY, TITLE, SUB_TITLE; PSP SAVEDATA_DIRECTORY, TITLE, SAVEDATA_TITLE;
 * Vita INSTALL_DIR_SAVEDATA, TITLE_ID, TITLE.
 */
class ParamSfo private constructor(private val values: Map<String, Any>) {
    /** Every key that has a readable value, in file order. */
    val keys: Set<String> get() = values.keys

    /** The text of a UTF-8 entry (0x0004 or 0x0204), cut at its first NUL. Null when missing or not text. */
    fun string(key: String): String? = values[key] as? String

    /** A u32 entry (0x0404). Values above [Int.MAX_VALUE] keep their bits and come out negative. Null when missing or not a number. */
    fun int(key: String): Int? = values[key] as? Int

    companion object {
        /** Real PARAM.SFO files are a few KiB; anything larger is refused. */
        const val MAX_BYTES = 64 * 1024

        private const val HEADER = 0x14
        private const val ENTRY = 16
        private val MAGIC = byteArrayOf(0, 'P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte())

        /**
         * Parses [bytes], or returns null when they are not a well-formed PSF: wrong magic, tables out of order or
         * outside the file, a key that is empty, repeated or not NUL-terminated inside the key table, or a value that
         * runs past the end.
         */
        fun parse(bytes: ByteArray): ParamSfo? {
            if (bytes.size < HEADER || bytes.size > MAX_BYTES || !bytes.matchesAt(0, MAGIC)) return null
            val keyTable = bytes.u32le(8)
            val dataTable = bytes.u32le(12)
            val count = bytes.u32le(16)
            if (HEADER + count * ENTRY > keyTable || keyTable > dataTable || dataTable > bytes.size) return null
            val values = LinkedHashMap<String, Any>()
            for (i in 0 until count.toInt()) {
                val entry = HEADER + i * ENTRY
                val keyStart = keyTable.toInt() + bytes.u16le(entry)
                var keyEnd = keyStart
                while (keyEnd < dataTable && bytes[keyEnd] != 0.toByte()) keyEnd++
                if (keyEnd >= dataTable) return null
                val key = String(bytes, keyStart, keyEnd - keyStart, Charsets.UTF_8)
                if (key.isEmpty() || key in values) return null
                val length = bytes.u32le(entry + 4)
                val start = dataTable + bytes.u32le(entry + 12)
                if (start + length > bytes.size) return null
                when (bytes.u16le(entry + 2)) {
                    0x0004, 0x0204 -> values[key] = bytes.cString(start.toInt(), length.toInt())
                    0x0404 -> if (length == 4L) values[key] = bytes.u32le(start.toInt()).toInt()
                }
            }
            return ParamSfo(values)
        }
    }
}
