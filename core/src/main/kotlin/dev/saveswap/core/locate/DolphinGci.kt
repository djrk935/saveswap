package dev.saveswap.core.locate

import dev.saveswap.core.parse.GciHeader

/** Dolphin's own names for a .gci added to a GCI folder, GC/<region>/Card A (the "region" and "file" add choices). */
object DolphinGci {
    /**
     * The file name Dolphin gives [header]'s save: "<maker>-<game code>-<internal file name>.gci", with "__" and the
     * characters Windows forbids escaped the way Dolphin escapes them [VERIFIED in source: GCMemcardDirectory
     * GenerateDefaultGCIFilename, NandPaths EscapeFileName]. As the "file" choice, drop the ".gci".
     */
    fun fileName(header: GciHeader): String {
        val out = StringBuilder()
        for (c in "${header.makerCode}-${header.gameCode}-${header.fileName}.gci".replace("__", "__5f____5f__")) {
            if (c.code <= 0x1F || c in "\"*/:<>?\\|\u007F") out.append("__").append(c.code.toString(16).padStart(2, '0')).append("__")
            else out.append(c)
        }
        return out.toString()
    }

    /**
     * The region folder for [header]'s game, "USA", "EUR" or "JAP", from the game code's last letter; null when that
     * letter names no region. [LIKELY: Dolphin goes by the disc's own region, which the letter matches on retail
     * discs; the letter table is Dolphin's CountryCodeToRegion, with Korean discs in JAP as Dolphin files them.]
     */
    fun regionFolder(header: GciHeader): String? = when (header.gameCode.getOrNull(3)) {
        'E', 'B', 'N' -> "USA"
        'J', 'W', 'K', 'Q', 'T' -> "JAP"
        'D', 'F', 'H', 'I', 'L', 'M', 'P', 'R', 'S', 'U', 'V', 'X', 'Y', 'Z' -> "EUR"
        else -> null
    }
}
