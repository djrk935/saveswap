package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.retroarch.RetroArchSrmConverter
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.model.UnitKind
import java.io.IOException
import java.util.Locale

/** The PlayStation and RetroArch import converters (design §5.5): DuckStation, PCSX2 family, RPCS3 family, PPSSPP, Vita3K, RetroArch. */
object SonyRetroArchConverters {
    /** One of each, in [dev.saveswap.core.convert.ConverterIds] order. */
    val all: List<Converter> = listOf(
        Ps1CardConverter(),
        Ps2CardConverter(),
        Ps2FolderCardConverter(),
        Ps3SavedataConverter(),
        PspSavedataConverter(),
        VitaSavedataConverter(),
        RetroArchSrmConverter(),
    )
}

// Shared by the converters above. Every source check throws ConvertException; detect turns that into "not recognised".

/** The warning every whole-card replace carries (design §5.4). */
internal const val WHOLE_CARD_WARNING = "This replaces every game on this memory card."

/** [inspect] for [Converter.detect]: a source it refuses or can't read is not recognised (null), never an exception. */
internal inline fun <T> detectOrNull(inspect: () -> T): T? = try {
    inspect()
} catch (e: IOException) {
    null
} catch (e: ConvertException) {
    null
} catch (e: IllegalArgumentException) {
    null
} catch (e: IllegalStateException) {
    null
}

/** Runs [block], turning a read failure into a [ConvertException] naming [what] was being read. */
internal inline fun <T> readOrRefuse(what: String, block: () -> T): T = try {
    block()
} catch (e: IOException) {
    throw ConvertException("Can't read $what: ${e.message}")
}

/** Refuses a [Target.kind] outside [kinds]; [what] names the source, e.g. "A PS1 memory card". */
internal fun Target.requireKind(what: String, vararg kinds: UnitKind) {
    if (kind in kinds) return
    val there = when (kind) {
        UnitKind.FOLDER -> "a save folder"
        UnitKind.FILE -> "a save file"
        UnitKind.CARD -> "a whole memory card"
    }
    throw ConvertException("$what can't replace $there on the Thor")
}

/**
 * The one file the user picked: [Source.root] itself, or the only entry of the picked folder once the names [skip]
 * accepts are left out. Anything else is refused with what was found; [expected] says what should have been picked.
 */
internal fun pickedFile(source: Source, expected: String, skip: (String) -> Boolean = { false }): Entry =
    readOrRefuse("the picked save") {
        val root = source.vfs.stat(source.root) ?: throw ConvertException("The picked item is gone: ${source.displayName}")
        if (root.isSymlink) throw ConvertException("${source.displayName} is a link or special file; pick the real file")
        if (!root.isDirectory) return@readOrRefuse root
        val entries = source.vfs.list(source.root).filter { !skip(it.name) }
        val only = entries.singleOrNull()
        if (only == null || only.isDirectory || only.isSymlink) {
            throw ConvertException("Expected $expected, found ${folderText(entries)}")
        }
        only
    }

/** "an empty folder" or "a folder holding 3 items (a, b, c)", for refusals. */
internal fun folderText(entries: List<Entry>): String =
    if (entries.isEmpty()) "an empty folder" else "a folder holding ${count(entries.size, "item")} (${nameList(entries.map { it.name })})"

/** Up to five names, then "…". */
internal fun nameList(names: List<String>): String =
    names.sorted().take(5).joinToString(", ") + if (names.size > 5) ", …" else ""

/** The common warning when the source names another game than the target, both known; [same] decides equality. */
internal fun mismatchWarning(
    sourceKey: String?,
    targetKey: String?,
    same: (String, String) -> Boolean = { a, b -> a.equals(b, ignoreCase = true) },
): String? =
    if (sourceKey == null || targetKey == null || same(sourceKey, targetKey)) null
    else "This save is for $sourceKey, but you picked $targetKey."

/** The size of an existing FILE or CARD unit, or null in add mode (or when it is gone, which the plan then refuses). */
internal fun currentSize(target: Target): Long? =
    if (!target.exists) null else readOrRefuse("the current save") { target.vfs.stat(target.path) }?.size

/** The common warning when an existing FILE or CARD unit changes size (design §5.4 step 3). */
internal fun sizeChangeWarning(target: Target, newSize: Long): String? {
    val old = currentSize(target) ?: return null
    return if (old == newSize) null else "The new file is ${exactBytes(newSize)}, but the current one is ${exactBytes(old)}."
}

/** "131,072 bytes". */
internal fun exactBytes(bytes: Long): String = String.format(Locale.ROOT, "%,d bytes", bytes)

/** A short size for summaries: "512 bytes", "128 KB", "12.6 MB", "1.2 GB". */
internal fun sizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes bytes"
    bytes < 1L shl 20 -> "${(bytes + 512) / 1024} KB"
    bytes < 1L shl 30 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
}

/** "1 file", "3 files". */
internal fun count(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"

/** Text from a save's metadata, made safe for one UI line: control characters and runs of spaces become one space, at most 80 characters. */
internal fun oneLine(text: String): String = text.replace(Regex("[\\s\\x00-\\x1F\\x7F]+"), " ").trim().take(80)
