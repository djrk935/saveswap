package dev.saveswap.core.convert

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.model.UnitKind

/** Converter ids. The catalog lists, per emulator, which of these it accepts (design §5.2, §5.5). */
object ConverterIds {
    const val SWITCH_EDEN = "switch.eden"
    const val N3DS_SAVE = "3ds.save"
    const val N3DS_EXTDATA = "3ds.extdata"
    const val NDS_RAW = "nds.raw"
    const val NDS_DRASTIC = "nds.drastic"
    const val WIIU_CEMU = "wiiu.cemu"
    const val GC_GCI = "gc.gci"
    const val GC_RAW_CARD = "gc.rawcard"
    const val WII_DATA = "wii.data"
    const val PS1_CARD = "ps1.card"
    const val PS2_CARD = "ps2.card"
    const val PS2_FOLDER_CARD_SAVE = "ps2.foldercard"
    const val PS3_SAVEDATA = "ps3.savedata"
    const val PSP_SAVEDATA = "psp.savedata"
    const val VITA_SAVEDATA = "vita.savedata"
    const val RETROARCH_SRM = "retroarch.srm"

    val ALL = listOf(
        SWITCH_EDEN, N3DS_SAVE, N3DS_EXTDATA, NDS_RAW, NDS_DRASTIC, WIIU_CEMU, GC_GCI, GC_RAW_CARD,
        WII_DATA, PS1_CARD, PS2_CARD, PS2_FOLDER_CARD_SAVE, PS3_SAVEDATA, PSP_SAVEDATA, VITA_SAVEDATA,
        RETROARCH_SRM,
    )
}

/**
 * What the user picked, after any zip was safely extracted. [root] is a file or a folder in [vfs].
 * Everything in it is untrusted input (safety rule 5).
 */
class Source(val vfs: Vfs, val root: RelPath, val displayName: String)

/**
 * WHOLE_UNIT: back up everything under the unit (every normal save).
 * TOUCHED_FILES: back up only the files the plan overwrites or deletes, and record the files it creates.
 * Used when the unit is a whole drive_c (Ludusavi restores, design §5.6 step 6).
 */
enum class BackupScope { WHOLE_UNIT, TOUCHED_FILES }

/**
 * Where the save goes. [path] is the unit: a folder for [UnitKind.FOLDER], a file for FILE and CARD.
 * [exists] is false when the Thor has no save for this game yet ("add" mode, design §5.4).
 * [options] carries per-target choices, e.g. "drastic.form" = "footer" | "raw".
 * [root] identifies the data root [path] is relative to (the app passes its absolute path), so the same path in two
 * roots keeps two sets of backups; null when unknown (tests, and backups made before roots were recorded).
 */
class Target(
    val vfs: Vfs,
    val emulatorId: String,
    val kind: UnitKind,
    val path: RelPath,
    val exists: Boolean,
    val gameKey: String?,
    val options: Map<String, String> = emptyMap(),
    val backupScope: BackupScope = BackupScope.WHOLE_UNIT,
    val root: String? = null,
)

/** What a converter recognised in a source. [summary] is shown to the user, e.g. "Ryujinx save, 14 files, 12.6 MB". */
class Detection(
    val converterId: String,
    val summary: String,
    val gameKey: String?,
    val fileCount: Int,
    val totalBytes: Long,
)

/** The bytes of one planned file. */
sealed interface Content {
    /** [length] < 0 means "to the end of the file". */
    class FromSource(val vfs: Vfs, val path: RelPath, val offset: Long = 0, val length: Long = -1) : Content

    class Bytes(val data: ByteArray) : Content

    class Concat(val parts: List<Content>) : Content
}

class FileWrite(val dst: RelPath, val content: Content)

/**
 * The exact change to one unit, computed before anything is written (design §5.4 step 3).
 * Order of execution: [deletes], then [mkdirs] (parents first), then [writes]. Every write and delete
 * is inside [Target.path]. [mkdirs] may also hold missing ancestors of a unit that doesn't exist yet
 * (a new game's folder chain); everything else in [mkdirs] is inside a FOLDER unit.
 * [unitEntries] is what an existing FOLDER unit held when the plan was made: the path of every file and folder
 * under it, folders ending in '/' ([Plans.folderPlan] fills it). A write refuses the plan when the unit no longer
 * holds exactly these. Null when the plan doesn't depend on it (a new unit, or a file rewritten whole).
 */
class WritePlan(
    val target: Target,
    val deletes: List<RelPath>,
    val mkdirs: List<RelPath>,
    val writes: List<FileWrite>,
    val warnings: List<String>,
    val needsSecondConfirm: Boolean,
    val unitEntries: Set<String>? = null,
) {
    /** Throws [ConvertException] when the plan would touch anything outside the unit, or writes nothing. */
    fun validate() {
        val unit = target.path
        if (writes.isEmpty()) throw ConvertException("Nothing to write")
        for (w in writes) {
            val ok = if (target.kind == UnitKind.FOLDER) w.dst.isInside(unit) && w.dst != unit else w.dst == unit
            if (!ok) throw ConvertException("Planned write outside the save: ${w.dst}")
        }
        for (d in mkdirs) {
            val insideFolderUnit = target.kind == UnitKind.FOLDER && d.isInside(unit)
            val missingAncestor = !target.exists && unit.isInside(d) && d != unit && !d.isRoot
            if (!insideFolderUnit && !missingAncestor) throw ConvertException("Planned folder outside the save: $d")
        }
        for (d in deletes) {
            if (target.kind != UnitKind.FOLDER || !d.isInside(unit) || d == unit) {
                throw ConvertException("Planned delete outside the save: $d")
            }
        }
        if (writes.map { it.dst }.toSet().size != writes.size) throw ConvertException("Two planned writes to the same file")
    }
}

/** A user-facing refusal: the source can't go to this target (empty, wrong size, unknown format...). */
class ConvertException(message: String) : Exception(message)

/** Turns a picked source into exactly what one kind of target expects (design §5.5). */
interface Converter {
    val id: String

    /** Null when the source isn't something this converter understands. Must not throw for unrecognised input. */
    fun detect(source: Source): Detection?

    /** The exact plan for [target]. Throws [ConvertException] with a user-facing message when it can't be done. */
    fun plan(source: Source, target: Target): WritePlan
}
