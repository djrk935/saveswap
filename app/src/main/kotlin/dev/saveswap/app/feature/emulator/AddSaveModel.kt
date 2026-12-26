package dev.saveswap.app.feature.emulator

import android.net.Uri
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.QuietButton
import dev.saveswap.app.ui.components.ScreenColumn
import dev.saveswap.app.ui.components.StockChip
import dev.saveswap.app.ui.components.TextDialog
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.components.WritingNotice
import dev.saveswap.app.ui.components.rememberSourcePicker
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.catalog.KeyFormat
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Converters
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Source
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.locate.AddTargets
import dev.saveswap.core.locate.DolphinGci
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.GciHeader
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Add a save for a game the emulator has no save for yet: the kind of save, the pick, then the game key and any
 * folder choice the save's path needs (an Eden profile, a region...), prefilled from the pick when it carries them.
 */
class AddSaveModel(app: AppContext, val opened: Opened, val root: DataRootView) : Dest(app) {
    override val title: String get() = "Add a save"
    override val subtitle: String get() = if (opened.roots.size > 1) "${opened.name} · ${root.label}" else opened.name

    private val rules = addableRules(opened.emu.entry.units)
    private val profiles = root.eden?.profiles.orEmpty().map { Option(it.classicFolderName, it.name) } +
        Option(AddTargets.EDEN_DEVICE_PROFILE, "Device save")
    private var kind by mutableIntStateOf(0)
    private var block by mutableStateOf(engine.block(opened))
    private var pickName by mutableStateOf<String?>(null)
    private var pickDetail by mutableStateOf("")
    private val values = mutableStateMapOf<String, String>()
    private var busy by mutableStateOf<String?>(null)
    private var refusal by mutableStateOf<Refusal?>(null)
    private var editing by mutableStateOf<String?>(null)

    // The pick waiting for Continue; this screen closes it unless a ticket took it over.
    private var staged: StagedSource? = null
    private var gci: GciHeader? = null
    private var job: Job? = null

    private val rule: UnitRule? get() = rules.getOrNull(kind)

    internal val ui: AddSaveUi
        get() {
            val rule = rule
            val needsProfile = rule != null && captures(rule).any { it.name == "profile" }
            return AddSaveUi(
                kinds = if (rules.size > 1) rules.map(::kindLabel) else emptyList(),
                kind = kind,
                block = block,
                refusal = refusal,
                busy = busy,
                pick = pickName?.let { PickUi(it, pickDetail) },
                fields = if (rule != null && pickName != null) addFields(rule, values, profiles) else emptyList(),
                note = if (needsProfile && profiles.size == 1) noProfiles(opened.name) else null,
                empty = rule == null,
                writing = engine.busy,
            )
        }

    @Composable
    override fun Content() {
        // Shown again through the rail: access or the writes switch may have changed in Settings meanwhile.
        LaunchedEffect(Unit) { block = engine.block(opened) }
        val context = LocalContext.current
        val picker = rememberSourcePicker(onFile = { pick(it, folder = false) }, onFolder = { pick(it, folder = true) })
        val ui = ui
        AddSaveScreen(
            emulator = opened.name,
            ui = ui,
            onKind = ::chooseKind,
            onPickFile = picker::pickFile,
            onPickFolder = picker::pickFolder,
            onPickAnother = ::clearPick,
            onEdit = { editing = it },
            onChoose = { id, value -> values[id] = value },
            onContinue = ::proceed,
            onTurnOn = { openAllFilesAccess(context, app::say) },
        )
        val rule = rule
        val field = ui.fields.firstOrNull { it.id == editing }
        if (rule != null && field != null) {
            TextDialog(
                title = field.label,
                label = field.label,
                initial = field.value,
                onConfirm = { text ->
                    values[field.id] = if (field.id == "key" && rule.key == KeyFormat.UPPER) text.uppercase() else text
                    editing = null
                },
                onDismiss = { editing = null },
                body = field.hint,
                confirm = "Use",
                validate = { fieldProblem(rule, field.id, it) },
            )
        }
    }

    override fun onResume() {
        block = engine.block(opened)
    }

    override fun onPop() {
        super.onPop()
        val s = staged
        staged = null
        if (s != null) app.scope.launch { release(s) }
    }

    private fun chooseKind(index: Int) {
        if (index == kind) return
        kind = index
        clearPick()
    }

    private fun clearPick() {
        val s = staged
        staged = null
        gci = null
        pickName = null
        values.clear()
        refusal = null
        if (s != null) scope.launch { release(s) }
    }

    private fun pick(uri: Uri, folder: Boolean) {
        val rule = rule ?: return
        job?.cancel()
        clearPick()
        job = scope.launch {
            busy = "Reading the picked save…"
            var owned: StagedSource? = null
            try {
                val fresh = if (folder) engine.stageFolder(uri) else engine.stageFile(uri)
                owned = fresh
                val name = fresh.source.displayName
                busy = "Checking $name…"
                val gciRule = rule.key == KeyFormat.GCI_HEADER
                val (detection, header) = withContext(Dispatchers.IO) { detect(fresh.source, rule) to if (gciRule) readGci(fresh.source) else null }
                if (detection == null || (gciRule && header == null)) {
                    // The text Converters.plan gives when no converter of the kind knows the pick.
                    refusal = Refusal("Can't use $name", "$name doesn't look like a ${systemOf(rule).label} save SaveSwap can use here")
                    return@launch
                }
                staged = fresh
                owned = null
                gci = header
                pickName = name
                pickDetail = fromDetail(detection)
                values.putAll(prefill(rule, detection.gameKey, name, header, defaultProfile()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Staging refusals (ConvertException) carry their message for the user.
                refusal = Refusal("Can't use the picked save", Format.problem(e))
            } finally {
                release(owned)
                busy = null
            }
        }
    }

    private fun proceed() {
        val rule = rule ?: return
        val source = staged ?: return
        val name = pickName ?: return
        val key = gameKeyOf(rule, values, gci) ?: return
        val choices = choicesOf(rule, values, gci)
        job?.cancel()
        refusal = null
        job = scope.launch {
            busy = "Checking $name…"
            try {
                val target = engine.addTarget(opened, root, rule, key, choices)
                val planned = engine.plan(source, target, rule.converters, systemOf(rule))
                // Left meanwhile (another section): the ticket would open on the wrong stack. The pick stays.
                if (nav.current !== this@AddSaveModel) {
                    refusal = Refusal("Check $name again", "You left this screen while SaveSwap checked it. Continue checks it again.")
                    return@launch
                }
                val profile = choices["profile"]?.let { p -> profiles.firstOrNull { it.value.equals(p, ignoreCase = true) }?.label }
                val write = WriteJob.Write(
                    opened = opened,
                    action = "Add save",
                    toLabel = toLabel(opened.name, profile, target.gameKey ?: key),
                    toDetail = toDetail(target),
                    backupFolder = engine.backupFolder(target),
                    plan = planned.plan,
                    fromLabel = name,
                    fromDetail = fromDetail(planned.detection),
                    sourceName = name,
                    staged = source,
                )
                staged = null // the ticket closes it now
                clearPick()
                // The form is spent (the pick went to the ticket), so Back from the ticket goes to the emulator's list.
                nav.replace(ApplyModel(app, write))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // AddTargets and the converters refuse with a message for the user (ConvertException).
                refusal = Refusal("Can't add $name", Format.problem(e))
            } finally {
                busy = null
            }
        }
    }

    private fun systemOf(rule: UnitRule): GameSystem = rule.system ?: opened.emu.entry.systems.first()

    private fun defaultProfile(): String? =
        root.eden?.current?.classicFolderName ?: AddTargets.EDEN_DEVICE_PROFILE.takeIf { profiles.size == 1 }
}

private fun noProfiles(emulator: String) =
    "SaveSwap can't read $emulator's profiles here, so it can only add a device save, which few games use. " +
        "For most games, start the game once on this Thor and save, then use Replace on that save."

/** What the first of [rule]'s converters recognises in [source], or null. */
private fun detect(source: Source, rule: UnitRule): Detection? =
    rule.converters.firstNotNullOfOrNull { id -> runCatching { Converters.byId(id)?.detect(source) }.getOrNull() }

// The largest .gci Dolphin loads: the header and 2043 blocks.
private const val MAX_GCI = 0x40L + GciHeader.MAX_BLOCKS * 0x2000L

/** The .gci header of the picked file, or of the only file in a picked folder; null when there is none. */
private fun readGci(source: Source): GciHeader? = runCatching {
    val top = source.vfs.stat(source.root)?.takeIf { !it.isSymlink } ?: return null
    val file = if (top.isDirectory) source.vfs.list(source.root).singleOrNull()?.takeIf { !it.isDirectory && !it.isSymlink } ?: return null else top
    GciHeader.parse(source.vfs.readBytes(file.path, MAX_GCI))
}.getOrNull()

internal data class AddSaveUi(
    /** The kinds of save to choose from; empty when there is only one. */
    val kinds: List<String>,
    val kind: Int,
    val block: Block?,
    val refusal: Refusal?,
    val busy: String?,
    val pick: PickUi?,
    val fields: List<AddField>,
    val note: String?,
    /** No kind of save of this emulator can be added. */
    val empty: Boolean = false,
    /** Another change is being written: picking waits for it (one at a time). */
    val writing: Boolean = false,
)

internal data class PickUi(val name: String, val detail: String)

/** One thing the form asks for: the game key ("key") or a capture of the save's path. [options] non-empty: a choice. */
internal data class AddField(
    val id: String,
    val label: String,
    /** What to enter, and the message while the value can't be used: "Enter a title ID, like 0100F2C0115B6000". */
    val hint: String,
    val value: String,
    val options: List<Option>,
    val problem: String?,
)

// Mirrors EdenLayout's account and device prefixes (core keeps them internal); AddTargets refuses both layouts.
internal fun addableRules(rules: List<UnitRule>): List<UnitRule> =
    rules.filterNot { it.pattern.startsWith("user/save/account/") || it.pattern.startsWith("user/save/device/") }

/** The kind of save a rule holds, for the kind choice. */
internal fun kindLabel(rule: UnitRule): String = when (rule.converters.firstOrNull()) {
    ConverterIds.N3DS_EXTDATA -> "Extra data"
    ConverterIds.NDS_RAW -> "Save file (.${rule.pattern.substringAfterLast('.')})"
    ConverterIds.GC_GCI -> "GameCube save (.gci)"
    ConverterIds.GC_RAW_CARD -> "GameCube memory card"
    ConverterIds.WII_DATA -> "Wii save"
    ConverterIds.PS1_CARD -> if (rule.kind == UnitKind.CARD) "Shared memory card" else "Per-game memory card"
    ConverterIds.PS2_CARD -> if (rule.kind == UnitKind.CARD) "Memory card" else "Per-game memory card"
    ConverterIds.PS2_FOLDER_CARD_SAVE -> "Save in a folder memory card"
    ConverterIds.RETROARCH_SRM -> if ('/' in rule.pattern) "Save in a core folder" else "Save in the saves folder"
    else -> "Game save"
}

/** One capture of a rule's path: `{name:type}` between a literal [prefix] and [suffix] in one segment. */
internal data class Capture(val name: String, val type: Regex?, val prefix: String, val suffix: String, val last: Boolean)

private val CAPTURE = Regex("""(.*?)\{([A-Za-z][A-Za-z0-9_]*)(?::([A-Za-z0-9]+))?}(.*)""")

// PathPattern's capture types (core keeps its table private); AddTargets checks them again.
private val TYPES = mapOf(
    "hex16" to Regex("[0-9A-Fa-f]{16}"),
    "hex8" to Regex("[0-9A-Fa-f]{8}"),
    "hex" to Regex("[0-9A-Fa-f]+"),
    "digits" to Regex("[0-9]+"),
    "serial" to Regex("[A-Za-z]{4}-[0-9]{5}"),
)

internal fun captures(rule: UnitRule): List<Capture> {
    val segments = rule.pattern.split('/')
    return segments.mapIndexedNotNull { i, s ->
        CAPTURE.matchEntire(s)?.destructured?.let { (prefix, name, type, suffix) -> Capture(name, TYPES[type], prefix, suffix, i == segments.lastIndex) }
    }
}

private val KEYED = setOf(KeyFormat.UPPER, KeyFormat.AS_IS)

internal val REGIONS = listOf(Option("USA", "USA"), Option("EUR", "Europe"), Option("JAP", "Japan"))

private class Ask(val label: String, val what: String, val example: String) {
    val hint: String get() = "Enter $what, like $example"
}

private fun keyAsk(rule: UnitRule): Ask = when (rule.converters.firstOrNull()) {
    ConverterIds.SWITCH_EDEN -> Ask("Title ID", "a title ID", "0100F2C0115B6000")
    ConverterIds.N3DS_SAVE -> Ask("Title ID", "a title ID starting 00040000", "0004000000055D00")
    ConverterIds.N3DS_EXTDATA -> Ask("Extra data ID", "an extra data ID starting 00000000", "000000000000055D")
    ConverterIds.WIIU_CEMU -> Ask("Title ID", "a title ID starting 00050000", "0005000010101C00")
    ConverterIds.WII_DATA -> Ask("Title ID", "a title ID starting 00010000", "0001000052534245")
    ConverterIds.NDS_RAW, ConverterIds.NDS_DRASTIC -> Ask("ROM name", "the ROM's file name without its extension", "Pokemon - Platinum (USA)")
    ConverterIds.RETROARCH_SRM -> Ask("ROM name", "the ROM's file name without its extension", "Super Metroid (USA)")
    ConverterIds.PS1_CARD ->
        if (rule.kind == UnitKind.CARD) Ask("Card", "shared_card_ and the slot", "shared_card_1") else Ask("Card name", "the card's name without _1.mcd", "Crash Bandicoot (USA)")
    ConverterIds.PS2_CARD -> Ask("Serial", "the game's serial", "SLUS-21274")
    ConverterIds.PS2_FOLDER_CARD_SAVE -> Ask("Save folder", "the save folder's name", "BASLUS-21274")
    ConverterIds.PS3_SAVEDATA -> Ask("Save folder", "the save folder's name", "BLUS30443-SAVE00")
    ConverterIds.PSP_SAVEDATA -> Ask("Save folder", "the save folder's name", "ULUS10041DATA00")
    ConverterIds.VITA_SAVEDATA -> Ask("Save folder", "the save folder's name", "PCSE00082")
    else -> Ask("Game key", "the game's key", rule.keyPrefix.ifEmpty { "…" })
}

private fun captureAsk(c: Capture): Ask = when (c.name) {
    "card" -> if (c.last) Ask("Memory card", "the card's file name without ${c.suffix}", "Mcd001") else Ask("Folder memory card", "the folder card's name", "Mcd001.ps2")
    "core" -> Ask("Core folder", "the core's folder name", "Snes9x")
    "user" -> Ask("User folder", "the user folder's number", "00000001")
    else -> Ask(c.name.replaceFirstChar(Char::uppercaseChar), "the ${c.name}", "…")
}

/** [value] fills [c] as one safe name of its type. */
private fun fits(c: Capture, value: String): Boolean =
    value.isNotEmpty() && c.type?.matches(value) != false && RelPath.parseOrNull(c.prefix + value + c.suffix)?.segments?.size == 1

private fun keyFits(rule: UnitRule, c: Capture, key: String): Boolean {
    if (!key.startsWith(rule.keyPrefix, ignoreCase = true)) return false
    val rest = key.substring(rule.keyPrefix.length)
    return fits(c, rest) && rule.skipPrefix?.let { (c.prefix + rest + c.suffix).startsWith(it) } != true
}

/** The form for [rule] with [values]: the game key unless it comes from the file, then each other capture of its path. */
internal fun addFields(rule: UnitRule, values: Map<String, String>, profiles: List<Option>): List<AddField> = captures(rule).mapNotNull { c ->
    val value = values[c.name].orEmpty()
    fun choice(label: String, options: List<Option>): AddField {
        val hint = "Choose a ${label.lowercase()}"
        return AddField(c.name, label, hint, value, options, hint.takeIf { options.none { it.value == value } })
    }
    when {
        c.name == "key" && rule.key in KEYED -> keyAsk(rule).let { AddField(c.name, it.label, it.hint, value, emptyList(), it.hint.takeUnless { keyFits(rule, c, value) }) }
        c.name == "file" && rule.key == KeyFormat.GCI_HEADER -> null // Dolphin's own name for the save, from the .gci header
        c.name == "profile" -> choice("Profile", profiles)
        c.name == "region" -> choice("Region", REGIONS)
        else -> captureAsk(c).let { AddField(c.name, it.label, it.hint, value, emptyList(), it.hint.takeUnless { fits(c, value) }) }
    }
}

/** Why [value] can't be [rule]'s field [id], or null. */
internal fun fieldProblem(rule: UnitRule, id: String, value: String): String? =
    addFields(rule, mapOf(id to value), emptyList()).firstOrNull { it.id == id }?.problem

/** The game key AddTargets takes: the key field, the file name a whole-card rule makes, or the .gci header's. */
internal fun gameKeyOf(rule: UnitRule, values: Map<String, String>, gci: GciHeader?): String? = when (rule.key) {
    KeyFormat.UPPER, KeyFormat.AS_IS -> values["key"]
    KeyFormat.FILE_NAME -> {
        val c = captures(rule).lastOrNull { it.last }
        if (c == null) rule.pattern.substringAfterLast('/') else values[c.name]?.let { c.prefix + it + c.suffix }
    }
    KeyFormat.GCI_HEADER -> gci?.gameKey
}

/** The captures AddTargets fills besides the key; for a .gci, Dolphin's file name from the header. */
internal fun choicesOf(rule: UnitRule, values: Map<String, String>, gci: GciHeader?): Map<String, String> {
    val out = values.filterKeys { it != "key" }.toMutableMap()
    if (rule.key == KeyFormat.GCI_HEADER && gci != null) out["file"] = DolphinGci.fileName(gci).removeSuffix(".gci")
    return out
}

/** Starting values for [rule]'s fields: the pick's own key or file name when they fit, then the usual defaults. */
internal fun prefill(rule: UnitRule, sourceKey: String?, displayName: String, gci: GciHeader?, profile: String?): Map<String, String> {
    val out = HashMap<String, String>()
    for (c in captures(rule)) {
        val value = when {
            c.name == "key" && rule.key in KEYED ->
                sourceKey?.let { if (rule.key == KeyFormat.UPPER) it.uppercase() else it }?.takeIf { keyFits(rule, c, it) }
            rule.key == KeyFormat.FILE_NAME && c.last -> listOfNotNull(sourceKey, displayName).firstNotNullOfOrNull { inner(c, it) } ?: default(c)
            c.name == "region" -> gci?.let(DolphinGci::regionFolder)
            c.name == "profile" -> profile
            else -> default(c)
        }
        if (value != null) out[c.name] = value
    }
    return out
}

/** The part of [name] that fills [c], when [name] has its prefix and suffix. */
private fun inner(c: Capture, name: String): String? {
    if (name.length <= c.prefix.length + c.suffix.length) return null
    if (!name.startsWith(c.prefix, ignoreCase = true) || !name.endsWith(c.suffix, ignoreCase = true)) return null
    return name.substring(c.prefix.length, name.length - c.suffix.length).takeIf { fits(c, it) }
}

// PCSX2's first card, and RPCS3's first user [LIKELY: the defaults each emulator creates].
private fun default(c: Capture): String? = when (c.name) {
    "card" -> if (c.last) "Mcd001" else "Mcd001.ps2"
    "user" -> "00000001"
    else -> null
}

@Composable
internal fun AddSaveScreen(
    emulator: String,
    ui: AddSaveUi,
    onKind: (Int) -> Unit,
    onPickFile: () -> Unit,
    onPickFolder: () -> Unit,
    onPickAnother: () -> Unit,
    onEdit: (String) -> Unit,
    onChoose: (String, String) -> Unit,
    onContinue: () -> Unit,
    onTurnOn: () -> Unit,
) {
    if (ui.busy != null) {
        Loading(ui.busy)
        return
    }
    if (ui.empty) {
        EmptyState(
            "SaveSwap can't add saves to $emulator yet",
            body = "Start the game once on this Thor and save, then use Replace on that save.",
            icon = Ic.info,
        )
        return
    }
    val writable = ui.block == null
    // One thing leads the D-pad, the first that must be read or done: the block, a refusal, the device-save note, the form.
    // Focus on something further down would scroll a notice at the top out of view.
    val refusalLeads = writable && ui.refusal != null
    val noteLeads = writable && ui.refusal == null && ui.note != null
    val formLeads = writable && ui.refusal == null && ui.note == null
    ScreenColumn {
        ui.block?.let { BlockNotice(it, emulator, onTurnOn, modifier = Modifier.initialFocus()) }
        ui.refusal?.let { Notice(it.title, Modifier.initialFocusIf(refusalLeads).focusRing().focusable(), body = it.reason, tone = Tone.RED) }
        ui.note?.let { Notice("Only a device save", Modifier.initialFocusIf(noteLeads).focusRing().focusable(), body = it) }
        if (ui.kinds.isNotEmpty()) {
            GroupHeading("Kind of save")
            Choices(ui.kinds.mapIndexed { i, k -> Option("$i", k) }, "${ui.kind}", { onKind(it.toInt()) })
        }
        GroupHeading("Save from your PC")
        val pick = ui.pick
        if (pick == null) {
            Text(
                "A file, a zip or a folder, as the PC emulator keeps it. SaveSwap checks it before anything is written.",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Ink2,
            )
            // While another change is written, this holds the D-pad; the pickers take it back after.
            if (ui.writing) WritingNotice(Modifier.initialFocusIf(formLeads))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PickButtons(onPickFile, onPickFolder, enabled = writable && !ui.writing, modifier = Modifier.initialFocusIf(formLeads && !ui.writing))
            }
        } else {
            ListRow(
                pick.name,
                onClick = null,
                supporting = pick.detail,
                leading = { Icon(painterResource(Ic.file), contentDescription = null, tint = Palette.Ink2) },
                focusable = true,
            )
            // The D-pad starts on the first thing still missing, else on Continue; filling one moves it on.
            val lead = ui.fields.indexOfFirst { it.problem != null }
            ui.fields.forEachIndexed { i, field ->
                val first = Modifier.initialFocusIf(formLeads && i == lead)
                if (field.options.isNotEmpty()) {
                    GroupHeading(field.label)
                    Choices(field.options, field.value, { onChoose(field.id, it) }, lead = first)
                } else {
                    ListRow(
                        field.label,
                        { onEdit(field.id) },
                        first,
                        supporting = listOfNotNull(field.value.ifEmpty { null }, field.problem).joinToString(" · "),
                        trailing = { if (field.problem != null && field.value.isNotEmpty()) StockChip("Check", Tone.RED) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Continue", onContinue, Modifier.initialFocusIf(formLeads && lead < 0), enabled = writable && lead < 0)
                QuietButton("Pick another", onPickAnother)
            }
        }
    }
}
