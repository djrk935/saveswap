package dev.saveswap.app.feature.emulator

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.UserException
import dev.saveswap.app.feature.home.PICK_ON_STORAGE
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.ReadOnlyChip
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.StockChip
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One emulator: its saves by game in each data root, Eden's profile switcher, and Add a save. Opens through Engine.open. */
class EmulatorModel(app: AppContext, val emu: InstalledEmulator) : Dest(app) {
    override val title: String get() = emu.entry.displayName
    override val subtitle: String? get() = ui.subtitle

    internal var ui by mutableStateOf(EmulatorUi())
        private set
    internal val list = LazyListState()
    internal val focus = FocusMemory()

    // What the rows on screen came from; replaced together with [ui], so a row always opens its own root.
    private var opened: Opened? = null
    private var saves: Map<String, Pair<DataRootView, SaveUnit>> = emptyMap()

    // The profile shown per data root (label → classic folder name); absent: the one Eden uses.
    private val shownProfile = HashMap<String, String>()
    private var job: Job? = null

    @Composable
    override fun Content() {
        // Coming back from a game: its save may have changed, so re-read without blanking the list.
        LaunchedEffect(Unit) { load(quiet = ui.phase == Phase.READY) }
        val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), ::picked)
        EmulatorScreen(
            name = title,
            ui = ui,
            list = list,
            focus = focus,
            onOpen = ::openSave,
            onAdd = ::addSave,
            onProfile = ::showProfile,
            onRetry = { load(quiet = false) },
            onPick = {
                try {
                    tree.launch(null)
                } catch (e: Exception) {
                    app.say(Format.problem(e))
                }
            },
        )
    }

    /** A folder picked from the error screen joins the emulator's data roots, as Home's folder pick does. */
    private fun picked(tree: Uri?) {
        if (tree == null) return // the user left the picker without choosing
        if (!engine.addPickedFolder(emu, tree)) app.say(PICK_ON_STORAGE)
        load(quiet = false)
    }

    @Composable
    override fun Actions() {
        if (ui.readOnly) ReadOnlyChip(Modifier.padding(end = 16.dp))
    }

    override fun onResume() = load(quiet = ui.phase == Phase.READY)

    private fun load(quiet: Boolean) {
        job?.cancel()
        if (!quiet) ui = EmulatorUi()
        job = scope.launch {
            ui = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UserException) {
                EmulatorUi(Phase.ERROR, error = e.message)
            } catch (e: Exception) {
                EmulatorUi(Phase.ERROR, error = Format.problem(e))
            }
        }
    }

    private suspend fun read(): EmulatorUi {
        val o = engine.open(emu)
        if (o.roots.isEmpty()) {
            return EmulatorUi(
                Phase.ERROR,
                error = o.notes.joinToString("\n").ifEmpty { "SaveSwap found none of ${o.name}'s save folders." },
                canPick = canPickFolder(o, AllFilesAccess.isGranted()),
            )
        }
        val notes = LinkedHashSet<String>(emu.entry.warnings + o.notes)
        val failures = ArrayList<String>()
        val found = HashMap<String, Pair<DataRootView, SaveUnit>>()
        val groups = o.roots.mapIndexed { g, root ->
            notes += root.notes
            val eden = root.eden
            val profile = eden?.profiles?.firstOrNull { it.classicFolderName == shownProfile[root.label] } ?: eden?.current
            val units = try {
                engine.units(o, root, profile).also { notes += it.notes }.units
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += "Couldn't list ${root.label}: ${Format.problem(e)}"
                emptyList()
            }
            val rows = units.map { unit ->
                val id = "$g:${unit.path.value}"
                found[id] = root to unit
                saveRow(id, unit, engine.prefs.nickname(nicknameKey(emu.key, unit.key)))
            }
            val inUse = eden?.current?.classicFolderName
            val choices = eden?.profiles.orEmpty().map { Option(it.classicFolderName, if (it.classicFolderName == inUse) "${it.name} (in use)" else it.name) }
            RootGroup(
                label = root.label,
                heading = o.roots.size > 1,
                profiles = if (choices.size > 1) choices else emptyList(),
                profile = profile?.classicFolderName,
                rows = rows,
            )
        }
        // Nothing could be listed: an empty list would claim there are no saves.
        if (failures.size == o.roots.size) return EmulatorUi(Phase.ERROR, error = failures.joinToString("\n"))
        notes += failures
        // A partial count, or another profile's, would put a wrong number on the emulator list.
        val inUseShown = o.roots.all { r -> shownProfile[r.label].let { it == null || it == r.eden?.current?.classicFolderName } }
        if (failures.isEmpty() && inUseShown) engine.prefs.setSaveCount(emu.key, found.size)
        val profileName = o.roots.firstNotNullOfOrNull { root ->
            root.eden?.let { eden -> eden.profiles?.firstOrNull { it.classicFolderName == shownProfile[root.label] } ?: eden.current }
        }?.name
        opened = o
        saves = found
        return EmulatorUi(
            phase = Phase.READY,
            subtitle = profileName?.let { "Profile: $it" } ?: o.roots.singleOrNull()?.label ?: Format.count(o.roots.size, "folder"),
            readOnly = engine.writeBlock(o) != null,
            notes = notes.toList(),
            notesFailed = failures.isNotEmpty(),
            groups = groups,
        )
    }

    private fun openSave(id: String) {
        val o = opened ?: return
        val (root, unit) = saves[id] ?: return
        nav.push(GameModel(app, o, root, unit))
    }

    private fun addSave(group: Int) {
        val o = opened ?: return
        nav.push(AddSaveModel(app, o, o.roots.getOrNull(group) ?: return))
    }

    private fun showProfile(group: Int, profile: String) {
        val root = opened?.roots?.getOrNull(group) ?: return
        shownProfile[root.label] = profile
        ui = ui.copy(groups = ui.groups.mapIndexed { i, g -> if (i == group) g.copy(profile = profile) else g })
        load(quiet = true)
    }
}

internal enum class Phase { LOADING, ERROR, READY }

/**
 * Whether the error screen offers to pick a folder: every data root [o] found was left out because the emulator keeps
 * no saves there (RetroArch saving next to each game), and the emulator has a route whose folders the user picks.
 */
internal fun canPickFolder(o: Opened, allFiles: Boolean): Boolean =
    allFiles && o.roots.isEmpty() && o.unused.isNotEmpty() && o.emu.entry.routes.any { it.kind == RouteKind.ALL_FILES && it.userPicks }

internal data class EmulatorUi(
    val phase: Phase = Phase.LOADING,
    val error: String? = null,
    /** On an error: a folder the user picks would give the emulator a data root. */
    val canPick: Boolean = false,
    val subtitle: String? = null,
    /** Writes are blocked (no All files access, or a route that only reads). */
    val readOnly: Boolean = false,
    val notes: List<String> = emptyList(),
    /** A folder couldn't be listed, so the notes are an error. */
    val notesFailed: Boolean = false,
    val groups: List<RootGroup> = emptyList(),
)

/** One data root's saves. [heading] when the emulator has several roots; [profiles] when there are profiles to switch. */
internal data class RootGroup(
    val label: String,
    val heading: Boolean,
    val profiles: List<Option>,
    val profile: String?,
    val rows: List<SaveRow>,
)

internal data class SaveRow(val id: String, val title: String, val key: String, val date: String, val size: String, val card: Boolean)

internal fun saveRow(id: String, unit: SaveUnit, nickname: String?) = SaveRow(
    id = id,
    title = gameTitle(nickname, unit),
    key = unit.key,
    date = Format.date(unit.lastModified),
    size = Format.size(unit.sizeBytes),
    card = unit.kind == UnitKind.CARD,
)

@Composable
internal fun EmulatorScreen(
    name: String,
    ui: EmulatorUi,
    list: LazyListState,
    focus: FocusMemory,
    onOpen: (String) -> Unit,
    onAdd: (Int) -> Unit,
    onProfile: (Int, String) -> Unit,
    onRetry: () -> Unit,
    onPick: () -> Unit = {},
) {
    when (ui.phase) {
        Phase.LOADING -> Loading("Reading $name's saves…")
        Phase.ERROR -> ScreenColumn {
            Notice("Can't read $name's saves", body = ui.error, tone = Tone.RED, action = {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (ui.canPick) SecondaryButton("Pick a folder", onPick, Modifier.initialFocus(), icon = Ic.folder)
                    SecondaryButton("Retry", onRetry, if (ui.canPick) Modifier else Modifier.initialFocus(), icon = Ic.refresh)
                }
            })
        }
        Phase.READY -> LazyColumn(state = list, contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
            if (ui.notes.isNotEmpty()) {
                item("notes") {
                    // Focusable, so the D-pad can scroll back up to it.
                    Notice(
                        if (ui.notesFailed) "Some of $name's saves couldn't be read" else "About $name's saves",
                        Modifier.focusRing().focusable(),
                        body = ui.notes.joinToString("\n"),
                        tone = if (ui.notesFailed) Tone.RED else Tone.NEUTRAL,
                    )
                }
            }
            val first = ui.groups.firstNotNullOfOrNull { it.rows.firstOrNull()?.id } ?: "add:0"
            val alone = ui.groups.size == 1 && ui.notes.isEmpty() && ui.groups[0].profiles.isEmpty()
            ui.groups.forEachIndexed { g, group ->
                if (group.heading) item("heading:$g") { GroupHeading(group.label) }
                if (group.profiles.isNotEmpty()) {
                    item("profiles:$g") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("Profile", style = MaterialTheme.typography.titleSmall, color = Palette.Ink2)
                            Choices(group.profiles, group.profile, { onProfile(g, it) }, Modifier.weight(1f))
                        }
                    }
                }
                if (group.rows.isEmpty()) {
                    item("empty:$g") {
                        EmptyState(
                            "No saves found in ${group.label}",
                            if (alone) Modifier.fillParentMaxHeight(0.9f) else Modifier,
                            body = "Start a game on this Thor and save, or add a save copied from your PC.",
                            action = { PrimaryButton("Add a save", { onAdd(g) }, Modifier.focusSlot(focus, "add:$g", first == "add:$g"), icon = Ic.add) },
                        )
                    }
                } else {
                    items(group.rows, key = { "save:${it.id}" }) { row ->
                        ListRow(
                            row.title,
                            { onOpen(row.id) },
                            Modifier.focusSlot(focus, row.id, row.id == first),
                            supporting = row.key.takeIf { it != row.title },
                            trailing = {
                                if (row.card) StockChip("Card", Tone.NEUTRAL)
                                Meta(row.date, width = 104.dp)
                                Meta(row.size)
                            },
                        )
                    }
                    item("add:$g") {
                        ListRow(
                            "Add a save for a game not listed…",
                            { onAdd(g) },
                            Modifier.focusSlot(focus, "add:$g", first = false),
                            leading = { Icon(painterResource(Ic.add), contentDescription = null, tint = Palette.Ink) },
                        )
                    }
                }
            }
        }
    }
}
