package dev.saveswap.core.parse

import java.nio.charset.Charset

// Readers for fixed binary layouts. Every caller checks the bounds first.

internal fun ByteArray.u16le(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

internal fun ByteArray.u32le(at: Int): Long = u16le(at).toLong() or (u16le(at + 2).toLong() shl 16)

internal fun ByteArray.u16be(at: Int): Int = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)

internal fun ByteArray.u32be(at: Int): Long = (u16be(at).toLong() shl 16) or u16be(at + 2).toLong()

/** True when [expected] sits at [at], entirely inside this array. */
internal fun ByteArray.matchesAt(at: Int, expected: ByteArray): Boolean =
    at >= 0 && at + expected.size <= size && expected.indices.all { this[at + it] == expected[it] }

/** The text in [from, from + length) up to its first NUL byte. */
internal fun ByteArray.cString(from: Int, length: Int, charset: Charset = Charsets.UTF_8): String {
    var end = from
    while (end < from + length && this[end] != 0.toByte()) end++
    return String(this, from, end - from, charset)
}

/** Two hex digits per byte, in array order. */
internal fun ByteArray.hex(upperCase: Boolean): String {
    val digits = if (upperCase) "0123456789ABCDEF" else "0123456789abcdef"
    return buildString(size * 2) {
        for (b in this@hex) {
            append(digits[(b.toInt() shr 4) and 0xF])
            append(digits[b.toInt() and 0xF])
        }
    }
}
