package dev.saveswap.core.parse

/** Reader for the ExtraData0 file next to a Ryujinx save's 0/ and 1/ folders [VERIFIED: LibHac SaveDataExtraData]. */
object RyujinxExtraData {
    /**
     * The title the save belongs to: the first u64 of the file (SaveDataAttribute.ProgramId), little-endian, as 16
     * upper-case hex digits (GameKeys form). Null when [bytes] is shorter than 8 bytes or the ID is zero.
     */
    fun programId(bytes: ByteArray): String? {
        if (bytes.size < 8) return null
        val id = bytes.copyOf(8)
        return if (id.all { it == 0.toByte() }) null else id.reversedArray().hex(upperCase = true)
    }
}
