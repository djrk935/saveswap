package dev.saveswap.app.engine

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.access.DocumentsVfs
import dev.saveswap.app.access.OpenRoute
import dev.saveswap.app.access.Pickers
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Routes
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.ShizukuVfs
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.Installed
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.data.Prefs
import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.catalog.DataRootKind
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.convert.Converters
import dev.saveswap.core.convert.Planned
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.SubVfs
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.locate.AddTargets
import dev.saveswap.core.locate.DataRoots
import dev.saveswap.core.locate.EdenUsers
import dev.saveswap.core.locate.Place
import dev.saveswap.core.locate.SaveUnits
import dev.saveswap.core.locate.UnitListing
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.HistoryEntry
import dev.saveswap.core.pipeline.HistoryRead
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunListener
import dev.saveswap.core.pipeline.SavePipeline
import dev.saveswap.core.pipeline.StagedSource
import dev.saveswap.core.pipeline.Stager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/** A failure whose message is written for the user. */
class UserException(message: String) : Exception(message)

/**
 * One place an emulator keeps its saves. [vfs] is rooted at the emulator's data root, the root every unit path,
 * add target and backup of this emulator is relative to (so one emulator's backups restore through any route).
 */
class DataRootView(
    val vfs: Vfs,
    /** Where it is, for the user: an absolute path when known. */
    val label: String,
    /** Eden's profiles, when the emulator is Eden-like. */
    val eden: EdenUsers?,
    /** For the user: how the data root was found and what was odd about it. */
    val notes: List<String>,
    /**
     * Found outside the opened route ([Place.Elsewhere]) and reached through All files access or Shizuku instead, a
     * way no route check covers: writes into it count as unverified (rule 8).
     */
    val outsideRoute: Boolean = false,
) {
    /**
     * The root's identity, recorded with its backups and history lines ([Target.root]): its absolute path when known,
     * else its label. Backups and Undo are keyed on it, so it must name this root the same way through every route.
     */
    val id: String get() = label
}

/** An emulator opened through its best ready route. */
class Opened(
    val emu: InstalledEmulator,
    val route: RouteState,
    /** One per place the route reaches; most emulators have exactly one. Empty when none could be read. */
    val roots: List<DataRootView>,
    /** For the user: places left out and why. */
    val notes: List<String>,
    /** The notes of data roots left out because the emulator keeps no saves there (RetroArch saving next to each game). */
    val unused: List<String> = emptyList(),
) {
    val name: String get() = emu.entry.displayName

    /** The root whose own Vfs [vfs] is, as a bottle's is (bottles are found in their root's Vfs); null when none. */
    fun rootOf(vfs: Vfs): DataRootView? = roots.firstOrNull { it.vfs === vfs }

    /** A Restore or Undo ticket's "To" in ids: [detail], then [root]'s label when there are roots to tell apart. */
    fun detailIn(root: DataRootView?, detail: String): String = if (root != null && roots.size > 1) "$detail · ${root.label}" else detail
}

/**
 * Everything the screens do to files, in one place. Every function that touches files or binders is `suspend`
 * and moves to Dispatchers.IO itself. The safety gates live here, not only in the UI: [run] refuses a write
 * without All files access (no backup, no write), through an unverified route or root (rule 8), while the emulator
 * runs (rule 4), and while another write runs.
 */
class Engine(private val context: Context) {
    val catalog: Catalog by lazy { Catalog.bundled() }
    val prefs = Prefs(context)

    /** /storage/emulated/0/SaveSwap: Backups/, Exports/ and history.json (design §5.7). */
    val saveSwapDir: File get() = File(AllFilesAccess.storageRoot, "SaveSwap")

    val pipeline: SavePipeline by lazy { SavePipeline(saveSwapDir, context.cacheDir) }
    private val stager by lazy { Stager(context.cacheDir) }

    /** True while a [run] holds the write gate, this engine's or another one's in the process. Compose state. */
    val busy: Boolean get() = writing.value

    /**
     * The change that was cut short before this start, as [settleInterrupted] recorded it (result RESTORE_FAILED): its
     * save may be half-written, and its backup holds the save as it was. Compose state; the UI sets it back to null
     * once the user has seen it.
     */
    var interrupted by mutableStateOf<HistoryEntry?>(null)

    /**
     * The last run whose screens were cleared before it ended, so no ticket showed its result; Home shows it. Compose
     * state, process-wide like [busy]; the UI sets it back to null once the user has seen it.
     */
    var unseenRun: UnseenRun?
        get() = unseen.value
        set(value) {
            unseen.value = value
        }

    /**
     * Staging and restore folders in the cache. Listed at start, before any work, it is exactly what a killed
     * process left behind, so deleting the list later can't touch a folder a new pick just made. Only the first call
     * in a process lists them: the write service keeps the process alive after its screens are gone, and a relaunched
     * app must not delete the folders a run still going reads.
     */
    fun cacheLeftovers(): List<File> {
        if (!cleaned.compareAndSet(false, true)) return emptyList()
        return context.cacheDir.listFiles()?.filter { it.name.startsWith("stage-") || it.name.startsWith("restore-") }.orEmpty()
    }

    /** Deletes [folders] (from [cacheLeftovers]). Never follows a link. */
    fun deleteLeftovers(folders: List<File>) = folders.forEach(::deleteTree)

    private fun deleteTree(file: File) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory) file.listFiles()?.forEach(::deleteTree)
        file.delete()
    }

    // ---- Emulators -------------------------------------------------------------------------------------------

    /** The catalog's emulators installed on this device, by name. */
    suspend fun installed(): List<InstalledEmulator> = withContext(Dispatchers.IO) { Installed.find(context, catalog) }

    /** Each of [emu]'s routes as it stands now; [Routes.best] picks the one to show. */
    suspend fun routeStates(emu: InstalledEmulator): List<RouteState> = withContext(Dispatchers.IO) { Routes.states(context, emu, prefs) }

    /** Design rule 8. */
    fun canWrite(route: AccessRoute): Boolean = route.verified || prefs.allowUnverifiedWrites

    /** Opens [emu] through its best route and finds its data roots. Throws [UserException] when it isn't ready. */
    suspend fun open(emu: InstalledEmulator): Opened = withContext(Dispatchers.IO) {
        val name = emu.entry.displayName
        val state = Routes.best(Routes.states(context, emu, prefs))
            ?: throw UserException("SaveSwap knows no way into $name's saves.")
        if (state.status != Status.READY) throw UserException(notReady(name, state))
        val opened = Routes.open(context, emu, state)
        val notes = ArrayList<String>()
        if (opened.isEmpty()) notes += "None of $name's folders exist yet. Start $name once, then come back."
        val internal = settingsReader(emu)
        val unused = ArrayList<String>()
        val roots = opened.mapNotNull { dataRoot(emu, it, internal, notes, unused) }
        Opened(emu, state, roots, notes, unused)
    }

    /**
     * What [DataRoots] reads settings outside the route through, rooted at internal storage. RetroArch keeps
     * retroarch.cfg in its Android/data, which only Shizuku reaches (only read through here); All files access can't,
     * so DataRoots then notes it assumes the default folder. Null without either.
     */
    private suspend fun settingsReader(emu: InstalledEmulator): Vfs? {
        // Only RetroArch reads it: binding Shizuku for every other emulator would only slow down (or fail) its open.
        if (emu.entry.dataRoot.kind == DataRootKind.RETROARCH_CFG && ShizukuAccess.state(context) == ShizukuAccess.State.READY) {
            try {
                return ShizukuVfs(ShizukuAccess.service(context), RelPath.ROOT, "Internal storage (Shizuku)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The All-files one below: DataRoots then says it couldn't read the settings.
            }
        }
        return if (AllFilesAccess.isGranted()) AllFilesAccess.vfs(RelPath.ROOT, "Internal storage") else null
    }

    private fun notReady(name: String, state: RouteState): String = when (state.status) {
        Status.TAP_TO_ALLOW -> "Allow SaveSwap into $name first."
        Status.NEEDS_SHIZUKU -> "$name's saves need Shizuku. Start Shizuku first."
        else -> state.route.text ?: "SaveSwap can't reach $name's saves."
    }

    private suspend fun dataRoot(
        emu: InstalledEmulator,
        r: OpenRoute,
        internal: Vfs?,
        notes: MutableList<String>,
        unused: MutableList<String>,
    ): DataRootView? {
        val name = emu.entry.displayName
        // A folder the user picked is a data root as it is, whatever the settings say: RetroArch saving next to each
        // game drops only its own saves folder, never the ROM folders picked for that.
        if (r.baseIsDataRoot) return DataRootView(SubVfs(r.vfs, r.base), r.baseAbsolutePath ?: r.vfs.label, null, emptyList())
        val found = try {
            DataRoots.locate(emu.entry, r.vfs, r.base, r.baseAbsolutePath, internal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notes += "Couldn't work out where $name keeps its saves: ${Format.problem(e)}"
            return null
        }
        if (found.unused) {
            notes += found.notes
            unused += found.notes
            return null
        }
        return when (val place = found.root) {
            is Place.InRoute -> {
                val label = if (r.baseAbsolutePath != null && place.path.isInside(r.base)) {
                    joinPath(r.baseAbsolutePath, place.path.relativeTo(r.base))
                } else {
                    joinPath(r.vfs.label, place.path)
                }
                DataRootView(SubVfs(r.vfs, place.path, label), label, found.eden, found.notes)
            }
            is Place.Elsewhere -> {
                val vfs = elsewhere(place.absolutePath, name)
                if (vfs == null) {
                    notes += "$name keeps its saves in ${place.absolutePath}. " +
                        if ("/Android/data/" in place.absolutePath + "/") "SaveSwap reaches that folder only with Shizuku." else "Turn on All files access so SaveSwap can reach it."
                    null
                } else {
                    DataRootView(vfs, place.absolutePath, found.eden, found.notes, outsideRoute = true)
                }
            }
        }
    }

    private fun joinPath(base: String, rel: RelPath): String = if (rel.isRoot) base else "${base.trimEnd('/')}/${rel.value}"

    /** A data root outside the route: shared storage or an SD card with All files access, else Android/data with Shizuku. */
    private suspend fun elsewhere(absolutePath: String, name: String): Vfs? {
        val path = absolutePath.trimEnd('/')
        val appData = "/Android/data/" in "$path/" || "/Android/obb/" in "$path/"
        if (!appData && path.startsWith("/storage/") && AllFilesAccess.isGranted() && File(path).isDirectory) {
            return LocalVfs(File(path), path)
        }
        if (path.startsWith(Routes.STORAGE + "/") && ShizukuAccess.state(context) == ShizukuAccess.State.READY) {
            val rel = RelPath.parseOrNull(path.removePrefix(Routes.STORAGE + "/")) ?: return null
            val vfs = ShizukuVfs(ShizukuAccess.service(context), rel, "$name (Shizuku)")
            if (vfs.stat(RelPath.ROOT)?.isDirectory == true) return vfs
        }
        return null
    }

    /** [root]'s saves, for [profile] when the emulator is Eden-like (null: the profile Eden uses now). */
    suspend fun units(opened: Opened, root: DataRootView, profile: EdenProfile? = root.eden?.current): UnitListing =
        withContext(Dispatchers.IO) { SaveUnits.list(opened.emu.entry, root.vfs, profile) }

    // ---- Targets ---------------------------------------------------------------------------------------------

    /**
     * The write target for an existing save in [root]. Backups key on [InstalledEmulator.key], never the bare entry id,
     * and on the root's [DataRootView.id].
     */
    fun target(opened: Opened, root: DataRootView, unit: SaveUnit, options: Map<String, String> = emptyMap()): Target =
        Target(root.vfs, opened.emu.key, unit.kind, unit.path, exists = true, gameKey = unit.key, options = options, root = root.id)

    /**
     * The target for a new save of [gameKey] under [rule], one of `opened.emu.entry.units`, in [root] (design §5.4 add
     * mode). Throws ConvertException with a message for the user when the save can't go there.
     */
    suspend fun addTarget(opened: Opened, root: DataRootView, rule: UnitRule, gameKey: String, choices: Map<String, String>): Target =
        withContext(Dispatchers.IO) {
            val t = AddTargets.target(opened.emu.entry, root.vfs, rule, gameKey, choices)
            Target(t.vfs, opened.emu.key, t.kind, t.path, t.exists, t.gameKey, t.options, t.backupScope, root.id)
        }

    /** Where [target]'s backups go, as the user sees it: "SaveSwap/Backups/<emulator>/<unit>". */
    fun backupFolder(target: Target): String = "SaveSwap/" + pipeline.backups.backupFolder(target)

    // ---- Picks -----------------------------------------------------------------------------------------------

    /**
     * Keeps the folder picked as [tree] as one of [emu]'s data roots (an ALL_FILES route the user picks for). False,
     * keeping nothing, when it isn't a folder on this device's storage or SD card.
     */
    fun addPickedFolder(emu: InstalledEmulator, tree: Uri): Boolean {
        val path = Pickers.storagePath(tree) ?: return false
        prefs.addPickedFolder(emu.key, path)
        return true
    }

    /** Copies a picked file or zip into the cache, checked (design rule 5). Close the result when done with it. */
    suspend fun stageFile(uri: Uri): StagedSource = staged {
        val doc = Pickers.singleDocument(context.contentResolver, uri)
        stager.stage(doc, doc.path, doc.displayName)
    }

    /** Copies a picked folder (a tree from the system picker) into the cache, checked. Close it when done. */
    suspend fun stageFolder(tree: Uri): StagedSource = staged {
        val name = treeName(tree)
        stager.stage(DocumentsVfs(context.contentResolver, tree, name), RelPath.ROOT, name)
    }

    private fun treeName(tree: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return id.substringAfterLast('/').substringAfterLast(':').ifEmpty { "picked folder" }
    }

    /** Detects what [staged] is and plans writing it into [target] with the unit's converters. */
    suspend fun plan(staged: StagedSource, target: Target, converterIds: List<String>, system: GameSystem): Planned =
        withContext(Dispatchers.IO) { Converters.plan(staged.source, target, converterIds, system.label) }

    // ---- Writes ----------------------------------------------------------------------------------------------

    /**
     * Why nothing may be written into [opened] now, for the user; null when writes are allowed. Read live, never
     * kept: the user can change All files access or the unchecked-routes switch while a screen stays open.
     */
    fun writeBlock(opened: Opened): String? = when {
        !AllFilesAccess.isGranted() ->
            "SaveSwap backs up every save before it changes it, in SaveSwap/Backups on this Thor. Turn on All files access in Settings first."
        !canWrite(opened.route.route) ->
            "SaveSwap hasn't been checked with ${opened.name} on a Thor yet, so here it only reads and exports. " +
                "To test it, turn on \"Write through unchecked routes\" in Settings. Every write is still backed up first."
        else -> null
    }

    /** Why an export can't run now; null when it can. */
    fun exportBlock(): String? =
        if (AllFilesAccess.isGranted()) null else "Exports go to SaveSwap/Exports on this Thor. Turn on All files access in Settings first."

    /** Whether [opened]'s app is running: true or false when Shizuku can tell, null when the user has to say. */
    suspend fun isRunning(opened: Opened): Boolean? = withContext(Dispatchers.IO) {
        if (ShizukuAccess.state(context) != ShizukuAccess.State.READY) return@withContext null
        try {
            ShizukuAccess.service(context).isRunning(opened.emu.packageId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Closes [opened]'s app through Shizuku (am force-stop). Throws when Shizuku isn't ready, and [UserException] while a
     * change is written: on a provider route the app's process serves that change.
     */
    suspend fun forceStop(opened: Opened) = withContext(Dispatchers.IO) {
        refuseWhileWriting()
        ShizukuAccess.service(context).forceStop(opened.emu.packageId)
    }

    /**
     * Runs [job]: backs up, writes, verifies, and restores on failure (the pipeline), [listener] hearing each stage on
     * the IO thread (it must not throw). [WriteService] keeps the app in the foreground meanwhile. One run at a time:
     * while another holds the write gate, this one changes nothing. Refuses, changing nothing, when [writeBlock] says
     * so, when the job's data root was found outside the route and unchecked writes are off (rule 8), while the
     * emulator runs, when Shizuku can't tell and the user hasn't confirmed it is closed ([confirmedClosed]), and when
     * Undo would now put back another backup than its ticket shows.
     */
    suspend fun run(job: WriteJob, confirmedClosed: Boolean, listener: RunListener = RunListener { _, _ -> }): PipelineResult =
        withContext(Dispatchers.IO) {
            if (!writeGate.tryLock()) {
                return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "Another change is still being written. Wait for it to finish, then try again.")
            }
            writing.value = true
            stepAt.longValue = SystemClock.elapsedRealtime()
            // Each stage tells the screens the run still moves; one that stops for minutes looks stuck.
            val heard = RunListener { stage, backup ->
                stepAt.longValue = SystemClock.elapsedRealtime()
                listener.stage(stage, backup)
            }
            try {
                writeBlock(job.opened)?.let { return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = it) }
                val rootId = when (job) {
                    is WriteJob.Write -> job.plan.target.root
                    is WriteJob.Undo -> job.target.root
                    is WriteJob.Restore -> job.root
                }
                // A root the opened route didn't find (or none known) is reached a way no route check covers.
                val root = job.opened.roots.firstOrNull { it.id == rootId }
                if ((root == null || root.outsideRoute) && !prefs.allowUnverifiedWrites) {
                    return@withContext PipelineResult(
                        Outcome.NOT_CHANGED,
                        failure = "SaveSwap reaches ${root?.label ?: "this save"} in a way that hasn't been checked on a Thor yet, " +
                            "so there it only reads and exports. To test it, turn on \"Write through unchecked routes\" in Settings. " +
                            "Every write is still backed up first.",
                    )
                }
                when (isRunning(job.opened)) {
                    true -> return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "${job.opened.name} is running. Close it, then try again.")
                    null -> if (!confirmedClosed) {
                        return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "Confirm that ${job.opened.name} is closed first.")
                    }
                    false -> Unit
                }
                if (job is WriteJob.Undo && pipeline.undoCandidate(job.target)?.path != job.backup.path) {
                    return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "This save changed since the ticket opened. Go back and press Undo again.")
                }
                val service = WriteService.start(context, "Changing ${job.toLabel}")
                val result = try {
                    when (job) {
                        is WriteJob.Write -> pipeline.write(job.plan, job.sourceName, heard)
                        is WriteJob.Undo -> pipeline.undo(job.target, heard)
                        is WriteJob.Restore -> pipeline.restore(job.vfs, job.backup.file, job.root, heard)
                    }
                } finally {
                    if (service) WriteService.stop(context)
                }
                // The caller was cancelled (its screens cleared) while the run went on: nobody gets this result but Home.
                if (!isActive) unseen.value = UnseenRun(job, result)
                result
            } finally {
                // Before unlocking: a run that takes the gate next must not see its own busy overwritten.
                writing.value = false
                writeGate.unlock()
            }
        }

    /** The backup Undo would put back for [target], or null (none, or no All files access to read them). */
    suspend fun undoCandidate(target: Target): BackupInfo? = withContext(Dispatchers.IO) {
        if (AllFilesAccess.isGranted()) pipeline.undoCandidate(target) else null
    }

    /** Zips [target]'s unit into SaveSwap/Exports. Throws [UserException] without All files access, and while a change is written. */
    suspend fun export(target: Target): File = withContext(Dispatchers.IO) {
        exportBlock()?.let { throw UserException(it) }
        refuseWhileWriting()
        pipeline.backups.export(target)
    }

    private fun refuseWhileWriting() {
        if (writeGate.isLocked) throw UserException("A change is still being written. Wait for it to finish, then try again.")
    }

    // ---- Backups ---------------------------------------------------------------------------------------------

    /** Every backup in SaveSwap/Backups; empty without All files access. */
    suspend fun backups(): List<BackupInfo> = withContext(Dispatchers.IO) {
        if (AllFilesAccess.isGranted()) pipeline.backups.list() else emptyList()
    }

    /** The newest backup with only its manifest read (Home's stub); null when there is none, or without All files access. */
    suspend fun newestBackup(): BackupInfo? = withContext(Dispatchers.IO) {
        if (AllFilesAccess.isGranted()) pipeline.backups.newest() else null
    }

    /**
     * The backup [file], a zip in a unit folder of SaveSwap/Backups, with only its unit's manifests read; null when it
     * is no such backup, or without All files access.
     */
    suspend fun backup(file: File): BackupInfo? = withContext(Dispatchers.IO) {
        val zip = file.absoluteFile.normalize()
        val unit = zip.parentFile ?: return@withContext null
        val emulator = unit.parentFile ?: return@withContext null
        if (!AllFilesAccess.isGranted() || emulator.parentFile != pipeline.backups.backupsDir.absoluteFile.normalize()) return@withContext null
        pipeline.backups.list(emulator.name, unit.name).firstOrNull { it.file.name == zip.name }
    }

    /** The installed emulator a backup belongs to, from its manifest; null when it isn't installed. */
    fun emulatorOf(backup: BackupInfo, installed: List<InstalledEmulator>): InstalledEmulator? {
        val id = backup.manifest?.emulatorId ?: return null
        return installed.firstOrNull { it.key == id }
    }

    /**
     * The data root [backup] goes back into, out of [opened]'s ([chooseRoot]): the one its manifest names, else the one
     * that holds its unit, else the only one. Throws [UserException] when there is none, or it can't be told.
     */
    suspend fun rootFor(opened: Opened, backup: BackupInfo): DataRootView = withContext(Dispatchers.IO) {
        if (opened.roots.isEmpty()) throw UserException(opened.notes.firstOrNull() ?: "SaveSwap can't reach any of ${opened.name}'s save folders.")
        val unit = backup.manifest?.unitPath?.let { RelPath.parseOrNull(it) }
        chooseRoot(opened.name, opened.roots, backup.manifest?.root, "SaveSwap/${backup.path}", opened.unused) { root ->
            unit != null && runCatching { root.vfs.stat(unit) != null }.getOrDefault(false)
        }
    }

    /** Deletes one backup zip, which is recorded in history.json. Throws [UserException] while a change is written. */
    suspend fun deleteBackup(file: File): PipelineResult = withContext(Dispatchers.IO) {
        refuseWhileWriting()
        pipeline.deleteBackup(file)
    }

    suspend fun history(): HistoryRead = withContext(Dispatchers.IO) { pipeline.history.read() }

    /**
     * Records a change the app died in the middle of (SaveSwap/pending.json) in the history, and keeps it in
     * [interrupted] for the screens. Does nothing without All files access. Throws IOException when it can't be recorded.
     */
    suspend fun settleInterrupted() {
        val entry = withContext(Dispatchers.IO) { if (AllFilesAccess.isGranted()) pipeline.settleInterrupted() else null }
        if (entry != null) {
            interrupted = entry
            // pending.json is gone now: this keeps the notice until the user dismisses it, across restarts.
            prefs.cutShortUnseen = entry.id
            return
        }
        val id = prefs.cutShortUnseen ?: return
        if (interrupted == null) interrupted = withContext(Dispatchers.IO) { pipeline.history.read().entries.lastOrNull { it.id == id } }
    }

    /** The user has seen the change cut short: its notice goes, and stays gone after a restart. */
    fun dismissInterrupted() {
        interrupted = null
        prefs.cutShortUnseen = null
    }

    companion object {
        // One writer per process, not per engine: the write service keeps the process alive after its screens are gone,
        // so a relaunched app builds a new engine while the old one's run goes on.
        private val writeGate = Mutex()
        private val writing = mutableStateOf(false)
        private val stepAt = mutableLongStateOf(0L)
        private val unseen = mutableStateOf<UnseenRun?>(null)
        private val cleaned = AtomicBoolean(false)

        /** While a run holds the write gate: when it started or last reached a stage (elapsedRealtime); else null. Compose state. */
        val lastStep: Long? get() = if (writing.value) stepAt.longValue else null

        /** Lets a test start a new process's cache cleanup. */
        internal fun resetCleanup() = cleaned.set(false)
    }
}

/** A run that ended after its screens were cleared ([Engine.unseenRun]): the job and how it ended. */
class UnseenRun(val job: WriteJob, val result: PipelineResult)

/**
 * The root, out of [roots] (an emulator's, never empty), that a backup goes back into: the one whose id is [named],
 * the root its manifest names (with [unused], the notes of roots left out as unused, saying why it isn't there). A backup made before roots were recorded names none: then the one root [holdsUnit],
 * or with none, the only root. Throws [UserException] when the named root isn't there, or the root can't be told;
 * that one names [zip], the backup as the user finds it, to put back by hand.
 */
internal fun chooseRoot(
    emulator: String,
    roots: List<DataRootView>,
    named: String?,
    zip: String,
    unused: List<String> = emptyList(),
    holdsUnit: (DataRootView) -> Boolean,
): DataRootView {
    if (named != null) {
        return roots.firstOrNull { it.id == named }
            ?: throw UserException(
                // A root left out because the emulator no longer saves there: its notes say why, not a missing folder.
                if (unused.isNotEmpty()) {
                    "This backup is from $named. ${unused.joinToString(" ")}"
                } else {
                    "This backup is from $named, which SaveSwap can't reach now. Check that the folder is still there, then try again."
                },
            )
    }
    // With one root, the unit is in it or nowhere; with several, only a unit in exactly one of them tells.
    return roots.filter(holdsUnit).singleOrNull()
        ?: roots.singleOrNull()
        ?: throw UserException(
            "$emulator has more than one save folder, and this older backup doesn't say which one it came from, so SaveSwap won't guess. " +
                "To put it back by hand, unzip $zip into the right one.",
        )
}

/**
 * Runs [stage] on IO to its end and gets its copy back even when the caller was cancelled meanwhile (Back while a
 * pick is read), to delete it. NonCancellable wraps the switch to IO rather than joining it: a withContext that
 * changes the dispatcher drops a finished result once its caller is cancelled, which would leave the copy in the cache.
 */
internal suspend fun <T : Closeable> staged(stage: () -> T): T {
    val copy = withContext(NonCancellable) { withContext(Dispatchers.IO) { stage() } }
    try {
        currentCoroutineContext().ensureActive()
    } catch (e: CancellationException) {
        withContext(NonCancellable) { withContext(Dispatchers.IO) { runCatching { copy.close() } } }
        throw e
    }
    return copy
}
