package dev.saveswap.core.convert

import java.io.OutputStream

/** Applies a plan the plain way (deletes, mkdirs, writes) so tests can check the bytes that land. Tests only. */
fun WritePlan.applyForTest() {
    validate()
    val vfs = target.vfs
    deletes.forEach { vfs.delete(it) }
    mkdirs.forEach { vfs.mkdirs(it) }
    for (w in writes) vfs.openWrite(w.dst).use { writeContent(w.content, it) }
}

private fun writeContent(content: Content, out: OutputStream) {
    when (content) {
        is Content.Bytes -> out.write(content.data)
        is Content.Concat -> content.parts.forEach { writeContent(it, out) }
        is Content.FromSource -> content.vfs.openRead(content.path).use { input ->
            var skip = content.offset
            while (skip > 0) {
                val n = input.skip(skip)
                check(n > 0) { "Short read skipping in ${content.path}" }
                skip -= n
            }
            if (content.length < 0) {
                input.copyTo(out)
            } else {
                val buf = ByteArray(8192)
                var left = content.length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    check(n > 0) { "Short read in ${content.path}" }
                    out.write(buf, 0, n)
                    left -= n
                }
            }
        }
    }
}
