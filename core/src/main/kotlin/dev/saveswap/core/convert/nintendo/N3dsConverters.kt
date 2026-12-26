package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.SourceTree
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.folderTree
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.mismatch
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.names
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.notASave
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.orNull
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.refuseOnError
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.rootName
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.subtree
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters.summary
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind

private const val SAVE = "00000001"
private const val NO_METADATA = "This save has no 00000001.metadata. Start the game once on the Thor and save, then replace."
private const val NO_SAVE_FILES = "This save's 00000001 folder holds no files: play and save on the PC first."
private const val EXPECTED_SAVE =
    "Azahar's data folder (holding 00000001 and 00000001.metadata), the game's title/00040000/<ID> folder, " +
        "or the save files themselves"
private const val EXPECTED_EXTDATA = "the game's extra data folder (named by 8 hex digits), or the files inside it"
private const val NOT_WHOLE_EXTDATA = "This isn't a whole 3DS extra data folder: one holds a user folder and a metadata " +
    "file, and this one doesn't. Copy the game's extra data folder itself (named by 8 hex digits)."
private const val EXTDATA_NOT_SAVE = "This is 3DS extra data (a user folder and a metadata file), not a game save. " +
    "Copy the game's data folder (holding 00000001 and 00000001.metadata) instead."
private val SAVE_DIR = RelPath.of(SAVE)
private val METADATA = RelPath.of("$SAVE.metadata")
private val EXTDATA_USER = RelPath.of("user")
private val EXTDATA_METADATA = RelPath.of("metadata")
private val HEX8 = Regex("[0-9A-Fa-f]{8}")

/**
 * True when [tree] is an extra data folder as Azahar makes it: a `user/` folder, which opening the archive needs, and a
 * `metadata` file, which its format query needs [VERIFIED: Azahar archive_extsavedata.cpp FormatAsExtData, Open,
 * GetFormatInfo]. Its `boss/` folder and `icon` file are not required.
 */
private fun isExtdataFolder(tree: SourceTree): Boolean =
    EXTDATA_USER in tree.folders && tree.files.any { tree.relative(it) == EXTDATA_METADATA }

/**
 * 3ds.save (design §5.5 "3DS"): copies a PC 3DS save into Azahar's or Citra MMJ's `title/00040000/<low>/data`
 * folder, the unit, which holds `00000001/` and `00000001.metadata` [VERIFIED: Azahar archive_source_sd_savedata.cpp;
 * PC and Android share the layout].
 *
 * Sources: a folder holding a `00000001/` save folder, either directly (the data folder, or a zip of its inside)
 * or inside a folder named `data`, anywhere down the tree (`title/<high>/<low>/`, a `<low>` folder, or a whole
 * `sdmc` tree), as long as there is exactly one; or else a folder of the save's own files (`00000001/` itself, or a
 * plain folder). A data folder that has `00000001.metadata` but no `00000001/` holds no save and is refused, and so is
 * a plain folder shaped like extra data (a `user/` folder and a `metadata` file). The game key is "00040000" + low,
 * upper case, whenever the folder above `data` is named by 8 hex digits; a high half shown as `title/<high>/` must be
 * 00040000, where game saves live, or the save is refused.
 *
 * The plan writes `00000001/` (whose old files go) and the source's `00000001.metadata` when it has one; without
 * one it keeps the target's, and with neither it refuses: Azahar reads a save without metadata as unformatted
 * [VERIFIED]. Every other file in the unit is kept.
 */
class N3dsSaveConverter : Converter {
    override val id: String = ConverterIds.N3DS_SAVE

    override fun detect(source: Source): Detection? = orNull {
        find(source)?.let { Detection(id, it.summary, it.key, it.fileCount, it.bytes) }
    }

    override fun plan(source: Source, target: Target): WritePlan {
        if (target.kind != UnitKind.FOLDER) {
            throw ConvertException("A 3DS save goes into the game's data folder, but this target is a single file.")
        }
        val save = refuseOnError { find(source) } ?: throw ConvertException(notASave(source, "a 3DS save", EXPECTED_SAVE))
        save.problem?.let { throw ConvertException(it) }
        val targetHasMetadata = target.exists &&
            refuseOnError { target.vfs.stat(target.path.resolve(METADATA)) }.let { it != null && !it.isDirectory && !it.isSymlink }
        if (!save.hasMetadata && !targetHasMetadata) throw ConvertException(NO_METADATA)
        val warning = mismatch(save.key, target.gameKey)
        val warnings = listOfNotNull(warning)
        if (save.isDataFolder) {
            return Plans.folderPlan(
                source,
                save.tree,
                target,
                include = { it.isInside(SAVE_DIR) || (save.hasMetadata && it == METADATA) },
                keep = { !it.isInside(SAVE_DIR) },
                warnings = warnings,
                needsSecondConfirm = warning != null,
            )
        }
        // The save's own files never carry the metadata (it sits beside 00000001/), so only 00000001/ changes:
        // plan that folder, then hand the plan back for the whole unit.
        val folder = target.path.resolve(SAVE_DIR)
        val exists = refuseOnError { target.vfs.stat(folder) } != null
        val inner = Target(target.vfs, target.emulatorId, UnitKind.FOLDER, folder, exists, target.gameKey, target.options, target.backupScope, target.root)
        val plan = Plans.folderPlan(source, save.tree, inner, warnings = warnings, needsSecondConfirm = warning != null)
        // The write re-walks the whole unit, so the stale check needs the unit's entries, not the inner folder's.
        val entries = if (target.exists) refuseOnError { Plans.unitEntries(target.vfs, target.path) } else null
        return WritePlan(target, plan.deletes, plan.mkdirs, plan.writes, plan.warnings, plan.needsSecondConfirm, entries)
            .also { it.validate() }
    }

    /** A recognised source: [tree] is a data folder or the save's own files, and why it can't be used, if it can't. */
    private class Found(
        val tree: SourceTree,
        val isDataFolder: Boolean,
        val hasMetadata: Boolean,
        val key: String?,
        val fileCount: Int,
        val bytes: Long,
        val summary: String,
        val problem: String?,
    )

    private fun find(source: Source): Found? {
        val all = folderTree(source) ?: return null
        // A data folder shows by its 00000001/ or its 00000001.metadata, so one whose save folder is missing is refused
        // below instead of its metadata being copied in as a save file.
        val marks = all.folders.filter { it.name == SAVE } + all.files.map { all.relative(it) }.filter { it.name == METADATA.name }
        val datas = marks.map { it.parent!! }.filter { it.isRoot || it.name.equals("data", true) }.distinct()
        if (datas.size > 1) {
            val which = datas.map { titleKey(names(source, it.resolve(SAVE_DIR))) ?: it.value.ifEmpty { rootName(source) } }.sorted()
            return Found(
                all, true, false, null, all.files.size, all.totalBytes,
                summary("3DS saves for ${datas.size} games", all.files.size, all.totalBytes),
                "This folder holds ${datas.size} 3DS saves (${which.joinToString()}): copy just the one game's folder.",
            )
        }
        val data = datas.singleOrNull()
        if (data == null) {
            if (all.files.isEmpty()) return null
            val problem = if (isExtdataFolder(all)) EXTDATA_NOT_SAVE else null
            return Found(all, false, false, null, all.files.size, all.totalBytes, summary("3DS save", all.files.size, all.totalBytes), problem)
        }
        val names = names(source, data.resolve(SAVE_DIR))
        val tree = subtree(all, data)
        val files = tree.files.filter { tree.relative(it).isInside(SAVE_DIR) }
        val metadata = tree.files.firstOrNull { tree.relative(it) == METADATA }
        val count = files.size + (if (metadata == null) 0 else 1)
        val bytes = files.sumOf { it.size } + (metadata?.size ?: 0L)
        val key = titleKey(names)
        val problem = when {
            key != null && !key.startsWith("00040000") ->
                "This is data for 3DS title $key, not a game save: Azahar keeps game saves only under title/00040000. " +
                    "Copy the game's own save folder."
            files.isEmpty() -> NO_SAVE_FILES
            else -> null
        }
        return Found(tree, true, metadata != null, key, count, bytes, summary("3DS save", count, bytes), problem)
    }

    /**
     * The title ID that the folders above `data/00000001` show ([names] ends with them): `<low>/data/00000001` gives
     * "00040000" + low, and `title/<high>/<low>/data/00000001` gives high + low. Null when the low ID isn't shown.
     */
    private fun titleKey(names: List<String>): String? {
        val n = names.size
        val low = names.getOrNull(n - 3)?.takeIf { names[n - 2].equals("data", true) && HEX8.matches(it) } ?: return null
        val high = names.getOrNull(n - 4)?.takeIf { names.getOrNull(n - 5).equals("title", true) && HEX8.matches(it) }
        return ((high ?: "00040000") + low).uppercase()
    }
}

/**
 * 3ds.extdata (design §5.5 "3DS"): replaces one whole extra data folder, `extdata/00000000/<id>` (the unit), with
 * the picked one. Sources: exactly one `00000000/<id>/` folder down the tree (from `extdata`, which may sit above
 * the picked folder); else a folder named by 8 hex digits, the `<id>` folder itself; else any folder holding a file,
 * whose game is unknown. Whatever the shape, the folder must be a whole extra data folder ([isExtdataFolder]), or it is
 * refused: the replace deletes everything else in the unit. The game key is "00000000" + id, upper case, as the catalog
 * keys it. Folder names match ignoring case: Azahar writes extdata IDs upper case for games and lower case in its UI
 * [VERIFIED].
 */
class N3dsExtdataConverter : Converter {
    override val id: String = ConverterIds.N3DS_EXTDATA

    override fun detect(source: Source): Detection? = orNull {
        find(source)?.let { Detection(id, it.summary, it.key, it.tree.files.size, it.tree.totalBytes) }
    }

    override fun plan(source: Source, target: Target): WritePlan {
        if (target.kind != UnitKind.FOLDER) {
            throw ConvertException("3DS extra data goes into a folder, but this target is a single file.")
        }
        val found = refuseOnError { find(source) } ?: throw ConvertException(notASave(source, "3DS extra data", EXPECTED_EXTDATA))
        found.problem?.let { throw ConvertException(it) }
        val warning = mismatch(found.key, target.gameKey)
        return Plans.folderPlan(source, found.tree, target, warnings = listOfNotNull(warning), needsSecondConfirm = warning != null)
    }

    /** A recognised source: the folder to copy, its key when known, and why it can't be used, if it can't. */
    private class Found(val tree: SourceTree, val key: String?, val summary: String, val problem: String?)

    private fun find(source: Source): Found? {
        val all = folderTree(source) ?: return null
        val folders = all.folders.filter { HEX8.matches(it.name) && names(source, it).let { n -> n[n.size - 2] == "00000000" } }
        if (folders.size > 1) {
            val keys = folders.map { "00000000" + it.name.uppercase() }.sorted().joinToString()
            return Found(
                all, null, summary("3DS extra data for ${folders.size} games", all.files.size, all.totalBytes),
                "This folder holds ${folders.size} 3DS extra data folders ($keys): copy just the one game's folder.",
            )
        }
        val folder = folders.singleOrNull()
        val tree = if (folder == null) all else subtree(all, folder)
        val key = (folder?.name ?: rootName(source).takeIf { HEX8.matches(it) })?.let { "00000000" + it.uppercase() }
        if (tree.files.isEmpty()) {
            return if (folder == null) null else Found(tree, key, summary("3DS extra data", 0, 0), "This extra data folder holds no files.")
        }
        // A whole-folder replace with anything less would leave Azahar unable to open the game's extra data.
        val problem = if (isExtdataFolder(tree)) null else NOT_WHOLE_EXTDATA
        return Found(tree, key, summary("3DS extra data", tree.files.size, tree.totalBytes), problem)
    }
}
