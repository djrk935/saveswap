package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Vfs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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

    /**
     * A step failed and the restore failed too, or the run was cut short ([SavePipeline.settleInterrupted]): the save
     * may be half-written, and its backup ([PipelineResult.backup], [HistoryEntry.backupPath]) holds it as it was.
     */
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

/** Where a run is, for the screen. */
enum class RunStage {
    /** Taking and checking the backup; nothing is written yet. */
    BACKING_UP,

    /** The backup is verified and the run is on record in pending.json; the save is being written. */
    WRITING,
}

/**
 * Hears each [RunStage] a run enters, on the caller's thread: [backup] is the verified backup zip from
 * [RunStage.WRITING] on, else null. It must not throw: a throw stops the run where it is, as if the process died.
 */
fun interface RunListener {
    fun stage(stage: RunStage, backup: File?)
}

/**
 * The one way SaveSwap changes a save (design §5.4 steps 5 to 9, §5.7, safety rules 1, 2 and 6): back up, write,
 * verify, restore on any failure, record. Backups, history.json and pending.json live in [saveSwapDir]
 * (/storage/emulated/0/SaveSwap on the device); backups are unpacked into new folders under [cacheDir] to restore.
 * Times come from [clock], in its zone. Files up to [hashCap] bytes are checked by SHA-256 after writing, bigger ones
 * by size. The emulator must be closed (step 4) before any call: that check is the app's. Runs never overlap, even
 * through two pipelines in one process: a second one waits for the first to end.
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

    /** SaveSwap/pending.json: the history line of the run that is writing, until that line is recorded. */
    private val pending = File(saveSwapDir, "pending.json")

    /**
     * Replaces a save, or adds one when [WritePlan.target] doesn't exist yet: validates [plan] again, refuses it when the
     * unit no longer holds its [WritePlan.unitEntries], backs up per [BackupStore]'s rules (an add records the empty
     * state), runs the deletes, folders and writes, verifies them, restores from the backup after any failure from the
     * first change on, and records the outcome. [sourceName] is the picked item's name, for the backup and the history;
     * [listener] hears each [RunStage]. The plan's sources must stay readable until this returns.
     */
    fun write(plan: WritePlan, sourceName: String, listener: RunListener = RunListener { _, _ -> }): PipelineResult {
        try {
            plan.validate()
        } catch (e: ConvertException) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = e.message)
        }
        val target = plan.target
        if (plan.unitEntries != null && target.exists) {
            val now = try {
                Plans.unitEntries(target.vfs, target.path)
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "Can't read the current save, so nothing was written: ${describe(e)}")
            }
            if (now != plan.unitEntries) {
                return PipelineResult(
                    Outcome.NOT_CHANGED,
                    failure = "This save changed after the preview was made, so nothing was written. Pick the new save again.",
                )
            }
        }
        val action = if (target.exists) HistoryAction.REPLACE else HistoryAction.ADD
        return run(action, target, Change(plan.deletes, plan.mkdirs, plan.writes), sourceName, listener)
    }

    /**
     * Undoes the last change to [target]'s unit (found by its emulator, data root, path and game key) by putting back
     * [undoCandidate] through [restore]'s steps, [listener] hearing each [RunStage]. Undoing again puts back the state
     * this undo replaced, since that was backed up first.
     */
    fun undo(target: Target, listener: RunListener = RunListener { _, _ -> }): PipelineResult {
        val (pick, why) = findUndo(target)
        if (pick == null) return PipelineResult(Outcome.NOT_CHANGED, failure = why)
        if (pick.manifest == null) {
            return PipelineResult(Outcome.NOT_CHANGED, failure = "The backup to go back to can't be read (${pick.problem}); choose one on the Backups screen")
        }
        return restore(target.vfs, pick.file, HistoryAction.UNDO, target, target.root, listener)
    }

    /**
     * The backup [undo] puts back for [target], or null when there is none: the one taken before the newest change to
     * that unit in the history (design §5.4 step 9), where a change is a replace, add, restore or undo that was
     * applied, or that failed and whose own restore failed too (as does a run cut short, once [settleInterrupted] has
     * recorded it). A write that failed and was restored changed nothing, so it is skipped: its backup equals the
     * current save. With no change in the history (history.json lost), the newest backup of the unit. Null when that
     * change's backup was deleted: the Backups screen still lists the rest.
     */
    fun undoCandidate(target: Target): BackupInfo? = findUndo(target).first

    private fun findUndo(target: Target): Pair<BackupInfo?, String> {
        val unitId = BackupStore.unitId(target.path, target.gameKey, target.root)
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
     * (the Vfs of that backup's emulator, rooted at the data root [root] identifies, like [Target.root]; the unit comes
     * from the manifest, which must name the emulator and unit folders the zip sits in). A backup whose manifest names
     * another data root than [root] is refused; one made before roots were recorded names none. The current state is
     * backed up first and the restore runs through [write]'s steps, [listener] hearing each [RunStage]. A whole-unit
     * backup makes the unit equal to it; any other backup undoes its one change: it rewrites the files it holds and
     * deletes what that change created, inside the unit only.
     */
    fun restore(vfs: Vfs, backup: File, root: String? = null, listener: RunListener = RunListener { _, _ -> }): PipelineResult =
        restore(vfs, backup, HistoryAction.RESTORE, null, root, listener)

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
            m?.unitPath, info.unitId, m?.kind, m?.gameKey, null, info.path, Outcome.APPLIED, m?.root,
        )
        return PipelineResult(Outcome.APPLIED, historyFailure = record(entry))
    }

    /**
     * Settles a run cut short between its first change and its history line, as when the process died. When
     * pending.json holds that run's line (its result RESTORE_FAILED: the save may be half-written, and the run's backup
     * holds it as it was), appends it to the history unless a line with its id is there already, deletes pending.json
     * and returns the line. Null when there is none, and when pending.json can't be read, which leaves it in place.
     * Throws [IOException] when the history can't be read or written, or pending.json can't be deleted. For app start;
     * every run settles first too. Waits while a run goes on, so a live run is never taken for a cut-short one.
     */
    fun settleInterrupted(): HistoryEntry? {
        synchronized(runLock) {
            val entry = readPending() ?: return null
            // Its real line is there when the process died after recording the result but before deleting the journal.
            val recorded = history.read().entries.any { it.id == entry.id }
            if (!recorded) history.append(entry)
            if (!pending.delete() && pending.exists()) throw IOException("Can't delete ${pending.path}")
            return entry.takeUnless { recorded }
        }
    }

    private fun restore(vfs: Vfs, zip: File, action: HistoryAction, expected: Target?, root: String?, listener: RunListener): PipelineResult {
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
            if (root != null && m.root != null && root != m.root) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} is a backup of the save in ${m.root}, not the one in $root, so it isn't used")
            }
            if (safeName(m.emulatorId) != emulatorFolder.name || BackupStore.unitId(b.unit, m.gameKey, m.root) != unitFolder.name) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} names another save than the folder it sits in, so it isn't used")
            }
            if (b.isSnapshot && b.unit.isRoot) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "${zip.name} names the emulator's whole folder as the save, so it isn't used")
            }
            val (target, restore) = try {
                val target = Target(
                    vfs, m.emulatorId, m.kind, b.unit, vfs.stat(b.unit) != null, m.gameKey,
                    backupScope = if (b.isSnapshot) BackupScope.WHOLE_UNIT else BackupScope.TOUCHED_FILES,
                    root = root ?: m.root,
                )
                target to restoreChange(vfs, b)
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "Can't restore ${zip.name}: ${describe(e)}")
            }
            if (restore.change.isEmpty) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "Nothing to change: the save already matches ${zip.name}", leftovers = restore.leftovers)
            }
            return run(action, target, restore.change, backups.relative(zip), listener, restore.leftovers)
        }
    }

    private fun run(
        action: HistoryAction,
        target: Target,
        change: Change,
        sourceName: String,
        listener: RunListener,
        leftovers: List<String> = emptyList(),
    ): PipelineResult {
        synchronized(runLock) {
            try {
                settleInterrupted()
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "A change that was cut short can't be recorded, so nothing was written: ${describe(e)}")
            }
            // Left by settleInterrupted because it can't be read: never overwritten, since it may be the only record of a run.
            if (pending.exists()) {
                return PipelineResult(
                    Outcome.NOT_CHANGED,
                    failure = "${pending.path} can't be read, so nothing was written. Move it out of the SaveSwap folder, then try again.",
                )
            }
            listener.stage(RunStage.BACKING_UP, null)
            val backup = try {
                backups.backUp(target, change, sourceName)
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, failure = "No verified backup, so nothing was written: ${describe(e)}")
            }
            // On record as failed before the first change: if the process dies from here on, settleInterrupted records it.
            val started = HistoryEntry(
                UUID.randomUUID().toString(), isoNow(clock), action, target.emulatorId, target.path.value,
                BackupStore.unitId(target.path, target.gameKey, target.root), target.kind, target.gameKey, sourceName, backup.path,
                Outcome.RESTORE_FAILED, target.root,
            )
            try {
                writePending(started)
            } catch (e: Exception) {
                return PipelineResult(Outcome.NOT_CHANGED, backup.file, failure = "Can't record this change before writing it, so nothing was written: ${describe(e)}")
            }
            listener.stage(RunStage.WRITING, backup.file)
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
            val historyFailure = record(started.copy(result = result.outcome))
            pending.delete()
            return result.copy(historyFailure = historyFailure)
        }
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

    /** Writes [entry] as pending.json, whole or not at all: into a synced file beside it, then renamed over it. */
    private fun writePending(entry: HistoryEntry) {
        val tmp = File(pending.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(PipelineJson.encodeToString(HistoryEntry.serializer(), entry).toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        Files.move(tmp.toPath(), pending.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** pending.json's line; null when there is none, or it isn't a history line of at most 64 KiB. */
    private fun readPending(): HistoryEntry? {
        if (!pending.isFile || pending.length() > MAX_PENDING_BYTES) return null
        return try {
            PipelineJson.decodeFromString(HistoryEntry.serializer(), pending.readText())
        } catch (e: Exception) {
            null
        }
    }

    private fun describe(e: Throwable) = e.message ?: e.javaClass.simpleName

    /** Defaults. */
    companion object {
        /** Written files up to this size are read back and checked by SHA-256 (design §5.4 step 7). */
        const val DEFAULT_HASH_CAP: Long = 64L shl 20
    }
}

private const val MAX_PENDING_BYTES = 64 * 1024

// One lock for the process, not per pipeline: a relaunched app builds a new pipeline while the old one's run goes on.
private val runLock = Any()
