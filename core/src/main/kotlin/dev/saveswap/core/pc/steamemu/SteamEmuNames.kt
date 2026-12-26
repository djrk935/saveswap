package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.parse.IniFile
import dev.saveswap.core.pc.Bottle

/** Names for Steam-emulator saves (design §5.6 "Names", §5.8). */
object SteamEmuNames {
    /**
     * The name of the game folder in [bottle] whose steam_appid.txt or emulator ini names [appId], or null when
     * drive_c holds no such folder (games on other drives aren't reached, §2); the app then shows the app ID
     * and a nickname. Walks drive_c within [limits]; a [SteamEmuScan] already carries these in [SteamEmuScan.games].
     */
    fun nameFor(bottle: Bottle, appId: String, limits: ScanLimits = ScanLimits()): String? =
        findGameFolders(bottle.driveC, Walker(bottle.vfs, limits)).games.firstOrNull { it.appId == appId }?.name
}

/** Game folders found in drive_c, and the save folders their portable-save settings point at. */
internal class GameFolders(val games: List<SteamEmuGame>, val saveFolders: List<RelPath>)

/**
 * Walks [driveC] breadth-first, minus windows/ and users/, for folders holding a Steam emulator: steam_appid.txt,
 * steam_settings/, local_save.txt or a known emulator ini. The first (shallowest) folder naming an app ID wins.
 */
internal fun findGameFolders(driveC: RelPath, walker: Walker): GameFolders {
    val games = LinkedHashMap<String, SteamEmuGame>()
    val saveFolders = LinkedHashSet<RelPath>()
    walker.walk(driveC) { dir, depth, entries ->
        val byName = entries.associateBy { it.name.lowercase() }
        val settings = byName["steam_settings"]?.takeIf { it.isDirectory }?.path
        val appId = appIdIn(byName, settings, walker)
        if (appId != null && appId !in games) games[appId] = SteamEmuGame(appId, dir, gameName(dir, driveC))
        saveFolders += portableSaveFolders(dir, byName, settings, driveC, walker)
        entries.filter { it.isDirectory && it.path != settings && !(depth == 0 && it.name.lowercase() in SKIPPED_AT_TOP) }
    }
    return GameFolders(games.values.toList(), saveFolders.toList())
}

/** users/ is scanned on its own; windows/ holds no games. */
private val SKIPPED_AT_TOP = setOf("windows", "users")

/**
 * Emulator inis that carry the app ID, lower case. steam_api.ini ([Steam] AppId) is the style seen on the
 * owner's PC; steam_emu.ini (CODEX, RUNE) is [LIKELY]; the rest are [GUESS] from community knowledge.
 * OnlineFix.ini's RealAppId wins over its FakeAppId (480, Spacewar) [GUESS].
 */
private val EMULATOR_INIS =
    listOf("steam_emu.ini", "steam_api.ini", "onlinefix.ini", "coldclientloader.ini", "steamconfig.ini", "smartsteamemu.ini", "cream_api.ini")

/** The app ID a game folder declares, in the order gbe_fork reads it: steam_settings, then next to the dll. */
private fun appIdIn(byName: Map<String, Entry>, settings: RelPath?, walker: Walker): String? {
    fun txt(path: RelPath) = walker.read(path)?.let { leadingAppId(it.toString(Charsets.UTF_8)) }
    settings?.let { txt(it.child("steam_appid.txt")) }?.let { return it }
    byName["steam_appid.txt"]?.takeIf { !it.isDirectory }?.let { txt(it.path) }?.let { return it }
    for (name in EMULATOR_INIS) {
        val entry = byName[name]?.takeIf { !it.isDirectory } ?: continue
        val ini = IniFile.parse(walker.read(entry.path) ?: continue)
        val id = ini.sectionNames.firstNotNullOfOrNull { ini.get(it, "realappid")?.let(::leadingAppId) }
            ?: ini.sectionNames.firstNotNullOfOrNull { ini.get(it, "appid")?.let(::leadingAppId) }
        if (id != null) return id
    }
    return null
}

/**
 * The save folders a game folder's emulator config names, when they exist. The emulator then keeps
 * `<that folder>/<appid>/` instead of its global folder:
 * - gbe_fork (GSE): `[user::saves] local_save_path` in steam_settings/configs.user.ini, absolute or relative to
 *   the dll folder, which is the folder holding steam_settings [VERIFIED, gbe_fork settings_parser.cpp
 *   parse_local_save, local_storage.cpp `save_directory + appid`, base.cpp get_full_program_path].
 * - Original Goldberg: local_save.txt next to the dll names a folder relative to it [LIKELY in the design;
 *   matches a GitHub mirror of its settings_parser.cpp].
 */
private fun portableSaveFolders(
    dir: RelPath,
    byName: Map<String, Entry>,
    settings: RelPath?,
    driveC: RelPath,
    walker: Walker,
): List<RelPath> {
    val paths = listOfNotNull(
        settings?.let { walker.read(it.child("configs.user.ini")) }?.let { IniFile.parse(it).get("user::saves", "local_save_path") },
        byName["local_save.txt"]?.takeIf { !it.isDirectory }?.let { walker.read(it.path) }?.let(::goldbergSavePath),
    )
    return paths.mapNotNull { raw -> windowsPathUnderDriveC(raw, dir, driveC)?.let { walker.resolve(driveC, it) } }
}

/**
 * Original Goldberg reads at most 32 bytes of local_save.txt as a C string, drops line breaks, turns other
 * unprintable bytes into spaces and appends the result to the dll folder, so it is always relative; an empty file
 * leaves the saves in the dll folder itself (`save_path = program_path + sanitize(array)`).
 */
private fun goldbergSavePath(bytes: ByteArray): String? {
    val text = StringBuilder()
    for (b in bytes.take(32)) {
        val c = b.toInt() and 0xFF
        when {
            c == 0 -> break
            c == '\n'.code || c == '\r'.code -> {}
            c in 0x20..0x7E -> text.append(c.toChar())
            else -> text.append(' ')
        }
    }
    return text.toString().takeIf { ':' !in it }?.trimStart('\\', '/')?.ifEmpty { "." }
}

private val GENERIC_FOLDERS = setOf(
    "game", "bin", "bin32", "bin64", "binaries", "win32", "win64", "x86", "x64", "x86_64",
    "engine", "thirdparty", "steamworks", "plugins", "release", "retail", "shipping",
)
private val STEAMWORKS_VERSION = Regex("steamv\\d+", RegexOption.IGNORE_CASE)

/**
 * [GUESS] The folder a player would call the game: [folder] itself, or its nearest ancestor whose name isn't a
 * build folder like "Game", "x64", "Binaries" or "<name>_Data" ("Dark Souls II/Game" gives "Dark Souls II").
 * Never climbs to drive_c.
 */
internal fun gameName(folder: RelPath, driveC: RelPath): String {
    var current = folder
    while (current.name.lowercase().let { it in GENERIC_FOLDERS || it.endsWith("_data") } || STEAMWORKS_VERSION.matches(current.name)) {
        val parent = current.parent ?: break
        if (parent == driveC || !parent.isInside(driveC)) break
        current = parent
    }
    return current.name
}
