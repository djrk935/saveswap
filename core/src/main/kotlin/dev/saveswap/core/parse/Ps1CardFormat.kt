package dev.saveswap.core.parse

/**
 * PS1 memory card files reduced to the raw 131,072-byte image DuckStation keeps [VERIFIED: design §5.5; DuckStation
 * src/core/memory_card_image.cpp ImportCard].
 */
object Ps1CardFormat {
    /** Size of a raw card: 16 blocks of 8 KiB. */
    const val CARD_SIZE = 131_072

    /** Lower-case extensions of raw cards, which pass through unchanged. */
    val RAW_EXTENSIONS: Set<String> = setOf("mcd", "mcr", "mc", "srm", "psm", "ps", "ddf", "bin", "mci", "sav", "vm1", "vmc")

    /** Every extension [toRaw] reads: [RAW_EXTENSIONS] plus DexDrive .gme and Connectix VGS .mem/.vgs. */
    val EXTENSIONS: Set<String> = RAW_EXTENSIONS + setOf("gme", "mem", "vgs")

    private const val GME_HEADER = 3904
    private const val VGS_HEADER = 64
    private val VGS_MAGIC = "VgsM".toByteArray(Charsets.US_ASCII)

    /**
     * The raw card in [bytes], by [fileName]'s extension in any case: a raw card comes back as the same array; .gme
     * loses its 3,904-byte header (a .gme of exactly [CARD_SIZE] bytes is a raw card, as DuckStation reads it); .mem
     * and .vgs lose a 64-byte header that must start with "VgsM". Null unless the result is exactly [CARD_SIZE] bytes
     * and starts with the "MC" frame DuckStation checks, and for any other extension (.psx and .vmp are not read).
     */
    fun toRaw(fileName: String, bytes: ByteArray): ByteArray? {
        val raw = when (fileName.substringAfterLast('.', "").lowercase()) {
            in RAW_EXTENSIONS -> bytes
            "gme" -> when (bytes.size) {
                CARD_SIZE -> bytes
                GME_HEADER + CARD_SIZE -> bytes.copyOfRange(GME_HEADER, bytes.size)
                else -> return null
            }
            "mem", "vgs" ->
                if (bytes.size == VGS_HEADER + CARD_SIZE && bytes.matchesAt(0, VGS_MAGIC)) bytes.copyOfRange(VGS_HEADER, bytes.size) else return null
            else -> return null
        }
        return raw.takeIf { it.size == CARD_SIZE && it[0] == 'M'.code.toByte() && it[1] == 'C'.code.toByte() }
    }
}
