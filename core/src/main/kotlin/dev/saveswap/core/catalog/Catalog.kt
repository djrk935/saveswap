package dev.saveswap.core.catalog

import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.UnitKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val ID = Regex("[a-z0-9][a-z0-9-]*")
private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
private const val SAMPLE_PACKAGE = "com.example.app"

/**
 * The emulator catalog (design §5.2): one entry per emulator build, plus the PC-side data of §5.6 and §5.9.
 * It ships as `emulators.json` beside this class; supporting a new build is a data change.
 */
@Serializable
data class Catalog(
    /** Every known build, including the locked apps and the ones not supported yet. */
    val emulators: List<EmulatorEntry>,
    /** "On your PC" rows (§5.9, Appendix B). */
    val pcHints: List<PcHint> = emptyList(),
    /** Where Steam emulators keep per-app-ID saves inside a bottle (§5.6 route B). */
    val steamEmulatorRoots: List<SteamEmulatorRoot> = emptyList(),
    /** Files in a game folder that move a Steam emulator's saves next to the game (§5.6 route B). */
    val portableSaveConfigs: List<PortableSaveConfig> = emptyList(),
) {

    /**
     * The entries an installed app is, each filled in for [packageId] (see [EmulatorEntry.forPackage]).
     * [authorities] are the app's DocumentsProvider authorities and [label] its launcher label.
     * A package marked shared counts only when one of the entry's authorities is among [authorities] or
     * [label] contains one of its labels (never by package id alone); any other package counts by its id.
     */
    fun detect(packageId: String, authorities: Collection<String>, label: String?): List<EmulatorEntry> =
        emulators.mapNotNull { entry ->
            val ref = entry.packages.firstOrNull { it.id == packageId } ?: return@mapNotNull null
            val filled = entry.forPackage(packageId)
            val byProvider = filled.authorities().any { it in authorities }
            val byLabel = label != null && entry.detect.labels.any { label.contains(it, ignoreCase = true) }
            filled.takeIf { !ref.shared || byProvider || byLabel }
        }

    /** Problems that make this catalog unsafe or unusable, one line each; empty when it is fine. */
    fun validate(): List<String> {
        val errors = ArrayList<String>()
        if (emulators.isEmpty()) errors += "no emulators"
        emulators.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach { errors += "$it: duplicate id" }
        emulators.flatMap { it.packages }.groupBy { it.id }
            .filterValues { refs -> refs.size > 1 && refs.any { !it.shared } }
            .keys.forEach { errors += "$it: listed more than once but not marked shared everywhere" }
        emulators.forEach { entry -> entry.problems().forEach { errors += "${entry.id}: $it" } }
        pcHints.forEachIndexed { i, h ->
            val fields = listOf(h.emulator, h.windowsPath, h.whatToCopy, h.tag) + listOfNotNull(h.menuItem)
            if (h.systems.isEmpty() || fields.any { it.isBlank() }) errors += "pcHints[$i]: empty field"
        }
        steamEmulatorRoots.forEach { r ->
            if (patternOrNull(r.pattern) == null) errors += "steam root \"${r.pattern}\": bad pattern"
            if ((listOf(r.name, r.tag) + listOfNotNull(r.note)).any { it.isBlank() }) errors += "steam root \"${r.pattern}\": empty field"
        }
        portableSaveConfigs.forEach { c ->
            if (c.file.isEmpty() || RelPath.parseOrNull(c.file) == null) errors += "portable config \"${c.file}\": bad file"
            if ((c.section == null) != (c.key == null)) errors += "portable config \"${c.file}\": section and key go together"
            if ((listOf(c.name, c.tag) + listOfNotNull(c.section, c.key, c.note)).any { it.isBlank() }) {
                errors += "portable config \"${c.file}\": empty field"
            }
        }
        return errors
    }

    companion object {
        private val bundledCatalog: Catalog by lazy {
            val stream = checkNotNull(Catalog::class.java.getResourceAsStream("emulators.json")) { "emulators.json is missing" }
            load(stream.bufferedReader().use { it.readText() })
        }

        /** Parses catalog JSON strictly: unknown keys or values throw an [IllegalArgumentException]. Does not [validate]. */
        fun load(json: String): Catalog = Json.decodeFromString(serializer(), json)

        /** The catalog that ships with the app, loaded once. */
        fun bundled(): Catalog = bundledCatalog
    }
}

/** One emulator build (or a family sharing one layout), in the words of design §5.2. */
@Serializable
data class EmulatorEntry(
    /** Stable id, lower-case letters, digits and '-'; used in backup paths and history. */
    val id: String,
    /** Name shown in the UI. */
    val displayName: String,
    /** Systems it runs; [GameSystem.MULTI] for RetroArch, [GameSystem.PC] for Wine apps. */
    val systems: List<GameSystem>,
    /** Every package id this build ships under. */
    val packages: List<PackageRef>,
    /** How to tell this build apart when a package id is shared. */
    val detect: DetectRule = DetectRule(),
    /** Ways to reach its files, best first (design §4.2: provider, All files, Shizuku). */
    val routes: List<AccessRoute>,
    /** Where the save units sit below a route's base folder. */
    val dataRoot: DataRoot = DataRoot(),
    /** Save units, in the emulator's own order of precedence. Empty for Wine apps and locked apps. */
    val units: List<UnitRule> = emptyList(),
    /** Wine bottles, for GameHub Lite / BannerHub and Winlator (§5.6). */
    val bottles: BottleRule? = null,
    /** Warnings shown to the user for this emulator. */
    val warnings: List<String> = emptyList(),
) {
    /**
     * This entry with "{pkg}" in its routes, detection authorities and data-root file replaced by [packageId].
     * Throws [IllegalArgumentException] when [packageId] isn't a valid package name.
     */
    fun forPackage(packageId: String): EmulatorEntry {
        require(PACKAGE.matches(packageId)) { "Bad package id \"$packageId\"" }
        fun String.filled() = replace("{pkg}", packageId)
        return copy(
            detect = detect.copy(authorities = detect.authorities.map { it.filled() }),
            routes = routes.map { r ->
                r.copy(
                    authority = r.authority?.filled(),
                    rootId = r.rootId?.filled(),
                    path = r.path.filled(),
                    folders = r.folders.map { it.filled() },
                    marker = r.marker?.filled(),
                )
            },
            dataRoot = dataRoot.copy(file = dataRoot.file?.filled()),
        )
    }
}

/** A package id. [shared] marks ids that other apps or builds also use (design §5.2); those need [DetectRule]. */
@Serializable
data class PackageRef(
    /** The Android package name. */
    val id: String,
    /** True when the id alone doesn't identify this build. */
    val shared: Boolean = false,
)

/** Extra signals for shared package ids. Provider authorities of [AccessRoute]s count too. */
@Serializable
data class DetectRule(
    /** DocumentsProvider authorities, "{pkg}" allowed, that only this build exposes. */
    val authorities: List<String> = emptyList(),
    /** Words the launcher label contains, ignoring case. [GUESS] for every bundled label: no APK was opened. */
    val labels: List<String> = emptyList(),
)

/** Kinds of [AccessRoute]. */
enum class RouteKind {
    /** The emulator's own DocumentsProvider, opened through the system picker. */
    PROVIDER,

    /** Plain file access to shared storage (All files access). */
    ALL_FILES,

    /** A Shizuku UserService running as shell, for Android/data. */
    SHIZUKU,

    /** No route without root; [AccessRoute.text] gives the workaround. */
    LOCKED,

    /** Detected but not handled yet; [AccessRoute.text] says so. */
    NOT_SUPPORTED,
}

/**
 * One way to reach an emulator's files. The route's base folder is where [EmulatorEntry.dataRoot] starts.
 * "{pkg}" in any field is the installed package id ([EmulatorEntry.forPackage]).
 */
@Serializable
data class AccessRoute(
    /** What kind of route this is. */
    val kind: RouteKind,
    /** PROVIDER: the authority, e.g. "{pkg}.user". */
    val authority: String? = null,
    /** PROVIDER: the root id to open the picker on (buildRootUri); null when unknown, so the user finds it. */
    val rootId: String? = null,
    /** PROVIDER: the base folder inside that root; "" for the root's own folder. */
    val path: String = "",
    /** ALL_FILES and SHIZUKU: candidate base folders, relative to a storage volume's root. */
    val folders: List<String> = emptyList(),
    /** ALL_FILES: the user can add folders too, each used directly as a data root ([EmulatorEntry.dataRoot] doesn't apply). */
    val userPicks: Boolean = false,
    /** A path that must exist under a candidate or picked folder for it to count, e.g. "PSP/SYSTEM/ppsspp.ini". */
    val marker: String? = null,
    /** Text for the user: how to pick the folder, or a LOCKED app's workaround. */
    val text: String? = null,
    /** False until the route passes the on-device check (design §8); an unverified route is read-only (rule 8). */
    val verified: Boolean,
)

/** Kinds of [DataRoot]. */
enum class DataRootKind {
    /** Always [DataRoot.path]. */
    FIXED,

    /** The first non-empty [DataRoot.keys] value in [DataRoot.section] of an INI file below the route's base. */
    INI,

    /**
     * The first [DataRoot.keys] value in retroarch.cfg (`key = "value"` lines). [DataRoot.file] is relative to
     * internal storage and sits in Android/data, so only Shizuku reads it. An empty value or "default" means unset.
     */
    RETROARCH_CFG,
}

/**
 * How to find the folder the save units sit in. A configured value is an absolute device path; when nothing is
 * configured (or the file can't be read) the data root is [path] below the route's base folder.
 */
@Serializable
data class DataRoot(
    /** Where the value comes from. */
    val kind: DataRootKind = DataRootKind.FIXED,
    /** The default data root, relative to the route's base folder. */
    val path: String = "",
    /** The config file (see [DataRootKind]); "{pkg}" allowed. */
    val file: String? = null,
    /** INI: the section holding [keys]. */
    val section: String = "",
    /** Keys tried in order; the first one set wins. */
    val keys: List<String> = emptyList(),
)

/** How a [UnitRule] turns a match into a game key ([dev.saveswap.core.model.GameKeys]). */
enum class KeyFormat {
    /** [UnitRule.keyPrefix] + the `key` capture, upper-cased: title IDs and PS2 serials. */
    UPPER,

    /** [UnitRule.keyPrefix] + the `key` capture as it is: ROM names and save folder names. */
    AS_IS,

    /** The unit's file name: whole memory cards ("Mcd001.ps2"). */
    FILE_NAME,

    /** Read from the .gci header (game code + maker), so [UnitRule.gameKey] can't give it. */
    GCI_HEADER,
}

/** Where a unit's game name comes from (design §5.8). */
enum class NameSource {
    /** A PARAM.SFO / param.sfo ([UnitRule.nameFile]): PS3, PSP, and the installed Vita game. */
    PARAM_SFO,

    /** Wii U meta.xml ([UnitRule.nameFile]). */
    META_XML,

    /** The .gci header (game code and comment). */
    GCI,

    /** Wii banner.bin ([UnitRule.nameFile]). */
    BANNER_BIN,

    /** The bundled Switch title list, by title ID. */
    TITLEDB,

    /** The unit's file name without its extension. */
    FILENAME,

    /** No name source: the key, or a nickname the user sets. */
    NONE,
}

/**
 * One kind of save unit (design §5.4). A FOLDER rule counts only folders, FILE and CARD rules only files.
 * A path that an earlier rule of the same entry already made a unit is skipped.
 */
@Serializable
data class UnitRule(
    /** Folder, single file, or whole memory card. */
    val kind: UnitKind,
    /** The system of these units; null means the entry's only system. */
    val system: GameSystem? = null,
    /** A [PathPattern] relative to the data root. */
    val pattern: String,
    /** How the game key is formed. */
    val key: KeyFormat,
    /** Text put before the `key` capture, e.g. the "00040000" title ID high half. */
    val keyPrefix: String = "",
    /** The import converters ([ConverterIds]) this unit accepts. */
    val converters: List<String>,
    /** Where the game name comes from. */
    val name: NameSource = NameSource.NONE,
    /** The file the name is read from, a template relative to the data root filled from the captures ([fill]). */
    val nameFile: String? = null,
    /** A template path (relative to the data root) that must exist for a match to count, e.g. a folder card's superblock. */
    val requires: String? = null,
    /** Unit names starting with this are skipped, e.g. RPCS3's ".backup_" folders. */
    val skipPrefix: String? = null,
) {
    /** [pattern], parsed. Throws [IllegalArgumentException] when it is invalid ([Catalog.validate] reports that). */
    val pathPattern: PathPattern by lazy { PathPattern.parse(pattern) }

    /** The game key of a [match] of [pattern], or null when it must be read from the file ([KeyFormat.GCI_HEADER]). */
    fun gameKey(match: PatternMatch): String? = when (key) {
        KeyFormat.UPPER -> match.captures["key"]?.let { (keyPrefix + it).uppercase() }
        KeyFormat.AS_IS -> match.captures["key"]?.let { keyPrefix + it }
        KeyFormat.FILE_NAME -> match.path.name
        KeyFormat.GCI_HEADER -> null
    }
}

/** Wine bottles inside a PC-game app (design §5.6). */
@Serializable
data class BottleRule(
    /** [PathPattern]s relative to the route's base folder; each match is one bottle folder. */
    val containers: List<String>,
    /** drive_c relative to a bottle folder. */
    val driveC: String,
    /** The Wine user this app creates; [dev.saveswap.core.pc.Bottle.user] still decides from drive_c/users. */
    val defaultUser: String,
    /** A JSON file in the bottle folder whose "name" field labels the bottle, if the app writes one. */
    val nameFile: String? = null,
)

/** One "On your PC" row (Appendix B): where a PC emulator keeps saves and what to copy. */
@Serializable
data class PcHint(
    /** The systems this row helps with. */
    val systems: List<GameSystem>,
    /** The PC program. */
    val emulator: String,
    /** Default Windows save location, with its portable variant. */
    val windowsPath: String,
    /** The menu item (or command) that opens it; null when there is none. */
    val menuItem: String? = null,
    /** What to copy to the Thor. */
    val whatToCopy: String,
    /** Confidence tag from Appendix B, e.g. "VERIFIED" or "VERIFIED layout; root LIKELY". */
    val tag: String,
)

/**
 * A folder where a Steam emulator keeps saves inside a bottle. [pattern] is a [PathPattern] relative to drive_c;
 * `{user}` matches any Wine user folder. Each child folder named by digits is one unit keyed by that app ID.
 */
@Serializable
data class SteamEmulatorRoot(
    /** The root, relative to drive_c. */
    val pattern: String,
    /** The emulator or release style, shown in the UI. */
    val name: String,
    /** Confidence tag: VERIFIED, LIKELY or GUESS. */
    val tag: String,
    /** Where the fact comes from, or what is still open. */
    val note: String? = null,
)

/**
 * A file beside steam_api(64).dll that moves a Steam emulator's saves out of its global folder.
 * With [section] and [key] it is an INI value; without them the whole file is the save folder's name.
 */
@Serializable
data class PortableSaveConfig(
    /** The file, relative to the folder that holds steam_api(64).dll. */
    val file: String,
    /** The INI section. */
    val section: String? = null,
    /** The INI key. */
    val key: String? = null,
    /** The emulator, shown in the UI. */
    val name: String,
    /** Confidence tag: VERIFIED, LIKELY or GUESS. */
    val tag: String,
    /** How the value is read, and the source. */
    val note: String? = null,
)

private fun patternOrNull(text: String): PathPattern? = try {
    PathPattern.parse(text)
} catch (e: IllegalArgumentException) {
    null
}

private fun EmulatorEntry.authorities(): List<String> = detect.authorities + routes.mapNotNull { it.authority }

private fun EmulatorEntry.problems(): List<String> {
    val p = ArrayList<String>()
    if (!ID.matches(id)) p += "id must be lower-case letters, digits and '-'"
    if (displayName.isBlank()) p += "empty display name"
    if (systems.isEmpty()) p += "no systems"
    if (packages.isEmpty()) p += "no packages"
    packages.filterNot { PACKAGE.matches(it.id) }.forEach { p += "bad package id \"${it.id}\"" }
    if (packages.any { it.shared } && authorities().isEmpty() && detect.labels.isEmpty()) {
        p += "shared package ids need a provider authority or a label to detect by"
    }
    if (detect.labels.any { it.isBlank() } || detect.authorities.any { it.isBlank() }) p += "empty detection value"
    if (routes.isEmpty()) p += "no routes"
    if (routes.any { it.verified }) p += "a route is marked verified before the on-device check (rule 8)"
    val closed = routes.any { it.kind == RouteKind.LOCKED || it.kind == RouteKind.NOT_SUPPORTED }
    if (closed && (routes.size != 1 || units.isNotEmpty() || bottles != null)) {
        p += "a locked or unsupported entry has that one route and nothing else"
    }
    if (!closed && units.isEmpty() && bottles == null) p += "no save units or bottles"
    routes.forEach { p += it.problems() }
    p += dataRoot.problems()
    val viaProvider = routes.any { it.kind == RouteKind.PROVIDER }
    units.forEach { u ->
        p += u.problems(viaProvider)
        val systemFits = u.system?.let { it in systems } ?: (systems.size == 1)
        if (!systemFits) p += "unit \"${u.pattern}\" needs one of the entry's systems"
    }
    bottles?.let { p += it.problems(viaProvider) }
    if (warnings.any { it.isBlank() }) p += "empty warning"
    return p
}

private fun AccessRoute.problems(): List<String> {
    val p = ArrayList<String>()
    fun checkPath(raw: String, what: String) {
        if (RelPath.parseOrNull(raw.replace("{pkg}", SAMPLE_PACKAGE)) == null) p += "$kind route: bad $what \"$raw\""
    }
    when (kind) {
        RouteKind.PROVIDER -> if (authority.isNullOrBlank()) p += "PROVIDER route without an authority"
        RouteKind.ALL_FILES -> if (folders.isEmpty() && !userPicks) p += "ALL_FILES route without folders"
        RouteKind.SHIZUKU -> if (folders.isEmpty() || folders.any { it != "Android/data/{pkg}" && !it.startsWith("Android/data/{pkg}/") }) {
            p += "SHIZUKU route folders must be inside Android/data/{pkg}"
        }
        RouteKind.LOCKED, RouteKind.NOT_SUPPORTED -> if (text.isNullOrBlank()) p += "$kind route without text"
    }
    if (userPicks && text.isNullOrBlank()) p += "a route the user picks needs text"
    if (text?.isBlank() == true || rootId?.isBlank() == true) p += "$kind route: empty field"
    checkPath(path, "path")
    folders.forEach { checkPath(it, "folder") }
    marker?.let { checkPath(it, "marker") }
    return p
}

private fun DataRoot.problems(): List<String> {
    val p = ArrayList<String>()
    if (RelPath.parseOrNull(path) == null) p += "bad data root path \"$path\""
    when (kind) {
        DataRootKind.FIXED -> if (file != null || keys.isNotEmpty()) p += "a FIXED data root has no file or keys"
        DataRootKind.INI, DataRootKind.RETROARCH_CFG -> {
            if (file.isNullOrEmpty() || RelPath.parseOrNull(file.replace("{pkg}", SAMPLE_PACKAGE)) == null) {
                p += "$kind data root needs a file"
            }
            if (keys.isEmpty() || keys.any { it.isBlank() }) p += "$kind data root needs keys"
        }
    }
    return p
}

private fun UnitRule.problems(viaProvider: Boolean): List<String> {
    val parsed = patternOrNull(pattern) ?: return listOf("bad pattern \"$pattern\"")
    val p = ArrayList<String>()
    if (viaProvider && !parsed.startsWithLiteral) p += "pattern \"$pattern\" would list a provider folder from its top"
    if (converters.isEmpty()) p += "pattern \"$pattern\" accepts no converters"
    converters.filter { it !in ConverterIds.ALL }.forEach { p += "unknown converter \"$it\"" }
    if ((key == KeyFormat.UPPER || key == KeyFormat.AS_IS) && "key" !in parsed.captureNames) {
        p += "pattern \"$pattern\" has no {key} capture"
    }
    val sample = PatternMatch(RelPath.ROOT, parsed.captureNames.associateWith { "x" })
    // An empty template fills to the data root itself, so a "requires" check would always pass.
    listOfNotNull(nameFile, requires).filter { it.isEmpty() || sample.fill(it) == null }
        .forEach { p += "template \"$it\" doesn't fit \"$pattern\"" }
    if (name in setOf(NameSource.PARAM_SFO, NameSource.META_XML, NameSource.BANNER_BIN) && nameFile == null) {
        p += "$name needs a nameFile"
    }
    if (skipPrefix?.isEmpty() == true) p += "empty skipPrefix"
    return p
}

private fun BottleRule.problems(viaProvider: Boolean): List<String> {
    val p = ArrayList<String>()
    if (containers.isEmpty()) p += "bottles without container patterns"
    for (c in containers) {
        val parsed = patternOrNull(c)
        if (parsed == null) p += "bad container pattern \"$c\""
        else if (viaProvider && !parsed.startsWithLiteral) p += "container pattern \"$c\" would list a provider folder from its top"
    }
    if (driveC.isEmpty() || RelPath.parseOrNull(driveC) == null) p += "bad driveC \"$driveC\""
    if (defaultUser.isBlank()) p += "empty default user"
    nameFile?.let { if (it.isEmpty() || RelPath.parseOrNull(it) == null) p += "bad bottle nameFile \"$it\"" }
    return p
}
