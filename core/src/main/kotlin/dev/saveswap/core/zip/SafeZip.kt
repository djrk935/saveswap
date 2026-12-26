package dev.saveswap.core.zip

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Caps for unpacking an untrusted zip (design safety rule 5). Bytes are counted as written, never taken from headers.
 * @property maxEntries most entries a zip may list, and most files and folders it may unpack to (folders implied
 *   by deeper names included).
 * @property maxTotalBytes most bytes the whole zip may unpack to.
 * @property maxEntryBytes most bytes one entry may unpack to.
 */
class ZipLimits(
    val maxEntries: Int = 50_000,
    val maxTotalBytes: Long = 4L shl 30,
    val maxEntryBytes: Long = 4L shl 30,
)

/** A zip SaveSwap won't use: an unsafe or colliding name, a cap exceeded, or a damaged or unreadable archive. */
class UnsafeZipException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** What [SafeZip.extract] wrote: regular [files], [folders] (named or implied by deeper names) and [bytes] unpacked. */
data class ExtractResult(val files: Int, val folders: Int, val bytes: Long)

/**
 * Unpacks user-picked zips into the app's cache (design §5.4 step 1, §5.11). Android 13's java.util.zip has no
 * zip-slip guard [VERIFIED], so every name is checked here before anything is written.
 */
object SafeZip {
    /**
     * Extracts [zip] into [destDir] of [dest], which must be missing or an empty folder (else
     * [IllegalArgumentException]). Reads the central directory through [ZipFile], so ZIP64 archives and data
     * descriptors work [LIKELY on Android 13 for Ludusavi's ZIP64 zips: checked on the device, design §8].
     *
     * Before writing anything, refuses the whole zip with [UnsafeZipException] when an entry name is unsafe
     * ('\' becomes '/', one trailing '/' marks a folder, and the rest must be a non-empty [RelPath]: nothing
     * absolute, no "." or "..", at most 4096 characters and 255 per segment), when two names collide ignoring
     * case (Android shared storage ignores case [LIKELY]), or when there are more than [ZipLimits.maxEntries]
     * entries or files and folders. While writing, it counts the bytes actually unpacked against
     * [ZipLimits.maxEntryBytes] and [ZipLimits.maxTotalBytes] and checks each CRC-32. Any [ZipException]
     * (Android 14+ throws one itself for ".." names when targetSdk >= 34 [VERIFIED]) becomes an
     * [UnsafeZipException], with a plain explanation for password-protected zips and compression other than
     * stored or deflate; a missing or unreadable [zip] file stays a plain [IOException].
     *
     * On any failure it deletes what it created under [destDir], and [destDir] itself if it created it (not the
     * parents above it), then rethrows. Directory entries become folders.
     */
    fun extract(zip: File, dest: Vfs, destDir: RelPath, limits: ZipLimits = ZipLimits()): ExtractResult =
        open(zip).use { zf ->
            val names = ZipNames(limits.maxEntries)
            val items = scan(zf, names, limits)
            val existing = dest.stat(destDir)
            require(existing == null || (existing.isDirectory && !existing.isSymlink && dest.list(destDir).isEmpty())) {
                "$destDir must be missing or an empty folder"
            }
            if (existing == null) dest.mkdirs(destDir)
            try {
                val (files, bytes) = unpack(zf, items, dest, destDir, limits)
                ExtractResult(files, names.folders, bytes)
            } catch (e: Throwable) {
                try {
                    if (existing == null) dest.delete(destDir) else dest.list(destDir).forEach { dest.delete(it.path) }
                } catch (cleanup: Exception) {
                    e.addSuppressed(cleanup)
                }
                throw e
            }
        }

    private class Item(val entry: ZipEntry, val path: RelPath, val isDir: Boolean)

    private fun open(zip: File): ZipFile = try {
        ZipFile(zip)
    } catch (e: Exception) {
        if (e is IOException && e !is ZipException) throw e
        val why = e.message.orEmpty()
        // The JDK and Android 13's zip_util.c both refuse these while opening, in these words [VERIFIED].
        val message = when {
            "encrypted entry" in why -> "${zip.name} is password-protected. Zip the save again without a password."
            "compression method" in why -> "${zip.name} uses a compression SaveSwap can't unpack. Zip it again " +
                "with deflate (Ludusavi: --compression deflate, or --format simple)."
            else -> "${zip.name} can't be read as a zip: $why"
        }
        throw UnsafeZipException(message, e)
    }

    private fun scan(zf: ZipFile, names: ZipNames, limits: ZipLimits): List<Item> {
        val items = ArrayList<Item>()
        try {
            for (entry in zf.entries()) {
                if (items.size >= limits.maxEntries) {
                    throw UnsafeZipException("The zip has more than ${limits.maxEntries} entries")
                }
                val (path, isDir) = names.claim(entry.name)
                items += Item(entry, path, isDir)
            }
        } catch (e: UnsafeZipException) {
            throw e
        } catch (e: Exception) {
            // Android decodes names while listing and throws IllegalArgumentException for ones that aren't UTF-8.
            throw UnsafeZipException("Can't read the zip's list of files: ${e.message}", e)
        }
        return items
    }

    private fun unpack(zf: ZipFile, items: List<Item>, dest: Vfs, destDir: RelPath, limits: ZipLimits): Pair<Int, Long> {
        var files = 0
        var total = 0L
        val made = HashSet<RelPath>()
        val buf = ByteArray(64 * 1024)
        for (item in items) {
            val target = destDir.resolve(item.path)
            if (item.isDir) {
                if (made.add(target)) dest.mkdirs(target)
                continue
            }
            val folder = target.parent!!
            if (made.add(folder)) dest.mkdirs(folder)
            var size = 0L
            dest.openWrite(target).use { out ->
                readEntry(zf, item.entry, buf) { n ->
                    size += n
                    if (size > limits.maxEntryBytes) {
                        throw UnsafeZipException("${item.path} unpacks to more than ${limits.maxEntryBytes} bytes")
                    }
                    if (total + size > limits.maxTotalBytes) {
                        throw UnsafeZipException("The zip unpacks to more than ${limits.maxTotalBytes} bytes")
                    }
                    out.write(buf, 0, n)
                }
            }
            files++
            total += size
        }
        return files to total
    }
}

/**
 * The entry-name rules, shared by [SafeZip] and [ZipWriter] so every zip SaveSwap writes extracts again.
 * Remembers every file and folder it accepted, folders implied by deeper names included, and refuses more than
 * [maxNames] of them. One node per name segment keeps memory linear even for hostile, deeply nested names.
 */
internal class ZipNames(private val maxNames: Int = Int.MAX_VALUE) {
    // Children are keyed by their folded segment. Upper-then-lower also folds pairs like "ß" and "SS".
    // shortcut: no Unicode normalization, so NFC and NFD spellings of one name aren't caught; add java.text.Normalizer if that bites.
    private class Node(val name: String, val isDir: Boolean) {
        val children = HashMap<String, Node>()
    }

    private val root = Node("", isDir = true)
    private var count = 0

    /** Folders accepted so far. */
    var folders = 0
        private set

    /**
     * Applies the rules to [raw]: '\' becomes '/', one trailing '/' marks a folder, and the rest must be a
     * non-empty [RelPath] that fits Android's limits (4096 characters, 255 per segment) and doesn't collide,
     * ignoring case, with an earlier name or its folders. Returns the path and whether it is a folder; throws
     * [UnsafeZipException] otherwise. A folder may be named again.
     */
    fun claim(raw: String): Pair<RelPath, Boolean> {
        if (raw.length > MAX_NAME) throw tooLong(raw)
        val slashed = raw.replace('\\', '/')
        val isDir = slashed.endsWith('/')
        val path = RelPath.parseOrNull(slashed.removeSuffix("/"))
        if (path == null || path.isRoot) throw UnsafeZipException("Unsafe name in the zip: \"$raw\"")
        val segments = path.segments
        var node = root
        for ((i, segment) in segments.withIndex()) {
            if (segment.length > MAX_SEGMENT) throw tooLong(raw)
            val dir = isDir || i < segments.lastIndex
            val key = segment.uppercase().lowercase()
            val old = node.children[key]
            if (old == null) {
                if (++count > maxNames) throw UnsafeZipException("The zip holds more than $maxNames files and folders")
                if (dir) folders++
                val child = Node(segment, dir)
                node.children[key] = child
                node = child
                continue
            }
            val here = segments.subList(0, i + 1).joinToString("/")
            if (old.name != segment) {
                val other = (segments.subList(0, i) + old.name).joinToString("/")
                throw UnsafeZipException("\"$other\" and \"$here\" differ only in case; Android storage can't keep both")
            }
            if (!dir || !old.isDir) throw UnsafeZipException("\"$here\" is in the zip twice, or as both a file and a folder")
            node = old
        }
        return path to isDir
    }

    private fun tooLong(raw: String) = UnsafeZipException("A name in the zip is longer than Android allows: \"${raw.take(80)}…\"")

    private companion object {
        const val MAX_NAME = 4096 // Android's PATH_MAX: nothing longer can be created there
        const val MAX_SEGMENT = 255 // NAME_MAX on Android, and Windows' own limit
    }
}

/**
 * Reads [entry] to its end through [buf], calling [sink] with the length of each chunk in [buf], then checks its
 * CRC-32 (ZipFile itself doesn't). Returns the bytes read. Whatever the zip side throws becomes
 * [UnsafeZipException]; [sink]'s exceptions pass through.
 */
internal fun readEntry(zf: ZipFile, entry: ZipEntry, buf: ByteArray, sink: (Int) -> Unit): Long {
    val crc = CRC32()
    var total = 0L
    zipSide(entry) { zf.getInputStream(entry) ?: throw ZipException("entry not found") }.use { input ->
        while (true) {
            val n = zipSide(entry) { input.read(buf) }
            if (n < 0) break
            sink(n)
            crc.update(buf, 0, n)
            total += n
        }
    }
    if (crc.value != entry.crc) throw UnsafeZipException("${entry.name} is damaged: its checksum doesn't match")
    return total
}

private inline fun <T> zipSide(entry: ZipEntry, block: () -> T): T = try {
    block()
} catch (e: Exception) {
    throw UnsafeZipException("Can't read ${entry.name} from the zip: ${e.message}", e)
}
