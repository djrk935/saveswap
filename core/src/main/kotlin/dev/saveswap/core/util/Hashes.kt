package dev.saveswap.core.util

import java.io.InputStream
import java.security.MessageDigest

/** Content hashes as lower-case hex, for write verification (design §5.4 step 7) and Ludusavi's SHA-1s (§5.6). */
object Hashes {
    private const val DIGITS = "0123456789abcdef"

    /** SHA-256 of everything left in [input]. Reads to the end; does not close it. */
    fun sha256(input: InputStream): String = digest("SHA-256", input)

    /** SHA-1 of everything left in [input]. Reads to the end; does not close it. */
    fun sha1(input: InputStream): String = digest("SHA-1", input)

    /** Lower-case hex, two digits per byte. */
    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for ((i, b) in bytes.withIndex()) {
            val v = b.toInt() and 0xFF
            out[2 * i] = DIGITS[v ushr 4]
            out[2 * i + 1] = DIGITS[v and 0x0F]
        }
        return out.concatToString()
    }

    private fun digest(algorithm: String, input: InputStream): String {
        val md = MessageDigest.getInstance(algorithm)
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return toHex(md.digest())
    }
}
