package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.SourceTree
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.Ps2CardSize
import dev.saveswap.core.parse.Ps2CardType

/** What a formatted PS2 card starts with [VERIFIED: PCSX2 pcsx2/SIO/Memcard/MemoryCardFile.cpp, FileMcd_IsMemoryCardFormatted]. */
private val FORMATTED = "Sony PS2 Memory Card Format".toByteArray(Charsets.US_ASCII)

private val SERIAL = Regex("[A-Za-z]{4}-[0-9]{5}")

/** The file that marks a folder as a PCSX2 folder card. */
private const val SUPERBLOCK = "_pcsx2_superblock"

/** PCSX2's per-folder index; every save folder it flushes holds one. */
private const val INDEX = "_pcsx2_index"

/** Prefix of every name PCSX2 keeps for itself inside a folder card; PCSX2 never lists these as saves. */
private const val PCSX2_OWN = "_pcsx2_"

private const val FOLDER_FOR_FILE =
    "This is a PCSX2 folder card (or a save from one), but the Thor uses a memory card file. On the PC, convert it to a " +
        "file card in PCSX2 (Settings › Memory Cards › Convert), then copy the .ps2 file."

private const val FILE_FOR_FOLDER =
    "This is a whole memory card file, but the Thor keeps this game's save in a PCSX2 folder card. On the PC, convert the " +
        "card to a folder card in PCSX2 (Settings › Memory Cards › Convert), then copy this game's save folder."

/**
 * ps2.card: a PS2 memory card file. CARD units are whole cards (`memcards/<card>.ps2` on NetherSX2 and ARMSX2), so every
 * game on the card changes; NetherSX2 imports whole cards only (design §5.5, from its bundled FAQ). FILE units are ARMSX2's
 * per-game cards (`memcards/<SERIAL>.ps2`) and change one game.
 *
 * Accepts one card file, alone or as the only file of a picked folder; ARMSX2's `.import.part` staging entries are
 * skipped [VERIFIED: ARMSX2 MemoryCardViewModel.kt, UNFINISHED_IMPORT]. Its size must be an 8, 16, 32 or 64 MB card with or
 * without ECC ([Ps2CardSize], [VERIFIED]), and it must be formatted. No conversion in v1: a card whose ECC form differs
 * from the Thor's is refused, and a new card's form follows its name the way PCSX2 reads it (.bin and .mc2 without ECC,
 * the rest with) [VERIFIED: PCSX2 MemoryCardFile.cpp]; a different capacity is a warning. The card is copied byte for byte
 * to the target's path, whose extension must be lower case: PCSX2 matches extensions case-sensitively [VERIFIED]. A Thor
 * card that is a PCSX2 folder card is refused with the convert advice; its saves go through [Ps2FolderCardConverter].
 * The game key is the serial in the file name ("SLUS-21274"), else the card's file name.
 */
class Ps2CardConverter : Converter {
    override val id: String = ConverterIds.PS2_CARD

    override fun detect(source: Source): Detection? = detectOrNull {
        val card = inspect(source)
        val ecc = if (card.type.hasEcc) "" else " without ECC"
        Detection(id, "PS2 memory card$ecc, ${card.type.sizeMb} MB", serialOf(card.file.name) ?: card.file.name, 1, card.file.size)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A PS2 memory card", UnitKind.CARD, UnitKind.FILE)
        val ext = target.path.name.substringAfterLast('.', "")
        if (ext.isEmpty() || ext != ext.lowercase()) {
            throw ConvertException(
                "SaveSwap only writes memory cards with a lower-case extension such as .ps2, and the Thor's card is \"${target.path.name}\"",
            )
        }
        // Checked before the source: whatever was picked, a card file can't stand in for a folder card.
        if (target.exists && readOrRefuse("the Thor's memory card") { target.vfs.stat(target.path) }?.isDirectory == true) {
            throw ConvertException(
                "The Thor's card \"${target.path.name}\" is a PCSX2 folder card, so a card file can't replace it. Replace one " +
                    "game's save folder inside it instead, converting on the PC first if needed (PCSX2 Settings › Memory Cards › Convert).",
            )
        }
        val card = inspect(source)
        val current = currentSize(target)?.let { size ->
            Ps2CardSize.classify(size)
                ?: throw ConvertException("The Thor's card is ${exactBytes(size)}, which isn't a PS2 memory card size, so SaveSwap won't replace it")
        }
        val wantEcc = current?.hasEcc ?: (ext != "bin" && ext != "mc2")
        if (card.type.hasEcc != wantEcc) {
            val thors = if (current == null) "a new .$ext card needs" else "the Thor's has"
            throw ConvertException(
                "This card is ${card.type.sizeMb} MB ${if (card.type.hasEcc) "with" else "without"} ECC; " +
                    "$thors ${if (wantEcc) "ECC" else "no ECC"}. Convert it on the PC first.",
            )
        }
        val warnings = listOfNotNull(
            if (target.kind == UnitKind.CARD) WHOLE_CARD_WARNING else mismatchWarning(serialOf(card.file.name), target.gameKey),
            current?.takeIf { it.sizeMb != card.type.sizeMb }?.let { "This card is ${card.type.sizeMb} MB; the Thor's is ${it.sizeMb} MB." },
        )
        return Plans.filePlan(target, Content.FromSource(source.vfs, card.file.path), warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    private class Card(val file: Entry, val type: Ps2CardType)

    private fun inspect(source: Source): Card {
        if (isFolderCardOrSave(source)) throw ConvertException(FOLDER_FOR_FILE)
        val file = pickedFile(source, "one PS2 memory card file (.ps2)", ::isImportPart)
        val type = Ps2CardSize.classify(file.size)
            ?: throw ConvertException("\"${file.name}\" (${exactBytes(file.size)}) is not a PS2 memory card: expected an 8, 16, 32 or 64 MB card")
        if (!readOrRefuse("the picked save") { head(source.vfs, file.path, FORMATTED.size) }.contentEquals(FORMATTED)) {
            throw ConvertException("\"${file.name}\" is the size of a PS2 memory card but was never formatted, so it holds no saves")
        }
        return Card(file, type)
    }
}

/**
 * ps2.foldercard: one game's save folder inside a PCSX2 folder card (FOLDER unit `memcards/<card>/<save folder>` on
 * ARMSX2). A folder card is a folder named like a card holding `_pcsx2_superblock`, `_pcsx2_index` and one folder per save
 * [VERIFIED: design §5.5]. A save folder holds the game's files plus PCSX2's own `_pcsx2_index` (file order and times,
 * written whenever PCSX2 flushes the folder), and `_pcsx2_meta_directory` and `_pcsx2_meta/<file>` when an entry's metadata
 * isn't standard [VERIFIED: PCSX2 pcsx2/SIO/Memcard/MemoryCardFolder.cpp, FlushFileEntries and WriteMetadata]. Every file
 * of the save folder is copied; card-level files never are.
 *
 * Accepts a save folder taken from a PC folder card (it holds `_pcsx2_index`), or a whole folder card holding exactly one
 * save folder (names starting with `_pcsx2_`, such as deleted saves, are PCSX2's own and skipped, as PCSX2 does). When
 * only one side uses folder cards, the user converts on the PC under Settings › Memory Cards › Convert [VERIFIED: design
 * §5.5]. The target must sit in a folder card on the Thor. The game key is the save folder's name.
 */
class Ps2FolderCardConverter : Converter {
    override val id: String = ConverterIds.PS2_FOLDER_CARD_SAVE

    override fun detect(source: Source): Detection? = detectOrNull {
        val save = inspect(source)
        val files = save.tree.files.size
        val summary = "PS2 save ${save.name} from a PCSX2 folder card, ${count(files, "file")}, ${sizeText(save.tree.totalBytes)}"
        Detection(id, summary, save.name, files, save.tree.totalBytes)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A PS2 folder-card save", UnitKind.FOLDER)
        val save = inspect(source)
        val card = target.path.parent
        if (card == null || !readOrRefuse("the Thor's memory card") { target.vfs.hasFile(card, SUPERBLOCK) }) {
            throw ConvertException("The Thor's memory card \"${card?.name.orEmpty()}\" isn't a PCSX2 folder card")
        }
        val warnings = listOfNotNull(mismatchWarning(save.name, target.gameKey))
        return Plans.folderPlan(source, save.tree, target, warnings = warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    private class Save(val name: String, val tree: SourceTree)

    private fun inspect(source: Source): Save {
        val vfs = source.vfs
        val root = source.root
        val folder = readOrRefuse("the picked save") {
            val isFolder = vfs.stat(root)?.let { it.isDirectory && !it.isSymlink } == true
            when {
                isFolder && vfs.hasFile(root, SUPERBLOCK) -> {
                    val saves = vfs.list(root).filter { it.isDirectory && !it.isSymlink && !it.name.startsWith(PCSX2_OWN) }
                    when (saves.size) {
                        1 -> saves.single().path
                        0 -> throw ConvertException("This folder card holds no saves")
                        else -> throw ConvertException(
                            "This folder card holds ${saves.size} saves (${nameList(saves.map { it.name })}); pick the one save folder you want",
                        )
                    }
                }
                isFolder && vfs.hasFile(root, INDEX) -> root
                isCardFile(source) -> throw ConvertException(FILE_FOR_FOLDER)
                else -> throw ConvertException(
                    "Expected a save folder from a PCSX2 folder card (it holds $INDEX) or a folder card (it holds $SUPERBLOCK), " +
                        "found \"${root.name.ifEmpty { source.displayName }}\"",
                )
            }
        }
        val tree = Plans.sourceTree(source, folder)
        if (tree.files.all { file -> tree.relative(file).segments.any { it.startsWith(PCSX2_OWN) } }) {
            throw ConvertException("The picked save folder holds no save files")
        }
        return Save(folder.name.ifEmpty { source.displayName }, tree)
    }
}

/** ARMSX2 keeps an import under way at ".import.part" until all of it is there [VERIFIED: ARMSX2 MemoryCardViewModel.kt]. */
private fun isImportPart(name: String): Boolean = name.endsWith(".import.part")

/** The PS2 serial in a card's file name, upper case ("slus-21274.ps2" -> "SLUS-21274"), or null. */
private fun serialOf(fileName: String): String? = SERIAL.find(fileName)?.value?.uppercase()

private fun Vfs.hasFile(dir: RelPath, name: String): Boolean = stat(dir.child(name)).let { it != null && !it.isDirectory && !it.isSymlink }

/** True when the pick is a PCSX2 folder card, or a save folder taken from one. */
private fun isFolderCardOrSave(source: Source): Boolean = readOrRefuse("the picked save") {
    val root = source.vfs.stat(source.root)
    root != null && root.isDirectory && !root.isSymlink &&
        (source.vfs.hasFile(source.root, SUPERBLOCK) || source.vfs.hasFile(source.root, INDEX))
}

/** True when the pick is one file the size of a PS2 card. */
private fun isCardFile(source: Source): Boolean = try {
    Ps2CardSize.classify(pickedFile(source, "a card", ::isImportPart).size) != null
} catch (e: ConvertException) {
    false
}

/** Up to [count] bytes from the start of [path]. */
private fun head(vfs: Vfs, path: RelPath, count: Int): ByteArray = vfs.openRead(path).use { input ->
    val buf = ByteArray(count)
    var n = 0
    while (n < count) {
        val read = input.read(buf, n, count - n)
        if (read < 0) break
        n += read
    }
    buf.copyOf(n)
}
