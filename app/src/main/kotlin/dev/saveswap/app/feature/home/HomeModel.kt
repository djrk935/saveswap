package dev.saveswap.app.feature.home

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.access.Pickers
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Routes
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.feature.apply.ApplyNotice
import dev.saveswap.app.feature.apply.jobKind
import dev.saveswap.app.feature.apply.resultFor
import dev.saveswap.app.feature.apply.summary
import dev.saveswap.app.feature.backups.openBackup
import dev.saveswap.app.feature.emulator.EmulatorModel
import dev.saveswap.app.feature.pc.PcAppModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.pipeline.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * Emulators, the home screen (design §5.1): every installed emulator with its status and the one fix for each
 * blocked one, under the newest backup stub. Save counts come from Prefs; after the list shows they are recounted
 * only where that starts no emulator (All files and Shizuku routes).
 */
class HomeModel(app: AppContext) : Dest(app) {
    override val title: String get() = "SaveSwap"

    var ui by mutableStateOf(HomeUi())
        private set
    var dialog by mutableStateOf<HomeDialog?>(null)
        private set
    val list = LazyListState()
    val focus = FocusMemory()

    private class Item(val emu: InstalledEmulator, val state: RouteState?) {
        val status: Status get() = state?.status ?: Status.NOT_SUPPORTED
        val isPc: Boolean get() = emu.entry.bottles != null
    }

    /** The tree picker that is open, and what its result is for. */
    private class Pending(val emu: InstalledEmulator, val route: AccessRoute)

    private var items: Map<String, Item> = emptyMap()
    private var pending: Pending? = null
    private var job: Job? = null

    // Grants, All files access and Shizuku change while the picker, Android's settings or Shizuku are open.
    override fun onResume() = load()

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked(context, it) }
        // Every time the screen shows: counts and backups change on the screens stacked over it.
        LaunchedEffect(Unit) { load() }
        HomeScreen(
            ui.copy(cutShort = cutShort, lastRun = lastRun),
            list,
            focus,
            onRow = { key -> choose(context, key, tree::launch) },
            onBackups = { nav.select(Section.BACKUPS) },
            onAllFiles = { openAllFilesAccess(context, app) },
            onRefresh = ::load,
            onOpenCutShort = if (engine.interrupted?.backupPath != null) ::openCutShort else null,
            onDismissCutShort = ::dismissCutShort,
            onDismissLastRun = ::dismissLastRun,
        )
        dialog?.let { d ->
            HomeDialogs(
                d,
                onDismiss = { dialog = null },
                onAllowShizuku = {
                    dialog = null
                    askShizuku(app)
                },
                onOpenShizuku = {
                    dialog = null
                    openShizuku(context, app)
                },
                onPickFolder = { key ->
                    dialog = null
                    val item = items[key]
                    val route = item?.state?.route
                    if (item != null && route != null) pick(item.emu, route, null, tree::launch)
                },
            )
        }
    }

    /**
     * The notice's words for a change cut short before this start ([dev.saveswap.app.engine.Engine.interrupted], Compose
     * state), naming the emulator as installed; null when there is none.
     */
    internal val cutShort: String?
        get() = engine.interrupted?.let { cutShortText(it, items[it.emulatorId]?.emu?.entry?.displayName ?: it.emulatorId) }

    /** Backup detail for the backup the cut-short change took; the notice stays until it is dismissed. */
    internal fun openCutShort() {
        val path = engine.interrupted?.backupPath ?: return
        scope.launch { app.openBackup(this@HomeModel, File(engine.saveSwapDir, path)) }
    }

    internal fun dismissCutShort() = engine.dismissInterrupted()

    /**
     * A run that ended after its screens were cleared ([dev.saveswap.app.engine.Engine.unseenRun]), in the words its
     * ticket would have used; null when there is none, or it was applied (history and Backups show that one).
     */
    internal val lastRun: ApplyNotice?
        get() = engine.unseenRun?.takeIf { it.result.outcome != Outcome.APPLIED }?.let { run ->
            val job = run.job
            val result = resultFor(job.action, jobKind(job), job.backupFolder, run.result, null)
            ApplyNotice(summary(result, job.toLabel), result.body)
        }

    internal fun dismissLastRun() {
        engine.unseenRun = null
    }

    /** Reads the emulators again. A newer load cancels this one, so a late result never replaces a newer one. */
    fun load() {
        job?.cancel()
        if (ui.rows.isEmpty()) ui = HomeUi(loading = true)
        job = scope.launch {
            val found = try {
                engine.installed().map { Item(it, Routes.best(engine.routeStates(it))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ui.rows.isEmpty()) ui = HomeUi(loading = false, error = Format.problem(e)) else app.say(Format.problem(e))
                return@launch
            }
            val newest = newest(found)
            items = found.associateBy { it.emu.key }
            ui = HomeUi(loading = false, rows = found.map(::row), newest = newest, allFilesOff = !AllFilesAccess.isGranted())
            refreshCounts(found)
        }
    }

    private fun row(item: Item): EmulatorRow {
        val emu = item.emu
        return EmulatorRow(
            key = emu.key,
            code = Format.code(emu.entry.systems),
            name = emu.entry.displayName,
            supporting = supportingText(emu.entry.displayName, emu.appLabel, item.state?.route?.kind),
            status = item.status,
            count = countText(item.status, item.isPc, engine.prefs.saveCount(emu.key)),
        )
    }

    private suspend fun newest(found: List<Item>): StubInfo? {
        val backup = try {
            engine.newestBackup() ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null // the stub is only a shortcut; Backups says what went wrong
        }
        // An emulator no longer installed still has its catalog name.
        val id = (backup.manifest?.emulatorId ?: backup.emulatorId).substringBefore('@')
        val name = engine.emulatorOf(backup, found.map { it.emu })?.entry?.displayName
            ?: engine.catalog.emulators.firstOrNull { it.id == id }?.displayName
        return stubOf(backup, name, nicknameKey(backup)?.let(engine.prefs::nickname))
    }

    private suspend fun refreshCounts(found: List<Item>) {
        for (item in found) {
            if (!countsInBackground(item.status, item.state?.route?.kind, item.isPc)) continue
            val count = try {
                val opened = engine.open(item.emu)
                var n = 0
                for (root in opened.roots) n += engine.units(opened, root).units.size
                n
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue // the Emulator screen says what went wrong when it is opened
            }
            engine.prefs.setSaveCount(item.emu.key, count)
            val text = countText(item.status, item.isPc, count)
            ui = ui.copy(rows = ui.rows.map { if (it.key == item.emu.key) it.copy(count = text) else it })
        }
    }

    private fun choose(context: Context, key: String, launchTree: (Uri?) -> Unit) {
        val item = items[key] ?: return
        val name = item.emu.entry.displayName
        val route = item.state?.route
        when (rowAction(item.status, route?.kind, item.isPc, AllFilesAccess.isGranted())) {
            RowAction.OPEN_EMULATOR -> nav.push(EmulatorModel(app, item.emu))
            RowAction.OPEN_PC_APP -> nav.push(PcAppModel(app, item.emu))
            RowAction.PICK_PROVIDER -> if (route != null) pick(item.emu, route, Pickers.initialUri(route), launchTree)
            RowAction.ALL_FILES_SETTINGS -> openAllFilesAccess(context, app)
            RowAction.PICK_FOLDER -> dialog = HomeDialog.PickFolder(key, name, pickFolderText(name, route?.text))
            RowAction.SHIZUKU_HELP -> {
                val state = ShizukuAccess.state(context)
                if (state == ShizukuAccess.State.READY) load() else dialog = HomeDialog.Shizuku(name, state, canOpenShizuku(context))
            }
            RowAction.EXPLAIN -> {
                val (title, body) = explainText(name, item.status, route?.text)
                dialog = HomeDialog.Explain(title, body)
            }
        }
    }

    private fun pick(emu: InstalledEmulator, route: AccessRoute, initial: Uri?, launchTree: (Uri?) -> Unit) {
        pending = Pending(emu, route)
        try {
            launchTree(initial)
        } catch (e: Exception) {
            pending = null
            app.say(Format.problem(e))
        }
    }

    private fun picked(context: Context, tree: Uri?) {
        val p = pending ?: return
        pending = null
        if (tree == null) return // the user left the picker without choosing
        val name = p.emu.entry.displayName
        try {
            if (p.route.kind == RouteKind.PROVIDER) {
                if (!Pickers.keepProviderGrant(context, p.route, tree)) app.say("That folder belongs to another app. Pick $name's folder.")
            } else {
                if (!engine.addPickedFolder(p.emu, tree)) app.say(PICK_ON_STORAGE)
            }
        } catch (e: Exception) {
            app.say(Format.problem(e))
        }
        load()
    }
}
