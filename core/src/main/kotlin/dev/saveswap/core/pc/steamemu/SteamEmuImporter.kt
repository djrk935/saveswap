package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.walk
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import java.io.IOException

/**
 * A Steam-emulator save recognised in a picked source. [folder] is its `<appid>` folder in the source's vfs,
 * named by the Steam [appId]; [rootPattern] is the catalog root it sat under on the PC when the source shows
 * one, so "add" can offer the same root in the bottle. [fileCount] and [totalBytes] count its files; they stop
 * once more than [SteamEmuImporter.MAX_FILES] entries were seen.
 */
data class SteamEmuSource(
    val appId: String,
    val folder: RelPath,
    val rootPattern: String?,
    val fileCount: Int,
    val totalBytes: Long,
)

/**
 * Copies one Steam-emulator `<appid>` folder from the PC into a bottle (design §5.6 route B, with §5.4's
 * replace and add rules). [roots] are the catalog patterns [SteamEmuScanner] takes; they decide which source
 * folders count as "under a recognisable root". Throws [IllegalArgumentException] for an unsafe pattern.
 */
class SteamEmuImporter(roots: List<String>) {
    private val roots = roots.map(::RootPattern)

    /**
     * The save in [source], or null when it isn't one, checked in this order: a folder holding exactly one
     * `<appid>` folder besides OS clutter (how a zip of that folder unpacks); a folder named with digits only;
     * otherwise exactly one `<appid>` folder inside whose parents end like a root, e.g. `.../Steam/CODEX/335300`,
     * `.../GSE Saves/335300` or `.../OnlineFix/335300`. None, several or a capped search give null.
     */
    fun detect(source: Source): SteamEmuSource? = try {
        find(source)
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null // a file name RelPath refuses, such as one holding '\'
    }

    private fun find(source: Source): SteamEmuSource? {
        val vfs = source.vfs
        val top = vfs.stat(source.root) ?: return null
        if (!top.isDirectory || top.isSymlink) return null
        val walker = Walker(vfs, ScanLimits())
        val only = walker.list(source.root)?.filterNot { isClutter(it.name) }?.singleOrNull()
        val folder = when {
            only != null && only.isDirectory && isAppId(only.name) -> only.path
            isAppId(source.root.name) -> source.root
            else -> {
                val units = mutableListOf<RelPath>()
                walker.walk(source.root) { _, _, entries ->
                    entries.filter { e ->
                        val unit = e.isDirectory && isAppId(e.name) && rootOf(e.path) != null
                        if (unit) units += e.path
                        e.isDirectory && !unit
                    }
                }
                if (walker.capsHit.isNotEmpty()) return null
                units.singleOrNull() ?: return null
            }
        }
        var seen = 0
        var files = 0
        var bytes = 0L
        for (e in vfs.walk(folder)) {
            if (++seen > MAX_FILES) break
            if (!e.isDirectory && !e.isSymlink) {
                files++
                bytes += e.size
            }
        }
        return SteamEmuSource(folder.name, folder, rootOf(folder), files, bytes)
    }

    /**
     * The root the folders above [folder] end like, the longest match first: ".../AppData/Roaming/Steam/CODEX"
     * is the AppData CODEX root, not the Public one that also ends in "Steam/CODEX". Ties go to the earlier root.
     */
    private fun rootOf(folder: RelPath): String? {
        val chain = folder.parent?.segments ?: return null
        val best = roots.maxByOrNull { it.matchLength(chain) } ?: return null
        return best.raw.takeIf { best.matchLength(chain) > 0 }
    }

    /**
     * The exact change that copies [info] from [source] into [targetFolder] in [bottle]: a FOLDER unit with a
     * WHOLE_UNIT backup, run as deletes, then folders, then files.
     * - Replace ([targetExists]): writes every source file, deletes the unit's files the source lacks and any
     *   folder standing where the source has a file. Nothing outside the unit is touched.
     * - Add: creates the unit; a missing root folder above it is created too, and a warning says so.
     *
     * Refuses (with [ConvertException]) an empty or oversized source, a source or unit holding links, a target
     * outside drive_c or not named by an app ID (each `<appid>` folder is one unit, design §5.6, so a root or a
     * profile folder is never replaced whole), a target whose existence doesn't match [targetExists], and the unit
     * itself picked as the source. Warns and asks for a second confirm when the source's app ID differs from the
     * target folder's name. [root] is the [Target.root] of the data root the bottle is in. A replace records the unit's
     * entries ([WritePlan.unitEntries]) so the write refuses if the save changed after this preview.
     */
    fun plan(
        source: Source,
        info: SteamEmuSource,
        bottle: Bottle,
        targetFolder: RelPath,
        targetExists: Boolean,
        emulatorId: String,
        root: String? = null,
    ): WritePlan {
        if (!targetFolder.isInside(bottle.driveC) || targetFolder == bottle.driveC) {
            throw ConvertException("$targetFolder is not a folder inside this bottle's drive_c.")
        }
        if (!isAppId(targetFolder.name)) {
            throw ConvertException("${targetFolder.name} is not a Steam-emulator save folder; those are named by the game's Steam app ID.")
        }
        if (!info.folder.isInside(source.root)) throw ConvertException("The detected save is not inside ${source.displayName}.")
        if (source.vfs === bottle.vfs && (info.folder.isInside(targetFolder) || targetFolder.isInside(info.folder))) {
            throw ConvertException("The picked folder is this save itself.")
        }

        val files = mutableListOf<Entry>()
        val dirs = mutableListOf<RelPath>()
        var bytes = 0L
        refuseOnError("Can't read ${source.displayName}") {
            for (e in source.vfs.walk(info.folder)) {
                when {
                    // Skipping it instead would make replace delete the unit's copy of that file.
                    e.isSymlink -> throw ConvertException("${e.path} is a link; SaveSwap won't copy a save that holds links.")
                    e.isDirectory -> dirs += e.path
                    else -> {
                        files += e
                        bytes += e.size
                    }
                }
                if (files.size + dirs.size > MAX_FILES || bytes > MAX_BYTES) {
                    throw ConvertException("${source.displayName} is too big for a save: over $MAX_FILES files or ${MAX_BYTES shr 20} MB.")
                }
            }
        }
        if (files.isEmpty()) throw ConvertException("${source.displayName} holds no files, so there is no save to copy.")

        val vfs = bottle.vfs
        val deletes = mutableListOf<RelPath>()
        var unitEntries: Set<String>? = null
        val rootMissing = refuseOnError("Can't use $targetFolder") {
            val existing = vfs.stat(targetFolder)
            when {
                existing?.isSymlink == true -> throw ConvertException("$targetFolder is a link; SaveSwap never writes through links.")
                targetExists && existing?.isDirectory != true -> throw ConvertException("The save folder $targetFolder is gone. Scan the bottle again.")
                !targetExists && existing != null -> throw ConvertException("$targetFolder already exists. Replace it instead.")
            }
            if (targetExists) {
                unitEntries = Plans.unitEntries(vfs, targetFolder)
                val sourceFiles = files.map { it.path.relativeTo(info.folder) }.toSet()
                val cleared = mutableListOf<RelPath>()
                for (e in vfs.walk(targetFolder)) {
                    if (e.isSymlink) throw ConvertException("${e.path} is a link; SaveSwap won't replace a save that holds links.")
                    if (cleared.any { e.path.isInside(it) }) continue
                    val inSource = e.path.relativeTo(targetFolder) in sourceFiles
                    if (e.isDirectory && inSource) {
                        deletes += e.path
                        cleared += e.path
                    }
                    if (!e.isDirectory && !inSource) deletes += e.path
                }
            }
            val parent = targetFolder.parent!!
            !targetExists && parent != bottle.driveC && vfs.stat(parent) == null
        }

        val warnings = mutableListOf<String>()
        val otherGame = targetFolder.name != info.appId
        if (otherGame) {
            warnings += "This save is for app ${info.appId}, but the target folder is named ${targetFolder.name}. Check that both are the same game."
        }
        if (rootMissing) warnings += "Also creates the folder ${targetFolder.parent!!.relativeTo(bottle.driveC)} in this bottle."

        val target = Target(
            vfs = vfs,
            emulatorId = emulatorId,
            kind = UnitKind.FOLDER,
            path = targetFolder,
            exists = targetExists,
            gameKey = targetFolder.name,
            backupScope = BackupScope.WHOLE_UNIT,
            root = root,
        )
        val mkdirs = listOf(targetFolder) + dirs.map { targetFolder.resolve(it.relativeTo(info.folder)) }
        val writes = files.map { FileWrite(targetFolder.resolve(it.path.relativeTo(info.folder)), Content.FromSource(source.vfs, it.path)) }
        return WritePlan(target, deletes, mkdirs, writes, warnings, needsSecondConfirm = otherGame, unitEntries = unitEntries)
            .also { it.validate() }
    }

    /** Caps on a picked source (safety rule 5). */
    companion object {
        /** [GUESS] Most files and folders one Steam-emulator save may hold; real ones hold a handful. */
        const val MAX_FILES = 10_000

        /** [GUESS] Largest total size accepted for one save: 1 GiB. */
        const val MAX_BYTES = 1L shl 30
    }
}

/** Runs [block], turning a read error, or a file name RelPath refuses, into a refusal the user sees. */
private inline fun <T> refuseOnError(what: String, block: () -> T): T = try {
    block()
} catch (e: IOException) {
    throw ConvertException("$what: ${e.message}")
} catch (e: IllegalArgumentException) {
    throw ConvertException("$what: ${e.message}")
}

/** OS clutter that a zip or a copied folder carries beside the save. */
private fun isClutter(name: String) =
    name.startsWith(".") || name.equals("__MACOSX", ignoreCase = true) ||
        name.equals("Thumbs.db", ignoreCase = true) || name.equals("desktop.ini", ignoreCase = true)
