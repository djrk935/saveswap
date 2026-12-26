package dev.saveswap.app.feature.pc

import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.ui.Format
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.steamemu.SteamEmuImporter
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pc.steamemu.SteamEmuSource
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val REPLACE = "replace:"
private const val ADD = "add:"
internal const val STEAM_INTRO =
    "Pick the game's save folder from the PC (named by its Steam app ID, such as 1245620), a zip of it, or the emulator's folder that holds it."

internal fun steamFixedIntro(appId: String) = "Pick the newer copy of this save from the PC: its $appId folder, or a zip of it."

private const val START_ONCE = "Start the game once in this bottle and let it save, then replace that save instead."

/**
 * Design §5.6 route B: a Steam-emulator `<app ID>` folder from the PC (or a zip of it) copied into the bottle.
 * It replaces the bottle's save for that app ID; with none yet, the user chooses the root it goes under (§5.4's add
 * rules). With [fixed], it can only replace that save (the save screen's Replace).
 */
class SteamImportModel(
    app: AppContext,
    opened: Opened,
    bottle: Bottle,
    bottleLabel: String,
    private var scan: SteamEmuScan?,
    private val fixed: SteamEmuSave? = null,
    private val fixedName: String? = null,
) : PickFlowModel(app, opened, bottle, bottleLabel) {
    override val title: String get() = if (fixed == null) "Replace a Steam-emulator save" else "Replace with a newer save"
    override val subtitle: String get() = if (fixed == null) super.subtitle else "${opened.name} › $bottleLabel › $fixedName"

    private val roots = engine.catalog.steamEmulatorRoots
    private val importer = SteamEmuImporter(roots.map { it.pattern })
    private var source: SteamEmuSource? = null

    override val intro: String = if (fixed == null) STEAM_INTRO else steamFixedIntro(fixed.appId)

    // The fixed save's own emulator first: that is where the PC keeps it too.
    override val hints: List<Pair<String, String>> = steamPcHints(roots.sortedBy { it.pattern != fixed?.root })

    override suspend fun onStaged(pick: StagedSource) {
        val name = pick.source.displayName
        step = PickStep.Working("Looking for a Steam-emulator save in $name…")
        val info = withContext(Dispatchers.IO) { importer.detect(pick.source) }
        if (info == null) {
            refuse(
                "No Steam-emulator save in $name",
                "SaveSwap looks for one folder named by the game's Steam app ID, such as 1245620. Pick that folder, a zip of it, " +
                    "or the emulator's folder when it holds only this game.",
            )
            return
        }
        source = info
        if (fixed != null) {
            write(info, fixed.folder, exists = true)
            return
        }
        val s = scan ?: withContext(Dispatchers.IO) { steamScanner(roots).scan(bottle) }.also { scan = it }
        val matches = s.saves.filter { it.appId == info.appId }
        val match = replaceMatch(s.saves, info)
        when {
            match != null -> write(info, match.folder, exists = true)
            matches.isNotEmpty() -> step = PickStep.Choose(
                "Saves for app ${info.appId} in this bottle",
                matches.map {
                    val changed = if (it.lastModified > 0) Format.date(it.lastModified) else "–"
                    ChoiceRow(REPLACE + it.folder.value, rootLabel(it, roots), inDriveC(it.folder, bottle.driveC), meta = listOf(changed, Format.size(it.sizeBytes)))
                },
            )
            else -> {
                val choices = withContext(Dispatchers.IO) {
                    rootChoices(bottle, wineUser(), roots, s, info.rootPattern, ::isRealFolder)
                }
                if (choices.isEmpty()) {
                    refuse("This bottle has no save folder for app ${info.appId} yet", START_ONCE)
                } else {
                    step = PickStep.Choose(
                        "Where the save for app ${info.appId} goes",
                        choices.map { c ->
                            val path = inDriveC(c.folder.child(info.appId), bottle.driveC)
                            ChoiceRow(
                                ADD + c.folder.value,
                                c.name,
                                if (c.exists) path else "$path (new folder)",
                                chip = if (c.fromPc) "Same as on the PC" else null,
                            )
                        },
                    )
                }
            }
        }
    }

    override fun choose(key: String) {
        val info = source ?: return
        val choosing = step as? PickStep.Choose ?: return
        val add = key.startsWith(ADD)
        val folder = RelPath.parseOrNull(key.removePrefix(if (add) ADD else REPLACE)) ?: return
        write(info, if (add) folder.child(info.appId) else folder, exists = !add, choosing = choosing)
    }

    /** Plans copying [info] into [folder] (a replace when it [exists], else an add) and hands it to the ticket. */
    private fun write(info: SteamEmuSource, folder: RelPath, exists: Boolean, choosing: PickStep.Choose? = null) {
        val name = nameOf(folder.name)
        val fail: (PickStep.Refused) -> PickStep.Refused = { r -> if (exists) r else r.copy(body = listOfNotNull(r.body, START_ONCE).joinToString("\n")) }
        launchStep(
            if (exists) "SaveSwap can't replace $name" else "SaveSwap can't add this save",
            onFail = choosing?.let { c -> { r -> step = c.copy(working = null, problem = fail(r)) } },
        ) {
            val working = "Checking the save…"
            step = choosing?.copy(working = working, problem = null) ?: PickStep.Working(working)
            val plan = withContext(Dispatchers.IO) {
                importer.plan(pick().source, info, bottle, folder, exists, opened.emu.key, opened.rootOf(bottle.vfs)?.id)
            }
            val from = pick().source.displayName
            handOver { staged ->
                WriteJob.Write(
                    opened = opened,
                    action = if (exists) "Replace" else "Add save",
                    toLabel = "${opened.name} › $bottleLabel › $name",
                    // The target's game key is its folder's app ID, which can differ from the picked save's.
                    toDetail = "${folder.name} · ${folder.value}",
                    backupFolder = engine.backupFolder(plan.target),
                    plan = plan,
                    fromLabel = from,
                    fromDetail = importDetail(info, roots),
                    sourceName = from,
                    staged = staged,
                )
            }
        }
    }

    /** The game's name for app [appId]: the save screen's, else the game folder's in this bottle, else the app ID. */
    private fun nameOf(appId: String): String =
        fixedName?.takeIf { fixed?.appId == appId } ?: scan?.games?.firstOrNull { it.appId == appId }?.name ?: appId

    private fun wineUser(): String = try {
        bottle.user()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Bottle.DEFAULT_USER
    }

    /** A real folder: links are never written through (walking rules). */
    private fun isRealFolder(path: RelPath): Boolean = try {
        bottle.vfs.stat(path)?.let { it.isDirectory && !it.isSymlink } == true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
}
