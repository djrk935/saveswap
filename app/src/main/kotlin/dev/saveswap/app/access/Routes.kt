package dev.saveswap.app.access

import android.content.Context
import android.net.Uri
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.data.Prefs
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import java.io.File

/** What the Home screen shows for one emulator (design §5.1). */
enum class Status { READY, TAP_TO_ALLOW, NEEDS_SHIZUKU, LOCKED, NOT_SUPPORTED }

/**
 * One route of an installed emulator as it stands on this device. [folders] are absolute folders for
 * ALL_FILES and SHIZUKU routes; [treeUri] is the kept provider grant for a PROVIDER route.
 */
class RouteState(
    val route: AccessRoute,
    val status: Status,
    val folders: List<Folder> = emptyList(),
    val treeUri: Uri? = null,
) {
    /** One folder a route reaches. [isDataRoot]: picked by the user, so it is the data root itself (catalog `userPicks`). */
    class Folder(val absolutePath: String, val isDataRoot: Boolean)
}

/**
 * An opened route: its files, the route's base folder in them, and that folder's absolute device path when
 * known (for mapping configured data roots, design §5.2). [baseIsDataRoot] skips the catalog's data-root rule.
 */
class OpenRoute(
    val state: RouteState,
    val vfs: Vfs,
    val base: RelPath,
    val baseAbsolutePath: String?,
    val baseIsDataRoot: Boolean,
)

/** Route status and opening (design §5.3). */
object Routes {
    const val STORAGE = "/storage/emulated/0"

    fun states(context: Context, emu: InstalledEmulator, prefs: Prefs): List<RouteState> =
        emu.entry.routes.map { state(context, emu, it, prefs) }

    /** The route to use: the first ready one, else the first one the user can act on, else the first. */
    fun best(states: List<RouteState>): RouteState? =
        states.firstOrNull { it.status == Status.READY }
            ?: states.firstOrNull { it.status == Status.TAP_TO_ALLOW || it.status == Status.NEEDS_SHIZUKU }
            ?: states.firstOrNull()

    private fun state(context: Context, emu: InstalledEmulator, route: AccessRoute, prefs: Prefs): RouteState =
        when (route.kind) {
            RouteKind.PROVIDER -> {
                val grant = context.contentResolver.persistedUriPermissions.firstOrNull {
                    it.uri.authority == route.authority && it.isReadPermission && it.isWritePermission
                }
                if (grant != null) RouteState(route, Status.READY, treeUri = grant.uri) else RouteState(route, Status.TAP_TO_ALLOW)
            }
            RouteKind.ALL_FILES -> {
                val folders = if (AllFilesAccess.isGranted()) {
                    route.folders.map { RouteState.Folder("$STORAGE/$it", false) }
                        .filter { File(it.absolutePath).isDirectory && hasMarker(it.absolutePath, route.marker) } +
                        prefs.pickedFolders(emu.key).filter { File(it).isDirectory }.map { RouteState.Folder(it, true) }
                } else {
                    emptyList()
                }
                RouteState(route, if (folders.isEmpty()) Status.TAP_TO_ALLOW else Status.READY, folders)
            }
            RouteKind.SHIZUKU ->
                if (ShizukuAccess.state(context) == ShizukuAccess.State.READY) {
                    // Android/data isn't visible to SaveSwap itself, so existence is checked when the route is opened.
                    RouteState(route, Status.READY, route.folders.map { RouteState.Folder("$STORAGE/$it", false) })
                } else {
                    RouteState(route, Status.NEEDS_SHIZUKU)
                }
            RouteKind.LOCKED -> RouteState(route, Status.LOCKED)
            RouteKind.NOT_SUPPORTED -> RouteState(route, Status.NOT_SUPPORTED)
        }

    private fun hasMarker(folder: String, marker: String?): Boolean =
        marker == null || RelPath.parseOrNull(marker)?.let { File(folder, it.value).exists() } == true

    /**
     * Opens every place [state] reaches: one [OpenRoute] per folder (ALL_FILES, SHIZUKU) or the granted tree
     * (PROVIDER). Folders that turn out missing are left out. Throws when the route isn't ready.
     */
    suspend fun open(context: Context, emu: InstalledEmulator, state: RouteState): List<OpenRoute> {
        check(state.status == Status.READY) { "${emu.entry.displayName} isn't ready" }
        val label = emu.entry.displayName
        return when (state.route.kind) {
            RouteKind.PROVIDER -> {
                val uri = checkNotNull(state.treeUri)
                // [GUESS] emulator providers serve the app's external files folder (yuzu/Eden and Dolphin do in source);
                // a configured data root elsewhere is then reported to the user instead of being mapped.
                val abs = "$STORAGE/Android/data/${emu.packageId}/files".let { if (state.route.path.isEmpty()) it else "$it/${state.route.path}" }
                listOf(OpenRoute(state, DocumentsVfs(context.contentResolver, uri, label), RelPath.of(state.route.path), abs, false))
            }
            RouteKind.ALL_FILES -> state.folders.filter { File(it.absolutePath).isDirectory }.map {
                OpenRoute(state, LocalVfs(File(it.absolutePath), label), RelPath.ROOT, it.absolutePath, it.isDataRoot)
            }
            RouteKind.SHIZUKU -> {
                val vfs = ShizukuVfs(ShizukuAccess.service(context), RelPath.ROOT, "$label (Shizuku)")
                state.folders.mapNotNull { folder ->
                    val rel = RelPath.parseOrNull(folder.absolutePath.removePrefix("$STORAGE/")) ?: return@mapNotNull null
                    if (vfs.stat(rel)?.isDirectory != true) return@mapNotNull null
                    OpenRoute(state, vfs, rel, folder.absolutePath, folder.isDataRoot)
                }
            }
            RouteKind.LOCKED, RouteKind.NOT_SUPPORTED -> emptyList()
        }
    }
}
