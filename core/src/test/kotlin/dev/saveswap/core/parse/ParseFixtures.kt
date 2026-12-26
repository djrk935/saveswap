package dev.saveswap.core.parse

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** Builders for the synthetic binary fixtures the parser tests share. Nothing is read from disk. */
object ParseFixtures {
    class PsfEntry(val key: String, val format: Int, val data: ByteArray, val maxLen: Int)

    fun psfString(key: String, value: String, maxLen: Int = 0): PsfEntry {
        val data = value.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        return PsfEntry(key, 0x0204, data, maxOf(maxLen, data.size))
    }

    fun psfArray(key: String, data: ByteArray) = PsfEntry(key, 0x0004, data, data.size)

    fun psfInt(key: String, value: Int) = PsfEntry(key, 0x0404, le32(value), 4)

    /** A PSF laid out the way RPCS3 and PPSSPP write it: header, index, 4-aligned key table, data table. */
    fun psf(vararg entries: PsfEntry): ByteArray {
        val keys = ByteArrayOutputStream()
        val keyOffsets = entries.map { e ->
            keys.size().also {
                keys.write(e.key.toByteArray(Charsets.UTF_8))
                keys.write(0)
            }
        }
        while (keys.size() % 4 != 0) keys.write(0)
        val data = ByteArrayOutputStream()
        val dataOffsets = entries.map { e ->
            data.size().also {
                data.write(e.data)
                repeat(e.maxLen - e.data.size) { data.write(0) }
            }
        }
        val keyTable = 20 + 16 * entries.size
        val dataTable = keyTable + keys.size()
        val out = ByteBuffer.allocate(dataTable + data.size()).order(ByteOrder.LITTLE_ENDIAN)
        out.put(byteArrayOf(0, 0x50, 0x53, 0x46)).putInt(0x101).putInt(keyTable).putInt(dataTable).putInt(entries.size)
        entries.forEachIndexed { i, e ->
            out.putShort(keyOffsets[i].toShort()).putShort(e.format.toShort())
                .putInt(e.data.size).putInt(e.maxLen).putInt(dataOffsets[i])
        }
        out.put(keys.toByteArray()).put(data.toByteArray())
        return out.array()
    }

    fun metaXml(body: String): ByteArray =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<menu type=\"complex\" access=\"777\">\n$body\n</menu>\n"
            .toByteArray(Charsets.UTF_8)

    /** Eden's profiles.dat: 0x10 header, 8 slots of 0xC8 (uuid, uuid2, u64 timestamp, name[0x20], extra[0x80]). */
    fun profilesDat(slots: Map<Int, Pair<ByteArray, String>>): ByteArray {
        val out = ByteArray(0x650)
        for ((slot, user) in slots) {
            val at = 0x10 + slot * 0xC8
            user.first.copyInto(out, at)
            user.first.copyInto(out, at + 0x10)
            le32(0x5F00_0000).copyInto(out, at + 0x20)
            val name = user.second.toByteArray(Charsets.UTF_8)
            name.copyInto(out, at + 0x28, 0, minOf(name.size, 0x20))
            out.fill(0x5A, at + 0x48, at + 0xC8)
        }
        return out
    }

    val windows1252: Charset = Charset.forName("windows-1252")
    val shiftJis: Charset = Charset.forName("Shift_JIS")

    /** A GameCube .gci: a big-endian 0x40-byte DEntry, then [blocks] blocks of 0x2000 bytes. */
    fun gci(
        gameCode: String = "GALE",
        maker: String = "01",
        fileName: String = "SuperSmashBros0110290334",
        blocks: Int = 1,
        commentsAddress: Long = 0,
        comment1: String = "Super Smash Bros. Melee",
        comment2: String = "Données de jeu",
        charset: Charset = windows1252,
    ): ByteArray {
        val out = ByteArray(0x40 + blocks * 0x2000)
        gameCode.toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        maker.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
        out[6] = 0xFF.toByte()
        fileName.toByteArray(charset).copyInto(out, 0x08)
        be32(0x1F2E3D4C).copyInto(out, 0x28)
        out[0x38] = (blocks shr 8).toByte()
        out[0x39] = blocks.toByte()
        out[0x3A] = 0xFF.toByte()
        out[0x3B] = 0xFF.toByte()
        be32(commentsAddress.toInt()).copyInto(out, 0x3C)
        val at = 0x40 + commentsAddress
        if (commentsAddress >= 0 && at + 0x40 <= out.size) {
            comment1.toByteArray(charset).copyInto(out, at.toInt())
            comment2.toByteArray(charset).copyInto(out, at.toInt() + 0x20)
        }
        return out
    }

    /** A Wii banner.bin header ("WIBN", flags, speed, padding, UTF-16BE name[32], description[32]) plus image bytes. */
    fun wiiBanner(name: String, description: String = "Save data", magic: String = "WIBN"): ByteArray {
        val out = ByteArray(0xA0 + 192 * 64 * 2 + 48 * 48 * 2)
        magic.toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        name.toByteArray(Charsets.UTF_16BE).copyInto(out, 0x20)
        description.toByteArray(Charsets.UTF_16BE).copyInto(out, 0x60)
        out.fill(0x7F, 0xA0, out.size)
        return out
    }

    /** A raw 131,072-byte PS1 card: "MC" header frame, then filler. */
    fun ps1Card(): ByteArray = ByteArray(131072) { (it * 7).toByte() }.also {
        it[0] = 'M'.code.toByte()
        it[1] = 'C'.code.toByte()
    }

    fun le32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    fun be32(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    fun le64(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()

    fun ByteArray.patch(at: Int, bytes: ByteArray): ByteArray = copyOf().also { bytes.copyInto(it, at) }
}
