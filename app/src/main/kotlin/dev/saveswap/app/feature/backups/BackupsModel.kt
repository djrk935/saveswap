package dev.saveswap.app.feature.backups

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.core.pipeline.BackupInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * Backups (design §5.7): every backup in SaveSwap/Backups, newest first and grouped by emulator, each opening its
 * own screen with Restore and Delete. The list is read again whenever it comes into view and when the app returns.
 */
class BackupsModel(app: AppContext) : Dest(app) {
    override val title: String get() = "Backups"

    override val subtitle: String?
        get() = ui.count.takeIf { ui.access && !ui.loading && ui.error == null && it > 0 }?.let { "${Format.count(it, "backup")} in SaveSwap/Backups" }

    val listState = LazyListState()
    val memory = FocusMemory()

    private var ui by mutableStateOf(BackupsUi())
    private var items: Map<String, Listed> = emptyMap()
    private var installed: List<InstalledEmulator> = emptyList()
    private var loadJob: Job? = null

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) { reload() }
        val context = LocalContext.current
        BackupsScreen(ui, listState, memory, onOpen = ::open, onAllowAccess = { allowAccess(context) }, onRetry = ::reload)
    }

    override fun onResume() = reload()

    /** Reads the backups again; a newer read cancels an older one, so a late answer can't overwrite a newer list. */
    fun reload() {
        loadJob?.cancel()
        loadJob = scope.launch {
            if (!AllFilesAccess.isGranted()) {
                ui = BackupsUi(access = false, loading = false)
                return@launch
            }
            try {
                val found = read()
                items = found.associateBy { it.info.path }
                ui = BackupsUi(loading = false, groups = groupsOf(found))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = BackupsUi(loading = false, error = Format.problem(e))
            }
        }
    }

    private suspend fun read(): List<Listed> {
        val backups = engine.backups()
        val emulators = engine.installed()
        installed = emulators
        return withContext(Dispatchers.IO) { engine.listed(backups, emulators) }
    }

    private fun open(key: String) {
        val item = items[key] ?: return
        if (nav.current !== this) return
        nav.push(BackupModel(app, item, installed, onDeleted = ::deleted))
    }

    /** Drops a deleted backup at once, and moves the remembered focus to its neighbour, before the list is read again. */
    private fun deleted(key: String) {
        val keys = ui.groups.flatMap { group -> group.rows.map { it.key } }
        val at = keys.indexOf(key)
        if (memory.key == key) memory.key = keys.getOrNull(at + 1) ?: keys.getOrNull(at - 1)
        items = items - key
        ui = ui.copy(groups = ui.groups.mapNotNull { group -> group.rows.filter { it.key != key }.takeIf { it.isNotEmpty() }?.let { group.copy(rows = it) } })
        reload()
    }

    private fun allowAccess(context: Context) {
        try {
            context.startActivity(AllFilesAccess.requestIntent(context))
        } catch (e: ActivityNotFoundException) {
            app.say("This Thor has no All files access screen to open. Turn it on in Android Settings › Apps › SaveSwap.")
        }
    }
}

/**
 * [backups] as the Backups screens show them: each under its emulator's heading (its name, from the [installed]
 * emulators or the catalog), with its game's title (the nickname first), size and time. Reads the zips' sizes and
 * times, so call it on the IO thread.
 */
internal fun Engine.listed(backups: List<BackupInfo>, installed: List<InstalledEmulator>): List<Listed> {
    val nameIds = backups.groupBy { it.emulatorId }.mapValues { (_, infos) -> nameId(infos) }
    val names = emulatorNames(
        nameIds.values.distinct(),
        installed = installed.associate { it.key to it.entry.displayName },
        catalog = catalog.emulators.associate { it.id to it.displayName },
    )
    val zone = ZoneId.systemDefault()
    return backups.map { info ->
        Listed(
            info,
            emulator = names.getValue(nameIds.getValue(info.emulatorId)),
            game = gameTitle(info, prefs::nickname),
            sizeBytes = info.file.length(),
            takenAt = takenAt(info, zone) { info.file.lastModified() },
        )
    }
}
