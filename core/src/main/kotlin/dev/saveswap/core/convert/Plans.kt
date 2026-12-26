package dev.saveswap.core.convert

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.walk
import dev.saveswap.core.model.UnitKind
import java.io.IOException

/** The regular files and folders under one picked source folder, read once and capped. */
class SourceTree(val root: RelPath, val files: List<Entry>, val folders: List<RelPath>, val totalBytes: Long) {
    /** [entry]'s path relative to [root]. */
    fun relative(entry: Entry): RelPath = entry.path.relativeTo(root)
}

/**
 * Shared building blocks, so every converter plans a folder or a file the same way (design §5.4 step 3).
 * Everything here throws [ConvertException] with a user-facing message.
 */
object Plans {
    const val MAX_ENTRIES = 50_000
    const val MAX_BYTES = 4L shl 30

    /**
     * Every regular file and folder under [folder] in the source. A link or special file anywhere in it
     * is refused: copying around it could leave a save half-replaced.
     */
    fun sourceTree(
        source: Source,
        folder: RelPath = source.root,
        maxEntries: Int = MAX_ENTRIES,
        maxBytes: Long = MAX_BYTES,
    ): SourceTree {
        val files = ArrayList<Entry>()
        val folders = ArrayList<RelPath>()
        var bytes = 0L
        val shown = folder.name.ifEmpty { source.displayName }
        try {
            val top = source.vfs.stat(folder) ?: throw ConvertException("The picked item is gone: $shown")
            if (top.isSymlink || !top.isDirectory) throw ConvertException("$shown isn't a folder")
            for (e in source.vfs.walk(folder)) {
                if (e.isSymlink) throw ConvertException("The picked save holds a link or special file (${e.name}); copy the real files instead")
                if (e.isDirectory) folders += e.path.relativeTo(folder) else { files += e; bytes += e.size }
                if (files.size + folders.size > maxEntries) throw ConvertException("The picked save has more than $maxEntries files and folders")
                if (bytes > maxBytes) throw ConvertException("The picked save is larger than ${maxBytes shr 20} MB")
            }
        } catch (e: IOException) {
            throw ConvertException("Can't read the picked save: ${e.message}")
        }
        return SourceTree(folder, files, folders, bytes)
    }

    /**
     * Fills (add mode) or replaces the FOLDER unit [target] with the files of [tree] that [include] accepts,
     * each at the same relative path. On replace, everything else in the unit is deleted except files
     * [keep] accepts (and the folders holding them); anything standing where the source needs the other
     * kind (file vs folder) is deleted first. A link or special file in the unit is refused, never touched.
     * Only folders that will be missing are created, parents first, including a new unit's missing ancestors.
     */
    fun folderPlan(
        source: Source,
        tree: SourceTree,
        target: Target,
        include: (RelPath) -> Boolean = { true },
        keep: (RelPath) -> Boolean = { false },
        warnings: List<String> = emptyList(),
        needsSecondConfirm: Boolean = false,
    ): WritePlan {
        if (target.kind != UnitKind.FOLDER) throw ConvertException("This save is a single file, not a folder")
        val unit = target.path
        val wanted = LinkedHashMap<RelPath, Entry>()
        for (e in tree.files) {
            val rel = tree.relative(e)
            if (include(rel)) wanted[rel] = e
        }
        if (wanted.isEmpty()) throw ConvertException("The picked save is empty")
        val wantedFolders = HashSet<RelPath>()
        fun addWithParents(start: RelPath?) {
            var p = start
            while (p != null && !p.isRoot && wantedFolders.add(p)) p = p.parent
        }
        wanted.keys.forEach { addWithParents(it.parent) }
        tree.folders.filter(include).forEach { addWithParents(it) }

        val deletes = ArrayList<RelPath>()
        val keptFolders = HashSet<RelPath>()
        val mkdirs = ArrayList<RelPath>()
        try {
            val there = target.vfs.stat(unit)
            if (target.exists) {
                if (there == null || !there.isDirectory || there.isSymlink) {
                    throw ConvertException("The current save folder is missing or isn't a real folder; refresh the list")
                }
                val entries = ArrayList<Entry>()
                for (e in target.vfs.walk(unit)) {
                    if (e.isSymlink) throw ConvertException("The current save holds a link or special file (${e.name}); SaveSwap won't touch it")
                    entries += e
                    if (entries.size > MAX_ENTRIES) throw ConvertException("The current save has more than $MAX_ENTRIES files and folders")
                }
                // Folders holding a kept file stay, whatever the source holds.
                val pinned = HashSet<RelPath>()
                for (e in entries) {
                    val rel = e.path.relativeTo(unit)
                    if (!e.isDirectory && rel !in wanted && rel !in wantedFolders && keep(rel)) {
                        var p = rel.parent
                        while (p != null && !p.isRoot && pinned.add(p)) p = p.parent
                    }
                }
                val gone = HashSet<RelPath>()
                for (e in entries) { // walk order: parents before children
                    val rel = e.path.relativeTo(unit)
                    var p = rel.parent
                    var insideGone = false
                    while (p != null && !p.isRoot) {
                        if (p in gone) { insideGone = true; break }
                        p = p.parent
                    }
                    if (insideGone) continue
                    val remove = if (e.isDirectory) {
                        rel in wanted || (rel !in wantedFolders && rel !in pinned)
                    } else {
                        rel in wantedFolders || (rel !in wanted && !keep(rel))
                    }
                    if (remove) {
                        deletes += e.path
                        if (e.isDirectory) gone += rel
                    } else if (e.isDirectory) {
                        keptFolders += rel
                    }
                }
            } else {
                if (there != null) throw ConvertException("Something is already at $unit; refresh the list before adding")
                var p: RelPath? = unit
                val chain = ArrayList<RelPath>()
                while (p != null && !p.isRoot) { chain += p; p = p.parent }
                for (d in chain.asReversed()) {
                    val e = target.vfs.stat(d)
                    if (e == null) mkdirs += d
                    else if (!e.isDirectory || e.isSymlink) throw ConvertException("$d isn't a real folder")
                }
            }
        } catch (e: IOException) {
            throw ConvertException("Can't read the current save: ${e.message}")
        }
        wantedFolders.filter { it !in keptFolders }
            .sortedWith(compareBy<RelPath>({ d -> d.value.count { it == '/' } }, { it.value }))
            .forEach { mkdirs += unit.resolve(it) }

        // Whole files, never a pinned length: a size a provider misreports must not truncate a save.
        val writes = wanted.keys.sortedBy { it.value }.map { rel ->
            FileWrite(unit.resolve(rel), Content.FromSource(source.vfs, wanted.getValue(rel).path))
        }
        return WritePlan(target, deletes, mkdirs, writes, warnings, needsSecondConfirm).also { it.validate() }
    }

    /** Writes [content] as the FILE or CARD unit [target], creating a new unit's missing parent folders. */
    fun filePlan(
        target: Target,
        content: Content,
        warnings: List<String> = emptyList(),
        needsSecondConfirm: Boolean = false,
    ): WritePlan {
        if (target.kind == UnitKind.FOLDER) throw ConvertException("This save is a folder, not a single file")
        val mkdirs = ArrayList<RelPath>()
        try {
            val there = target.vfs.stat(target.path)
            if (target.exists) {
                if (there == null) throw ConvertException("The current save file is missing; refresh the list")
                if (there.isDirectory || there.isSymlink) throw ConvertException("A folder or link is where the save file should be")
            } else {
                if (there != null) throw ConvertException("Something is already at ${target.path}; refresh the list before adding")
                var p = target.path.parent
                val chain = ArrayList<RelPath>()
                while (p != null && !p.isRoot) { chain += p; p = p.parent }
                for (d in chain.asReversed()) {
                    val e = target.vfs.stat(d)
                    if (e == null) mkdirs += d
                    else if (!e.isDirectory || e.isSymlink) throw ConvertException("$d isn't a real folder")
                }
            }
        } catch (e: IOException) {
            throw ConvertException("Can't read the current save: ${e.message}")
        }
        return WritePlan(target, emptyList(), mkdirs, listOf(FileWrite(target.path, content)), warnings, needsSecondConfirm)
            .also { it.validate() }
    }
}
