package dev.saveswap.app.feature.apply

import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.TicketField
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunStage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/** The ticket's words and gates: who may write, where focus starts, and how each outcome reads. */
class ApplyTextTest {
    private val locale = Locale.getDefault()
    private val backup = File("/storage/emulated/0/SaveSwap/Backups/eden/0100F2C0115B6000-1a2b3c4d/2026-12-25_21-14-03.zip")
    private val folder = "Backups/eden/0100F2C0115B6000-1a2b3c4d"

    @Before
    fun english() = Locale.setDefault(Locale.US)

    @After
    fun restore() = Locale.setDefault(locale)

    private fun ui(closed: ClosedState, confirmed: Boolean = false, block: ApplyBlock? = null, phase: ApplyPhase = ApplyPhase.PREVIEW) =
        ApplyUi("Replace", "Eden", emptyList(), StubInfo(folder), phase = phase, block = block, closed = closed, confirmedClosed = confirmed)

    private fun result(outcome: Outcome, kind: JobKind = JobKind.REPLACE, crash: String? = null, r: PipelineResult? = PipelineResult(outcome)) =
        resultFor("Replace", kind, folder, r, crash)

    @Test
    fun writesOnlyWhenClosedAndNothingBlocks() {
        assertTrue(ui(ClosedState.CLOSED).canAct)
        assertTrue(ui(ClosedState.ASK, confirmed = true).canAct)
        assertFalse(ui(ClosedState.ASK).canAct)
        assertFalse(ui(ClosedState.RUNNING, confirmed = true).canAct)
        assertFalse(ui(ClosedState.CHECKING).canAct)
        assertFalse(ui(ClosedState.CLOSED, block = blockNotice("Replace", "Eden", "Off", access = true)).canAct)
        assertFalse(ui(ClosedState.CLOSED, phase = ApplyPhase.WORKING).canAct)
        assertFalse(ui(ClosedState.CLOSED, phase = ApplyPhase.RESULT).canAct)
    }

    /** One change at a time: while another screen's is written, this ticket waits. */
    @Test
    fun waitsWhileAnotherChangeIsWritten() {
        assertFalse(ui(ClosedState.CLOSED).copy(busy = true).canAct)
        assertFalse(ui(ClosedState.ASK, confirmed = true).copy(busy = true).canAct)
        // The line saying so leads in place of the action it holds back; any other step still leads.
        assertEquals(ApplyLead.WAIT, waitingLead(ApplyLead.ACTION, busy = true))
        assertEquals(ApplyLead.CONFIRM, waitingLead(ApplyLead.CONFIRM, busy = true))
        assertEquals(ApplyLead.ACTION, waitingLead(ApplyLead.ACTION, busy = false))
    }

    @Test
    fun theBusyButtonSaysTheStep() {
        assertEquals("Replace", stageLabel("Replace", null))
        assertEquals("Backing up…", stageLabel("Replace", RunStage.BACKING_UP))
        assertEquals("Writing…", stageLabel("Replace", RunStage.WRITING))
    }

    @Test
    fun focusStartsOnTheStepThatClearsTheWay() {
        assertEquals(ApplyLead.SETTINGS, leadFor(blocked = true, ClosedState.RUNNING, confirmed = false))
        assertEquals(ApplyLead.NONE, leadFor(blocked = false, ClosedState.CHECKING, confirmed = false))
        assertEquals(ApplyLead.CLOSE, leadFor(blocked = false, ClosedState.RUNNING, confirmed = false))
        assertEquals(ApplyLead.CONFIRM, leadFor(blocked = false, ClosedState.ASK, confirmed = false))
        assertEquals(ApplyLead.ACTION, leadFor(blocked = false, ClosedState.ASK, confirmed = true))
        assertEquals(ApplyLead.ACTION, leadFor(blocked = false, ClosedState.CLOSED, confirmed = false))
    }

    @Test
    fun backupsReadByTheirNames() {
        assertEquals(TicketField("FROM", "Backup from Dec 25, 2026, 21:14", "2026-12-25_21-14-03.zip"), backupField(backup))
        assertEquals(TicketField("FROM", "copied.zip"), backupField(File("copied.zip")))
        assertEquals(StubInfo(folder), stubFor(folder, null))
        // Once taken, the stub names what finds the backup on disk: the folder's game key and the zip, never cut.
        assertEquals(StubInfo("0100F2C0115B6000\n2026-12-25_21-14-03.zip", "21:14", "Dec 25, 2026"), stubFor(folder, backup))
        assertEquals(StubInfo("0100F2C0115B6000\n2026-12-25_21-14-03-2.zip", "21:14", "Dec 25, 2026"), stubFor(folder, File("2026-12-25_21-14-03-2.zip")))
        assertEquals("Dark-Souls_II\n2026-12-25_21-14-03.zip", stubFor("SaveSwap/Backups/pc/Dark-Souls_II-0c1d2e3f", backup).detail)
    }

    @Test
    fun ticketPathsShortenIdsButKeepTheirEnd() {
        assertEquals(
            "0100F2C0115B6000 · nand/user/save/0000000000000000/7B1A…E8F9/0100F2C0115B6000",
            Format.displayPath("0100F2C0115B6000 · nand/user/save/0000000000000000/7B1A2C3D4E5F60718293A4B5C6D7E8F9/0100F2C0115B6000"),
        )
        assertEquals(
            "sdmc/Nintendo 3DS/0a1b…e8f9/1122…eeff/title/00040000/00055d00/data/00000001",
            Format.displayPath("sdmc/Nintendo 3DS/0a1b2c3d4e5f60718293a4b5c6d7e8f9/11223344556677889900aabbccddeeff/title/00040000/00055d00/data/00000001"),
        )
        // Only a whole 32-digit folder is shortened: not a longer one, not ids inside a name.
        val other = "SaveSwap/Backups/eden_dev.eden.eden_emulator/0100F2C0115B6000-1a2b3c4d/7B1A2C3D4E5F60718293A4B5C6D7E8F90"
        assertEquals(other, Format.displayPath(other))
        assertEquals("x7B1A2C3D4E5F60718293A4B5C6D7E8F9", Format.displayPath("x7B1A2C3D4E5F60718293A4B5C6D7E8F9"))
    }

    @Test
    fun actionIconFollowsTheJob() {
        assertEquals(Ic.file, actionIcon(JobKind.REPLACE))
        assertEquals(Ic.file, actionIcon(JobKind.ADD))
        assertEquals(Ic.undo, actionIcon(JobKind.UNDO))
        assertEquals(Ic.restore, actionIcon(JobKind.RESTORE))
    }

    @Test
    fun memoryCardsAndPlanWarningsAreStated() {
        assertEquals("Replaces the whole memory card", planWarning(JobKind.REPLACE, isCard = true, emptyList())?.title)
        assertTrue(planWarning(JobKind.REPLACE, isCard = true, emptyList())!!.body!!.startsWith("Every game saved on this card"))
        assertEquals(ApplyNotice("Puts back the whole memory card", "A. B."), planWarning(JobKind.UNDO, isCard = true, listOf("A.", "B.")))
        assertEquals(ApplyNotice("Puts back the whole memory card", "A."), planWarning(JobKind.RESTORE, isCard = true, listOf("A.")))
        assertNull(planWarning(JobKind.ADD, isCard = true, emptyList()))
        assertNull(planWarning(JobKind.REPLACE, isCard = false, emptyList()))
        assertEquals(ApplyNotice("Big change", null), planWarning(JobKind.REPLACE, isCard = false, listOf("Big change")))
        assertEquals(ApplyNotice("Big change", "More. Again."), planWarning(JobKind.ADD, isCard = false, listOf("Big change", "More.", "Again.")))
        assertEquals(
            "Big change. More. The current save is backed up first, so Undo can put it back.",
            secondLook(ApplyNotice("Big change", "More.")),
        )
        assertEquals("The current save is backed up first, so Undo can put it back.", secondLook(null))
    }

    @Test
    fun blocksNameTheirCause() {
        assertEquals(ApplyBlock("Restore needs All files access", "Why", access = true), blockNotice("Restore", "Eden", "Why", access = true))
        assertEquals(ApplyBlock("Eden is read-only here", "Why", access = false), blockNotice("Restore", "Eden", "Why", access = false))
    }

    @Test
    fun successSaysWhatChangedAndHowToGoBack() {
        val done = result(Outcome.APPLIED, r = PipelineResult(Outcome.APPLIED, backup = backup, leftovers = listOf("extra.bin")))
        assertTrue(done.success)
        assertEquals("Replaced", done.title)
        assertEquals("SaveSwap checked every file it wrote. Undo puts the old save back.", done.body)
        assertEquals(listOf("extra.bin"), done.leftovers)
        assertNull(done.historyNote)
        assertFalse(done.canRetry || done.openBackups)
        val added = resultFor("Add", JobKind.ADD, folder, PipelineResult(Outcome.APPLIED), null)
        assertEquals("Added", added.title)
        assertEquals("SaveSwap checked every file it wrote. Undo removes it again.", added.body)
        assertEquals("SaveSwap checked every file it wrote. Undo puts back the save this replaced.", result(Outcome.APPLIED, kind = JobKind.UNDO).body)
        assertEquals(result(Outcome.APPLIED, kind = JobKind.UNDO).body, result(Outcome.APPLIED, kind = JobKind.RESTORE).body)
    }

    @Test
    fun unrecordedSuccessPointsAtTheBackup() {
        val done = result(Outcome.APPLIED, r = PipelineResult(Outcome.APPLIED, backup = backup, historyFailure = "history.json is read-only"))
        assertEquals(
            "history.json is read-only. To go back, restore $folder/2026-12-25_21-14-03.zip on the Backups screen.",
            done.historyNote,
        )
    }

    @Test
    fun failuresSayWhereTheSaveStands() {
        val kept = result(Outcome.NOT_CHANGED, r = PipelineResult(Outcome.NOT_CHANGED, failure = "The disk is full"))
        assertFalse(kept.success)
        assertEquals("Nothing was changed", kept.title)
        assertEquals("The disk is full. The save is untouched.", kept.body)
        assertTrue(kept.canRetry)
        // The stub names the backup; the words stay short enough for the actions beside them.
        val keptWithBackup = result(Outcome.NOT_CHANGED, r = PipelineResult(Outcome.NOT_CHANGED, backup = backup, failure = "The disk is full"))
        assertEquals("The disk is full. The save is untouched.", keptWithBackup.body)

        val back = result(Outcome.RESTORED, r = PipelineResult(Outcome.RESTORED, backup = backup, failure = "A file didn't match"))
        assertEquals("Replace failed; the save is as it was", back.title)
        assertEquals("A file didn't match. SaveSwap put the save back from its backup and checked it.", back.body)
        assertTrue(back.canRetry)
        assertFalse(back.openBackups)

        val stuck = result(Outcome.RESTORE_FAILED, r = PipelineResult(Outcome.RESTORE_FAILED, backup = backup, failure = "Write failed", restoreFailure = "Read-only"))
        assertEquals("Replace failed, and the save couldn't be put back", stuck.title)
        assertTrue(stuck.body.contains("Putting the backup back failed too: Read-only."))
        assertTrue(stuck.body.contains("$folder/2026-12-25_21-14-03.zip"))
        assertTrue(stuck.openBackups)

        val crash = result(Outcome.APPLIED, crash = "Socket closed")
        assertEquals("Replace stopped unexpectedly", crash.title)
        assertTrue(crash.body.startsWith("Socket closed. SaveSwap can't tell whether the save changed."))
        assertTrue(crash.openBackups)
        assertEquals("Replace stopped unexpectedly", result(Outcome.APPLIED, r = null).title)
    }

    @Test
    fun wording() {
        assertEquals("Replaced", pastTense("Replace"))
        assertEquals("Restored", pastTense("Restore"))
        assertEquals("Undone", pastTense("Undo"))
        assertEquals("Done", pastTense("Copy"))
        assertEquals("Full stop.", sentence(" Full stop "))
        assertEquals("Asked?", sentence("Asked?"))
        assertEquals("", sentence(""))
        assertEquals("Replaced: Eden › Zelda", summary(result(Outcome.APPLIED), "Eden › Zelda"))
    }
}
