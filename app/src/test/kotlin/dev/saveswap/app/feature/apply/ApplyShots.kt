package dev.saveswap.app.feature.apply

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.ShellFrame
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.TicketField
import dev.saveswap.app.ui.theme.SaveSwapTheme
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    /** Before the write the ticket prints every name and path whole, and breaks a path only after a "/". */
    @Test
    fun previewPrintsPathsWhole() {
        compose.setContent { SaveSwapTheme { Screen(replace) } }
        assertPrintedWhole()
    }

    @Test
    @Config(fontScale = 1.3f)
    fun previewPrintsPathsWholeInLargestText() {
        compose.setContent { SaveSwapTheme { Screen(replace) } }
        assertPrintedWhole()
    }

    /** The receipt names the backup's game key and its zip, whole. */
    @Test
    fun receiptNamesItsBackup() {
        compose.setContent { SaveSwapTheme { Screen(done, openEmulator = true) } }
        assertPrintedWhole()
        compose.onNodeWithText("0100F2C0115B6000\n2026-12-25_21-14-03.zip", useUnmergedTree = true).assertExists()
    }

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

    /** While it runs, the button says the step: the backup first. */
    @Test
    fun working() = shoot("apply-working", act = { compose.onNodeWithText("Backing up…").assertExists() }) { Screen(backingUp) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun workingLarge() = shoot("apply-working") { Screen(backingUp) }

    /** Then the save: the stub already names the backup made for it. */
    @Test
    fun writing() = shoot("apply-writing", act = {
        compose.onNodeWithText("Writing…").assertExists()
        compose.onNodeWithText("0100F2C0115B6000\n2026-12-25_21-14-03.zip", useUnmergedTree = true).assertExists()
    }) { Screen(writing) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun writingLarge() = shoot("apply-writing") { Screen(writing) }

    /** Another screen's change is being written: the line says so and holds the D-pad while Replace waits. */
    @Test
    fun waiting() = shoot("apply-waiting", keyboard = true, act = {
        compose.onNode(hasText("Replace") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(isFocusable() and hasAnyChild(hasText(WAIT_LINE))).assertIsFocused()
    }) { Screen(replace.copy(busy = true, lead = ApplyLead.WAIT)) }

    @Test
    fun done() = shoot("apply-done") { Screen(done, openEmulator = true) }

    /** The D-pad starts on Done, then Open Eden, then the torn stub, which opens its backup. */
    @Test
    fun doneStubFocus() {
        var opened = 0
        shoot("apply-done-stub-focus", keyboard = true, act = {
            compose.onNode(hasText("Done") and hasClickAction()).assertIsFocused()
            press(Key.DirectionRight)
            compose.onNode(hasText("Open Eden") and hasClickAction()).assertIsFocused()
            press(Key.DirectionRight)
            compose.onNode(SemanticsMatcher("the stub") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open this backup" }).assertIsFocused()
            press(Key.DirectionCenter)
            assertEquals(1, opened)
        }) {
            Screen(done, openEmulator = true, on = object : ApplyActions {
                override fun openBackup() {
                    opened++
                }
            })
        }
    }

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

    /** With the D-pad, focus lands on Done; ticket, notice and Done fit the small screen, so nothing scrolls away. */
    @Test
    fun restoredFocus() = shoot("apply-restored-focus", keyboard = true, act = {
        compose.onNode(hasText("Done") and hasClickAction()).assertIsFocused()
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode()
        assertEquals(0f, scroll.config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), 0f)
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

    private fun press(key: Key) {
        compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    /** Nothing on the ticket is cut short, and a line inside a path ends only after a "/" (or at a space). */
    private fun assertPrintedWhole() {
        val ticket = SemanticsMatcher("the ticket") { it.config.isMergingSemanticsOfDescendants } and hasAnyDescendant(hasText("BACKUP"))
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(ticket), useUnmergedTree = true)
            .fetchSemanticsNodes()
        texts.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            val layout = layouts.single()
            val text = layout.layoutInput.text.text
            assertFalse(text, layout.didOverflowHeight)
            assertFalse(text, (0 until layout.lineCount).any(layout::isLineEllipsized))
            for (line in 0 until layout.lineCount - 1) {
                if ('/' in text) assertTrue("$text breaks inside a folder", text[layout.getLineEnd(line) - 1] in "/\u200B ")
            }
        }
        assertTrue(texts.size >= 9)
    }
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
    return replace.copy(phase = ApplyPhase.RESULT, result = r, stub = stubFor(FOLDER, result.backup), lead = ApplyLead.DONE, hasBackup = result.backup != null)
}

private val done = ended(PipelineResult(Outcome.APPLIED, backup = BACKUP), torn = true)

private val backingUp = replace.copy(phase = ApplyPhase.WORKING, lead = ApplyLead.NONE, stage = RunStage.BACKING_UP)

private val writing = backingUp.copy(stage = RunStage.WRITING, stub = stubFor(FOLDER, BACKUP), hasBackup = true)

private const val WAIT_LINE = "Another change is still being written. This one can go ahead when it's done."

@Composable
private fun Screen(
    state: ApplyUi,
    title: String = state.action,
    subtitle: String = state.emulator,
    openEmulator: Boolean = false,
    on: ApplyActions = object : ApplyActions {},
) {
    ShellFrame(title = title, subtitle = subtitle, selected = Section.EMULATORS, onSelect = {}, onBack = {}) {
        ApplyScreen(state, on, onOpenEmulator = if (openEmulator) ({}) else null)
    }
}
