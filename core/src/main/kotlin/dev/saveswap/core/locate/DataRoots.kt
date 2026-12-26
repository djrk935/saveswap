package dev.saveswap.core.locate

import dev.saveswap.core.catalog.DataRootKind
import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.parse.EdenConfig
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.parse.EdenProfiles
import dev.saveswap.core.parse.IniFile

/** A folder an emulator uses: inside the route's [Vfs], or somewhere that route can't reach. */
sealed interface Place {
    /** Inside the route; [path] is relative to the route's [Vfs] root. */
    data class InRoute(val path: RelPath) : Place

    /**
     * Outside the route's base folder, at [absolutePath]: a device path without a trailing '/', with /sdcard,
     * /storage/self/primary and /mnt/sdcard written as [DataRoots.INTERNAL_STORAGE]. The user reaches it by picking it.
     */
    data class Elsewhere(val absolutePath: String) : Place
}

/**
 * Who uses an Eden-family emulator, from its config.ini and profiles.dat. [nand] is the NAND folder, which holds
 * profiles.dat ([DataRoots.EDEN_PROFILES]) even when saves live elsewhere. [currentUser] is config.ini's current_user
 * (0 when unset or unreadable). [profiles] is null when profiles.dat can't be read: missing, broken, or [nand] is
 * outside the route.
 */
data class EdenUsers(val nand: Place, val currentUser: Int, val profiles: List<EdenProfile>?) {
    /** The profile Eden runs as ([EdenProfiles.current]); null when [profiles] is null or empty. */
    val current: EdenProfile? get() = profiles?.let { EdenProfiles.current(it, currentUser) }
}

/**
 * An emulator's data root (where its save units sit), notes for the user, and for the Eden family its [EdenUsers].
 * [unused]: the emulator keeps no saves in [root] after all (RetroArch set to save next to each game), so this route
 * has no data root; [notes] say what to do instead.
 */
data class DataRootResult(val root: Place, val notes: List<String>, val eden: EdenUsers? = null, val unused: Boolean = false)

/** Finds an emulator's data root below one of its routes (design §5.3). */
object DataRoots {
    /** Internal shared storage. /sdcard, /storage/self/primary and /mnt/sdcard are the same folder. */
    const val INTERNAL_STORAGE = "/storage/emulated/0"

    /** profiles.dat, relative to Eden's NAND folder, not the save folder [VERIFIED: yuzu-family profile_manager.cpp, as in EdenProfiles]. */
    const val EDEN_PROFILES = "system/save/8000000000000010/su/avators/profiles.dat"

    /**
     * The data root of [entry] below [base], the route's base folder in [vfs]. [baseAbsolute] is that folder's absolute
     * device path, or null when unknown; configured paths inside it map into the route, the rest are [Place.Elsewhere].
     * [entry] must be filled in for its package ([EmulatorEntry.forPackage]).
     *
     * - FIXED: [base] + the catalog path. When the entry lists Eden-layout units (Citron Neo, whose Android build has no
     *   folder settings), that folder is also its NAND, and [DataRootResult.eden] gives its profiles and current user
     *   from <base>/config/config.ini, as for INI [LIKELY: Citron keeps the yuzu-family config.ini; its profiles.dat
     *   path is VERIFIED in research].
     * - INI (the Eden family): config.ini below [base], read with [EdenConfig]. Saves sit under the save folder,
     *   else the NAND folder; Eden skips a configured folder that doesn't exist and keeps its default, base + the
     *   catalog path ("nand"), for that setting [VERIFIED in source: android_config ReadPathValues, path_util
     *   SetEdenPath]. Eden always writes its NAND path, so pass [baseAbsolute] for its provider route too: the provider
     *   root is /storage/emulated/0/Android/data/<pkg>/files [VERIFIED in source: DocumentProvider uses
     *   getExternalFilesDir(null)]. [DataRootResult.eden] tells which profile is current.
     * - RETROARCH_CFG: retroarch.cfg read through [internal], a [Vfs] rooted at [INTERNAL_STORAGE] (Shizuku), since it
     *   sits in Android/data. An empty value or "default" (that exact case) means the default; so does a folder that
     *   doesn't exist [VERIFIED in source: RetroArch configuration.c, savefile_directory]. With savefiles_in_content_dir
     *   "true", RetroArch saves next to each game and ignores that folder, so the result is [DataRootResult.unused]
     *   [VERIFIED in research: RetroArch runloop.c].
     *
     * A config file that can't be read, or a value that isn't a plain absolute path ("." or ".." segments are
     * refused), gives the default with a note. Throws [IllegalArgumentException] when [baseAbsolute] isn't an absolute
     * path or the entry's config file still holds "{pkg}".
     */
    fun locate(entry: EmulatorEntry, vfs: Vfs, base: RelPath, baseAbsolute: String?, internal: Vfs? = null): DataRootResult {
        val baseAbs = baseAbsolute?.let { requireNotNull(normalizeAbsolute(it)) { "\"$it\" isn't an absolute path" } }
        val finder = Finder(vfs, base, baseAbs, base.resolve(RelPath.of(entry.dataRoot.path)), entry.displayName)
        return when (entry.dataRoot.kind) {
            DataRootKind.FIXED ->
                if (entry.units.any { EdenLayout.kind(it) != null }) finder.eden(RelPath.of(EDEN_CONFIG), movable = false)
                else DataRootResult(Place.InRoute(finder.default), emptyList())
            DataRootKind.INI -> finder.eden(configFile(entry), movable = true)
            DataRootKind.RETROARCH_CFG -> finder.retroArch(configFile(entry), entry.dataRoot.keys, internal)
        }
    }

    private fun configFile(entry: EmulatorEntry): RelPath {
        val file = requireNotNull(entry.dataRoot.file) { "${entry.id}: the data root names no config file" }
        require("{pkg}" !in file) { "${entry.id}: fill in the package with EmulatorEntry.forPackage first" }
        return RelPath.of(file)
    }
}

private const val MAX_CONFIG_BYTES = 1L shl 20

// The Eden family's settings file below the emulator's user folder [VERIFIED in research: <root>/config/config.ini].
private const val EDEN_CONFIG = "config/config.ini"

// RetroArch's switch for saving next to each game (it writes "true" or "false").
private const val SAVES_IN_CONTENT_DIR = "savefiles_in_content_dir"
//noinspection SdCardPath: these are the aliases being mapped to INTERNAL_STORAGE, not paths to use
private val ALIASES = listOf("/sdcard", "/storage/self/primary", "/mnt/sdcard")

/** [path] without empty segments or a trailing '/', aliases mapped; null unless it is absolute with no "." or ".." segment. */
private fun normalizeAbsolute(path: String): String? {
    val trimmed = path.trim()
    if (!trimmed.startsWith("/")) return null
    val rel = RelPath.parseOrNull(trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/"))
    if (rel == null || rel.isRoot) return null
    val joined = "/${rel.value}"
    val alias = ALIASES.firstOrNull { joined == it || joined.startsWith("$it/") } ?: return joined
    return DataRoots.INTERNAL_STORAGE + joined.removePrefix(alias)
}

private class Finder(val vfs: Vfs, val base: RelPath, val baseAbs: String?, val default: RelPath, val name: String) {
    val notes = ArrayList<String>()

    /** An Eden-family data root; [movable] when the emulator honours its NAND and save folder settings (INI). */
    fun eden(file: RelPath, movable: Boolean): DataRootResult {
        val bytes = vfs.readSmall(base.resolve(file), MAX_CONFIG_BYTES)
        if (bytes == null) notes += "Couldn't read $name's settings ($file), so SaveSwap assumes its default folders and first profile"
        val config = bytes?.let { EdenConfig.from(IniFile.parse(it)) } ?: EdenConfig(0, null, null)
        val nand = config.nandDirectory?.takeIf { movable }?.let { folder(it, "$name's NAND folder") } ?: Place.InRoute(default)
        // No save folder means the NAND folder; a missing one leaves the default even when the NAND moved (see locate).
        val saves = config.saveDirectory?.takeIf { movable }?.let { folder(it, "$name's save folder") } ?: nand
        val profiles = when (nand) {
            is Place.InRoute -> {
                val list = nand.path.resolve(RelPath.of(DataRoots.EDEN_PROFILES))
                vfs.readSmall(list, EdenProfiles.SIZE.toLong())?.let(EdenProfiles::parse).also {
                    if (it == null) notes += "Couldn't read $name's profile list ($list), so SaveSwap can't tell which profile is in use"
                }
            }
            is Place.Elsewhere -> null.also {
                notes += "$name's NAND folder ${nand.absolutePath} is outside this folder, so SaveSwap can't tell which profile is in use"
            }
        }
        return DataRootResult(saves, notes, EdenUsers(nand, config.currentUser, profiles))
    }

    fun retroArch(file: RelPath, keys: List<String>, internal: Vfs?): DataRootResult {
        val bytes = internal?.readSmall(file, MAX_CONFIG_BYTES)
        if (bytes == null) {
            val why = if (internal == null) "Reading RetroArch's settings ($file) needs Shizuku" else "Couldn't read RetroArch's settings ($file)"
            notes += "$why, so SaveSwap assumes its default save folder"
            return DataRootResult(Place.InRoute(default), notes)
        }
        val ini = IniFile.parse(bytes)
        if (ini.get("", SAVES_IN_CONTENT_DIR)?.removeSurrounding("\"") == "true") {
            notes += "RetroArch is set to keep saves next to your games, so it doesn't use its saves folder. Add your ROM folders."
            return DataRootResult(Place.InRoute(default), notes, unused = true)
        }
        val value = keys.asSequence()
            .mapNotNull { ini.get("", it)?.removeSurrounding("\"") }
            .firstOrNull { it.isNotEmpty() && it != "default" }
        return DataRootResult(value?.let { folder(it, "RetroArch's save folder") } ?: Place.InRoute(default), notes)
    }

    /** A configured folder the emulator skips unless it exists: its place, or the default (with a note) when unusable or missing. */
    fun folder(value: String, what: String): Place {
        val place = place(value)
        if (place == null) {
            notes += "$what \"$value\" isn't a plain absolute path, so SaveSwap assumes the default folder"
            return Place.InRoute(default)
        }
        if (place is Place.InRoute && place.path != default && !vfs.isRealFolder(place.path)) {
            notes += "$what $value doesn't exist, so the emulator uses its default folder"
            return Place.InRoute(default)
        }
        return place
    }

    private fun place(value: String): Place? {
        val abs = normalizeAbsolute(value) ?: return null
        val inner = when {
            baseAbs == null -> return Place.Elsewhere(abs)
            abs == baseAbs -> RelPath.ROOT
            abs.startsWith("$baseAbs/") -> RelPath.of(abs.substring(baseAbs.length + 1))
            else -> return Place.Elsewhere(abs)
        }
        return Place.InRoute(base.resolve(inner))
    }
}
