package dev.saveswap.core.parse

/**
 * DuckStation memory card names. The per-game card is `<sanitized title>_1.mcd`; the Windows build replaces control
 * characters and / \ < > : " | ? * with '_' and a trailing '.' with '_', while other builds replace only control
 * characters, '/' and '*' [VERIFIED for the open core: src/common/file_system.cpp SanitizeFileName; the Android app
 * itself is closed source].
 */
object DuckStationNames {
    /** [name] with every character either build may replace turned into '_', so the Windows and the Android name of one title compare equal. */
    fun normalize(name: String): String {
        val s = name.map { if (it.code <= 31 || it in "/\\<>:\"|?*") '_' else it }.joinToString("")
        return if (s.endsWith('.')) s.dropLast(1) + "_" else s
    }

    /**
     * The game part of a card file name, not yet normalized: the name without its extension, and without the "_1" of
     * a per-game .mcd ("Crash Bandicoot_1.mcd" -> "Crash Bandicoot"; "shared_card_2.mcd" stays "shared_card_2").
     * Null when the extension is not in [Ps1CardFormat.EXTENSIONS] or nothing is left.
     */
    fun cardKey(fileName: String): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext !in Ps1CardFormat.EXTENSIONS) return null
        val base = fileName.dropLast(ext.length + 1)
        return (if (ext == "mcd") base.removeSuffix("_1") else base).ifEmpty { null }
    }
}
