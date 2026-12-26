package dev.saveswap.app.feature.apply

import androidx.annotation.DrawableRes
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.TicketField
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunStage
import java.io.File

/** What a write job changes, for its wording. */
enum class JobKind { REPLACE, ADD, UNDO, RESTORE }

/** What [job] changes. */
internal fun jobKind(job: WriteJob): JobKind = when (job) {
    is WriteJob.Write -> if (job.plan.target.exists) JobKind.REPLACE else JobKind.ADD
    is WriteJob.Undo -> JobKind.UNDO
    is WriteJob.Restore -> JobKind.RESTORE
}

/** Preview (the ticket and its checks), working (the pipeline runs), result (how it ended). */
enum class ApplyPhase { PREVIEW, WORKING, RESULT }

/** Design rule 4: not checked yet, running, unknown without Shizuku (the user confirms), closed. */
enum class ClosedState { CHECKING, RUNNING, ASK, CLOSED }

/** The element the D-pad starts on; WAIT is the line saying another change is being written. */
enum class ApplyLead { NONE, ACTION, SETTINGS, CLOSE, CONFIRM, WAIT, DONE }

/** A notice's words. */
data class ApplyNotice(val title: String, val body: String?)

/** Why nothing may be written now ([access]: All files access is off; else the route is read-only). */
data class ApplyBlock(val title: String, val body: String, val access: Boolean)

/** How the write ended, in words, and what the user can do next. */
data class ApplyResult(
    val success: Boolean,
    val title: String,
    val body: String,
    val canRetry: Boolean = false,
    val openBackups: Boolean = false,
    val historyNote: String? = null,
    val leftovers: List<String> = emptyList(),
)

/** Everything the Apply screen shows, as plain data. */
data class ApplyUi(
    val action: String,
    val emulator: String,
    val fields: List<TicketField>,
    val stub: StubInfo,
    val phase: ApplyPhase = ApplyPhase.PREVIEW,
    val warning: ApplyNotice? = null,
    val block: ApplyBlock? = null,
    val closed: ClosedState = ClosedState.CHECKING,
    val confirmedClosed: Boolean = false,
    val closing: Boolean = false,
    val lead: ApplyLead = ApplyLead.NONE,
    val result: ApplyResult? = null,
    val lines: List<String> = emptyList(),
    /** The second look a plan asks for (its warnings), while that dialog is open. */
    val askSecond: String? = null,
    @param:DrawableRes val icon: Int = Ic.file,
    /** Where the write is while it runs; null until the run says. */
    val stage: RunStage? = null,
    /** The backup exists: on success, the stub opens it. */
    val hasBackup: Boolean = false,
    /** Another screen's change is being written, and this one waits for it (one at a time). */
    val busy: Boolean = false,
) {
    /** The write may start: nothing blocks it, none is being written, and the emulator is closed, by Shizuku's check or the user's word. */
    val canAct: Boolean
        get() = phase == ApplyPhase.PREVIEW && block == null && !busy &&
            (closed == ClosedState.CLOSED || (closed == ClosedState.ASK && confirmedClosed))

    /** The stub tears off only when the write succeeded. */
    val torn: Boolean get() = result?.success == true
}

/** Where the D-pad starts: the action when it can run, else the one step that clears the way. */
internal fun leadFor(blocked: Boolean, closed: ClosedState, confirmed: Boolean): ApplyLead = when {
    blocked -> ApplyLead.SETTINGS
    closed == ClosedState.CHECKING -> ApplyLead.NONE
    closed == ClosedState.RUNNING -> ApplyLead.CLOSE
    closed == ClosedState.ASK && !confirmed -> ApplyLead.CONFIRM
    else -> ApplyLead.ACTION
}

/** While another screen's change is written ([busy]), the line saying so leads in place of the action it holds back. */
internal fun waitingLead(lead: ApplyLead, busy: Boolean): ApplyLead = if (busy && lead == ApplyLead.ACTION) ApplyLead.WAIT else lead

/** The busy button's words while [action] runs: what the run says it is doing, else the action itself. */
internal fun stageLabel(action: String, stage: RunStage?): String = when (stage) {
    null -> action
    RunStage.BACKING_UP -> "Backing up…"
    RunStage.WRITING -> "Writing…"
}

/** "Dec 25, 2026, 21:14", read from a backup zip's name; null for a name in another form. */
internal fun backupWhen(file: File): String? = Format.serial(file)?.let { (time, day) -> "$day, $time" }

/** The FROM line when a backup goes back (Undo, Restore): its date and time, and its file name. */
internal fun backupField(file: File): TicketField =
    backupWhen(file)?.let { TicketField("FROM", "Backup from $it", file.name) } ?: TicketField("FROM", file.name)

/**
 * The stub: the backup folder, and once the backup exists, its serial and date and the names that find it, the
 * folder's game key and the zip ("0100F2C0115B6000", "2026-12-25_21-14-03.zip"). Backup detail prints the whole path.
 */
internal fun stubFor(backupFolder: String, backup: File?): StubInfo {
    val serial = backup?.let(Format::serial)
    val key = backupFolder.substringAfterLast('/').replace(UNIT_HASH, "")
    return StubInfo(backup?.let { "$key\n${it.name}" } ?: backupFolder, serial = serial?.first, date = serial?.second)
}

/** The hash a backup folder's name ends with, after its game key. */
private val UNIT_HASH = Regex("-[0-9a-f]{8}$")

/** The act button's icon: a write puts a file in, the same icon as the button that picked it; Undo and Restore go back. */
internal fun actionIcon(kind: JobKind): Int = when (kind) {
    JobKind.REPLACE, JobKind.ADD -> Ic.file
    JobKind.UNDO -> Ic.undo
    JobKind.RESTORE -> Ic.restore
}

/** What to say above the button: a whole memory card changes, and the plan's own warnings. */
internal fun planWarning(kind: JobKind, isCard: Boolean, warnings: List<String>): ApplyNotice? = when {
    isCard && kind != JobKind.ADD -> ApplyNotice(
        if (kind == JobKind.REPLACE) "Replaces the whole memory card" else "Puts back the whole memory card",
        warnings.joinToString(" ").ifEmpty { "Every game saved on this card changes, not only this one. The backup keeps the card as it is now." },
    )
    warnings.isNotEmpty() -> ApplyNotice(warnings.first(), warnings.drop(1).joinToString(" ").ifEmpty { null })
    else -> null
}

/** The second look's words, when the plan asks for one. */
internal fun secondLook(warning: ApplyNotice?): String =
    (listOfNotNull(warning?.title?.let(::sentence), warning?.body) + "The current save is backed up first, so Undo can put it back.")
        .joinToString(" ")

/** Why writing is off, with Settings as the way out. */
internal fun blockNotice(action: String, emulator: String, reason: String, access: Boolean): ApplyBlock =
    ApplyBlock(if (access) "$action needs All files access" else "$emulator is read-only here", reason, access)

/** "Replace" → "Replaced". */
internal fun pastTense(action: String): String = when (action.substringBefore(' ').lowercase()) {
    "replace" -> "Replaced"
    "add" -> "Added"
    "restore" -> "Restored"
    "undo" -> "Undone"
    "import" -> "Imported"
    else -> "Done"
}

/** [text] as a sentence, ending with a full stop. */
internal fun sentence(text: String): String = text.trim().let { if (it.isEmpty() || it.last() in ".!?") it else "$it." }

/**
 * The result of [action], by outcome; the ticket above it already names what went in and where. [backupFolder] is
 * where this change's backup went. [crash] is an exception the pipeline didn't turn into a result, so the state of
 * the save is unknown.
 */
internal fun resultFor(action: String, kind: JobKind, backupFolder: String, result: PipelineResult?, crash: String?): ApplyResult {
    if (result == null || crash != null) {
        return ApplyResult(
            success = false,
            title = "$action stopped unexpectedly",
            body = "${sentence(crash ?: "No result came back")} SaveSwap can't tell whether the save changed. " +
                "If it looks wrong, restore it on the Backups screen. This save's backups are in $backupFolder.",
            openBackups = true,
        )
    }
    val backup = result.backup?.let { "$backupFolder/${it.name}" }
    val failure = sentence(result.failure ?: "Something went wrong")
    return when (result.outcome) {
        Outcome.APPLIED -> ApplyResult(
            success = true,
            title = pastTense(action),
            body = "SaveSwap checked every file it wrote. " + when (kind) {
                JobKind.REPLACE -> "Undo puts the old save back."
                JobKind.ADD -> "Undo removes it again."
                JobKind.UNDO, JobKind.RESTORE -> "Undo puts back the save this replaced."
            },
            historyNote = result.historyFailure?.let {
                "${sentence(it)} To go back, restore ${backup ?: "this save's backup"} on the Backups screen."
            },
            leftovers = result.leftovers,
        )
        Outcome.NOT_CHANGED -> ApplyResult(
            success = false,
            title = "Nothing was changed",
            body = "$failure The save is untouched.",
            canRetry = true,
            leftovers = result.leftovers,
        )
        Outcome.RESTORED -> ApplyResult(
            success = false,
            title = "$action failed; the save is as it was",
            // No path: the stub above names the backup, and the words stay short enough for the actions to fit beside them.
            body = "$failure SaveSwap put the save back from its backup and checked it.",
            // The save checked out as it was before, so another try is as safe as the first.
            canRetry = true,
            leftovers = result.leftovers,
        )
        Outcome.RESTORE_FAILED -> ApplyResult(
            success = false,
            title = "$action failed, and the save couldn't be put back",
            body = "$failure Putting the backup back failed too: ${sentence(result.restoreFailure ?: "no reason given")} " +
                "The save may be half-written. The old save is safe in ${backup ?: backupFolder}: restore it on the Backups screen.",
            openBackups = true,
            leftovers = result.leftovers,
        )
    }
}

/** One snackbar line for a result the user didn't stay to see. */
internal fun summary(result: ApplyResult, toLabel: String): String = "${result.title}: $toLabel"
