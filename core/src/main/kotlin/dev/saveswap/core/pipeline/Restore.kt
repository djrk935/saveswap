package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.walk
import dev.saveswap.core.fs.walkFiles
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.util.Hashes
import dev.saveswap.core.zip.SafeZip
import dev.saveswap.core.zip.ZipLimits
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * A backup zip opened for restoring: its manifest with every path parsed and checked against the unit (the zip sits
 * on shared storage, so it is untrusted too), and, when it holds files, their copies unpacked into the cache and
 * checked against the manifest's sizes and SHA-256s. [close] deletes the unpacked copies.
 */
internal class OpenedBackup(
    val manifest: BackupManifest,
    val unit: RelPath,
    val files: List<RelPath>,
    val folders: List<RelPath>,
    val createdFiles: List<RelPath>,
    val createdFolders: List<RelPath>,
    private val unpacked: Vfs?,
    private val folder: File?,
) : Closeable {
    /** True when restoring means making the unit equal to the backup; false when it means undoing one change. */
    val isSnapshot: Boolean get() = manifest.scope == BackupScope.WHOLE_UNIT && manifest.existed

    /** The backed-up bytes of [path]. */
    fun content(path: RelPath): Content =
        Content.FromSource(unpacked ?: throw IOException("The backup holds no files"), entryPath(manifest.kind, unit, path))

    /** The unpacked copy of a folder unit, as a [Source] for [Plans]. */
    fun unitSource(): Source = Source(unpacked ?: throw IOException("The backup holds no files"), RelPath.of(UNIT_FOLDER), "backup")

    /** Deletes the unpacked copies, best effort: a leftover cache folder must not undo a restore that worked. */
    override fun close() {
        try {
            folder?.let(::deleteFolder)
        } catch (e: IOException) {
            // left for the app's cache cleanup
        }
    }
}

/** What restoring takes from the unit's current state, and what it will leave in place, each with the reason. */
internal class RestoreChange(val change: Change, val leftovers: List<String>)

/** Opens [zip] for restoring, unpacking into a new folder under [cacheDir]. Throws [IOException] when it can't be used. */
internal fun openBackup(zip: File, cacheDir: File): OpenedBackup {
    val m = BackupStore.readManifest(zip)
    val damaged = IOException("${zip.name} has a damaged list of files")
    fun parse(raw: List<String>) = raw.map { RelPath.parseOrNull(it) ?: throw damaged }
    val unit = RelPath.parseOrNull(m.unitPath) ?: throw damaged
    val files = parse(m.files.map { it.path })
    val folders = parse(m.folders)
    val createdFiles = parse(m.createdFiles)
    val createdFolders = parse(m.createdFolders)
    val folderUnit = m.kind == UnitKind.FOLDER
    val ok = files.toSet().size == files.size &&
        files.all { if (folderUnit) it.isInside(unit) && it != unit else it == unit } &&
        folders.all { folderUnit && it.isInside(unit) } &&
        createdFiles.all { it.isInside(unit) } &&
        (m.existed || files.isEmpty()) &&
        !(m.scope == BackupScope.WHOLE_UNIT && m.existed && !folderUnit && files.size != 1)
    if (!ok) throw damaged
    if (files.isEmpty()) return OpenedBackup(m, unit, files, folders, createdFiles, createdFolders, null, null)

    val folder = newFolder(cacheDir, "restore")
    try {
        val vfs = LocalVfs(folder)
        // Room for the manifest and the "unit" folder on top of what a backup may hold.
        SafeZip.extract(zip, vfs, RelPath.ROOT, ZipLimits(Plans.MAX_ENTRIES + 2, Plans.MAX_BYTES + MAX_MANIFEST_BYTES, Plans.MAX_BYTES))
        for ((i, f) in m.files.withIndex()) {
            val p = entryPath(m.kind, unit, files[i])
            val e = vfs.stat(p)
            val matches = e != null && !e.isDirectory && e.size == f.size &&
                vfs.openRead(p).use { Hashes.sha256(it) } == f.sha256
            if (!matches) throw IOException("${zip.name} doesn't match its own list of files ($p)")
        }
        if (vfs.walkFiles(RelPath.of(UNIT_FOLDER)).count() != files.size) throw IOException("${zip.name} holds files its list doesn't name")
        return OpenedBackup(m, unit, files, folders, createdFiles, createdFolders, vfs, folder)
    } catch (e: Exception) {
        try {
            deleteFolder(folder)
        } catch (cleanup: Exception) {
            e.addSuppressed(cleanup)
        }
        throw e
    }
}

/**
 * The change that brings [b]'s unit in [vfs] back to the backed-up state, planned from the unit's current state, which
 * may be half-written (design §5.4 step 8):
 * - a whole-unit backup of an existing unit: the unit is made equal to the backup with [Plans] (nothing kept); a
 *   backup of an empty folder empties it;
 * - otherwise (TOUCHED_FILES, or an add): the files the change created are deleted, then the folders it created
 *   inside the unit, deepest first and only when nothing else is in them, then the backed-up folders and files are
 *   put back. Nothing outside the unit is deleted (safety rule 2): folders created outside it stay, and are listed
 *   in [RestoreChange.leftovers] with anything else left in place.
 */
internal fun restoreChange(vfs: Vfs, b: OpenedBackup): RestoreChange {
    val m = b.manifest
    val unit = b.unit
    val there = vfs.stat(unit)
    if (b.isSnapshot) {
        val target = Target(vfs, m.emulatorId, m.kind, unit, there != null, m.gameKey)
        val plan = when {
            m.kind != UnitKind.FOLDER -> Plans.filePlan(target, b.content(unit))
            b.files.isNotEmpty() -> b.unitSource().let { Plans.folderPlan(it, Plans.sourceTree(it), target) }
            else -> return RestoreChange(emptyFolder(vfs, unit, there != null, b.folders), emptyList())
        }
        return RestoreChange(Change(plan.deletes, plan.mkdirs, plan.writes), emptyList())
    }

    val leftovers = ArrayList<String>()
    val deletes = ArrayList<RelPath>()
    val backedUp = b.files.toHashSet()
    for (f in b.createdFiles) {
        if (f in backedUp) continue // put back below instead
        val e = vfs.stat(f) ?: continue
        if (e.isDirectory || e.isSymlink) leftovers += "$f: no longer the file that was created, so it was left" else deletes += f
    }
    val gone = deletes.toHashSet()
    for (d in b.createdFolders.sortedByDescending { it.segments.size }) {
        val e = vfs.stat(d) ?: continue
        when {
            !d.isInside(unit) -> leftovers += "$d: created outside the save, so it stays"
            !e.isDirectory || e.isSymlink -> leftovers += "$d: no longer the folder that was created, so it was left"
            vfs.list(d).all { it.path in gone } -> {
                deletes += d
                gone += d
            }
            else -> leftovers += "$d: holds files that were not created by the change, so it stays"
        }
    }
    val mkdirs = (b.folders + b.files.mapNotNull { it.parent }).filter { !it.isRoot }.distinct()
        .sortedWith(compareBy<RelPath>({ it.segments.size }, { it.value }))
    val writes = b.files.map { FileWrite(it, b.content(it)) }
    return RestoreChange(Change(deletes, mkdirs, writes), leftovers)
}

/** Empties the folder [unit] (or creates it, with any missing ancestors), then recreates the backed-up [folders]. */
private fun emptyFolder(vfs: Vfs, unit: RelPath, exists: Boolean, folders: List<RelPath>): Change {
    val deletes = ArrayList<RelPath>()
    val mkdirs = ArrayList<RelPath>()
    if (exists) {
        val e = vfs.stat(unit)
        if (e == null || !e.isDirectory || e.isSymlink) throw IOException("$unit isn't a real folder")
        if (vfs.walk(unit).any { it.isSymlink }) throw IOException("$unit holds a link or special file; SaveSwap won't touch it")
        vfs.list(unit).mapTo(deletes) { it.path }
    } else {
        for (d in generateSequence(unit) { it.parent }.filter { !it.isRoot }.toList().asReversed()) {
            val e = vfs.stat(d)
            if (e == null) mkdirs += d else if (!e.isDirectory || e.isSymlink) throw IOException("$d isn't a real folder")
        }
    }
    folders.filter { it != unit }.sortedWith(compareBy<RelPath>({ it.segments.size }, { it.value })).forEach { mkdirs += it }
    return Change(deletes, mkdirs, emptyList())
}
