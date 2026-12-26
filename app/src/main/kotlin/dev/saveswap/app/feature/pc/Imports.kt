package dev.saveswap.app.feature.pc

import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.SteamEmulatorRoot
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.ludusavi.LudusaviGame
import dev.saveswap.core.pc.ludusavi.LudusaviRestorePlan
import dev.saveswap.core.pc.ludusavi.newestState
import dev.saveswap.core.pc.steamemu.SaveOrigin
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pc.steamemu.SteamEmuSource
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

// ---- Route A: Ludusavi ---------------------------------------------------------------------------------------

/** A Ludusavi game's name: its mapping.yaml `name`, else its folder's. */
internal fun ludusaviName(game: LudusaviGame, fallback: String): String =
    game.mapping?.name?.takeIf { it.isNotBlank() } ?: game.folder.name.ifEmpty { fallback }

/** Ludusavi's `when` (UTC, ISO 8601, "2026-12-24T21:03:07.123456789Z") as epoch millis, or null. */
internal fun ludusaviMillis(text: String): Long? = try {
    OffsetDateTime.parse(text.trim()).toInstant().toEpochMilli()
} catch (e: DateTimeParseException) {
    null
}

/** What a Ludusavi game's newest backup is: "Ludusavi backup Dec 24, 21:03 · 3 files". */
internal fun ludusaviDetail(time: String?, files: Int): String {
    val at = time?.let(::ludusaviMillis)
    return (if (at != null) "Ludusavi backup ${Format.dateTime(at)}" else "Ludusavi backup") + " · " + Format.count(files, "file")
}

/** [game]'s row in a list of games: why it can't be restored, else its newest backup's date and file count as columns. */
internal fun ludusaviRow(game: LudusaviGame, fallback: String): ChoiceRow {
    val name = ludusaviName(game, fallback)
    val mapping = game.mapping ?: return ChoiceRow(game.folder.value, name, null, problem = game.problem ?: "This backup can't be read")
    val state = mapping.newestState()
    if (state.files.isEmpty()) return ChoiceRow(game.folder.value, name, null, problem = "This backup has no files")
    val date = state.time?.let(::ludusaviMillis)?.let(Format::date) ?: "?"
    return ChoiceRow(game.folder.value, name, null, meta = listOf(date, Format.count(state.files.size, "file")))
}

/** The ticket's lines for a restore: every mapped file "C:/… → drive_c/…", then every skipped entry "Skipped: … (why)". */
internal fun restoreLines(plan: LudusaviRestorePlan, driveC: RelPath): List<String> =
    plan.mapped.map { "${it.windowsPath} → ${inDriveC(it.bottlePath, driveC)}" } +
        plan.skipped.map { "Skipped: ${it.what} (${it.why})" }

// ---- Route B: Steam-emulator saves ---------------------------------------------------------------------------

/** A catalog root as Windows shows it on the PC: "users/{user}/AppData/Roaming/GSE Saves" → "C:\Users\<you>\AppData\Roaming\GSE Saves". */
internal fun windowsPath(pattern: String): String =
    "C:\\" + pattern.split('/').mapIndexed { i, s ->
        when {
            s == "{user}" -> "<you>"
            s == "*" -> "<name>"
            i == 0 && s == "users" -> "Users"
            else -> s
        }
    }.joinToString("\\")

/** "On your PC" for Steam-emulator saves: each emulator and where it keeps a game's `<app ID>` folder on Windows. */
internal fun steamPcHints(roots: List<SteamEmulatorRoot>): List<Pair<String, String>> =
    roots.map { it.name to windowsPath(it.pattern) + "\\<app ID>" }

/**
 * The bottle's save a picked one replaces without asking: the only save for its app ID, else the only one under the
 * root the PC kept it under. Null when the bottle has none (an add) or the user must choose among several.
 */
internal fun replaceMatch(saves: List<SteamEmuSave>, info: SteamEmuSource): SteamEmuSave? {
    val matches = saves.filter { it.appId == info.appId }
    // A wildcard root ("ProgramData/Steam/*") can hold one game's folder twice: never pick one of those silently.
    return matches.singleOrNull() ?: matches.singleOrNull { it.origin == SaveOrigin.KNOWN_ROOT && it.root == info.rootPattern }
}

/** The picked save's ticket line: "CODEX save for app 1245620 · 3 files · 48 KB". */
internal fun importDetail(info: SteamEmuSource, roots: List<SteamEmulatorRoot>): String {
    val emulator = info.rootPattern?.let { p -> roots.firstOrNull { it.pattern == p }?.name } ?: "Steam-emulator"
    return "$emulator save for app ${info.appId} · ${Format.count(info.fileCount, "file")} · ${Format.size(info.totalBytes)}"
}

/**
 * A folder a new Steam-emulator save can go under (design §5.6 route B, add): [folder] in the bottle's vfs,
 * [exists] false when the save would create it too, [fromPc] when the PC kept the save under the same root.
 */
data class RootChoice(val folder: RelPath, val name: String, val exists: Boolean, val fromPc: Boolean)

/** [pattern] in [bottle] for its Wine [user]; null when a segment is "*", which only an existing folder can fill. */
internal fun resolveRoot(pattern: String, bottle: Bottle, user: String): RelPath? {
    val segments = pattern.split('/')
    if ("*" in segments) return null
    return RelPath.parseOrNull(segments.joinToString("/") { if (it == "{user}") user else it })?.let(bottle.driveC::resolve)
}

/**
 * Where a save with no folder in the bottle yet may go, best first: the root the PC kept it under ([pcRoot], even when
 * the bottle lacks that folder, since the import then creates it), then the roots that already hold Steam-emulator
 * saves here, then the other catalog roots that exist in the bottle ([isFolder]). Roots the bottle doesn't have are
 * left out: the game's emulator creates its own folder the first time the game saves.
 */
internal fun rootChoices(
    bottle: Bottle,
    user: String,
    roots: List<SteamEmulatorRoot>,
    scan: SteamEmuScan,
    pcRoot: String?,
    isFolder: (RelPath) -> Boolean,
): List<RootChoice> {
    fun name(pattern: String) = roots.firstOrNull { it.pattern == pattern }?.name ?: pattern
    val out = LinkedHashMap<RelPath, RootChoice>()
    pcRoot?.let { p -> resolveRoot(p, bottle, user)?.let { out[it] = RootChoice(it, name(p), isFolder(it), fromPc = true) } }
    for (save in scan.saves) {
        val parent = save.folder.parent ?: continue
        if (save.origin == SaveOrigin.KNOWN_ROOT && parent !in out) out[parent] = RootChoice(parent, name(save.root), exists = true, fromPc = false)
    }
    for (root in roots) {
        val folder = resolveRoot(root.pattern, bottle, user) ?: continue
        if (folder !in out && isFolder(folder)) out[folder] = RootChoice(folder, root.name, exists = true, fromPc = false)
    }
    return out.values.toList()
}
