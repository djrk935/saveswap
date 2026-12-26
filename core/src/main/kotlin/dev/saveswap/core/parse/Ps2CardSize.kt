package dev.saveswap.core.parse

/** A PS2 memory card's capacity in MB (8, 16, 32 or 64) and whether its file carries ECC. */
data class Ps2CardType(val sizeMb: Int, val hasEcc: Boolean)

/**
 * PS2 card files by size: an 8 MB card is 8,650,752 bytes with ECC (512-byte pages plus 16 spare bytes, PCSX2 .ps2)
 * or 8,388,608 bytes without (.bin, .mc2); 16, 32 and 64 MB cards scale by 2, 4 and 8 [VERIFIED: design §5.5;
 * PCSX2 MemoryCardFile.cpp].
 */
object Ps2CardSize {
    /** The card type of a file [size] bytes long, or null for any other size. */
    fun classify(size: Long): Ps2CardType? {
        for (mb in listOf(8, 16, 32, 64)) {
            if (size == mb * 1_081_344L) return Ps2CardType(mb, hasEcc = true)
            if (size == mb * 1_048_576L) return Ps2CardType(mb, hasEcc = false)
        }
        return null
    }
}
