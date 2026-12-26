package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.writeBytes
import java.security.MessageDigest

internal fun sha1(data: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }

internal fun sha1(text: String): String = sha1(text.toByteArray())

/** Writes [data] at [path], creating its folders. */
internal fun LocalVfs.put(path: String, data: ByteArray) {
    val p = RelPath.of(path)
    mkdirs(p.parent!!)
    writeBytes(p, data)
}

internal fun LocalVfs.put(path: String, text: String) = put(path, text.toByteArray())
