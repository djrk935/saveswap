package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.SourceTree
import dev.saveswap.core.fs.RelPath
import java.io.IOException
import java.util.Locale

/**
 * The Switch and 3DS import converters (design §5.5): [SwitchConverter] (switch.eden), [N3dsSaveConverter] (3ds.save)
 * and [N3dsExtdataConverter] (3ds.extdata), plus the few helpers they share.
 */
object SwitchAnd3dsConverters {
    /** One instance of each, in [dev.saveswap.core.convert.ConverterIds] order. */
    val all: List<Converter> = listOf(SwitchConverter(), N3dsSaveConverter(), N3dsExtdataConverter())

    /** [block]'s result, or null when untrusted input makes it fail: detect() never throws. */
    internal fun <T> orNull(block: () -> T?): T? = try {
        block()
    } catch (e: IOException) {
        null
    } catch (e: ConvertException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IllegalStateException) {
        null
    }

    /** [block]'s result, with a read error or an unusable name turned into a refusal the user sees. */
    internal fun <T> refuseOnError(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ConvertException("Can't read the picked save: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw ConvertException("Can't use the picked save: ${e.message}")
    }

    /** Everything in the picked folder ([Plans.sourceTree]), or null when the source is a single file or is gone. */
    internal fun folderTree(source: Source): SourceTree? {
        val top = source.vfs.stat(source.root) ?: return null
        return if (top.isDirectory && !top.isSymlink) Plans.sourceTree(source) else null
    }

    /** The part of [tree] inside its folder [folder] (relative to the tree's root), as a tree of its own. */
    internal fun subtree(tree: SourceTree, folder: RelPath): SourceTree {
        val base = tree.root.resolve(folder)
        val files = tree.files.filter { it.path.isInside(base) }
        val folders = tree.folders.filter { it.isInside(folder) && it != folder }.map { it.relativeTo(folder) }
        return SourceTree(base, files, folders, files.sumOf { it.size })
    }

    /** The picked folder's name. A zip's folder may keep the zip's name, so a ".zip" ending is dropped. */
    internal fun rootName(source: Source): String {
        val name = source.root.name.ifEmpty { source.displayName }
        return if (name.endsWith(".zip", ignoreCase = true)) name.dropLast(4) else name
    }

    /** The folder names from the picked folder down to [rel], the picked folder's own name first. */
    internal fun names(source: Source, rel: RelPath): List<String> = listOf(rootName(source)) + rel.segments

    /** One line for the user, e.g. "Ryujinx save, 14 files, 12.6 MB". */
    internal fun summary(kind: String, files: Int, bytes: Long): String {
        val size = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
            else -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        }
        return "$kind, ${if (files == 1) "1 file" else "$files files"}, $size"
    }

    /** The shared game-mismatch warning, or null when either key is unknown or [same] says they match. */
    internal fun mismatch(
        sourceKey: String?,
        targetKey: String?,
        same: (String, String) -> Boolean = { a, b -> a.equals(b, ignoreCase = true) },
    ): String? = if (sourceKey == null || targetKey == null || same(sourceKey, targetKey)) {
        null
    } else {
        "This save is for $sourceKey, but you picked $targetKey."
    }

    /** The refusal for a source no accepted shape fits: [what] it should have been, [expected], and what it is. */
    internal fun notASave(source: Source, what: String, expected: String): String {
        val top = try {
            source.vfs.stat(source.root)
        } catch (e: IOException) {
            null
        }
        val found = when {
            top == null -> "nothing: the picked item is gone"
            top.isSymlink -> "a link or special file"
            !top.isDirectory -> "a single file (${source.displayName})"
            else -> "a folder with no save files in it"
        }
        return "This doesn't look like $what. Expected $expected; found $found."
    }
}
