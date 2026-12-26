package dev.saveswap.app.feature.pc

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.ReadOnlyChip
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One bottle in a PC app's list. [key] is "<data root index>/<drive_c path>"; [where] is the bottle's folder; [games]
 * are the games found in a container that holds several ([containerGames]).
 */
data class BottleRow(val key: String, val label: String, val where: String, val saves: String, val changed: String, val games: String? = null)

sealed interface PcAppUi {
    data class Loading(val text: String) : PcAppUi

    /** The app couldn't be opened, or none of its bottle folders read; [PcAppScreen] offers Try again. */
    data class Failed(val title: String, val body: String) : PcAppUi

    /** [notes]: what was odd about the app's folders, and its catalog warnings. [looked]: where SaveSwap looked. */
    data class Loaded(val rows: List<BottleRow>, val notes: List<String>, val looked: String) : PcAppUi
}

/**
 * A PC-game app (GameHub Lite / BannerHub, Winlator Cmod / Ludashi): its Wine bottles, each labelled by [bottleLabel]
 * (design §5.6). Steam-emulator saves are counted after the list shows, one bottle at a time, so the list never waits
 * for a slow folder.
 */
class PcAppModel(app: AppContext, val emu: InstalledEmulator) : Dest(app) {
    override val title: String get() = emu.entry.displayName

    var ui: PcAppUi by mutableStateOf(PcAppUi.Loading("Looking for bottles in $title…"))
        private set

    /** Why nothing may be written into this app now; null when writes are allowed or it isn't open yet. */
    var block: String? by mutableStateOf(null)
        private set

    val list = LazyListState()
    val focus = FocusMemory()

    private class Found(val key: String, val bottle: Bottle)

    private val rule = emu.entry.bottles
    private var opened: Opened? = null
    private var found: List<Found> = emptyList()
    private var notes: List<String> = emptyList()
    private var looked = ""
    private val scans = HashMap<String, SteamEmuScan>()
    private val failed = HashSet<String>()
    private var job: Job? = null

    init {
        load()
    }

    /** Opens the app, lists its bottles, then counts each one's saves. Rows already shown stay until replaced. */
    fun load() {
        job?.cancel()
        job = scope.launch {
            try {
                val o = engine.open(emu)
                val problems = ArrayList<String>()
                val bottles = withContext(Dispatchers.IO) {
                    o.roots.flatMapIndexed { i, root ->
                        if (rule == null) return@flatMapIndexed emptyList()
                        try {
                            findBottles(root.vfs, rule).map { Found("$i/${it.driveC.value}", it) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            problems += "SaveSwap couldn't read ${root.label}: ${Format.problem(e)}"
                            emptyList()
                        }
                    }
                }
                opened = o
                block = engine.writeBlock(o)
                if (bottles.isEmpty() && problems.isNotEmpty()) {
                    ui = PcAppUi.Failed("SaveSwap can't read $title's bottles", problems.joinToString("\n"))
                    return@launch
                }
                found = bottles
                notes = o.notes + o.roots.flatMap { it.notes } + emu.entry.warnings + problems
                looked = lookedBody(o)
                scans.keys.retainAll(bottles.map { it.key }.toSet())
                failed.clear()
                show()
                val scanner = steamScanner(engine.catalog.steamEmulatorRoots)
                for (f in bottles) {
                    try {
                        scans[f.key] = withContext(Dispatchers.IO) { scanner.scan(f.bottle) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        scans -= f.key
                        failed += f.key
                    }
                    show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = PcAppUi.Failed("SaveSwap can't open $title", Format.problem(e))
            }
        }
    }

    private fun lookedBody(o: Opened): String {
        val folders = rule?.let { lookedIn(o.roots.map { it.label }, it) }.orEmpty()
        val start = "Start a game in $title once so it sets up its bottle, then come back."
        return when {
            rule == null -> "SaveSwap doesn't know where $title keeps its bottles."
            folders.isEmpty() -> "SaveSwap couldn't reach any of $title's folders. $start"
            else -> "SaveSwap looked in ${folders.joinToString(" and ")}. $start"
        }
    }

    private fun show() {
        val rows = found.map { f ->
            val scan = scans[f.key]
            val nickname = engine.prefs.nickname(bottleNicknameKey(emu.key, f.bottle))
            val bad = f.key in failed
            BottleRow(
                f.key,
                bottleLabel(rule, scan, nickname, f.bottle.label),
                bottleFolder(f.bottle, rule).value,
                savesMeta(scan, bad),
                lastChange(scan, bad),
                games = containerGames(rule, scan),
            )
        }
        ui = PcAppUi.Loaded(rows, notes, looked)
    }

    /** Back from a bottle: its nickname may have changed, and so may the access. */
    private fun shown() {
        opened?.let { block = engine.writeBlock(it) }
        if (ui is PcAppUi.Loaded) show()
    }

    fun open(key: String) {
        val o = opened ?: return
        val f = found.firstOrNull { it.key == key } ?: return
        val bottle = BottleModel(app, o, f.bottle)
        bottle.seed(scans[key])
        bottle.onScanned = { scan ->
            scans[key] = scan
            failed -= key
            if (ui is PcAppUi.Loaded) show()
        }
        nav.push(bottle)
    }

    override fun onResume() {
        load()
    }

    @Composable
    override fun Actions() = PcAppActions(readOnly = block != null)

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) { shown() }
        PcAppScreen(title, ui, list, focus, onOpen = ::open, onRetry = ::load)
    }
}

/** The Read-only chip while writes are off, its edge in line with the list's (the bar already insets 4 dp). */
@Composable
fun PcAppActions(readOnly: Boolean) {
    if (readOnly) ReadOnlyChip(Modifier.padding(end = 20.dp))
}

/** A PC-game app's bottles, with their Steam-emulator save count and newest save; A opens one. */
@Composable
fun PcAppScreen(app: String, ui: PcAppUi, list: LazyListState, focus: FocusMemory, onOpen: (String) -> Unit, onRetry: () -> Unit) {
    when (ui) {
        is PcAppUi.Loading -> Loading(ui.text)
        is PcAppUi.Failed -> ScreenColumn {
            Notice(ui.title, body = ui.body, tone = Tone.RED, action = {
                SecondaryButton("Try again", onRetry, Modifier.initialFocus(), icon = Ic.refresh)
            })
        }
        is PcAppUi.Loaded -> if (ui.rows.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(ScreenPadding), verticalArrangement = Arrangement.spacedBy(RowGap)) {
                if (ui.notes.isNotEmpty()) Notes(app, ui.notes)
                EmptyState("No bottles found in $app", Modifier.weight(1f), body = ui.looked, icon = Ic.pc, action = {
                    SecondaryButton("Look again", onRetry, Modifier.initialFocus(), icon = Ic.refresh)
                })
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
                // Focusable so the D-pad can scroll back up to it once the bottles have scrolled it away.
                if (ui.notes.isNotEmpty()) item("notes") { Notes(app, ui.notes, Modifier.focusRing().focusable()) }
                itemsIndexed(ui.rows, key = { _, row -> row.key }) { i, row ->
                    ListRow(
                        row.label,
                        onClick = { onOpen(row.key) },
                        modifier = Modifier.focusSlot(focus, row.key, first = i == 0),
                        supporting = listOfNotNull(row.games, row.where).joinToString(" · "),
                        trailing = {
                            Meta(row.saves)
                            Meta(row.changed, width = 88.dp)
                        },
                    )
                }
            }
        }
    }
}

/** What was odd about [app]'s folders, and its catalog warnings, under one title like the emulator screen's. */
@Composable
private fun Notes(app: String, notes: List<String>, modifier: Modifier = Modifier) {
    Notice("About $app's bottles", modifier, body = notes.joinToString("\n"))
}
