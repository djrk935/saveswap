package dev.saveswap.app.feature.pc

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.Facts
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.Stub
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.components.WritingNotice
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.walk
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pipeline.BackupInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The save screen's state. [block] and [exportBlock] say why writes or exports are off; [gone] when the folder
 * vanished; [undo] is the backup Undo would put back, or null when there is none; [writing] while another change is
 * written, which Replace, Undo and Export wait for.
 */
data class SaveUi(
    val facts: List<Pair<String, String>>,
    val block: String?,
    val exportBlock: String?,
    val gone: Boolean,
    val exporting: Boolean,
    val undo: StubInfo?,
    val writing: Boolean = false,
)

/**
 * One Steam-emulator save in a bottle: what it is and where, Replace it with a newer copy from the PC, Export it
 * (how it goes back to the PC, §5.7) and Undo the last change. Each is one `<app ID>` folder: one unit (§5.6).
 */
class SteamSaveModel(
    app: AppContext,
    private val opened: Opened,
    private val bottle: Bottle,
    private val bottleLabel: String,
    private val save: SteamEmuSave,
    private val name: String,
    private val rootName: String,
    private val scan: SteamEmuScan,
) : Dest(app) {
    override val title: String get() = name
    override val subtitle: String get() = "${opened.name} › $bottleLabel"

    /** The data root the bottle is in, whose id keys this save's backups. */
    private val root = opened.rootOf(bottle.vfs)
    private val target = Target(bottle.vfs, opened.emu.key, UnitKind.FOLDER, save.folder, exists = true, gameKey = save.appId, root = root?.id)
    private val folder = inDriveC(save.folder, bottle.driveC)

    var ui: SaveUi by mutableStateOf(
        SaveUi(facts(onThor(null)), engine.writeBlock(opened), engine.exportBlock(), gone = false, exporting = false, undo = null),
    )
        private set

    private var backup: BackupInfo? = null
    private var stale = true
    private var job: Job? = null

    private class Measure(val files: Int, val bytes: Long, val newest: Long)

    private fun onThor(m: Measure?): String = when {
        m == null -> "Counting…"
        m.files == 0 -> "Empty"
        else -> listOfNotNull(Format.count(m.files, "file"), Format.size(m.bytes), m.newest.takeIf { it > 0 }?.let { "changed ${Format.date(it)}" })
            .joinToString(" · ")
    }

    private fun facts(onThor: String) = listOf(
        "App ID" to save.appId,
        "Emulator" to rootName,
        "On this Thor" to onThor,
        "Folder" to folder,
    )

    /** Reads the folder and the backup Undo would use; on first show and after a screen opened from here. */
    private fun refresh() {
        // Until it is read again, Undo would offer a backup a change since may have replaced: undo() waits for it. The
        // stub stays meanwhile, so a focused Undo isn't switched off under the D-pad.
        backup = null
        ui = ui.copy(block = engine.writeBlock(opened), exportBlock = engine.exportBlock())
        job?.cancel()
        job = scope.launch {
            try {
                val measure = withContext(Dispatchers.IO) {
                    // A link where the save was is never read through (safety rule 3).
                    if (bottle.vfs.stat(save.folder)?.let { it.isDirectory && !it.isSymlink } != true) return@withContext null
                    var files = 0
                    var bytes = 0L
                    var newest = 0L
                    for (e in bottle.vfs.walk(save.folder)) {
                        if (e.isDirectory || e.isSymlink) continue
                        files++
                        bytes += e.size
                        newest = maxOf(newest, e.lastModified)
                    }
                    Measure(files, bytes, newest)
                }
                val last = engine.undoCandidate(target)
                backup = last
                val stub = last?.let { b ->
                    val serial = Format.serial(b.file)
                    StubInfo("Kept in SaveSwap/Backups", serial = serial?.first, date = serial?.second)
                }
                ui = ui.copy(facts = facts(if (measure == null) "Gone" else onThor(measure)), gone = measure == null, undo = stub)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(facts = facts("Couldn't read it: ${Format.problem(e)}"), undo = null)
            }
        }
    }

    private fun shown() {
        if (!stale) {
            ui = ui.copy(block = engine.writeBlock(opened), exportBlock = engine.exportBlock())
            return
        }
        stale = false
        refresh()
    }

    fun replace() {
        stale = true
        nav.push(SteamImportModel(app, opened, bottle, bottleLabel, scan, fixed = save, fixedName = name))
    }

    fun export() {
        if (ui.exporting) return
        ui = ui.copy(exporting = true)
        // The app's scope, so the result still shows if the user leaves this screen.
        app.scope.launch {
            try {
                val file = engine.export(target)
                app.say("Exported $name to SaveSwap/Exports/${file.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.say("$name wasn't exported: ${Format.problem(e)}")
            } finally {
                ui = ui.copy(exporting = false)
            }
        }
    }

    fun undo() {
        val last = backup ?: return
        stale = true
        nav.push(
            ApplyModel(
                app,
                WriteJob.Undo(
                    opened = opened,
                    toLabel = "${opened.name} › $bottleLabel › $name",
                    toDetail = opened.detailIn(root, "${save.appId} · ${save.folder.value}"),
                    backupFolder = engine.backupFolder(target),
                    target = target,
                    backup = last,
                ),
            ),
        )
    }

    override fun onResume() {
        refresh()
    }

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) { shown() }
        SteamSaveScreen(ui.copy(writing = engine.busy), onReplace = ::replace, onExport = ::export, onUndo = ::undo)
    }
}

/** A Steam-emulator save: Replace leads on the D-pad; the facts and the backup Undo would use follow. */
@Composable
fun SteamSaveScreen(ui: SaveUi, onReplace: () -> Unit, onExport: () -> Unit, onUndo: () -> Unit) {
    val canReplace = ui.block == null && !ui.gone && !ui.writing
    // Export stays on while it runs (the model ignores a second press), so the D-pad keeps its place on it.
    val canExport = ui.exportBlock == null && !ui.gone && !ui.writing
    val canUndo = ui.block == null && ui.undo != null && !ui.writing
    // The D-pad starts on the first action that is on: Undo alone when the folder is gone.
    val lead = when {
        canReplace -> 0
        canExport -> 1
        canUndo -> 2
        else -> -1
    }
    ScreenColumn {
        // Focusable so the D-pad can scroll back up to them; with no action on, the first one leads.
        val idle = if (lead == -1) Modifier.initialFocus() else Modifier
        ui.block?.let { ReadOnlyNotice(it, idle.focusRing().focusable()) }
        if (ui.gone) {
            Notice(
                "This save folder is gone",
                (if (ui.block == null) idle else Modifier).focusRing().focusable(),
                body = "Something removed it since SaveSwap looked. Go back to the bottle to look again.",
                tone = Tone.RED,
            )
        }
        if (ui.writing) WritingNotice(if (ui.block == null && !ui.gone) idle else Modifier)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(
                "Replace with a newer save…",
                onReplace,
                if (lead == 0) Modifier.initialFocus() else Modifier,
                icon = Ic.file,
                enabled = canReplace,
            )
            SecondaryButton(
                if (ui.exporting) "Exporting…" else "Export",
                onExport,
                if (lead == 1) Modifier.initialFocus() else Modifier,
                icon = Ic.export,
                enabled = canExport,
            )
            SecondaryButton("Undo last replace", onUndo, if (lead == 2) Modifier.initialFocus() else Modifier, icon = Ic.undo, enabled = canUndo)
        }
        // Focusable so the D-pad can scroll down to them.
        Column(Modifier.fillMaxWidth().focusRing().focusable(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupHeading("This save")
            Facts(ui.facts, labelWidth = 128.dp)
        }
        ui.undo?.let { stub ->
            Column(Modifier.focusRing().focusable(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GroupHeading("Undo puts back")
                Stub(stub)
            }
        }
    }
}
