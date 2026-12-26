package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pc.Bottle
import java.io.IOException

/**
 * Caps for one bottle scan, so a provider-backed bottle stays fast: [maxDepth] is how many folder levels a walk
 * lists below the folder it starts from; [maxFolders] and [maxEntries] are how many folders, and how many of
 * their entries, the whole scan may list. The defaults are a [GUESS] sized for a DocumentsProvider; tune them
 * on the device.
 */
data class ScanLimits(val maxDepth: Int = 8, val maxFolders: Int = 2000, val maxEntries: Int = 40_000)

/** A [ScanLimits] cap that cut a scan short: something was left unlisted. */
enum class ScanCap { DEPTH, FOLDERS, ENTRIES }

/**
 * How a save was found. KNOWN_ROOT: under a catalog root. PORTABLE: under the folder a game's emulator
 * config names (GSE `local_save_path`, Goldberg `local_save.txt`). UNKNOWN: a 4-8 digit folder holding files
 * under drive_c/users that nothing else explains, shown as "Unknown emulator".
 */
enum class SaveOrigin { KNOWN_ROOT, PORTABLE, UNKNOWN }

/**
 * One Steam-emulator save: [folder] (in the bottle's vfs), named by the Steam [appId], is the unit (design
 * §5.6 route B). [root] is the catalog pattern that found it for KNOWN_ROOT; for PORTABLE and UNKNOWN it is
 * the folder holding it, relative to drive_c, with the bottle user written "{user}" so it can become a
 * catalog root. [sizeBytes] totals its files; [lastModified] is the newest file's, or the folder's own when it
 * holds none. [origin] says how it was found.
 */
data class SteamEmuSave(
    val appId: String,
    val folder: RelPath,
    val root: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val origin: SaveOrigin,
)

/** A game folder in drive_c whose steam_appid.txt or emulator ini names [appId]; [name] is what the app shows. */
data class SteamEmuGame(val appId: String, val folder: RelPath, val name: String)

/**
 * What [SteamEmuScanner.scan] found: [saves], and the [games] whose folders sit in drive_c. [capsHit] is empty
 * when the scan saw everything it looked for; [notes] lists the links it did not follow and the folders it
 * could not read (walking rules, design §5.6).
 */
data class SteamEmuScan(
    val saves: List<SteamEmuSave>,
    val games: List<SteamEmuGame>,
    val capsHit: Set<ScanCap>,
    val notes: List<String>,
)

/**
 * Finds Steam-emulator saves in a bottle (design §5.6 route B). [roots] are catalog patterns relative to
 * drive_c, such as "users/Public/Documents/Steam/CODEX" or "users/{user}/AppData/Roaming/GSE Saves", whose
 * segments are folder names, "{user}" ([Bottle.user]) or "*" (any one folder: "ProgramData", "Steam", "*"
 * finds the steam_api.ini style's ProgramData\Steam\<UserName>). Which roots exist in the owner's bottles
 * is [LIKELY] until the on-device check (§8). Throws [IllegalArgumentException] for an unsafe pattern.
 */
class SteamEmuScanner(roots: List<String>) {
    private val roots = roots.map(::RootPattern)

    /**
     * Every save in [bottle], found in three passes that share one [limits] budget:
     * (a) app-ID folders under each root; (c) 4-8 digit folders holding files anywhere under drive_c/users
     * that (a) did not find; (b) a breadth-first walk of drive_c, minus windows/ and users/, for game folders,
     * to follow their portable-save settings and read their names. Nothing outside drive_c is read (dosdevices
     * sits beside it) and no link is followed.
     */
    fun scan(bottle: Bottle, limits: ScanLimits = ScanLimits()): SteamEmuScan {
        val walker = Walker(bottle.vfs, limits)
        val user = try {
            bottle.user()
        } catch (e: IOException) {
            Bottle.DEFAULT_USER
        } catch (e: IllegalArgumentException) {
            Bottle.DEFAULT_USER // a name in drive_c/users that RelPath refuses, such as one holding '\'
        }
        val found = LinkedHashMap<RelPath, SteamEmuSave>()

        fun addAppIdFolders(parent: RelPath, root: String, origin: SaveOrigin) {
            for (e in walker.list(parent).orEmpty()) {
                if (!e.isDirectory || !isAppId(e.name) || e.path in found) continue
                val size = walker.measure(e.path)
                val time = if (size.files > 0) size.newest else e.lastModified
                found[e.path] = SteamEmuSave(e.name, e.path, root, size.bytes, time, origin)
            }
        }

        for (pattern in roots) {
            for (folder in expand(pattern, bottle.driveC, user, walker)) addAppIdFolders(folder, pattern.raw, SaveOrigin.KNOWN_ROOT)
        }

        val unknown = mutableListOf<SteamEmuSave>()
        val users = bottle.driveC.child("users")
        if (walker.isFolder(users)) {
            walker.walk(users) { _, _, entries ->
                entries.filter { e ->
                    when {
                        !e.isDirectory || e.path in found -> false
                        e.name.length !in 4..8 || !isAppId(e.name) -> true
                        else -> {
                            val size = walker.measure(e.path)
                            if (size.files > 0) {
                                val root = rootName(e.path.parent!!, bottle.driveC, user)
                                unknown += SteamEmuSave(e.name, e.path, root, size.bytes, size.newest, SaveOrigin.UNKNOWN)
                            }
                            false
                        }
                    }
                }
            }
        }

        val games = findGameFolders(bottle.driveC, walker)
        for (folder in games.saveFolders) addAppIdFolders(folder, rootName(folder, bottle.driveC, user), SaveOrigin.PORTABLE)

        val saves = found.values + unknown.filter { it.folder !in found }
        return SteamEmuScan(saves, games.games, walker.capsHit.toSet(), walker.notes.distinct())
    }

    /** The real folders [pattern] names in this bottle. */
    private fun expand(pattern: RootPattern, driveC: RelPath, user: String, walker: Walker): List<RelPath> {
        var paths = listOf(driveC)
        for (segment in pattern.segments) {
            paths = when (segment) {
                RootPattern.ANY -> paths.flatMap { p ->
                    if (!walker.isFolder(p)) emptyList() else walker.list(p).orEmpty().filter { it.isDirectory }.map { it.path }
                }
                RootPattern.USER -> paths.map { it.child(user) }
                else -> paths.map { it.child(segment) }
            }
        }
        return paths.filter(walker::isFolder)
    }

    /** [folder] relative to drive_c, with the bottle user written "{user}". */
    private fun rootName(folder: RelPath, driveC: RelPath, user: String): String {
        val names = folder.relativeTo(driveC).segments.toMutableList()
        if (names.size >= 2 && names[0].equals("users", ignoreCase = true) && names[1] == user) names[1] = RootPattern.USER
        return names.joinToString("/")
    }
}
