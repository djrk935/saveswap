package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.model.UnitKind
import java.io.IOException
import java.util.Locale

/** The DS, Wii U and Dolphin import converters (design §5.5), one of each for the ids the catalog lists. */
object DsWiiUDolphinConverters {
    /** nds.raw, nds.drastic, wiiu.cemu, gc.gci, gc.rawcard and wii.data, in that order. */
    val all: List<Converter> = listOf(
        NdsRawConverter(),
        NdsDrasticConverter(),
        CemuConverter(),
        DolphinGciConverter(),
        DolphinRawCardConverter(),
        DolphinWiiDataConverter(),
    )
}

/** What this part's converters share, so they read picks, refuse and warn the same way. */
internal object DsWiiUDolphinKit {
    /** Eight hex digits: a title-id half or a Cemu account folder name. */
    val HEX8 = Regex("^[0-9A-Fa-f]{8}$")

    /** The Detection [inspect] builds, or null when it refuses the source or can't read it. */
    inline fun detectOrNull(inspect: () -> Detection): Detection? = try {
        inspect()
    } catch (e: ConvertException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IllegalStateException) {
        null
    }

    /** Runs [block], turning a read failure into a user-facing [ConvertException] about [what]. */
    inline fun <T> reading(what: String, block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ConvertException("Can't read $what: ${e.message}")
    }

    /** Refuses a [target] that isn't a [kind] unit; [what] names the save this converter makes. */
    fun requireKind(target: Target, kind: UnitKind, what: String) {
        if (target.kind == kind) return
        val there = when (target.kind) {
            UnitKind.FOLDER -> "a folder"
            UnitKind.FILE -> "a single file"
            UnitKind.CARD -> "a whole memory card"
        }
        throw ConvertException("SaveSwap can't put $what there: that save is $there")
    }

    /** The picked file: [Source.root] itself, or the only entry of a picked folder. [what] says what was expected. */
    fun singleFile(source: Source, what: String): Entry = reading("the picked save") {
        val root = source.vfs.stat(source.root) ?: throw ConvertException("The picked item is gone: ${source.displayName}")
        when {
            root.isSymlink -> throw ConvertException("${source.displayName} is a link or special file; pick the real file")
            !root.isDirectory -> root
            else -> {
                val children = source.vfs.list(source.root)
                children.singleOrNull()?.takeIf { !it.isDirectory && !it.isSymlink }
                    ?: throw ConvertException(
                        "Expected $what; the picked folder holds " +
                            if (children.isEmpty()) "nothing" else children.joinToString(limit = 3) { it.name },
                    )
            }
        }
    }

    /** The warning for a save that names another game than the one picked on the Thor (keys compared ignoring case). */
    fun mismatchWarning(sourceKey: String?, targetKey: String?): String? =
        if (sourceKey != null && targetKey != null && !sourceKey.equals(targetKey, ignoreCase = true)) {
            "This save is for $sourceKey, but you picked $targetKey."
        } else {
            null
        }

    /** The warning for a file or card whose size changes (design §5.4 step 3); null when there is no current size. */
    fun sizeChangeWarning(newSize: Long, currentSize: Long?): String? =
        if (currentSize != null && currentSize != newSize) {
            "The picked save is ${bytesText(newSize)}, but the current one is ${bytesText(currentSize)}."
        } else {
            null
        }

    /** The size of the regular file at [target]'s path when the target exists; null otherwise (Plans refuses the rest). */
    fun currentFileSize(target: Target): Long? = reading("the current save") {
        if (target.exists) target.vfs.stat(target.path)?.takeIf { !it.isDirectory && !it.isSymlink }?.size else null
    }

    /** "8,192 bytes". */
    fun bytesText(bytes: Long): String = String.format(Locale.US, "%,d bytes", bytes)

    /** "512 bytes", "8 KB", "12.6 MB". */
    fun sizeText(bytes: Long): String {
        if (bytes < 1024) return "$bytes bytes"
        var value = bytes / 1024.0
        var unit = 0
        while (value >= 1024 && unit < 2) {
            value /= 1024
            unit++
        }
        return String.format(Locale.US, "%.1f", value).removeSuffix(".0") + " " + listOf("KB", "MB", "GB")[unit]
    }

    /** "1 file", "14 files". */
    fun filesText(count: Int): String = if (count == 1) "1 file" else "$count files"
}
