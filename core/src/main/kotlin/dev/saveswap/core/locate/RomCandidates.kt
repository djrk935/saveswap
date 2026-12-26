package dev.saveswap.core.locate

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.model.GameSystem

/** A ROM file a new save can be named after: [gameKey] is its file name without the extension. */
data class RomCandidate(val path: RelPath, val gameKey: String)

/** ROM files found in one folder, by name; [capped] when there were more than the cap. */
data class RomList(val roms: List<RomCandidate>, val capped: Boolean)

/** ROM files in a folder the user picks, to key an add for emulators that name saves after the ROM (design §5.4). */
object RomCandidates {
    /** The most ROMs listed. */
    const val MAX_ROMS = 5_000

    /**
     * The ROM files directly in [folder] of [vfs], sorted by name, at most [max]. Folders, symlinks and hidden files
     * are skipped; extensions ignore case.
     * - [GameSystem.NDS]: .nds files.
     * - [GameSystem.PS1]: .cue .chd .pbp .m3u .iso, and a .bin only when no .cue of the same name (or of the same name
     *   without " (Track N)") is beside it [LIKELY: Redump names a multi-track disc "<name> (Track N).bin" beside
     *   "<name>.cue"]. The key is the file name [GUESS: DuckStation names per-game cards after the game's title from
     *   its database, which often differs].
     * - [GameSystem.MULTI] (RetroArch): any file except obvious non-ROMs: saves, states, text, images and settings
     *   [GUESS: the list of extras people keep beside ROMs].
     *
     * Throws [IllegalArgumentException] for any other system, and a VfsException when [folder] can't be listed.
     */
    fun list(vfs: Vfs, folder: RelPath, system: GameSystem, max: Int = MAX_ROMS): RomList {
        require(system == GameSystem.NDS || system == GameSystem.PS1 || system == GameSystem.MULTI) { "No ROM list for $system" }
        require(max > 0) { "max must be positive" }
        val files = vfs.list(folder).filter { !it.isDirectory && !it.isSymlink && !it.name.startsWith(".") }
        val cues = files.filter { it.ext == "cue" }.map { it.base.lowercase() }.toSet()
        val roms = files.filter { f ->
            when (system) {
                GameSystem.NDS -> f.ext == "nds"
                GameSystem.PS1 -> f.ext in PS1_DISCS || (f.ext == "bin" && f.base.lowercase().let { it !in cues && it.replace(TRACK, "") !in cues })
                else -> f.ext !in NOT_ROMS && !f.ext.startsWith("state")
            }
        }.sortedBy { it.name }
        return RomList(roms.take(max).map { RomCandidate(it.path, it.base) }, roms.size > max)
    }

    private val Entry.base: String get() = name.substringBeforeLast('.')
    private val Entry.ext: String get() = if ('.' in name) name.substringAfterLast('.').lowercase() else ""

    private val TRACK = Regex(""" \(track \d+\)$""")
    private val PS1_DISCS = setOf("cue", "chd", "pbp", "m3u", "iso")
    private val NOT_ROMS = setOf(
        "srm", "sav", "dsv", "rtc", "auto", "txt", "nfo", "md", "pdf", "xml", "json", "ini", "cfg", "opt", "log",
        "png", "jpg", "jpeg", "gif", "bmp", "webp",
    )
}
