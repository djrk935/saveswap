package dev.saveswap.app.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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
import dev.saveswap.core.pipeline.HistoryRead
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.SavePipeline
import dev.saveswap.core.pipeline.StagedSource
import dev.saveswap.core.pipeline.Stager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.file.Files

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
)

/** An emulator opened through its best ready route. */
class Opened(
    val emu: InstalledEmulator,
    val route: RouteState,
    /** One per place the route reaches; most emulators have exactly one. Empty when none could be read. */
    val roots: List<DataRootView>,
    /** For the user: places left out and why. */
    val notes: List<String>,
) {
    val name: String get() = emu.entry.displayName
}

/**
 * Everything the screens do to files, in one place. Every function that touches files or binders is `suspend`
 * and moves to Dispatchers.IO itself. The safety gates live here, not only in the UI: [run] refuses a write
 * without All files access (no backup, no write), through an unverified route (rule 8), or while the emulator
 * runs (rule 4).
 */
class Engine(private val context: Context) {
    val catalog: Catalog by lazy { Catalog.bundled() }
    val prefs = Prefs(context)

    /** /storage/emulated/0/SaveSwap: Backups/, Exports/ and history.json (design §5.7). */
    val saveSwapDir: File get() = File(AllFilesAccess.storageRoot, "SaveSwap")

    val pipeline: SavePipeline by lazy { SavePipeline(saveSwapDir, context.cacheDir) }
    private val stager by lazy { Stager(context.cacheDir) }

    /**
     * Staging and restore folders in the cache. Listed at start, before any work, it is exactly what a killed
     * process left behind, so deleting the list later can't touch a folder a new pick just made.
     */
    fun cacheLeftovers(): List<File> =
        context.cacheDir.listFiles()?.filter { it.name.startsWith("stage-") || it.name.startsWith("restore-") }.orEmpty()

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
        val internal = if (AllFilesAccess.isGranted()) AllFilesAccess.vfs(RelPath.ROOT, "Internal storage") else null
        val roots = opened.mapNotNull { dataRoot(emu, it, internal, notes) }
        Opened(emu, state, roots, notes)
    }

    private fun notReady(name: String, state: RouteState): String = when (state.status) {
        Status.TAP_TO_ALLOW -> "Allow SaveSwap into $name first."
        Status.NEEDS_SHIZUKU -> "$name's saves need Shizuku. Start Shizuku first."
        else -> state.route.text ?: "SaveSwap can't reach $name's saves."
    }

    private suspend fun dataRoot(emu: InstalledEmulator, r: OpenRoute, internal: Vfs?, notes: MutableList<String>): DataRootView? {
        val name = emu.entry.displayName
        if (r.baseIsDataRoot) return DataRootView(SubVfs(r.vfs, r.base), r.baseAbsolutePath ?: r.vfs.label, null, emptyList())
        val found = try {
            DataRoots.locate(emu.entry, r.vfs, r.base, r.baseAbsolutePath, internal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notes += "Couldn't work out where $name keeps its saves: ${Format.problem(e)}"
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
                    DataRootView(vfs, place.absolutePath, found.eden, found.notes)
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

    /** The write target for an existing save. Backups key on [InstalledEmulator.key], never the bare entry id. */
    fun target(opened: Opened, root: DataRootView, unit: SaveUnit, options: Map<String, String> = emptyMap()): Target =
        Target(root.vfs, opened.emu.key, unit.kind, unit.path, exists = true, gameKey = unit.key, options = options)

    /**
     * The target for a new save of [gameKey] under [rule], one of `opened.emu.entry.units` (design §5.4 add mode).
     * Throws ConvertException with a message for the user when the save can't go there.
     */
    suspend fun addTarget(opened: Opened, root: DataRootView, rule: UnitRule, gameKey: String, choices: Map<String, String>): Target =
        withContext(Dispatchers.IO) {
            val t = AddTargets.target(opened.emu.entry, root.vfs, rule, gameKey, choices)
            Target(t.vfs, opened.emu.key, t.kind, t.path, t.exists, t.gameKey, t.options, t.backupScope)
        }

    /** Where [target]'s backups go, as the user sees it: "SaveSwap/Backups/<emulator>/<unit>". */
    fun backupFolder(target: Target): String = "SaveSwap/" + pipeline.backups.backupFolder(target)

    // ---- Picks -----------------------------------------------------------------------------------------------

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

    /** Closes [opened]'s app through Shizuku (am force-stop). Throws when Shizuku isn't ready. */
    suspend fun forceStop(opened: Opened) = withContext(Dispatchers.IO) {
        ShizukuAccess.service(context).forceStop(opened.emu.packageId)
    }

    /**
     * Runs [job]: backs up, writes, verifies, and restores on failure (the pipeline). Refuses, changing nothing,
     * when [writeBlock] says so, while the emulator runs, or when Shizuku can't tell and the user hasn't confirmed
     * it is closed ([confirmedClosed]).
     */
    suspend fun run(job: WriteJob, confirmedClosed: Boolean): PipelineResult = withContext(Dispatchers.IO) {
        writeBlock(job.opened)?.let { return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = it) }
        when (isRunning(job.opened)) {
            true -> return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "${job.opened.name} is running. Close it, then try again.")
            null -> if (!confirmedClosed) {
                return@withContext PipelineResult(Outcome.NOT_CHANGED, failure = "Confirm that ${job.opened.name} is closed first.")
            }
            false -> Unit
        }
        when (job) {
            is WriteJob.Write -> pipeline.write(job.plan, job.sourceName)
            is WriteJob.Undo -> pipeline.undo(job.target)
            is WriteJob.Restore -> pipeline.restore(job.vfs, job.backup.file)
        }
    }

    /** The backup Undo would put back for [target], or null (none, or no All files access to read them). */
    suspend fun undoCandidate(target: Target): BackupInfo? = withContext(Dispatchers.IO) {
        if (AllFilesAccess.isGranted()) pipeline.undoCandidate(target) else null
    }

    /** Zips [target]'s unit into SaveSwap/Exports. Throws [UserException] without All files access. */
    suspend fun export(target: Target): File = withContext(Dispatchers.IO) {
        exportBlock()?.let { throw UserException(it) }
        pipeline.backups.export(target)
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

    /** The installed emulator a backup belongs to, from its manifest; null when it isn't installed. */
    fun emulatorOf(backup: BackupInfo, installed: List<InstalledEmulator>): InstalledEmulator? {
        val id = backup.manifest?.emulatorId ?: return null
        return installed.firstOrNull { it.key == id }
    }

    /** The data root [backup] goes back into: the one that holds its unit's parent folder, else the first. */
    suspend fun rootFor(opened: Opened, backup: BackupInfo): DataRootView? = withContext(Dispatchers.IO) {
        val parent = backup.manifest?.unitPath?.let { RelPath.parseOrNull(it) }?.parent
            ?: return@withContext opened.roots.firstOrNull()
        opened.roots.firstOrNull { root -> runCatching { root.vfs.stat(parent)?.isDirectory == true }.getOrDefault(false) }
            ?: opened.roots.firstOrNull()
    }

    /** Deletes one backup zip, which is recorded in history.json. */
    suspend fun deleteBackup(file: File): PipelineResult = withContext(Dispatchers.IO) { pipeline.deleteBackup(file) }

    suspend fun history(): HistoryRead = withContext(Dispatchers.IO) { pipeline.history.read() }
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
