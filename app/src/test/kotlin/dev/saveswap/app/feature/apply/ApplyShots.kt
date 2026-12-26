package dev.saveswap.app.feature.apply

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.requestFocus
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.TicketField
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

/** The Replace ticket at both Thor sizes: preview and its gates, working, and each way it can end. */
class ApplyShots : ShotTest() {
    @Test
    fun preview() = shoot("apply-preview") { Screen(replace) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun previewLarge() = shoot("apply-preview") { Screen(replace) }

    /** The D-pad starts on Replace. */
    @Test
    fun previewFocus() = shoot("apply-preview-focus", keyboard = true, act = {
        compose.onNode(hasText("Replace") and hasClickAction()).requestFocus()
        compose.onNode(hasText("Replace") and hasClickAction()).assertIsFocused()
    }) { Screen(replace) }

    @Test
    fun checking() = shoot("apply-checking") { Screen(replace.copy(closed = ClosedState.CHECKING, lead = ApplyLead.NONE)) }

    @Test
    fun confirm() = shoot("apply-confirm") { Screen(confirm) }

    /** Android 13's largest system text size. */
    @Test
    @Config(fontScale = 1.3f)
    fun confirmLargestText() = shoot("apply-confirm-largest-text") { Screen(confirm) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun confirmLarge() = shoot("apply-confirm") { Screen(confirm) }

    /** Ticked, then down to Replace: on the small screen the column scrolls to it. */
    @Test
    fun confirmFocus() = shoot("apply-confirm-focus", keyboard = true, act = {
        compose.onNode(hasText("Replace") and hasClickAction()).requestFocus()
        compose.onNode(hasText("Replace") and hasClickAction()).assertIsFocused()
    }) { Screen(confirm.copy(confirmedClosed = true)) }

    @Test
    fun running() = shoot("apply-running") { Screen(replace.copy(closed = ClosedState.RUNNING, lead = ApplyLead.CLOSE)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun runningLarge() = shoot("apply-running") { Screen(replace.copy(closed = ClosedState.RUNNING, lead = ApplyLead.CLOSE)) }

    /** No All files access: no backup, so no write. */
    @Test
    fun blocked() = shoot("apply-blocked") {
        Screen(replace.copy(block = blockNotice("Replace", "Eden", ACCESS_REASON, access = true), lead = ApplyLead.SETTINGS))
    }

    /** An unchecked route: read-only. */
    @Test
    fun readOnly() = shoot("apply-readonly") {
        Screen(replace.copy(block = blockNotice("Replace", "Eden", READ_ONLY_REASON, access = false), lead = ApplyLead.SETTINGS))
    }

    @Test
    fun card() = shoot("apply-card") { Screen(card) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun cardLarge() = shoot("apply-card") { Screen(card) }

    @Test
    fun lines() = shoot("apply-lines") { Screen(ludusavi, title = "Restore", subtitle = "GameHub Lite / BannerHub") }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun linesLarge() = shoot("apply-lines") { Screen(ludusavi, title = "Restore", subtitle = "GameHub Lite / BannerHub") }

    /** Each line is a stop for the D-pad, so the column scrolls down to the list. */
    @Test
    fun linesFocus() = shoot("apply-lines-focus", keyboard = true, act = {
        val row = isFocusable() and hasAnyChild(hasText("GraphicsConfig.xml", substring = true))
        compose.onNode(row).requestFocus()
        compose.onNode(row).assertIsFocused()
    }) { Screen(ludusavi, title = "Restore", subtitle = "GameHub Lite / BannerHub") }

    @Test
    fun working() = shoot("apply-working") { Screen(replace.copy(phase = ApplyPhase.WORKING, lead = ApplyLead.NONE)) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun workingLarge() = shoot("apply-working") { Screen(replace.copy(phase = ApplyPhase.WORKING, lead = ApplyLead.NONE)) }

    @Test
    fun done() = shoot("apply-done") { Screen(done, openEmulator = true) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun doneLarge() = shoot("apply-done") { Screen(done, openEmulator = true) }

    @Test
    fun notChanged() = shoot("apply-not-changed") {
        Screen(ended(PipelineResult(Outcome.NOT_CHANGED, failure = "Eden is running. Close it, then try again."), torn = false))
    }

    @Test
    fun restored() = shoot("apply-restored") {
        Screen(ended(PipelineResult(Outcome.RESTORED, backup = BACKUP, failure = "Can't write 0000000002: No space left on device"), torn = false))
    }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun restoredLarge() = shoot("apply-restored") {
        Screen(ended(PipelineResult(Outcome.RESTORED, backup = BACKUP, failure = "Can't write 0000000002: No space left on device"), torn = false))
    }

    /** With the D-pad, focus lands on Done, and the small screen scrolls to it. */
    @Test
    fun restoredFocus() = shoot("apply-restored-focus", keyboard = true, act = {
        compose.onNode(hasText("Done") and hasClickAction()).assertIsFocused()
    }) {
        Screen(ended(PipelineResult(Outcome.RESTORED, backup = BACKUP, failure = "Can't write 0000000002: No space left on device"), torn = false))
    }

    /** Up from Done: the ticket is a stop, so the D-pad scrolls FROM back into view. */
    @Test
    fun restoredTicketFocus() = shoot("apply-restored-ticket-focus", keyboard = true, act = {
        compose.onNode(isFocusable() and hasText("FROM")).requestFocus()
        compose.onNode(isFocusable() and hasText("FROM")).assertIsFocused()
    }) {
        Screen(ended(PipelineResult(Outcome.RESTORED, backup = BACKUP, failure = "Can't write 0000000002: No space left on device"), torn = false))
    }

    @Test
    fun restoreFailed() = shoot("apply-restore-failed") {
        Screen(
            ended(
                PipelineResult(
                    Outcome.RESTORE_FAILED,
                    backup = BACKUP,
                    failure = "Can't write 0000000002: No space left on device",
                    restoreFailure = "Can't write 0000000001: No space left on device",
                ),
                torn = false,
            ),
        )
    }

    /** Recorded nowhere: the result warns that Undo may not find the change. */
    @Test
    fun unrecorded() = shoot("apply-done-unrecorded") {
        Screen(
            ended(
                PipelineResult(Outcome.APPLIED, backup = BACKUP, historyFailure = "Not recorded in the history: history.json is read-only"),
                torn = true,
            ),
            openEmulator = true,
        )
    }

    @Test
    fun undo() = shoot("apply-undo") { Screen(undo, title = "Undo") }

    /** The second look a plan with warnings asks for; the shot holds only the dialog. */
    @Test
    fun secondLook() = shoot("apply-second-look", keyboard = true) { Screen(card.copy(askSecond = secondLook(card.warning))) }
}

private const val ACCESS_REASON =
    "SaveSwap backs up every save before it changes it, in SaveSwap/Backups on this Thor. Turn on All files access in Settings first."
private const val READ_ONLY_REASON =
    "SaveSwap hasn't been checked with Eden on a Thor yet, so here it only reads and exports. " +
        "To test it, turn on \"Write through unchecked routes\" in Settings. Every write is still backed up first."
private const val FOLDER = "SaveSwap/Backups/eden_dev.eden.eden_emulator/0100F2C0115B6000-1a2b3c4d"
private val BACKUP = File("/storage/emulated/0/$FOLDER/2026-12-25_21-14-03.zip")

private val replace = ApplyUi(
    action = "Replace",
    emulator = "Eden",
    fields = listOf(
        TicketField("FROM", "0100F2C0115B6000.zip", "Ryujinx save · 14 files · 12.6 MB"),
        TicketField(
            "TO",
            "Eden › Player › The Legend of Zelda: Tears of the Kingdom",
            "0100F2C0115B6000 · nand/user/save/0000000000000000/7B1A2C3D4E5F60718293A4B5C6D7E8F9/0100F2C0115B6000",
        ),
    ),
    stub = StubInfo(FOLDER),
    closed = ClosedState.CLOSED,
    lead = ApplyLead.ACTION,
)

private val confirm = replace.copy(closed = ClosedState.ASK, lead = ApplyLead.CONFIRM)

private val card = ApplyUi(
    action = "Replace",
    emulator = "NetherSX2",
    fields = listOf(
        TicketField("FROM", "Mcd001.ps2", "PS2 memory card · 8.0 MB"),
        TicketField("TO", "NetherSX2 › Mcd001.ps2", "Mcd001.ps2 · memcards/Mcd001.ps2"),
    ),
    stub = StubInfo("SaveSwap/Backups/nethersx2/Mcd001.ps2-5e6f7a8b"),
    warning = planWarning(JobKind.REPLACE, isCard = true, warnings = listOf("The new file is 8,650,752 bytes, but the current one is 8,388,608 bytes.")),
    closed = ClosedState.ASK,
    confirmedClosed = true,
    lead = ApplyLead.CONFIRM,
)

private val ludusavi = ApplyUi(
    action = "Restore",
    emulator = "GameHub Lite / BannerHub",
    fields = listOf(
        TicketField("FROM", "ELDEN RING (Ludusavi backup)", "Backup of Dec 24, 21:03 · 3 files · 26.1 MB"),
        TicketField("TO", "GameHub Lite / BannerHub › Elden Ring", "ELDEN RING · drive_c"),
    ),
    stub = StubInfo("SaveSwap/Backups/gamehub-lite_gamehub.lite/ELDEN_RING-0c1d2e3f"),
    warning = planWarning(JobKind.REPLACE, isCard = false, warnings = listOf("1 item(s) in the backup are not restored; see the list")),
    closed = ClosedState.CLOSED,
    lead = ApplyLead.ACTION,
    lines = listOf(
        "C:/Users/<you>/AppData/Roaming/EldenRing/76561198000000000/ER0000.sl2 → " +
            "drive_c/users/steamuser/AppData/Roaming/EldenRing/76561198000000000/ER0000.sl2",
        "C:/Users/<you>/AppData/Roaming/EldenRing/76561198000000000/ER0000.sl2.bak → " +
            "drive_c/users/steamuser/AppData/Roaming/EldenRing/76561198000000000/ER0000.sl2.bak",
        "C:/Users/<you>/AppData/Roaming/EldenRing/GraphicsConfig.xml → drive_c/users/steamuser/AppData/Roaming/EldenRing/GraphicsConfig.xml",
        "Skipped: 1 registry entry (not supported in v1)",
    ),
)

private val undo = ApplyUi(
    action = "Undo",
    emulator = "Eden",
    fields = listOf(
        backupField(File("/storage/emulated/0/$FOLDER/2026-12-24_08-30-12.zip")),
        replace.fields[1],
    ),
    stub = StubInfo(FOLDER),
    closed = ClosedState.CLOSED,
    lead = ApplyLead.ACTION,
    icon = Ic.undo,
)

private fun ended(result: PipelineResult, torn: Boolean): ApplyUi {
    val r = resultFor("Replace", JobKind.REPLACE, FOLDER, result, crash = null)
    check(r.success == torn)
    return replace.copy(phase = ApplyPhase.RESULT, result = r, stub = stubFor(FOLDER, result.backup), lead = ApplyLead.DONE)
}

private val done = ended(PipelineResult(Outcome.APPLIED, backup = BACKUP), torn = true)

@Composable
private fun Screen(state: ApplyUi, title: String = state.action, subtitle: String = state.emulator, openEmulator: Boolean = false) {
    ShellFrame(title = title, subtitle = subtitle, selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        ApplyScreen(state, object : ApplyActions {}, onOpenEmulator = if (openEmulator) ({}) else null)
    }
}
