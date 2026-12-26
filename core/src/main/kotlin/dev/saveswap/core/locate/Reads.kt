package dev.saveswap.core.locate

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import java.io.IOException

/** The regular file at [path] when it is at most [maxBytes] long and reads cleanly; null otherwise. Never throws for I/O. */
internal fun Vfs.readSmall(path: RelPath, maxBytes: Long): ByteArray? = try {
    val entry = stat(path)
    if (entry == null || entry.isDirectory || entry.isSymlink || entry.size > maxBytes) null else readBytes(path, maxBytes)
} catch (e: IOException) {
    null
}

/** True when [path] is a folder and not a symlink; false when it isn't or can't be checked. */
internal fun Vfs.isRealFolder(path: RelPath): Boolean = try {
    stat(path)?.let { it.isDirectory && !it.isSymlink } == true
} catch (e: IOException) {
    false
}

/** True when a file or folder (not a symlink) is at [path]; false when nothing is or it can't be checked. */
internal fun Vfs.isPresent(path: RelPath): Boolean = try {
    stat(path)?.isSymlink == false
} catch (e: IOException) {
    false
}
