package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.fs.RelPath
import org.snakeyaml.engine.v2.api.ConstructNode
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.constructor.ConstructYamlNull
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.schema.FailsafeSchema

/** One backed-up file: [hash] is the lowercase hex SHA-1 of its bytes, [size] its length [VERIFIED, Ludusavi src/path.rs]. */
data class LudusaviFile(val hash: String, val size: Long)

/** A backup's `registry` entry: [hash] is the SHA-1 of its registry export, or null when it holds no registry data. */
data class LudusaviRegistry(val hash: String?)

/**
 * An entry of a full backup's `children`. Differentials are cumulative against their own full backup, not chained
 * [VERIFIED]: a key missing from [files] means the full backup's copy is current, a null value ('~') means the file
 * was removed and is not restored. A null [registry] ('~' or missing) means "same as the full backup".
 */
data class LudusaviDifferentialBackup(
    val name: String,
    val time: String?,
    val files: Map<String, LudusaviFile?>,
    val registry: LudusaviRegistry?,
)

/**
 * An entry of `backups` [VERIFIED]: [name] "." means the files sit directly in the game folder, a name ending in
 * ".zip" is a zip in the game folder with the drive folders at its root, any other name is a subfolder.
 * [time] is the `when` text as written (UTC, ISO 8601), null when missing.
 */
data class LudusaviFullBackup(
    val name: String,
    val time: String?,
    val files: Map<String, LudusaviFile>,
    val registry: LudusaviRegistry,
    val children: List<LudusaviDifferentialBackup>,
)

/**
 * One game's mapping.yaml, as Ludusavi v0.32 writes it (serde_yaml, src/scan/layout.rs) [VERIFIED]. File keys are the
 * original paths as Ludusavi renders them ("C:/Users/..."). [drives] maps each drive folder of the backup to the
 * drive it holds ("drive-C" to "C:"). As in Ludusavi, every field may be missing. A mapping with [drives] but no
 * [backups] comes from an old Ludusavi; [LudusaviFinder] turns it into one "." backup.
 */
data class LudusaviMapping(
    val name: String,
    val drives: Map<String, String>,
    val backups: List<LudusaviFullBackup>,
) {
    companion object {
        /** Longest mapping.yaml accepted, in characters. */
        const val MAX_CHARS = 8 * 1024 * 1024

        /**
         * Parses mapping.yaml text, which is untrusted. Scalars are read as the text written, the way serde reads
         * them into Ludusavi's string fields. Throws [ConvertException] for anything Ludusavi would not have written:
         * invalid YAML, wrong types, aliases, deep nesting, a size that isn't a byte count, or a backup or drive
         * folder name that isn't exactly one safe folder name.
         */
        fun parse(yaml: String): LudusaviMapping {
            val settings = LoadSettings.builder()
                .setLabel("mapping.yaml")
                .setSchema(FailsafeSchema())
                .setTagConstructors(mapOf<Tag, ConstructNode>(Tag.NULL to ConstructYamlNull()))
                .setAllowDuplicateKeys(false)
                .setMaxAliasesForCollections(0)
                .setCodePointLimit(MAX_CHARS)
                .build()
            val loaded = try {
                checkDepth(settings, yaml)
                Load(settings).loadFromString(yaml)
            } catch (e: RuntimeException) {
                val detail = e.message.orEmpty().replace(Regex("\\s+"), " ").trim().take(300)
                fail("not valid YAML ($detail)")
            }
            val top = loaded.orNull() ?: fail("the file is empty")
            if (top !is Map<*, *>) fail("the file is not a map")
            val m = top.asMap("the file")
            return LudusaviMapping(
                name = m["name"].text("name") ?: "",
                drives = m["drives"].asMap("drives").mapValues { (folder, drive) ->
                    if (RelPath.parseOrNull(folder)?.segments?.size != 1) fail("drive folder \"$folder\" is not a safe folder name")
                    drive.text("the drive of $folder") ?: ""
                },
                backups = m["backups"].asList("backups").map(::fullBackup),
            )
        }
    }
}

/** One file of a [LudusaviState]: its key, the backup that holds its bytes, and its SHA-1 and size from mapping.yaml. */
data class LudusaviStateFile(val key: String, val backupName: String, val sha1: String, val size: Long)

/**
 * The newest restorable state of a game. [files] lists the last child's own files first, then the files it inherits
 * from its full backup, each part sorted by key. [time] is the newest backup's `when` (null when missing: Ludusavi then
 * shows mapping.yaml's modified time).
 */
data class LudusaviState(val files: List<LudusaviStateFile>, val hasRegistry: Boolean, val time: String?)

/**
 * The newest state: the last full backup in `backups` plus the last entry of its `children`, if any [VERIFIED,
 * layout.rs latest_backup and restorable_files]. A child's own files win; a key it doesn't list is inherited from the
 * full backup; a key it lists as '~' was removed and is left out. Registry data comes from the child when it says
 * anything about it, else from the full backup. Empty when there is no backup.
 */
fun LudusaviMapping.newestState(): LudusaviState {
    val full = backups.lastOrNull() ?: return LudusaviState(emptyList(), hasRegistry = false, time = null)
    val child = full.children.lastOrNull()
    val files = ArrayList<LudusaviStateFile>()
    if (child != null) {
        for ((key, file) in child.files.entries.sortedBy { it.key }) {
            if (file != null) files += LudusaviStateFile(key, child.name, file.hash, file.size)
        }
    }
    for ((key, file) in full.files.entries.sortedBy { it.key }) {
        if (child == null || key !in child.files) files += LudusaviStateFile(key, full.name, file.hash, file.size)
    }
    val registry = child?.registry ?: full.registry
    return LudusaviState(files, registry.hash != null, if (child != null) child.time else full.time)
}

// Ludusavi nests at most 7 levels (backups > full > children > diff > files > file > hash). The composer recurses, so
// anything much deeper is refused before it can overflow the stack.
private const val MAX_DEPTH = 32

private val NULLS = setOf("~", "null", "Null", "NULL")

private fun fail(message: String): Nothing = throw ConvertException("mapping.yaml: $message")

private fun checkDepth(settings: LoadSettings, yaml: String) {
    var depth = 0
    for (event in Parse(settings).parseString(yaml)) {
        when (event.eventId) {
            Event.ID.MappingStart, Event.ID.SequenceStart -> if (++depth > MAX_DEPTH) fail("it is nested too deeply")
            Event.ID.MappingEnd, Event.ID.SequenceEnd -> depth--
            else -> {}
        }
    }
}

/** Null for a missing or null value ('~', "null", empty), as serde_yaml reads an Option. */
private fun Any?.orNull(): Any? = if (this is String && this in NULLS) null else this

private fun Any?.text(what: String): String? = when (val v = orNull()) {
    null -> null
    is String -> v
    else -> fail("$what is not text")
}

private fun Any?.asMap(what: String): Map<String, Any?> {
    val v = orNull() ?: return emptyMap()
    if (v !is Map<*, *>) fail("$what is not a map")
    return v.entries.associate { (key, value) -> (key as? String ?: fail("$what has a key that is not text")) to value }
}

private fun Any?.asList(what: String): List<Any?> {
    val v = orNull() ?: return emptyList()
    return v as? List<*> ?: fail("$what is not a list")
}

private fun backupName(value: Any?): String {
    val name = value.text("a backup's name") ?: ""
    if (name != "." && RelPath.parseOrNull(name)?.segments?.size != 1) fail("backup name \"$name\" is not a safe folder name")
    return name
}

private fun file(value: Any, key: String): LudusaviFile {
    val m = value.asMap("the entry of $key")
    val size = m["size"].text("the size of $key")?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: fail("the size of $key is not a byte count") }
    return LudusaviFile(m["hash"].text("the hash of $key") ?: "", size ?: 0)
}

private fun registry(value: Any): LudusaviRegistry = LudusaviRegistry(value.asMap("registry")["hash"].text("the registry hash"))

private fun fullBackup(value: Any?): LudusaviFullBackup {
    val m = value.asMap("a backup")
    return LudusaviFullBackup(
        name = backupName(m["name"]),
        time = m["when"].text("when"),
        files = m["files"].asMap("files").mapValues { (key, f) -> file(f.orNull() ?: fail("$key has no hash in a full backup"), key) },
        registry = m["registry"].orNull()?.let(::registry) ?: LudusaviRegistry(null),
        children = m["children"].asList("children").map(::differentialBackup),
    )
}

private fun differentialBackup(value: Any?): LudusaviDifferentialBackup {
    val m = value.asMap("a differential backup")
    return LudusaviDifferentialBackup(
        name = backupName(m["name"]),
        time = m["when"].text("when"),
        files = m["files"].asMap("files").mapValues { (key, f) -> f.orNull()?.let { file(it, key) } },
        registry = m["registry"].orNull()?.let(::registry),
    )
}
