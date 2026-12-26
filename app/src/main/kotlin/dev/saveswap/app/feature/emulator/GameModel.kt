package dev.saveswap.app.feature.emulator

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.UserException
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.Facts
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.QuietButton
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.TextDialog
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.components.WritingNotice
import dev.saveswap.app.ui.components.rememberSourcePicker
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.catalog.PcHint
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One game's save: what is on this Thor, Replace with a PC save, Export, Undo last replace, and where it lives on a PC. */
class GameModel(app: AppContext, val opened: Opened, val root: DataRootView, val unit: SaveUnit) : Dest(app) {
    private val nicknameId = nicknameKey(opened.emu.key, unit.key)
    private var current by mutableStateOf(unit)
    private var nickname by mutableStateOf(engine.prefs.nickname(nicknameId))
    private var block by mutableStateOf(engine.block(opened))
    private var exportBlock by mutableStateOf(engine.exportBlock())
    private var undo by mutableStateOf(UndoState.LOADING)
    private var candidate: BackupInfo? = null
    private var choosing by mutableStateOf(false)
    private var exporting by mutableStateOf(false)
    private var busy by mutableStateOf<String?>(null)
    private var refusal by mutableStateOf<Refusal?>(null)
    private var naming by mutableStateOf(false)
    private val hints = engine.catalog.pcHints.filter { unit.system in it.systems }.map(::hintUi)
    private var shown = false
    private var refreshJob: Job? = null
    private var pickJob: Job? = null

    override val title: String get() = gameTitle(nickname, current)
    override val subtitle: String get() = if (title == unit.key) opened.name else unit.key

    internal val ui: GameUi
        get() = GameUi(gameFacts(root.label, current), block, exportBlock, undo, exporting, choosing, busy, refusal, hints, engine.busy)

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) {
            // Shown again after the ticket: the save may have changed, so read its facts again.
            refresh(relist = shown)
            shown = true
        }
        val context = LocalContext.current
        val picker = rememberSourcePicker(onFile = { pick(it, folder = false) }, onFolder = { pick(it, folder = true) })
        BackHandler(enabled = choosing) { choosing = false }
        GameScreen(
            emulator = opened.name,
            ui = ui,
            onReplace = {
                refusal = null
                choosing = true
            },
            onPickFile = picker::pickFile,
            onPickFolder = picker::pickFolder,
            onCancel = { choosing = false },
            onExport = ::export,
            onUndo = ::undoLast,
            onTurnOn = { openAllFilesAccess(context, app::say) },
        )
        if (naming) {
            TextDialog(
                title = "Name this game",
                label = "Name",
                initial = nickname ?: current.name.orEmpty(),
                onConfirm = ::rename,
                onDismiss = { naming = false },
                body = "Only SaveSwap shows this name. Leave it empty to show ${current.name ?: current.key} again.",
            )
        }
    }

    @Composable
    override fun Actions() {
        IconButton(onClick = { naming = true }, modifier = Modifier.focusRing(CircleShape, gap = 0.dp)) {
            Icon(painterResource(Ic.edit), contentDescription = "Rename this game")
        }
    }

    // Back from the emulator itself, the save may have changed.
    override fun onResume() = refresh(relist = true)

    private fun refresh(relist: Boolean) {
        // Until it is read again, Undo would offer a backup a change since may have replaced.
        undo = UndoState.LOADING
        candidate = null
        block = engine.block(opened)
        exportBlock = engine.exportBlock()
        // The pick buttons stand in for Replace, so they go when writes do.
        if (block != null) choosing = false
        refreshJob?.cancel()
        refreshJob = scope.launch {
            if (relist) {
                try {
                    val profile = profileOf(root.eden?.profiles, unit.path) ?: root.eden?.current
                    val now = engine.units(opened, root, profile).units.firstOrNull { it.path == unit.path }
                    if (now != null) {
                        current = now
                    } else if (withContext(Dispatchers.IO) { root.vfs.stat(unit.path) } == null) {
                        // Gone (an undone add, or deleted in the emulator): the list shows what is there now.
                        app.say("${opened.name} has no save of $title any more")
                        if (nav.current === this@GameModel) nav.pop()
                        return@launch
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    app.say("Couldn't read this save again: ${Format.problem(e)}")
                }
            }
            candidate = try {
                engine.undoCandidate(engine.target(opened, root, current))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.say("Couldn't read this save's backups: ${Format.problem(e)}")
                null
            }
            undo = if (candidate != null) UndoState.READY else UndoState.NONE
        }
    }

    private fun pick(uri: Uri, folder: Boolean) {
        choosing = false
        refusal = null
        pickJob?.cancel()
        pickJob = scope.launch {
            busy = "Reading the picked save…"
            var staged: StagedSource? = null
            try {
                staged = if (folder) engine.stageFolder(uri) else engine.stageFile(uri)
                val name = staged.source.displayName
                busy = "Checking $name…"
                val target = engine.target(opened, root, current)
                val planned = try {
                    engine.plan(staged, target, current.converterIds, current.system)
                } catch (e: ConvertException) {
                    refusal = Refusal("Can't use $name", Format.problem(e))
                    return@launch
                }
                // Left meanwhile (another section): the ticket would open on the wrong stack.
                if (nav.current !== this@GameModel) {
                    refusal = Refusal("Pick $name again", "You left this screen while SaveSwap checked it.")
                    return@launch
                }
                val job = WriteJob.Write(
                    opened = opened,
                    action = "Replace",
                    toLabel = toLabel(opened.name, profileOf(root.eden?.profiles, current.path)?.name, title),
                    toDetail = toDetail(target),
                    backupFolder = engine.backupFolder(target),
                    plan = planned.plan,
                    fromLabel = name,
                    fromDetail = fromDetail(planned.detection),
                    sourceName = name,
                    staged = staged,
                )
                staged = null // the ticket closes it now
                nav.push(ApplyModel(app, job))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Staging refusals (ConvertException) carry their message for the user.
                refusal = Refusal("Can't use the picked save", Format.problem(e))
            } finally {
                release(staged)
                busy = null
            }
        }
    }

    private fun export() {
        if (exporting) return
        exporting = true
        // The app's scope: the zip is written either way, so leaving the screen must not lose where it went.
        app.scope.launch {
            try {
                val file = engine.export(engine.target(opened, root, current))
                app.say("Exported to SaveSwap/Exports/${file.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: UserException) {
                app.say(Format.problem(e))
            } catch (e: Exception) {
                app.say("Couldn't export $title: ${Format.problem(e)}")
            } finally {
                exporting = false
            }
        }
    }

    private fun undoLast() {
        val backup = candidate ?: return
        val target = engine.target(opened, root, current)
        val to = toLabel(opened.name, profileOf(root.eden?.profiles, current.path)?.name, title)
        nav.push(ApplyModel(app, WriteJob.Undo(opened, to, opened.detailIn(root, toDetail(target)), engine.backupFolder(target), target, backup)))
    }

    private fun rename(name: String) {
        engine.prefs.setNickname(nicknameId, name)
        nickname = engine.prefs.nickname(nicknameId)
        naming = false
    }
}

internal enum class UndoState { LOADING, NONE, READY }

internal data class GameUi(
    val facts: List<Pair<String, String>>,
    val block: Block?,
    val exportBlock: String?,
    val undo: UndoState,
    val exporting: Boolean,
    /** Replace was pressed: the pick buttons stand in for the actions. */
    val choosing: Boolean,
    /** Staging or planning a pick: what is happening. */
    val busy: String?,
    val refusal: Refusal?,
    val hints: List<HintUi>,
    /** Another change is being written: Replace, Undo and Export wait for it (one at a time). */
    val writing: Boolean = false,
)

/** One "On your PC" card: the PC emulator and where its save for this system is. */
internal data class HintUi(val emulator: String, val facts: List<Pair<String, String>>)

internal fun gameFacts(rootLabel: String, unit: SaveUnit): List<Pair<String, String>> = listOf(
    "Size" to Format.size(unit.sizeBytes),
    "Changed" to Format.dateTime(unit.lastModified),
    "Where" to "${rootLabel.trimEnd('/')}/${unit.path.value}",
    "Kind" to when (unit.kind) {
        UnitKind.FOLDER -> "Folder"
        UnitKind.FILE -> "File"
        UnitKind.CARD -> "Memory card, shared by every game on it"
    },
)

internal fun hintUi(hint: PcHint) = HintUi(
    hint.emulator,
    listOfNotNull(
        hint.menuItem?.let { "Menu" to it.replaceFirstChar(Char::uppercaseChar) },
        "Copy" to hint.whatToCopy.replaceFirstChar(Char::uppercaseChar),
        "Where" to hint.windowsPath,
    ),
)

private val FactLabels = 88.dp

@Composable
internal fun GameScreen(
    emulator: String,
    ui: GameUi,
    onReplace: () -> Unit,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onCancel: () -> Unit,
    onExport: () -> Unit,
    onUndo: () -> Unit,
    onTurnOn: () -> Unit,
) {
    if (ui.busy != null) {
        Loading(ui.busy)
        return
    }
    // A refusal leads the D-pad, so the reason is in view and not scrolled away by focus on an action further down.
    val refused = ui.refusal != null
    ScreenColumn {
        ui.block?.let { BlockNotice(it, emulator, onTurnOn, modifier = if (it.access && !refused) Modifier.initialFocus() else Modifier) }
        ui.refusal?.let { Notice(it.title, Modifier.initialFocus().focusRing().focusable(), body = it.reason, tone = Tone.RED) }
        // While another change is written, this holds the D-pad; the action that led before takes it back after.
        if (ui.writing) WritingNotice(Modifier.initialFocusIf(!refused && ui.block?.access != true))
        GroupHeading("On this Thor")
        Facts(ui.facts, labelWidth = FactLabels)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (ui.choosing && !ui.writing) {
                PickButtons(onPickFile, onPickFolder, enabled = true, modifier = Modifier.initialFocus())
                QuietButton("Cancel", onCancel)
            } else {
                val writable = ui.block == null
                val leads = !refused && !ui.writing
                PrimaryButton(
                    "Replace with newer save…",
                    onReplace,
                    if (writable && leads) Modifier.initialFocus() else Modifier,
                    icon = Ic.file,
                    enabled = writable && !ui.writing,
                )
                SecondaryButton(
                    if (ui.exporting) "Exporting…" else "Export",
                    onExport,
                    if (ui.block?.access == false && leads) Modifier.initialFocus() else Modifier,
                    icon = Ic.export,
                    enabled = ui.exportBlock == null && !ui.exporting && !ui.writing,
                )
                SecondaryButton(
                    if (writable && ui.undo == UndoState.NONE) "No backup of this save yet" else "Undo last replace",
                    onUndo,
                    icon = Ic.undo,
                    // On while it is re-read (LOADING), so a focused Undo keeps the D-pad; undoLast waits for the candidate.
                    enabled = writable && !ui.writing && ui.undo != UndoState.NONE,
                )
            }
        }
        ui.exportBlock?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2) }
        if (ui.hints.isNotEmpty()) {
            GroupHeading("On your PC")
            ui.hints.forEach { HintCard(it) }
        }
    }
}

/** A PC emulator's hint. Focusable, so the D-pad scrolls down to it (it sits below the last action). */
@Composable
private fun HintCard(hint: HintUi) {
    Surface(
        Modifier.focusRing().focusable().fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = Corner,
        color = Palette.Surface1,
        contentColor = Palette.Ink,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(Ic.pc), contentDescription = null, modifier = Modifier.size(20.dp), tint = Palette.Ink2)
                Text(hint.emulator, style = MaterialTheme.typography.titleMedium)
            }
            Facts(hint.facts, labelWidth = FactLabels)
        }
    }
}
