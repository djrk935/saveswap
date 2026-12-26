package dev.saveswap.app.feature.pc

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.QuietButton
import dev.saveswap.app.ui.components.ReadOnlyChip
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.StockChip
import dev.saveswap.app.ui.components.TextDialog
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.TicketType
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.tabular
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface SavesUi {
    data object Loading : SavesUi

    data class Failed(val body: String) : SavesUi

    /** [notice]: what the scan didn't see, as title and body. */
    data class Loaded(val rows: List<SaveRow>, val notice: Pair<String, String>?) : SavesUi
}

/** [block]: why nothing may be written into this bottle now, or null. */
data class BottleUi(val block: String?, val saves: SavesUi)

/**
 * One bottle (design §5.6): the two ways a PC save comes in (a Ludusavi backup, or a Steam-emulator save folder)
 * and the Steam-emulator saves already in it. The title is the bottle's label: the game found inside, else the
 * user's nickname, else the bottle's own name.
 */
class BottleModel(app: AppContext, val opened: Opened, val bottle: Bottle) : Dest(app) {
    /** Hands each new scan back to the bottle list, so its row matches this screen. */
    internal var onScanned: (SteamEmuScan) -> Unit = {}

    private val rule = opened.emu.entry.bottles
    private val roots = engine.catalog.steamEmulatorRoots
    private val nicknameKey = bottleNicknameKey(opened.emu.key, bottle)

    private var scan: SteamEmuScan? by mutableStateOf(null)

    var saves: SavesUi by mutableStateOf(SavesUi.Loading)
        private set
    var block: String? by mutableStateOf(engine.writeBlock(opened))
        private set
    var nickname: String? by mutableStateOf(engine.prefs.nickname(nicknameKey))
        private set
    var naming: Boolean by mutableStateOf(false)
        private set

    val list = LazyListState()
    val focus = FocusMemory()

    /** Set until the first scan, and again whenever a screen opened from here may have changed the bottle. */
    private var stale = true
    private var job: Job? = null

    val label: String get() = bottleLabel(foundGame(scan), nickname, bottle.label)

    override val title: String get() = label
    override val subtitle: String get() = "${opened.name} › bottle ${bottleFolder(bottle, rule).name}"

    /** Shows the bottle list's scan of this bottle before the screen first shows, so its title and saves are there at once. */
    internal fun seed(known: SteamEmuScan?) {
        if (known == null) return
        show(known)
        stale = false
    }

    private fun shown() {
        block = engine.writeBlock(opened)
        if (!stale) return
        stale = false
        rescan()
    }

    private fun show(s: SteamEmuScan) {
        scan = s
        saves = SavesUi.Loaded(saveRows(s, bottle.driveC, roots), scanNotice(s, bottle.driveC))
    }

    /** Looks through the bottle again; the rows already shown stay until the new ones are ready. */
    fun rescan() {
        job?.cancel()
        if (saves !is SavesUi.Loaded) saves = SavesUi.Loading
        job = scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { steamScanner(roots).scan(bottle) }
                show(s)
                onScanned(s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saves = SavesUi.Failed(Format.problem(e))
            }
        }
    }

    fun openSave(key: String) {
        val s = scan ?: return
        val save = s.saves.firstOrNull { it.folder.value == key } ?: return
        stale = true
        nav.push(SteamSaveModel(app, opened, bottle, label, save, saveName(save, s), rootLabel(save, roots), s))
    }

    fun restore() {
        stale = true
        nav.push(LudusaviRestoreModel(app, opened, bottle, label, scan))
    }

    fun import() {
        stale = true
        nav.push(SteamImportModel(app, opened, bottle, label, scan))
    }

    fun rename(text: String) {
        engine.prefs.setNickname(nicknameKey, text.ifBlank { null })
        nickname = engine.prefs.nickname(nicknameKey)
        naming = false
    }

    override fun onResume() {
        block = engine.writeBlock(opened)
        rescan()
    }

    @Composable
    override fun Actions() = BottleActions(readOnly = block != null, onNickname = { naming = true })

    @Composable
    override fun Content() {
        LaunchedEffect(Unit) { shown() }
        BottleScreen(BottleUi(block, saves), list, focus, onRestore = ::restore, onImport = ::import, onOpen = ::openSave, onRetry = ::rescan)
        if (naming) {
            TextDialog(
                title = "Nickname this bottle",
                label = "Nickname",
                initial = nickname.orEmpty(),
                onConfirm = ::rename,
                onDismiss = { naming = false },
                body = "Shown for this bottle when SaveSwap finds no game inside it. Leave it empty to remove it.",
                validate = ::nicknameProblem,
            )
        }
    }
}

/** A bottle's top-bar actions: the Read-only chip while writes are off, and Nickname. */
@Composable
fun BottleActions(readOnly: Boolean, onNickname: () -> Unit) {
    if (readOnly) ReadOnlyChip()
    QuietButton("Nickname", onNickname, icon = Ic.edit)
}

private const val RESTORE = "restore"
private const val IMPORT = "import"
private const val RETRY = "retry"
private const val NONE = "none"

/**
 * A bottle: the two ways in (off, with the reason, while [BottleUi.block] is set), then its Steam-emulator saves.
 * On the D-pad the first way in leads; on a read-only bottle, the first save (or Try again, or the empty row).
 */
@Composable
fun BottleScreen(
    ui: BottleUi,
    list: LazyListState,
    focus: FocusMemory,
    onRestore: () -> Unit,
    onImport: () -> Unit,
    onOpen: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val writable = ui.block == null
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
        // Focusable so the D-pad can scroll back up to it once the saves have scrolled it away.
        ui.block?.let { item("block") { ReadOnlyNotice(it, Modifier.focusRing().focusable()) } }
        item("ways") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Restore a Ludusavi backup…", onRestore, Modifier.focusSlot(focus, RESTORE, first = writable), icon = Ic.restore, enabled = writable)
                SecondaryButton("Replace a Steam-emulator save…", onImport, Modifier.focusSlot(focus, IMPORT, first = false), icon = Ic.file, enabled = writable)
            }
        }
        item("heading") { GroupHeading("Steam-emulator saves in this bottle") }
        when (val saves = ui.saves) {
            SavesUi.Loading -> item("loading") { Loading("Looking for Steam-emulator saves…") }
            is SavesUi.Failed -> item("failed") {
                Notice("SaveSwap couldn't look through this bottle", body = saves.body, tone = Tone.RED, action = {
                    SecondaryButton("Try again", onRetry, Modifier.focusSlot(focus, RETRY, first = !writable), icon = Ic.refresh)
                })
            }
            is SavesUi.Loaded -> {
                if (saves.rows.isEmpty()) {
                    item("none") {
                        ListRow(
                            "No Steam-emulator saves here yet",
                            onClick = null,
                            modifier = Modifier.focusSlot(focus, NONE, first = !writable),
                            supporting = "Each is a folder named by the game's Steam app ID. It shows up here once the game has saved in this bottle.",
                            focusable = true,
                        )
                    }
                }
                itemsIndexed(saves.rows, key = { _, row -> row.key }) { i, row ->
                    SaveListRow(row, Modifier.focusSlot(focus, row.key, first = !writable && i == 0), onOpen)
                }
                saves.notice?.let { (title, body) ->
                    // Focusable so the D-pad can scroll down to it.
                    item("notice") { Notice(title, Modifier.focusRing().focusable(), body = body) }
                }
            }
        }
    }
}

@Composable
private fun SaveListRow(row: SaveRow, modifier: Modifier, onOpen: (String) -> Unit) {
    ListRow(
        row.name,
        onClick = { onOpen(row.key) },
        modifier = modifier,
        supporting = row.where,
        leading = { AppIdCode(row.appId) },
        trailing = {
            if (row.unknown) StockChip("Unknown emulator", Tone.NEUTRAL)
            Meta(row.changed, width = 88.dp)
            Meta(row.size, width = 72.dp)
        },
    )
}

/** A Steam app ID in a boxed column the width of a system code, in tabular figures so IDs line up. */
@Composable
fun AppIdCode(appId: String, modifier: Modifier = Modifier) {
    Box(
        modifier.width(64.dp).height(28.dp).border(1.dp, Palette.Hairline, MaterialTheme.shapes.extraSmall),
        contentAlignment = Alignment.Center,
    ) {
        Text(appId, style = TicketType.stamp.tabular(), color = Palette.Ink2, maxLines = 1)
    }
}
