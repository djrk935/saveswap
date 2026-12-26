package dev.saveswap.app.feature.pc

import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.nav.AppContext
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.SubVfs
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.ludusavi.LudusaviFinder
import dev.saveswap.core.pc.ludusavi.LudusaviGame
import dev.saveswap.core.pc.ludusavi.LudusaviRestorePlanner
import dev.saveswap.core.pc.ludusavi.newestState
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pipeline.StagedSource
import dev.saveswap.core.pipeline.Stager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val LUDUSAVI_INTRO =
    "Pick the game's folder from Ludusavi's backup folder (the one that holds mapping.yaml), a zip of it, or a folder of several games."

/** How a Ludusavi backup is made and found on the PC (design §5.6 route A, step 1). */
internal val LudusaviHints: List<Pair<String, String>> = listOf(
    "Back up" to "ludusavi backup --force --path <DIR> \"<Game Title>\"",
    "One zip per game" to "Add --format zip",
    "Exact title" to "ludusavi find --steam-id <app ID>",
    "Copy to the Thor" to "The game's folder in <DIR>, or a zip of it",
)

/**
 * Design §5.6 route A: a Ludusavi backup (one game's folder, its zip, or a folder of several games) restored into
 * the bottle. Every file the backup's mapping.yaml lists is placed by Ludusavi's own Wine rule; what can't be
 * placed is listed as skipped on the ticket.
 */
class LudusaviRestoreModel(
    app: AppContext,
    opened: Opened,
    bottle: Bottle,
    bottleLabel: String,
    private val scan: SteamEmuScan?,
) : PickFlowModel(app, opened, bottle, bottleLabel) {
    override val title: String get() = "Restore a Ludusavi backup"

    override val intro: String get() = LUDUSAVI_INTRO
    override val hints: List<Pair<String, String>> get() = LudusaviHints

    private var games: List<LudusaviGame> = emptyList()

    override suspend fun onStaged(pick: StagedSource) {
        step = PickStep.Working("Looking for Ludusavi backups in ${pick.source.displayName}…")
        val found = withContext(Dispatchers.IO) { LudusaviFinder.find(pick.source.vfs, pick.source.root) }
        games = found
        val only = found.singleOrNull()
        when {
            found.isEmpty() -> refuse(
                "No Ludusavi backup in ${pick.source.displayName}",
                "A Ludusavi backup is a folder with a mapping.yaml file. Pick the game's folder from the backup folder, or a zip of it.",
            )
            only != null && only.mapping == null -> refuse("SaveSwap can't read this Ludusavi backup", only.problem)
            only != null -> plan(only)
            else -> step = PickStep.Choose("Games in ${pick.source.displayName}", found.map { ludusaviRow(it, pick.source.displayName) })
        }
    }

    override fun choose(key: String) {
        val game = games.firstOrNull { it.folder.value == key && it.mapping != null } ?: return
        plan(game)
    }

    private fun plan(game: LudusaviGame) {
        val choosing = step as? PickStep.Choose
        val name = ludusaviName(game, pick().source.displayName)
        launchStep(
            "SaveSwap can't restore $name",
            onFail = choosing?.let { c -> { refused -> step = c.copy(working = null, problem = refused) } },
        ) {
            val working = "Checking $name's files…"
            step = choosing?.copy(working = working, problem = null) ?: PickStep.Working(working)
            val planned = withContext(Dispatchers.IO) {
                LudusaviRestorePlanner.plan(
                    game,
                    bottle,
                    opened.emu.key,
                    openZip = ::openZip,
                    steamEmuFolderFor = { appId -> scan?.saves?.firstOrNull { it.appId == appId }?.folder },
                    root = opened.rootOf(bottle.vfs)?.id,
                )
            }
            val mapping = checkNotNull(game.mapping)
            val state = mapping.newestState()
            val source = pick().source.displayName
            handOver { staged ->
                WriteJob.Write(
                    opened = opened,
                    action = "Restore",
                    toLabel = "${opened.name} › $bottleLabel",
                    toDetail = "${mapping.name} · ${bottle.driveC.value}",
                    backupFolder = engine.backupFolder(planned.writePlan.target),
                    plan = planned.writePlan,
                    fromLabel = name,
                    fromDetail = ludusaviDetail(state.time, state.files.size),
                    sourceName = source,
                    lines = restoreLines(planned, bottle.driveC),
                    staged = staged,
                )
            }
        }
    }

    /** A backup zip in the game's folder, staged (it is untrusted too) and opened at the zip's own root. */
    private fun openZip(vfs: Vfs, path: RelPath): Vfs {
        val zip = stageInner { cache -> Stager(cache).stage(vfs, path, path.name) }
        // The stager roots a zip holding one folder at that folder; the zip's root is the folder it unpacked into.
        return SubVfs(zip.source.vfs, RelPath.of(zip.source.root.segments.first()))
    }
}
