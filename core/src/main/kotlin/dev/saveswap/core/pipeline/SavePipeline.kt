package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Vfs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.time.Clock
import java.util.UUID

/** How a pipeline call ended; history.json stores it as the [SerialName]. */
@Serializable
enum class Outcome {
    /** Written and verified. */
    @SerialName("applied") APPLIED,

    /** Stopped before the first change: the save is as it was. */
    @SerialName("not-changed") NOT_CHANGED,

    /** A step failed after the first change; the save was restored from the backup and the restore verified. */
    @SerialName("restored") RESTORED,

    /** A step failed and the restore failed too: the save may be half-written, and [PipelineResult.backup] holds it. */
    @SerialName("restore-failed") RESTORE_FAILED,
}

/**
 * What a pipeline call did, for the UI.
 * @property backup the verified backup taken before the change, null when none was taken; after
 *   [Outcome.RESTORE_FAILED] it is the copy to recover by hand.
 * @property failure why the change failed, or why it didn't start.
 * @property restoreFailure why the automatic restore failed.
 * @property leftovers what undoing an add (or restoring after a failed one) left in place, each with the reason:
 *   folders it created outside the save, and folders still holding files it didn't create.
 * @property historyFailure set when the change happened but its history line couldn't be written.
 */
data class PipelineResult(
    val outcome: Outcome,
    val backup: File? = null,
    val failure: String? = null,
    val restoreFailure: String? = null,
    val leftovers: List<String> = emptyList(),
    val historyFailure: String? = null,
)

/**
 * The one way SaveSwap changes a save (design §5.4 steps 5 to 9, §5.7, safety rules 1, 2 and 6): back up, write,
 * verify, restore on any failure, record. Backups and history.json live in [saveSwapDir]
 * (/storage/emulated/0/SaveSwap on the device); backups are unpacked into new folders under [cacheDir] to restore.
 * Times come from [clock], in its zone. Files up to [hashCap] bytes are checked by SHA-256 after writing, bigger ones
 * by size. The emulator must be closed (step 4) before any call: that check is the app's.
 */
class SavePipeline(
    saveSwapDir: File,
    private val cacheDir: File,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val hashCap: Long = DEFAULT_HASH_CAP,
) {
    /** The backups and exports. */
    val backups = BackupStore(saveSwapDir, clock)

    /** SaveSwap/history.json. */
    val history = History(File(saveSwapDir, "history.json"))

    /**
     * Replaces a save, or adds one when [WritePlan.target] doesn't exist yet: validates [plan] again, backs up per
     * [BackupStore]'s rules (an add records the empty state), runs the deletes, folders and writes, verifies them,
     * restores from the backup after any failure from the first change on, and records the outcome. [sourceName] is
     * the picked item's name, for the backup and the history. The plan's sources must stay readable until this returns.
     */
    fun write(plan: WritePlan, sourceName: String): PipelineResult {
        try {
            plan.validate()
        } catch (e: ConvertException) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = e.message)
        }
        val action = if (plan.target.exists) HistoryAction.REPLACE else HistoryAction.ADD
        return run(action, plan.target, Change(plan.deletes, plan.mkdirs, plan.writes), sourceName)
    }

    /**
     * Undoes the last change to [target]'s unit (found by its emulator, path and game key) by putting back
     * [undoCandidate] through [restore]'s steps. Undoing again puts back the state this undo replaced, since that was
     * backed up first.
     */
    fun undo(target: Target): PipelineResult {
        val (pick, why) = findUndo(target)
        if (pick == null) return PipelineResult(Outcome.NOT_CHANGED, failure = why)
        if (pick.manifest == null) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = "The backup to go back to can't be read (${pick.problem}); choose one on the Backups screen")
        }
        return restore(target.vfs, pick.file, HistoryAction.UNDO, target)
    }

    /**
     * The backup [undo] puts back for [target], or null when there is none: the one taken before the newest change to
     * that unit in the history (design §5.4 step 9), where a change is a replace, add, restore or undo that was
     * applied, or that failed and whose own restore failed too. A write that failed and was restored changed nothing,
     * so it is skipped: its backup equals the current save. With no change in the history (history.json lost), the
     * newest backup of the unit. Null when that change's backup was deleted: the Backups screen still lists the rest.
     */
    fun undoCandidate(target: Target): BackupInfo? = findUndo(target).first

    private fun findUndo(target: Target): Pair<BackupInfo?, String> {
        val unitId = BackupStore.unitId(target.path, target.gameKey)
        val zips = backups.list(target.emulatorId, unitId)
        if (zips.isEmpty()) return null to "There is no backup of this save to go back to"
        val entries = try {
            history.read().entries
        } catch (e: IOException) {
            emptyList()
        }
        val last = entries.lastOrNull {
            it.emulatorId == target.emulatorId && it.unitId == unitId && it.action != HistoryAction.DELETE_BACKUP &&
                (it.result == Outcome.APPLIED || it.result == Outcome.RESTORE_FAILED) && it.backupPath != null
        } ?: return zips.first() to ""
        val pick = zips.firstOrNull { it.path == last.backupPath }
            ?: return null to "The backup taken before the last change (${last.backupPath}) is gone; choose another one on the Backups screen"
        return pick to ""
    }

    /**
     * Puts the backup zip [backup], one of [BackupStore.list]'s, back into the save it was taken from, through [vfs]
     * (the Vfs of that backup's emulator, rooted where it was when the backup was taken; the unit comes from the
     * manifest, which must name the emulator and unit folders the zip sits in). The current state is backed up first
     * and the restore runs through [write]'s steps. A whole-unit backup makes the unit equal to it; any other backup
     * undoes its one change: it rewrites the files it holds and deletes what that change created, inside the unit only.
     */
    fun restore(vfs: Vfs, backup: File): PipelineResult = restore(vfs, backup, HistoryAction.RESTORE, null)

    /** Deletes one backup zip from the Backups folder on the user's explicit request, and records it in the history. */
    fun deleteBackup(backup: File): PipelineResult {
        val info = try {
            backups.delete(backup)
        } catch (e: Exception) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = "Not deleted: ${describe(e)}")
        }
        val m = info.manifest
        val entry = HistoryEntry(
            UUID.randomUUID().toString(), isoNow(clock), HistoryAction.DELETE_BACKUP, m?.emulatorId ?: info.emulatorId,
            m?.unitPath, info.unitId, m?.kind, m?.gameKey, null, info.path, Outcome.APPLIED,
        )
        return PipelineResult(Outcome.APPLIED, historyFailure = record(entry))
    }

    private fun restore(vfs: Vfs, zip: File, action: HistoryAction, expected: Target?): PipelineResult {
        // The zip and its manifest sit on shared storage: only a backup in its own unit's folder is used.
        val (emulatorFolder, unitFolder) = backups.placeOf(zip)
            ?: return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} is not a backup in ${backups.backupsDir.name}")
        val opened = try {
            openBackup(zip, cacheDir)
        } catch (e: Exception) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = "Can't use ${zip.name}: ${describe(e)}")
        }
        opened.use { b ->
            val m = b.manifest
            if (expected != null && (m.emulatorId != expected.emulatorId || b.unit != expected.path || m.kind != expected.kind)) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} is a backup of another save")
            }
            if (safeName(m.emulatorId) != emulatorFolder.name || BackupStore.unitId(b.unit, m.gameKey) != unitFolder.name) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} names another save than the folder it sits in, so it isn't used")
            }
            if (b.isSnapshot && b.unit.isRoot) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} names the emulator's whole folder as the save, so it isn't used")
            }
            val (target, restore) = try {
                val target = Target(
                    vfs, m.emulatorId, m.kind, b.unit, vfs.stat(b.unit) != null, m.gameKey,
                    backupScope = if (b.isSnapshot) BackupScope.WHOLE_UNIT else BackupScope.TOUCHED_FILES,
                )
                target to restoreChange(vfs, b)
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "Can't restore ${zip.name}: ${describe(e)}")
            }
            if (restore.change.isEmpty) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "Nothing to change: the save already matches ${zip.name}", leftovers = restore.leftovers)
            }
            return run(action, target, restore.change, backups.relative(zip), restore.leftovers)
        }
    }

    private fun run(action: HistoryAction, target: Target, change: Change, sourceName: String, leftovers: List<String> = emptyList()): PipelineResult {
        val backup = try {
            backups.backUp(target, change, sourceName)
        } catch (e: Exception) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = "No verified backup, so nothing was written: ${describe(e)}")
        }
        val failure = try {
            applyChange(target.vfs, target.path, change, hashCap)
            null
        } catch (e: Throwable) { // Errors too: any failure once the save may be half-written must reach the restore
            describe(e)
        }
        val result = if (failure == null) {
            PipelineResult(Outcome.APPLIED, backup.file, leftovers = leftovers)
        } else {
            val (restoreFailure, left) = recover(target.vfs, backup.file)
            PipelineResult(if (restoreFailure == null) Outcome.RESTORED else Outcome.RESTORE_FAILED, backup.file, failure, restoreFailure, left)
        }
        val entry = HistoryEntry(
            UUID.randomUUID().toString(), isoNow(clock), action, target.emulatorId, target.path.value,
            BackupStore.unitId(target.path, target.gameKey), target.kind, target.gameKey, sourceName, backup.path, result.outcome,
        )
        return result.copy(historyFailure = record(entry))
    }

    /** Restores the unit from [zip] and verifies it; returns why that failed (null when it worked) and what it left. */
    private fun recover(vfs: Vfs, zip: File): Pair<String?, List<String>> = try {
        openBackup(zip, cacheDir).use { b ->
            val restore = restoreChange(vfs, b)
            applyChange(vfs, b.unit, restore.change, hashCap)
            null to restore.leftovers
        }
    } catch (e: Throwable) {
        describe(e) to emptyList()
    }

    private fun record(entry: HistoryEntry): String? = try {
        history.append(entry)
        null
    } catch (e: Exception) {
        "Not recorded in the history: ${describe(e)}"
    }

    private fun describe(e: Throwable) = e.message ?: e.javaClass.simpleName

    /** Defaults. */
    companion object {
        /** Written files up to this size are read back and checked by SHA-256 (design §5.4 step 7). */
        const val DEFAULT_HASH_CAP: Long = 64L shl 20
    }
}
