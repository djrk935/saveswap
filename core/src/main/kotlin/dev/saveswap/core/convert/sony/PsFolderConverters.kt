package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.SourceTree
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.ParamSfo

private const val SFO = "PARAM.SFO"

/** How Vita3K names save folders: a title ID, 4 upper-case letters and 5 digits ("PCSE00082"). */
private val TITLE_ID = Regex("[A-Z]{4}[0-9]{5}")

/**
 * ps3.savedata: a PS3 save folder for aPS3e, RPCSX and ARMSX3 (FOLDER unit `.../dev_hdd0/home/<user>/savedata/<SAVE_DIR>`).
 * Accepts a folder holding PARAM.SFO, or a folder holding exactly one such folder (folders starting with '.', RPCS3's
 * `.backup_`/`.working_` leftovers, are skipped). The PARAM.SFO must be a PS3 save's (CATEGORY "SD") and its
 * SAVEDATA_DIRECTORY must be the folder's own name: RPCS3 finds save folders by their names but reports each save under
 * its SAVEDATA_DIRECTORY [VERIFIED: RPCS3 rpcs3/Emu/Cell/Modules/cellSaveData.cpp]. The folder is copied as is: RPCS3 writes ACCOUNT_ID as
 * sixteen zeros and doesn't check it, and the user ID lives only in the path [LIKELY: design §5.5]. Summary: TITLE and
 * SUB_TITLE. The game key is the folder name.
 */
class Ps3SavedataConverter : Converter by SfoSaveConverter(ConverterIds.PS3_SAVEDATA, "PS3", "SD", "SUB_TITLE")

/**
 * psp.savedata: a PPSSPP save folder (FOLDER unit `PSP/SAVEDATA/<dir>`), with the same rules as [Ps3SavedataConverter]
 * for PPSSPP's PARAM.SFO: CATEGORY "MS", and SAVEDATA_DIRECTORY equal to the folder name, which PPSSPP builds from the game
 * ID and the save name [VERIFIED: hrydgard/ppsspp Core/Dialog/SavedataParam.cpp]. The folder is copied byte for byte, so
 * the hash in SAVEDATA_PARAMS stays valid. Summary: TITLE and SAVEDATA_TITLE.
 */
class PspSavedataConverter : Converter by SfoSaveConverter(ConverterIds.PSP_SAVEDATA, "PSP", "MS", "SAVEDATA_TITLE")

/**
 * vita.savedata: a Vita3K save folder (FOLDER unit `ux0/user/00/savedata/<id>`). `<id>` is the game's
 * INSTALL_DIR_SAVEDATA, else its title ID, so a game can save under another title's ID [VERIFIED: design §5.5]; the folder
 * is copied as is. Accepts a folder named like a title ID, upper case as Vita3K names them, or a folder holding exactly
 * one, and refuses an empty one. An encrypted save from a real PS Vita holds `sce_pfs/files.db` and is refused: Vita3K's
 * own Import from PS Vita decrypts those [VERIFIED in the research check: Vita3K vita3k/packages/src/savedata.cpp]. Any
 * `sce_pfs/files.db` inside counts, not just the top one. The game key is the folder name; the game's title lives with
 * the installed game, not the save (design §5.8), so the summary shows the ID.
 */
class VitaSavedataConverter : Converter {
    override val id: String = ConverterIds.VITA_SAVEDATA

    override fun detect(source: Source): Detection? = detectOrNull {
        val save = inspect(source)
        val files = save.tree.files.size
        Detection(id, "Vita save ${save.name}, ${count(files, "file")}, ${sizeText(save.tree.totalBytes)}", save.name, files, save.tree.totalBytes)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A Vita save folder", UnitKind.FOLDER)
        val save = inspect(source)
        val warnings = listOfNotNull(mismatchWarning(save.name, target.gameKey))
        return Plans.folderPlan(source, save.tree, target, warnings = warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    private class Save(val name: String, val tree: SourceTree)

    private fun inspect(source: Source): Save {
        val folder = saveFolder(source, "a Vita save folder named by its title ID (like PCSE00082)") { _, name -> TITLE_ID.matches(name) }
        val tree = Plans.sourceTree(source, folder)
        val name = folder.name.ifEmpty { source.displayName }
        if (tree.files.isEmpty()) throw ConvertException("\"$name\" is an empty folder, not a Vita save")
        if (tree.files.any { it.name == "files.db" && it.path.parent?.name == "sce_pfs" }) {
            throw ConvertException(
                "This is an encrypted save from a real PS Vita (it holds sce_pfs/files.db): use Vita3K's own Import from PS Vita instead",
            )
        }
        return Save(name, tree)
    }
}

/** A save folder named by its PARAM.SFO: the rules PS3 and PSP share, with each system's category and subtitle key. */
private class SfoSaveConverter(
    override val id: String,
    private val system: String,
    private val category: String,
    private val subtitleKey: String,
) : Converter {

    override fun detect(source: Source): Detection? = detectOrNull {
        val save = inspect(source)
        val title = listOfNotNull(save.sfo.string("TITLE"), save.sfo.string(subtitleKey)).map(::oneLine).filter { it.isNotEmpty() }
        val files = save.tree.files.size
        val summary = "$system save ${title.joinToString(" – ").ifEmpty { save.name }}, ${count(files, "file")}, ${sizeText(save.tree.totalBytes)}"
        Detection(id, summary, save.name, files, save.tree.totalBytes)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A $system save folder", UnitKind.FOLDER)
        val save = inspect(source)
        val warnings = listOfNotNull(mismatchWarning(save.name, target.gameKey))
        return Plans.folderPlan(source, save.tree, target, warnings = warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    private class Save(val name: String, val sfo: ParamSfo, val tree: SourceTree)

    private fun inspect(source: Source): Save {
        val vfs = source.vfs
        // The exact name: the emulators open "PARAM.SFO" on case-sensitive storage.
        val folder = saveFolder(source, "a $system save folder holding $SFO") { dir, _ ->
            vfs.list(dir).any { it.name == SFO && !it.isDirectory && !it.isSymlink }
        }
        val name = folder.name.ifEmpty { source.displayName }
        val sfo = ParamSfo.parse(readOrRefuse("the picked save") { vfs.readBytes(folder.child(SFO), ParamSfo.MAX_BYTES.toLong()) })
            ?: throw ConvertException("The $SFO in \"$name\" is damaged or isn't a $SFO")
        val found = sfo.string("CATEGORY")
        if (found != category) {
            val other = mapOf("SD" to "PS3", "MS" to "PSP")[found]
            throw ConvertException(
                if (other != null) "\"$name\" is a $other save, not a $system save"
                else "\"$name\" is not a $system save: its $SFO has category \"${found.orEmpty()}\"",
            )
        }
        val dir = sfo.string("SAVEDATA_DIRECTORY")
            ?: throw ConvertException("The $SFO in \"$name\" has no save folder name, so it isn't a $system save")
        if (dir != name) {
            throw ConvertException(
                "The folder is named \"$name\" but its $SFO says \"$dir\", so the emulator wouldn't find the save. " +
                    "Copy the save folder from the PC again without renaming it.",
            )
        }
        return Save(name, sfo, Plans.sourceTree(source, folder))
    }
}

/**
 * The picked save folder: [Source.root] when [isSave] accepts it (by path and name), else the one folder directly inside
 * it that [isSave] accepts. Names starting with '.' are skipped there. None or several are refused, naming what was found.
 */
private fun saveFolder(source: Source, what: String, isSave: (RelPath, String) -> Boolean): RelPath =
    readOrRefuse("the picked save") {
        val vfs = source.vfs
        val rootName = source.root.name.ifEmpty { source.displayName }
        val root = vfs.stat(source.root) ?: throw ConvertException("The picked item is gone: ${source.displayName}")
        if (!root.isDirectory || root.isSymlink) throw ConvertException("Expected $what, found the file \"$rootName\"")
        if (isSave(source.root, rootName)) return@readOrRefuse source.root
        val found = vfs.list(source.root).filter { it.isDirectory && !it.isSymlink && !it.name.startsWith(".") && isSave(it.path, it.name) }
        when (found.size) {
            1 -> found.single().path
            0 -> throw ConvertException("Expected $what, found \"$rootName\"")
            else -> throw ConvertException("\"$rootName\" holds ${found.size} saves (${nameList(found.map { it.name })}); pick one save folder")
        }
    }
