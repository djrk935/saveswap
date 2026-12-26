package dev.saveswap.app.feature.backups

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.UserException
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.feature.apply.sentence
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pipeline.HistoryAction
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One backup (design §5.7): its stub and facts, Restore (through the Apply ticket, like every write) and Delete
 * (confirmed, since it can't be undone). [onDeleted] tells the list, with the backup's path.
 */
class BackupModel internal constructor(
    app: AppContext,
    private val item: Listed,
    installed: List<InstalledEmulator>,
    private val onDeleted: (String) -> Unit,
) : Dest(app), BackupActions {
    override val title: String get() = item.game

    override val subtitle: String get() = item.emulator

    private var installed by mutableStateOf(installed)
    private var before by mutableStateOf<String?>(null)
    private var preparing by mutableStateOf(false)
    private var askDelete by mutableStateOf(false)
    private var deleting = false
    private var checkJob: Job? = null

    init {
        scope.launch { before = takenBefore(historyLine(), item.info.manifest?.sourceName) }
    }

    val ui: BackupUi
        get() = backupUi(item, before, engine.emulatorOf(item.info, installed) != null, installed.map { it.key }, preparing, askDelete, engine.busy)

    @Composable
    override fun Content() {
        BackupScreen(ui, this)
    }

    /** Back from another app: the emulator may have been installed or removed meanwhile. */
    override fun onResume() {
        checkJob?.cancel()
        checkJob = scope.launch { installed = engine.installed() }
    }

    private suspend fun historyLine() = try {
        engine.history().entries.lastOrNull { it.backupPath == item.info.path && it.action != HistoryAction.DELETE_BACKUP }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null // without its history line, the manifest still names the source
    }

    /**
     * Opens the emulator, finds the data root the backup goes back into ([dev.saveswap.app.engine.Engine.rootFor]), and
     * opens the Restore ticket. When that root can't be told, says why and opens nothing.
     */
    override fun restore() {
        val m = item.info.manifest ?: return
        if (preparing) return
        preparing = true
        scope.launch {
            try {
                val found = engine.installed()
                installed = found
                val emu = engine.emulatorOf(item.info, found) ?: return@launch
                val opened = engine.open(emu)
                val unit = RelPath.parseOrNull(m.unitPath)
                if (unit == null) {
                    app.say("This backup names a save path SaveSwap can't use: ${m.unitPath}")
                    return@launch
                }
                val root = engine.rootFor(opened, item.info)
                val job = WriteJob.Restore(
                    opened,
                    toLabel = restoreLabel(opened.name, profileName(m.unitPath, root.eden?.profiles), item.game),
                    toDetail = opened.detailIn(root, restoreDetail(m.gameKey, m.unitPath)),
                    backupFolder = engine.backupFolder(Target(root.vfs, m.emulatorId, m.kind, unit, exists = true, gameKey = m.gameKey, root = root.id)),
                    vfs = root.vfs,
                    root = root.id,
                    backup = item.info,
                )
                // The user may have switched sections meanwhile: the ticket opens only over this screen.
                if (nav.current === this@BackupModel) nav.push(ApplyModel(app, job))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UserException) {
                app.say(e.message.orEmpty())
            } catch (e: Exception) {
                app.say(Format.problem(e))
            } finally {
                preparing = false
            }
        }
    }

    override fun startDelete() {
        if (!deleting) askDelete = true
    }

    override fun cancelDelete() {
        askDelete = false
    }

    /** Deletes the zip in the app's scope, so the result is said even if the user has left the screen. */
    override fun confirmDelete() {
        askDelete = false
        if (deleting) return
        deleting = true
        app.scope.launch {
            val result = try {
                engine.deleteBackup(item.info.file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PipelineResult(Outcome.NOT_CHANGED, failure = "Not deleted: ${Format.problem(e)}")
            } finally {
                deleting = false
            }
            if (result.outcome == Outcome.APPLIED) {
                app.say("Deleted the backup of ${item.game} from ${whenOf(item)}." + (result.historyFailure?.let { " ${sentence(it)}" } ?: ""))
                onDeleted(item.info.path)
                if (nav.current === this@BackupModel) nav.pop()
            } else {
                app.say(result.failure ?: "The backup wasn't deleted.")
            }
        }
    }
}

/**
 * Opens Backup detail for [file], a zip in SaveSwap/Backups, over [from] while it is the screen showing, read the way
 * the Backups list reads it. When it can't be read, says why and opens nothing.
 */
internal suspend fun AppContext.openBackup(from: Dest, file: File) {
    val (item, installed) = try {
        val info = engine.backup(file)
        if (info == null) {
            say(if (AllFilesAccess.isGranted()) "${file.name} isn't in SaveSwap/Backups any more." else "Turn on All files access to open this backup.")
            return
        }
        val found = engine.installed()
        withContext(Dispatchers.IO) { engine.listed(listOf(info), found) }.single() to found
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        say("Couldn't open the backup: ${Format.problem(e)}")
        return
    }
    if (nav.current === from) nav.push(BackupModel(this, item, installed, onDeleted = {}))
}
