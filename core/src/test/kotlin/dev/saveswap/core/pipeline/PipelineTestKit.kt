package dev.saveswap.core.pipeline

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.util.Hashes
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * [inner] with injected faults. Writes are counted from 1: a write [failWrite] picks puts 2 bytes on disk and then
 * throws (a half-written file); one [flipWrite] picks flips its first byte. With [failReads], every read throws after
 * its first byte. [listedSize] replaces the sizes [stat] and [list] report for files.
 */
class FlakyVfs(
    private val inner: Vfs,
    private val failWrite: (Int) -> Boolean = { false },
    private val flipWrite: (Int) -> Boolean = { false },
    private val failReads: Boolean = false,
    private val listedSize: ((Entry) -> Long)? = null,
) : Vfs by inner {
    var writes = 0
        private set

    override fun stat(path: RelPath): Entry? = inner.stat(path)?.let(::relist)

    override fun list(dir: RelPath): List<Entry> = inner.list(dir).map(::relist)

    private fun relist(e: Entry) = if (listedSize == null || e.isDirectory) e else e.copy(size = listedSize.invoke(e))

    override fun openRead(path: RelPath): InputStream {
        val input = inner.openRead(path)
        if (!failReads) return input
        return object : InputStream() {
            var n = 0

            override fun read(): Int {
                if (n++ >= 1) throw IOException("injected read failure")
                return input.read()
            }

            override fun close() = input.close()
        }
    }

    override fun openWrite(path: RelPath): OutputStream {
        val n = ++writes
        val out = inner.openWrite(path)
        val fail = failWrite(n)
        val flip = flipWrite(n)
        if (!fail && !flip) return out
        return object : OutputStream() {
            var written = 0

            override fun write(b: Int) {
                if (fail && written >= 2) throw IOException("injected write failure")
                out.write(if (flip && written == 0) b xor 1 else b)
                written++
            }

            override fun close() = out.close()
        }
    }
}

/** A clock tests can move; Europe/Paris by default, so 20:14:03Z names a backup "..._21-14-03". */
class TestClock(var now: Instant, private val zone: ZoneId = ZoneId.of("Europe/Paris")) : Clock() {
    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = TestClock(now, zone)

    override fun instant(): Instant = now
}

/** Every file and folder under [root]: path relative to it -> "dir", or the file's bytes in hex. For byte-compares. */
fun tree(root: File): Map<String, String> = root.walkTopDown().filter { it != root }.associate {
    it.relativeTo(root).invariantSeparatorsPath to if (it.isDirectory) "dir" else Hashes.toHex(it.readBytes())
}
