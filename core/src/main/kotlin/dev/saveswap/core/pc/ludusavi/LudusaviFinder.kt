package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.walkFiles
import java.io.IOException
import java.security.MessageDigest

/**
 * One game in a Ludusavi backup: [folder] in [vfs] holds its mapping.yaml. [mapping] is null when that file can't be
 * used, and [problem] then says why, for the UI.
 */
data class LudusaviGame(val vfs: Vfs, val folder: RelPath, val mapping: LudusaviMapping?, val problem: String?)

/** Finds Ludusavi game backups in a folder the user picked (design §5.6 route A, step 2). */
object LudusaviFinder {
    /** The walk stops after listing this many folders. */
    const val MAX_FOLDERS = 5000

    /**
     * Every game under [root], sorted by name: [root] may be one game's folder or a backup root holding many.
     * A game is a folder with a mapping.yaml [VERIFIED: Ludusavi only considers those]; its subfolders are not
     * searched. Symlinks are never followed, folders deeper than [maxDepth] below [root] are not looked at, and the
     * walk stops after [MAX_FOLDERS] folders. A mapping with `drives` but no `backups` (older Ludusavi) gets one "."
     * backup built from its drive folders, as Ludusavi's own migration does [VERIFIED, layout.rs
     * migrate_legacy_backup]: those files have no hash in mapping.yaml, so theirs is computed here, within the
     * restore planner's file and byte limits. Throws [IOException] when [root] itself can't be listed.
     */
    fun find(vfs: Vfs, root: RelPath, maxDepth: Int = 4): List<LudusaviGame> {
        val games = ArrayList<LudusaviGame>()
        val queue = ArrayDeque<Pair<RelPath, Int>>()
        queue.addLast(root to 0)
        var listed = 0
        while (queue.isNotEmpty() && listed++ < MAX_FOLDERS) {
            val (dir, depth) = queue.removeFirst()
            val entries = try {
                vfs.list(dir)
            } catch (e: IOException) {
                if (dir == root) throw e else continue
            }
            val mapping = entries.firstOrNull { it.name == MAPPING && !it.isDirectory && !it.isSymlink }
            if (mapping != null) {
                games += load(vfs, dir, mapping)
                continue
            }
            if (depth < maxDepth) {
                for (e in entries.sortedBy { it.name }) if (e.isDirectory && !e.isSymlink) queue.addLast(e.path to depth + 1)
            }
        }
        return games.sortedWith(compareBy({ (it.mapping?.name ?: it.folder.name).lowercase() }, { it.folder.value }))
    }

    private fun load(vfs: Vfs, dir: RelPath, mappingFile: Entry): LudusaviGame = try {
        val text = vfs.readBytes(mappingFile.path, LudusaviMapping.MAX_CHARS.toLong()).toString(Charsets.UTF_8)
        LudusaviGame(vfs, dir, migrateLegacy(vfs, dir, LudusaviMapping.parse(text)), null)
    } catch (e: ConvertException) {
        LudusaviGame(vfs, dir, null, e.message)
    } catch (e: IOException) {
        LudusaviGame(vfs, dir, null, "Can't read this backup: ${e.message}")
    }

    private fun migrateLegacy(vfs: Vfs, dir: RelPath, mapping: LudusaviMapping): LudusaviMapping {
        if (mapping.backups.isNotEmpty() || mapping.drives.isEmpty()) return mapping
        val files = sortedMapOf<String, LudusaviFile>()
        var total = 0L
        for ((folder, drive) in mapping.drives) {
            val driveDir = dir.child(folder)
            val e = vfs.stat(driveDir)
            if (e == null || !e.isDirectory || e.isSymlink) continue
            for (f in vfs.walkFiles(driveDir)) {
                if (files.size >= LudusaviRestorePlanner.MAX_FILES) throw ConvertException("This backup has more than ${LudusaviRestorePlanner.MAX_FILES} files")
                // Checked before hashing, written so the sum can't overflow.
                if (f.size > LudusaviRestorePlanner.MAX_TOTAL_BYTES - total) {
                    throw ConvertException("This backup is larger than ${LudusaviRestorePlanner.MAX_TOTAL_BYTES shr 30} GB")
                }
                total += f.size
                val (hash, size) = sha1(vfs, f.path)
                files["$drive/${f.path.relativeTo(driveDir)}"] = LudusaviFile(hash, size)
            }
        }
        val registryFile = listOf("registry.reg", "registry.yaml").map(dir::child)
            .firstOrNull { vfs.stat(it)?.let { e -> !e.isDirectory && !e.isSymlink } == true }
        if (files.isEmpty() && registryFile == null) return mapping
        val full = LudusaviFullBackup(".", null, files, LudusaviRegistry(registryFile?.let { sha1(vfs, it).first }), emptyList())
        return mapping.copy(backups = listOf(full))
    }

    private const val MAPPING = "mapping.yaml"
}

/** Lowercase hex SHA-1 and length of the file at [path], read as a stream. */
internal fun sha1(vfs: Vfs, path: RelPath): Pair<String, Long> {
    val digest = MessageDigest.getInstance("SHA-1")
    var size = 0L
    vfs.openRead(path).use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
            size += n
        }
    }
    val hex = StringBuilder(40)
    for (b in digest.digest()) hex.append(HEX[(b.toInt() shr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
    return hex.toString() to size
}

private const val HEX = "0123456789abcdef"
