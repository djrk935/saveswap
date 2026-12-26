package dev.saveswap.core.convert.nintendo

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
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.HEX8
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.bytesText
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.currentFileSize
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.filesText
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.mismatchWarning
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.reading
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.requireKind
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.singleFile
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.sizeChangeWarning
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.sizeText
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.GciHeader
import dev.saveswap.core.parse.WiiBanner
import dev.saveswap.core.parse.u16be
import java.io.IOException
import java.util.Locale

/**
 * gc.gci: with Slot A set to a GCI folder, the default on Android [VERIFIED], Dolphin keeps each GameCube save as its own
 * file in GC/<region>/Card A/. Takes one .gci (the pick, or the only file of a picked folder) that [GciHeader.parse]
 * accepts, which includes its size matching its block count; it lands at the target path. A raw memory card is refused
 * with how to make Dolphin's Slot A setting match on both sides. Replacing a .gci that holds another save file of the
 * same game (another internal file name) asks for a second confirm.
 */
class DolphinGciConverter : Converter {
    override val id: String = ConverterIds.GC_GCI

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull {
        val (file, header) = read(source)
        val title = header.comment1?.trim()?.ifEmpty { null }
        val what = if (title != null) "GameCube save for $title (${header.gameKey})" else "GameCube save ${header.gameKey}"
        val blocks = if (header.blockCount == 1) "1 block" else "${header.blockCount} blocks"
        Detection(id, "$what, $blocks", header.gameKey, 1, file.size)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.FILE, "a GameCube .gci save")
        val (file, header) = read(source)
        val warnings = listOfNotNull(
            sizeChangeWarning(file.size, currentFileSize(target)),
            mismatchWarning(header.gameKey, target.gameKey),
            otherSaveFileWarning(header, currentHeader(target)),
        )
        return Plans.filePlan(target, Content.FromSource(source.vfs, file.path), warnings, warnings.isNotEmpty())
    }

    /** The current file's .gci header when the target exists and is one; null otherwise (Plans refuses what isn't a file). */
    private fun currentHeader(target: Target): GciHeader? = reading("the current save") {
        val current = if (target.exists) target.vfs.stat(target.path) else null
        if (current == null || current.isDirectory || current.isSymlink || current.size > GcFiles.GCI_MAX_BYTES) {
            null
        } else {
            GciHeader.parse(target.vfs.readBytes(target.path, GcFiles.GCI_MAX_BYTES))
        }
    }

    /**
     * Dolphin tells saves apart by game code, maker code and internal file name, and loads only one file per identity
     * [VERIFIED: Dolphin GCMemcardUtils.cpp HasSameIdentity, GCMemcardDirectory.cpp LoadGCI]. The same game with another
     * file name is another save of that game, so overwriting it is worth a second tap.
     */
    private fun otherSaveFileWarning(picked: GciHeader, current: GciHeader?): String? =
        if (current != null && current.gameKey == picked.gameKey && current.fileName != picked.fileName) {
            "This is ${picked.gameKey}'s save file \"${picked.fileName}\", but the file you picked on the Thor is its save " +
                "file \"${current.fileName}\"; Dolphin keeps these as two different saves."
        } else {
            null
        }

    private fun read(source: Source): Pair<Entry, GciHeader> {
        val file = singleFile(source, "one GameCube save file (.gci)")
        if (GcFiles.isRawCard(source.vfs, file)) throw ConvertException(GcFiles.CARD_FOR_GCI_FOLDER)
        val header = GcFiles.gciHeader(source.vfs, file) ?: throw ConvertException(
            "Expected a GameCube save exported by Dolphin (.gci); ${file.name} has no valid .gci header, " +
                "or its size (${bytesText(file.size)}) doesn't match it.",
        )
        return file to header
    }
}

/**
 * gc.rawcard: with Slot A set to a memory card, Dolphin keeps every GameCube save in one card image,
 * GC/MemoryCardA.<region>.raw. Takes one file (the pick, or the only file of a picked folder) of one of Dolphin's card
 * sizes, 59 to 2043 blocks, whose header gives that same size [VERIFIED: Dolphin GCMemcard.h MBIT_SIZE_MEMORY_CARD_*,
 * GCMemcard::Open, Header::CheckForErrors]. Always warns that every game on Memory Card A changes. A .gci is refused
 * with how to make Dolphin's Slot A setting match on both sides.
 */
class DolphinRawCardConverter : Converter {
    override val id: String = ConverterIds.GC_RAW_CARD

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull {
        val file = read(source)
        val blocks = file.size / GcFiles.MBIT_BYTES * 16 - 5 // Dolphin's MbitToFreeBlocks
        Detection(id, "GameCube memory card, $blocks blocks, ${sizeText(file.size)}", null, 1, file.size)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.CARD, "a GameCube memory card")
        val file = read(source)
        val warnings = listOfNotNull(EVERY_GAME, sizeChangeWarning(file.size, currentFileSize(target)))
        return Plans.filePlan(target, Content.FromSource(source.vfs, file.path), warnings, needsSecondConfirm = true)
    }

    private fun read(source: Source): Entry {
        val file = singleFile(source, "one memory card file (MemoryCardA.<region>.raw)")
        if (GcFiles.isRawCard(source.vfs, file)) return file
        if (GcFiles.gciHeader(source.vfs, file) != null) throw ConvertException(GcFiles.GCI_FOR_CARD)
        throw ConvertException(
            "Expected a Dolphin memory card file (MemoryCardA.<region>.raw); " +
                "${file.name} (${bytesText(file.size)}) isn't a card Dolphin can load.",
        )
    }

    private companion object {
        const val EVERY_GAME = "This replaces every game on Memory Card A."
    }
}

/**
 * wii.data: Dolphin keeps a Wii game's save in Wii/title/00010000/<hex8>/data [VERIFIED: Dolphin NandPaths.cpp]. Takes,
 * in this order: a <hex8> folder holding data/; a data folder holding banner.bin (named "data" or not, as when its files
 * were zipped); a tree holding exactly one .../00010000/<hex8>/data (a picked 00010000 folder counts); else a folder
 * named "data". The data folder's files replace the save. The game's name comes from banner.bin [LIKELY: design §5.8].
 */
class DolphinWiiDataConverter : Converter {
    override val id: String = ConverterIds.WII_DATA

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull {
        val save = read(source)
        val what = save.name?.let { "Wii save for $it" } ?: save.gameKey?.let { "Wii save $it" } ?: "Wii save"
        val tree = save.tree
        Detection(id, "$what, ${filesText(tree.files.size)}, ${sizeText(tree.totalBytes)}", save.gameKey, tree.files.size, tree.totalBytes)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.FOLDER, "a Wii save folder")
        val save = read(source)
        val warnings = listOfNotNull(mismatchWarning(save.gameKey, target.gameKey))
        return Plans.folderPlan(source, save.tree, target, warnings = warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    /** A picked data folder's files, its game key when the pick names the game, and the name from banner.bin. */
    private class WiiSave(val tree: SourceTree, val gameKey: String?, val name: String?)

    private fun read(source: Source): WiiSave = reading("the picked save") {
        val vfs = source.vfs
        val root = source.root
        val top = vfs.stat(root) ?: throw ConvertException("The picked item is gone: ${source.displayName}")
        if (!top.isDirectory || top.isSymlink) throw ConvertException(EXPECTED)
        // A bare "data" name comes last: a zip named data.zip can hold a whole copied NAND.
        val (data, hex) = when {
            HEX8.matches(root.name) && vfs.stat(root.child(DATA))?.let { it.isDirectory && !it.isSymlink } == true ->
                root.child(DATA) to root.name
            vfs.stat(root.child(BANNER))?.let { !it.isDirectory && !it.isSymlink } == true -> root to null
            else -> findData(source) ?: if (root.name == DATA) root to null else throw ConvertException(EXPECTED)
        }
        val tree = Plans.sourceTree(source, data)
        if (tree.files.isEmpty()) throw ConvertException("The picked Wii save folder holds no files")
        WiiSave(tree, hex?.let { TITLE_HIGH + it.uppercase(Locale.ROOT) }, bannerTitle(vfs, data.child(BANNER)))
    }

    /** The one .../00010000/<hex8>/data folder in the pick, with its <hex8>; null when there is none. */
    private fun findData(source: Source): Pair<RelPath, String>? {
        // Count path segments from the picked folder's own name, so a picked "00010000" folder matches too.
        val prefix = if (source.root.isRoot) emptyList() else listOf(source.root.name)
        val found = Plans.sourceTree(source).folders.mapNotNull { rel ->
            val s = prefix + rel.segments
            val hex = s.getOrNull(s.size - 2)
            if (s.size >= 3 && s.last() == DATA && hex != null && HEX8.matches(hex) && s[s.size - 3] == TITLE_HIGH) rel to hex else null
        }
        return when (found.size) {
            0 -> null
            1 -> source.root.resolve(found[0].first) to found[0].second
            else -> throw ConvertException(
                "The picked folder holds saves for ${found.size} Wii games (${found.joinToString { it.second }}); " +
                    "pick one game's data folder.",
            )
        }
    }

    private fun bannerTitle(vfs: Vfs, path: RelPath): String? = try {
        vfs.stat(path)?.takeIf { !it.isDirectory && !it.isSymlink }?.let { WiiBanner.title(vfs.readBytes(path, 1L shl 20)) }
    } catch (e: IOException) {
        null // only the name is lost
    }

    private companion object {
        const val DATA = "data"
        const val BANNER = "banner.bin"
        const val TITLE_HIGH = "00010000"
        const val EXPECTED = "Expected a Wii save: the data folder (with banner.bin) from Dolphin's " +
            "Wii/title/00010000/<game id>, or the <game id> folder holding it."
    }
}

/** The GameCube file checks both Dolphin GameCube converters share. */
internal object GcFiles {
    /** Bytes in one Mbit: card sizes are counted in Mbit. */
    const val MBIT_BYTES = 0x20000L

    /** Dolphin's card sizes in Mbit, 59 to 2043 free blocks [VERIFIED: Dolphin GCMemcard.h MBIT_SIZE_MEMORY_CARD_*]. */
    private val CARD_MBITS = setOf(4L, 8L, 16L, 32L, 64L, 128L)

    /** The largest .gci Dolphin loads: the header plus [GciHeader.MAX_BLOCKS] blocks. */
    const val GCI_MAX_BYTES = 0x40L + GciHeader.MAX_BLOCKS * 0x2000L

    // Menu paths [VERIFIED: Dolphin master DolphinQt MenuBar.cpp, SettingsWindow.cpp, GameCubePane.cpp, GCMemcardManager.cpp;
    // Android SettingsFragmentPresenter.kt and strings.xml]. Exporting comes first because Dolphin copies a card's saves
    // into a GCI folder only when it creates that folder [VERIFIED: EXI_DeviceMemoryCard.cpp SetupGciFolder,
    // GCMemcardDirectory.cpp MigrateFromMemcardFile].

    /** The refusal for a raw memory card picked for a .gci save (Slot A: Memory Card on the PC, GCI Folder on the Thor). */
    const val CARD_FOR_GCI_FOLDER = "This is a whole memory card file, but Dolphin on the Thor keeps each GameCube save as " +
        "its own .gci file: Slot A is set to Memory Card on your PC and to GCI Folder on the Thor. On the PC, export this " +
        "game's save with Tools › Memory Card Manager › Export as .gci and pick that file. Or set Slot A the same on both: " +
        "on the PC under Options › Configuration › GameCube › Slot A, on the Thor in Dolphin's " +
        "Settings › Config › GameCube › GameCube Slot A Device."

    /** The refusal for a .gci picked for a memory card (Slot A: GCI Folder on the PC, Memory Card on the Thor). */
    const val GCI_FOR_CARD = "This is one game's .gci save, but Dolphin on the Thor keeps GameCube saves in one memory card " +
        "file: Slot A is set to GCI Folder on your PC and to Memory Card on the Thor. Set Slot A the same on both, then " +
        "copy the save again: on the Thor in Dolphin's Settings › Config › GameCube › GameCube Slot A Device, on the PC " +
        "under Options › Configuration › GameCube › Slot A."

    /** A Dolphin card image: one of its card sizes, and the header's size field (u16 big-endian at 0x22, in Mbit) agrees. */
    fun isRawCard(vfs: Vfs, file: Entry): Boolean {
        val mbit = file.size / MBIT_BYTES
        if (file.size % MBIT_BYTES != 0L || mbit !in CARD_MBITS) return false
        val head = reading("the picked save") {
            vfs.openRead(file.path).use { input ->
                val buf = ByteArray(0x24)
                var n = 0
                while (n < buf.size) {
                    val read = input.read(buf, n, buf.size - n)
                    if (read < 0) break
                    n += read
                }
                buf.copyOf(n)
            }
        }
        return head.size == 0x24 && head.u16be(0x22).toLong() == mbit
    }

    /** The .gci header of [file], or null when it isn't a .gci Dolphin loads. */
    fun gciHeader(vfs: Vfs, file: Entry): GciHeader? =
        if (file.size > GCI_MAX_BYTES) null else GciHeader.parse(reading("the picked save") { vfs.readBytes(file.path, GCI_MAX_BYTES) })
}
