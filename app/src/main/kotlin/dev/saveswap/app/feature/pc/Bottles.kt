package dev.saveswap.app.feature.pc

import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.BottleRule
import dev.saveswap.core.catalog.SteamEmulatorRoot
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.bottles.BottleFinder
import dev.saveswap.core.pc.steamemu.SaveOrigin
import dev.saveswap.core.pc.steamemu.ScanCap
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pc.steamemu.SteamEmuScanner

/**
 * The bottles [rule] describes in one data root ([vfs]), through the core's finder for the rule's layout: drive_c
 * directly in each bottle folder (GameHub Lite / BannerHub), or Winlator's `xuser-<N>/.wine/drive_c`, labelled from
 * its .container file. Only each container pattern's parent folder is listed, never the provider's root.
 */
internal fun findBottles(vfs: Vfs, rule: BottleRule): List<Bottle> {
    val parents = containerParents(rule)
    return if (rule.driveC == "drive_c") BottleFinder.findGameHubBottles(vfs, parents) else parents.flatMap { BottleFinder.findWinlatorBottles(vfs, it) }
}

/** The folders [rule]'s bottles sit in ("files/usr/home/virtual_containers"): what SaveSwap lists. */
internal fun containerParents(rule: BottleRule): List<RelPath> =
    rule.containers.mapNotNull { RelPath.parseOrNull(it.substringBeforeLast('/', "")) }.filterNot { it.isRoot }.distinct()

/** Where SaveSwap looked for bottles, for the user: each container folder under each data root's [rootLabels]. */
internal fun lookedIn(rootLabels: List<String>, rule: BottleRule): List<String> =
    rootLabels.flatMap { root -> containerParents(rule).map { "${root.trimEnd('/')}/${it.value}" } }

/** The Steam-emulator scanner over the catalog's roots. */
internal fun steamScanner(roots: List<SteamEmulatorRoot>): SteamEmuScanner = SteamEmuScanner(roots.map { it.pattern })

/** The folder a bottle lives in: its drive_c minus the rule's drive_c path ("files/usr/home/virtual_containers/3939"). */
internal fun bottleFolder(bottle: Bottle, rule: BottleRule?): RelPath {
    var folder = bottle.driveC
    repeat(rule?.driveC?.split('/')?.size ?: 1) { folder = folder.parent ?: return folder }
    return folder
}

/** Prefs key of a bottle's nickname: "<emulator key>/bottle/<drive_c path>". */
internal fun bottleNicknameKey(emulatorKey: String, bottle: Bottle): String = "$emulatorKey/bottle/${bottle.driveC.value}"

/**
 * Design §5.6: the user's nickname, else the game found inside when [rule]'s bottles hold one game each (GameHub Lite),
 * else the bottle's own label. A container with a name file (Winlator, Ludashi) holds several games, so its name stays.
 */
internal fun bottleLabel(rule: BottleRule?, scan: SteamEmuScan?, nickname: String?, own: String): String =
    nickname?.takeIf { it.isNotBlank() }
        ?: foundGame(scan)?.takeIf { rule?.nameFile == null && it.isNotBlank() }
        ?: own

/** The games found in a container that holds several (its rule has a name file), A to Z: "DARK SOULS II, ELDEN RING"; else null. */
internal fun containerGames(rule: BottleRule?, scan: SteamEmuScan?): String? {
    if (rule?.nameFile == null || scan == null) return null
    return scan.games.map { it.name }.distinct().sortedBy { it.lowercase() }.joinToString(", ").ifEmpty { null }
}

/** The game a scan found inside a bottle: the named game of its first save, else the first game folder in drive_c. */
internal fun foundGame(scan: SteamEmuScan?): String? {
    if (scan == null) return null
    val names = scan.games.associate { it.appId to it.name }
    return scan.saves.firstNotNullOfOrNull { names[it.appId] } ?: scan.games.firstOrNull()?.name
}

/** A save's game name, from the game folder that names its app ID; null when no folder does. */
internal fun gameName(save: SteamEmuSave, scan: SteamEmuScan): String? = scan.games.firstOrNull { it.appId == save.appId }?.name

/** A save's game name, else its app ID. */
internal fun saveName(save: SteamEmuSave, scan: SteamEmuScan): String = gameName(save, scan) ?: save.appId

/** The emulator a save belongs to, as its chip reads: the catalog root's name, or how it was found. */
internal fun rootLabel(save: SteamEmuSave, roots: List<SteamEmulatorRoot>): String = when (save.origin) {
    SaveOrigin.KNOWN_ROOT -> roots.firstOrNull { it.pattern == save.root }?.name ?: save.root
    SaveOrigin.PORTABLE -> "Game folder"
    SaveOrigin.UNKNOWN -> "Unknown emulator"
}

/** [path] as the user reads it inside a bottle: "drive_c/users/Public/…". */
internal fun inDriveC(path: RelPath, driveC: RelPath): String =
    if (path == driveC) "drive_c" else "drive_c/${path.relativeTo(driveC)}"

/**
 * One Steam-emulator save in a bottle's list. [key] is its folder, unique in the bottle. [where] is its emulator
 * ("CODEX"), with its folder added when another save of the same game has the same emulator name; null for a save
 * no known emulator keeps ([unknown]), which shows a chip instead.
 */
data class SaveRow(
    val key: String,
    val appId: String,
    val name: String,
    val where: String?,
    val unknown: Boolean,
    val changed: String,
    val size: String,
)

/** A save row's title when no game folder names its app ID; the row's code shows the ID. */
internal const val UNKNOWN_GAME = "Unknown game"

/** The scan's saves as rows: named games A to Z, then the games no folder names, by app ID. */
internal fun saveRows(scan: SteamEmuScan, driveC: RelPath, roots: List<SteamEmulatorRoot>): List<SaveRow> {
    val labels = scan.saves.map { if (it.origin == SaveOrigin.UNKNOWN) null else rootLabel(it, roots) }
    val counts = scan.saves.mapIndexed { i, s -> s.appId to labels[i] }.groupingBy { it }.eachCount()
    return scan.saves.mapIndexed { i, s ->
        val label = labels[i]
        // Two CODEX roots, or two unknown folders, can hold the same game: only the folder tells them apart.
        val clash = counts.getValue(s.appId to label) > 1
        SaveRow(
            key = s.folder.value,
            appId = s.appId,
            name = gameName(s, scan) ?: UNKNOWN_GAME,
            where = if (clash) listOfNotNull(label, inDriveC(s.folder, driveC)).joinToString(" · ") else label,
            unknown = label == null,
            changed = if (s.lastModified > 0) Format.date(s.lastModified) else "–",
            size = Format.size(s.sizeBytes),
        )
    }.sortedWith(
        // App IDs are digits: shorter first, then digit by digit, is number order without parsing.
        compareBy({ it.name == UNKNOWN_GAME }, { it.name.lowercase() }, { it.appId.length }, { it.appId }, { it.where.orEmpty() }),
    )
}

/** A bottle row's save count: "…" while counting, "?" when the scan failed, "3+ saves" when the scan was cut short. */
internal fun savesMeta(scan: SteamEmuScan?, failed: Boolean): String = when {
    failed -> "?"
    scan == null -> "…"
    scan.capsHit.isNotEmpty() -> "${scan.saves.size}+ saves"
    else -> Format.count(scan.saves.size, "save")
}

/** A bottle row's last change: its newest save's date, "–" with none, "…" while counting. */
internal fun lastChange(scan: SteamEmuScan?, failed: Boolean): String = when {
    failed -> "–"
    scan == null -> "…"
    else -> scan.saves.maxOfOrNull { it.lastModified }?.takeIf { it > 0 }?.let(Format::date) ?: "–"
}

private const val MAX_NOTES = 4

/** The quiet notice under a bottle's saves: what the scan didn't see, as title and body. Null when it saw everything. */
internal fun scanNotice(scan: SteamEmuScan, driveC: RelPath): Pair<String, String>? {
    if (scan.capsHit.isEmpty() && scan.notes.isEmpty()) return null
    val lines = ArrayList<String>()
    if (ScanCap.FOLDERS in scan.capsHit || ScanCap.ENTRIES in scan.capsHit) {
        lines += "This bottle holds more folders than SaveSwap lists in one scan, so a save may be missing here."
    }
    if (ScanCap.DEPTH in scan.capsHit) lines += "Some folders sit deeper than SaveSwap looks, so a save may be missing here."
    val notes = scan.notes.map { it.replace(driveC.value + "/", "drive_c/") }
    lines += notes.take(MAX_NOTES)
    if (notes.size > MAX_NOTES) lines += "And ${notes.size - MAX_NOTES} more."
    val title = if (scan.capsHit.isNotEmpty()) "SaveSwap stopped looking early" else "SaveSwap skipped some folders"
    return title to lines.joinToString("\n")
}

/** The longest nickname: it has to fit a title bar on the Thor. */
internal const val MAX_NICKNAME = 40

/** Why [text] can't be a nickname, or null. Empty clears the nickname. */
internal fun nicknameProblem(text: String): String? =
    if (text.length > MAX_NICKNAME) "Keep it to $MAX_NICKNAME characters" else null
