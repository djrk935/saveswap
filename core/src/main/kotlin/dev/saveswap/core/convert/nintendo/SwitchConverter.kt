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
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.GameKeys
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.RyujinxExtraData
import dev.saveswap.core.parse.switchAccountTitleFolder
import java.io.IOException

private const val NO_RYUJINX_SAVE = "Ryujinx has no saved data in this folder yet: play and save on the PC first"
private const val NO_FILES = "This save folder holds no save files: play and save on the PC first."
private const val ONLY_IDS =
    "This folder holds only folders named by IDs, not a game's save: copy just the one game's folder."
private const val EXPECTED =
    "a Ryujinx save folder (the one named by 16 digits, or the 0 folder inside it) or an Eden/yuzu title ID folder"

// [GUESS] cap on an ExtraData file; only its first 8 bytes (the program ID) are used.
private const val EXTRA_DATA_MAX = 64L * 1024
private val COMMITS = listOf(RelPath.of("0"), RelPath.of("1"))
private val SAVE_DATA_FOLDERS = setOf("0", "1", "_")
private val EXTRA_DATA = listOf("ExtraData0", "ExtraData1")
private val BOOKKEEPING = setOf(".lock", "ExtraData0", "ExtraData1", "ExtraData_")
private val SAVE_SIZE = Regex("""\..+_save_size""")
private val HEX32 = Regex("[0-9A-Fa-f]{32}")

/**
 * switch.eden (design §5.5 "Switch (Eden family)"): copies a PC Switch save into one Eden-family title folder. The
 * catalog's three layouts (account `.../{key}/0`, device `.../{key}/0`, classic `.../{profile}/{key}`) all hold the
 * save's files directly, so they are handled alike, with [Plans.folderPlan].
 *
 * Sources, tried in this order (a single file is never a Switch save):
 * 1. A Ryujinx save-data folder [VERIFIED: Ryujinx ApplicationHelper.OpenSaveDir]: it holds `0/` or `1/` and nothing
 *    else but Ryujinx's own `1/`, `_/`, `.lock`, ExtraData0, ExtraData1 and ExtraData_ [VERIFIED], and is named by 16
 *    hex digits or holds an ExtraData0/ExtraData1 file, whatever its name (a zip of its inside). Its `0/` is the save,
 *    else its `1/`; the title ID is the program ID in ExtraData0, else ExtraData1, else its name when that is a Switch
 *    title ID. Its other entries are never copied.
 *    An Eden account or device folder (`<title>/0`) picked whole has this shape too [LIKELY]; a title folder whose game
 *    keeps a `0/` beside other files, like BotW's slot folders beside option.sav, does not, and is read as in 3.
 * 2. A tree holding `0000000000000000/<profile, 32 hex>/<title ID>/` (yuzu, Eden, Citron, Suyu on the PC, under
 *    `save/`, which may sit above the picked folder): its one title folder. Several are refused, listing their IDs.
 * 3. Any other folder named by 16 hex digits: a yuzu-family title folder named by its title ID.
 * 4. A folder named `0` or `1`: the inside of a Ryujinx save-data folder; the game is unknown.
 * 5. A folder holding Ryujinx save-data folders (as in 1) further down, e.g. Ryujinx's whole `bis/user/save`: its one
 *    such folder, read as in 1. Several are refused, listing their names.
 * 6. A folder holding title folders (named by a Switch title ID: 16 hex digits starting with 01) with files in them but
 *    without the path of 2 above them, e.g. a transfer folder, a PC profile folder or a zip with a readme: its one such
 *    folder, read as in 3. Several are refused, listing their IDs.
 * 7. Any other folder holding a save file: its contents; the game is unknown. One holding nothing but folders named by
 *    16 or 32 hex digits (save data, profiles) is refused: copied as it is, they would end up inside the target.
 * An empty `0/` or `1/` means Ryujinx has no committed save yet, so it is refused.
 *
 * OS clutter (.DS_Store, ._ files, __MACOSX, Thumbs.db, desktop.ini) is ignored and never copied.
 *
 * Emulator bookkeeping at the top of the save is never copied, and the target's copies are kept, never deleted:
 * `.yuzu_save_size`, which Eden reads [VERIFIED], and its fork names such as `.citron_save_size` [LIKELY]; `.lock`; and
 * ExtraData0/1/_, which Citron also writes into its title folders, with the PC user's ID in them [LIKELY].
 */
class SwitchConverter : Converter {
    override val id: String = ConverterIds.SWITCH_EDEN

    override fun detect(source: Source): Detection? = orNull {
        find(source)?.let { Detection(id, it.summary, it.titleId, it.fileCount, it.bytes) }
    }

    override fun plan(source: Source, target: Target): WritePlan {
        if (target.kind != UnitKind.FOLDER) {
            throw ConvertException("A Switch save goes into a title folder, but this target is a single file.")
        }
        val save = refuseOnError { find(source) } ?: throw ConvertException(notASave(source, "a Switch save", EXPECTED))
        save.problem?.let { throw ConvertException(it) }
        val warning = mismatch(save.titleId, target.gameKey, ::sameTitle)
        return Plans.folderPlan(
            source,
            save.tree,
            target,
            include = { !isBookkeeping(it) },
            keep = ::isBookkeeping,
            warnings = listOfNotNull(warning),
            needsSecondConfirm = warning != null,
        )
    }

    /** A recognised source: the folder to copy, its title ID when known, and why it can't be used, if it can't. */
    private class Found(
        val tree: SourceTree,
        val titleId: String?,
        val fileCount: Int,
        val bytes: Long,
        val summary: String,
        val problem: String?,
    )

    private fun find(source: Source): Found? {
        // Clutter from a Mac or Windows copy beside 0/ would make a Ryujinx folder look like it holds game files.
        val all = folderTree(source)?.withoutClutter() ?: return null
        val name = rootName(source)
        val folders = all.folders.toHashSet()
        val files = all.files.mapTo(HashSet()) { all.relative(it) }
        // Folders holding more than a Ryujinx save-data folder holds, e.g. a game's option.sav or 2/ beside its 0/.
        val mixed = (folders.filter { it.name !in SAVE_DATA_FOLDERS } + files.filter { it.name !in BOOKKEEPING })
            .mapNotNullTo(HashSet()) { it.parent }
        ryujinxCommit(folders, files, mixed, RelPath.ROOT, name)?.let { return ryujinx(source, all, RelPath.ROOT, name, it) }
        val titles = all.folders.filter { isTitleFolder(names(source, it)) }
        if (titles.size > 1) return several(all, titles.map { it.name.uppercase() })
        titles.singleOrNull()?.let { return found("Eden/yuzu save", subtree(all, it), it.name.uppercase(), NO_FILES) }
        val hasExtraData = EXTRA_DATA.any { RelPath.ROOT.child(it) in files }
        GameKeys.titleId16(name)?.let { return found("Eden/yuzu save", all, it, if (hasExtraData) NO_RYUJINX_SAVE else NO_FILES) }
        if (name == "0" || name == "1") return found("Ryujinx save", all, null, NO_RYUJINX_SAVE)
        // Ryujinx save-data folders deeper down (e.g. a picked bis/user/save): copying the pick as it is would put their
        // 0/, 1/ and ExtraData files inside the title folder.
        val nested = all.folders.mapNotNull { dir -> ryujinxCommit(folders, files, mixed, dir, dir.name)?.let { dir to it } }
        if (nested.size > 1) return several(all, nested.map { it.first.name })
        nested.singleOrNull()?.let { (dir, commit) -> return ryujinx(source, all, dir, dir.name, commit) }
        // Title folders without 0000000000000000/<profile> above them (a transfer folder, a PC profile folder, a zip with
        // a readme) would end up inside the title folder the same way.
        val holdsFiles = HashSet<RelPath>()
        for (file in files) {
            var p = file.parent
            while (p != null && holdsFiles.add(p)) p = p.parent
        }
        val loose = all.folders.filter { isSwitchTitle(it.name) && it in holdsFiles }
        if (loose.size > 1) return several(all, loose.map { it.name.uppercase() })
        loose.singleOrNull()?.let { return found("Eden/yuzu save", subtree(all, it), it.name.uppercase(), NO_FILES) }
        val plain = found("Switch save folder", all, null, whenEmpty = null) ?: return null
        // Nothing but folders named by IDs (save data, profiles) that no step above could read: they would nest the same way.
        val atTop = (folders + files).filter { it.parent?.isRoot == true }
        val onlyIds = atTop.all { it in folders && (GameKeys.titleId16(it.name) != null || HEX32.matches(it.name)) }
        return if (onlyIds) Found(all, null, plain.fileCount, plain.bytes, plain.summary, ONLY_IDS) else plain
    }

    /**
     * The folder to copy when [dir] (named [dirName]) is a Ryujinx save-data folder: its `0/`, else its `1/`. It is one
     * when it holds `0/` or `1/`, isn't in [mixed], and is named by 16 hex digits or holds an ExtraData0/ExtraData1
     * file; else null.
     */
    private fun ryujinxCommit(
        folders: Set<RelPath>,
        files: Set<RelPath>,
        mixed: Set<RelPath>,
        dir: RelPath,
        dirName: String,
    ): RelPath? {
        val commit = COMMITS.map { dir.resolve(it) }.firstOrNull { it in folders } ?: return null
        val hasExtraData = EXTRA_DATA.any { dir.child(it) in files }
        return commit.takeIf { dir !in mixed && (GameKeys.titleId16(dirName) != null || hasExtraData) }
    }

    /**
     * [dir]'s save: its title is the program ID in its ExtraData, else [dirName] when that is a Switch title ID (an Eden
     * account or device folder picked whole), so another game's target still warns.
     */
    private fun ryujinx(source: Source, all: SourceTree, dir: RelPath, dirName: String, commit: RelPath): Found? =
        found("Ryujinx save", subtree(all, commit), ryujinxTitle(source, dir) ?: dirName.takeIf(::isSwitchTitle)?.uppercase(), NO_RYUJINX_SAVE)

    private fun several(all: SourceTree, ids: List<String>) = Found(
        all, null, all.files.size, all.totalBytes,
        summary("Switch saves for ${ids.size} games", all.files.size, all.totalBytes),
        "This folder holds ${ids.size} Switch saves (${ids.sorted().joinToString()}): copy just the one game's folder.",
    )

    /** [tree] as a save of [kind]; [whenEmpty] is the refusal when it holds no save file (null: not a save at all). */
    private fun found(kind: String, tree: SourceTree, titleId: String?, whenEmpty: String?): Found? {
        val files = tree.files.filterNot { isBookkeeping(tree.relative(it)) }
        if (files.isEmpty() && whenEmpty == null) return null
        val bytes = files.sumOf { it.size }
        return Found(tree, titleId, files.size, bytes, summary(kind, files.size, bytes), whenEmpty.takeIf { files.isEmpty() })
    }

    /** The program ID in the Ryujinx save-data folder [dir]'s ExtraData0, else its ExtraData1; null when neither gives one. */
    private fun ryujinxTitle(source: Source, dir: RelPath): String? = EXTRA_DATA.firstNotNullOfOrNull { name ->
        try {
            RyujinxExtraData.programId(source.vfs.readBytes(source.root.resolve(dir).child(name), EXTRA_DATA_MAX))
        } catch (e: IOException) {
            null
        }
    }
}

/** True for `0000000000000000/<profile, 32 hex>/<title ID>`, the end of yuzu's classic save path. */
private fun isTitleFolder(names: List<String>): Boolean {
    val n = names.size
    return n >= 3 && GameKeys.titleId16(names[n - 1]) != null && HEX32.matches(names[n - 2]) &&
        names[n - 3] == "0000000000000000"
}

/** True for a Switch title ID: 16 hex digits starting with 01. */
private fun isSwitchTitle(name: String): Boolean = GameKeys.titleId16(name)?.startsWith("01") == true

/** Emulator bookkeeping at the top of a title folder, never the game's own files. */
private fun isBookkeeping(rel: RelPath): Boolean =
    rel.parent?.isRoot == true && (rel.name in BOOKKEEPING || SAVE_SIZE.matches(rel.name))

private fun sameTitle(a: String, b: String): Boolean {
    if (a.equals(b, ignoreCase = true)) return true
    val x = GameKeys.titleId16(a) ?: return false
    val y = GameKeys.titleId16(b) ?: return false
    // An account-layout unit is keyed by its folder: the title ID with its low byte cleared.
    return (x.endsWith("00") || y.endsWith("00")) && switchAccountTitleFolder(x) == switchAccountTitleFolder(y)
}
