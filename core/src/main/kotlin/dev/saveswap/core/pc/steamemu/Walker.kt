package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import java.io.IOException

/** A Steam app ID as a folder name: 1-10 digits, no leading zero, within 32 bits. */
internal fun isAppId(name: String): Boolean =
    name.length in 1..10 && name[0] in '1'..'9' && name.all { it in '0'..'9' } && name.toLong() <= 0xFFFFFFFFL

/** The app ID that [text] starts with (steam_appid.txt, an ini value), or null. */
internal fun leadingAppId(text: String): String? =
    text.removePrefix("\uFEFF").trim().takeWhile { it in '0'..'9' }.takeIf(::isAppId)

/**
 * One catalog root: a drive_c-relative pattern whose segments are folder names, [USER] (the bottle's
 * Wine user) or [ANY] (any one folder). Throws [IllegalArgumentException] for a pattern that could escape.
 */
internal class RootPattern(val raw: String) {
    val segments: List<String> = raw.split('/')

    init {
        segments.forEach { if (it != USER && it != ANY) RelPath.requireSegment(it) }
    }

    /**
     * How many of this pattern's segments the folder names above a source's `<appid>` folder ([chain], outermost
     * first) end with: compared from the right up to the first difference, ignoring case. 0 when that doesn't
     * count as this root: at least one literal name must match, and a pattern with [ANY] must match in full,
     * since "Steam/<anything>" alone would also take Steam's own `userdata/<account id>`.
     */
    fun matchLength(chain: List<String>): Int {
        var matched = 0
        var literals = 0
        while (matched < minOf(chain.size, segments.size)) {
            val p = segments[segments.size - 1 - matched]
            val wild = p == USER || p == ANY
            if (!wild && !p.equals(chain[chain.size - 1 - matched], ignoreCase = true)) break
            if (!wild) literals++
            matched++
        }
        return if (literals > 0 && (ANY !in segments || matched == segments.size)) matched else 0
    }

    companion object {
        const val USER = "{user}"
        const val ANY = "*"
    }
}

/** Files under one folder, as far as the budget allowed. [newest] is 0 when there are none. */
internal class FolderSize(val files: Int, val bytes: Long, val newest: Long)

/**
 * File access for one scan: every listing counts against one [ScanLimits] budget, links are dropped and
 * noted (safety rule 3), and read errors become [notes] instead of exceptions.
 */
internal class Walker(val vfs: Vfs, private val limits: ScanLimits) {
    private var folders = 0
    private var entries = 0
    val capsHit = mutableSetOf<ScanCap>()
    val notes = mutableListOf<String>()

    /** The entry at [path], or null when nothing is there or it can't be reached (noted). */
    fun stat(path: RelPath): Entry? = try {
        vfs.stat(path)
    } catch (e: IOException) {
        notes += "Skipped $path: ${e.message}"
        null
    }

    /** True when [path] is a real folder; a link there is noted and refused. */
    fun isFolder(path: RelPath): Boolean {
        val e = stat(path) ?: return false
        if (e.isSymlink) notes += "$path is a link; not followed"
        return e.isDirectory && !e.isSymlink
    }

    /** The real folder [dir], sorted by name, without links; null when the budget is spent or it can't be read. */
    fun list(dir: RelPath): List<Entry>? {
        if (folders >= limits.maxFolders) capsHit += ScanCap.FOLDERS
        if (entries >= limits.maxEntries) capsHit += ScanCap.ENTRIES
        if (ScanCap.FOLDERS in capsHit || ScanCap.ENTRIES in capsHit) return null
        folders++
        val found = try {
            vfs.list(dir)
        } catch (e: IOException) {
            notes += "Can't list $dir: ${e.message}"
            return null
        } catch (e: IllegalArgumentException) {
            notes += "Can't list $dir: ${e.message}" // a child name RelPath refuses, such as one holding '\'
            return null
        }
        entries += found.size
        found.filter { it.isSymlink }.forEach { notes += "${it.path} is a link; not followed" }
        return found.filter { !it.isSymlink }.sortedBy { it.name }
    }

    /**
     * Lists [start] and the folders below it breadth-first, so shallow folders come first when the budget runs
     * out. [visit] gets each listed folder, its depth ([start] = 0) and its entries, and returns the sub-folders
     * to enter; those deeper than [ScanLimits.maxDepth] are not listed.
     */
    fun walk(start: RelPath, visit: (dir: RelPath, depth: Int, entries: List<Entry>) -> List<Entry>) {
        val queue = ArrayDeque<Pair<RelPath, Int>>()
        queue.addLast(start to 0)
        while (queue.isNotEmpty()) {
            val (dir, depth) = queue.removeFirst()
            val found = list(dir) ?: continue
            for (sub in visit(dir, depth, found)) {
                if (depth + 1 > limits.maxDepth) capsHit += ScanCap.DEPTH else queue.addLast(sub.path to depth + 1)
            }
        }
    }

    /** Counts the files under [folder]. */
    fun measure(folder: RelPath): FolderSize {
        var files = 0
        var bytes = 0L
        var newest = 0L
        walk(folder) { _, _, found ->
            for (f in found) {
                if (f.isDirectory) continue
                files++
                bytes += f.size
                newest = maxOf(newest, f.lastModified)
            }
            found.filter { it.isDirectory }
        }
        return FolderSize(files, bytes, newest)
    }

    /** The bytes of a small text file, or null when it is missing, a link, too big or unreadable. */
    fun read(path: RelPath): ByteArray? = try {
        vfs.readBytes(path, MAX_TEXT_BYTES)
    } catch (e: IOException) {
        null
    }

    /**
     * The real folder for [names] below [from], matched the way Windows does: exact name first, then ignoring
     * case (a game writes "C:\Users", Wine's folder is "users"). Null when any part is missing or a link.
     */
    fun resolve(from: RelPath, names: List<String>): RelPath? {
        var current = from
        for (name in names) {
            if (RelPath.parseOrNull(name) == null) return null
            val children = list(current) ?: return null
            val match = children.firstOrNull { it.isDirectory && it.name == name }
                ?: children.firstOrNull { it.isDirectory && it.name.equals(name, ignoreCase = true) }
                ?: return null
            current = match.path
        }
        return current
    }

    companion object {
        /** steam_appid.txt, emulator inis and .container files are a few KB; anything bigger isn't one. */
        const val MAX_TEXT_BYTES = 256L * 1024
    }
}

/**
 * Maps a Windows path from a game's emulator config to folder names under drive_c, lexically, as Windows
 * would: "C:\x" and "\x" start at the drive root, anything else at [base] (a folder inside [driveC]); "."
 * is dropped and ".." never climbs above the drive root. Null for other drives, UNC paths and "C:x".
 */
internal fun windowsPathUnderDriveC(raw: String, base: RelPath, driveC: RelPath): List<String>? {
    val s = raw.trim()
    if (s.isEmpty() || s.startsWith("\\\\") || s.startsWith("//")) return null
    val (out, rest) = when {
        s.length >= 2 && s[1] == ':' -> {
            if (!s[0].equals('C', ignoreCase = true) || s.length < 3 || s[2] !in "\\/") return null
            mutableListOf<String>() to s.substring(3)
        }
        s[0] in "\\/" -> mutableListOf<String>() to s.substring(1)
        else -> base.relativeTo(driveC).segments.toMutableList() to s
    }
    for (part in rest.split('\\', '/')) {
        when (part) {
            "", "." -> {}
            ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
            else -> out += part
        }
    }
    return out
}
