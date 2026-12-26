package dev.saveswap.core.zip

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zip fixtures built in code with plain java.util.zip, which writes any name it is given. */
object ZipFixtures {
    /** Writes [entries] in order; a null value makes a directory entry. Deflated entries use data descriptors. */
    fun zip(file: File, vararg entries: Pair<String, ByteArray?>): File {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(file))).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                if (data != null) zos.write(data)
                zos.closeEntry()
            }
        }
        return file
    }

    /** One STORED entry, so a flipped data byte changes the content but not the size. */
    fun stored(file: File, name: String, data: ByteArray): File {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            zos.putNextEntry(
                ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    compressedSize = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                },
            )
            zos.write(data)
            zos.closeEntry()
        }
        return file
    }

    /** Flips one byte of the first occurrence of [marker] in [file]. */
    fun corrupt(file: File, marker: ByteArray) {
        val bytes = file.readBytes()
        val at = indexOf(bytes, marker)
        check(at >= 0) { "marker not found" }
        bytes[at] = (bytes[at].toInt() xor 0x01).toByte()
        file.writeBytes(bytes)
    }

    /** Rewrites the uncompressed size in the first central-directory header: a header that lies. */
    fun lieAboutSize(file: File, claimed: Int) = editCentralHeader(file) { le, cen -> le.putInt(cen + 24, claimed) }

    /** Marks the first entry as encrypted (general-purpose flag bit 0), as a password-protected zip does. */
    fun markEncrypted(file: File) = editCentralHeader(file) { le, cen -> le.putShort(cen + 8, (le.getShort(cen + 8).toInt() or 1).toShort()) }

    /** Sets the first entry's compression method, e.g. 12 for bzip2 or 93 for zstd. */
    fun setMethod(file: File, method: Int) = editCentralHeader(file) { le, cen -> le.putShort(cen + 10, method.toShort()) }

    /** Replaces every occurrence of [from] with [to] (same length) anywhere in [file]. */
    fun replaceAll(file: File, from: ByteArray, to: ByteArray) {
        check(from.size == to.size)
        val bytes = file.readBytes()
        var at = indexOf(bytes, from)
        check(at >= 0) { "marker not found" }
        while (at >= 0) {
            to.copyInto(bytes, at)
            at = indexOf(bytes, from)
        }
        file.writeBytes(bytes)
    }

    private fun editCentralHeader(file: File, edit: (ByteBuffer, Int) -> Unit) {
        val bytes = file.readBytes()
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val end = bytes.size - 22 // no archive comment
        check(le.getInt(end) == 0x06054b50) { "no end record" }
        val cen = le.getInt(end + 16)
        check(le.getInt(cen) == 0x02014b50) { "no central directory" }
        edit(le, cen)
        file.writeBytes(bytes)
    }

    /** True when [file] ends with a ZIP64 locator followed by the (comment-less) end record. */
    fun hasZip64End(file: File): Boolean {
        val le = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val locator = le.capacity() - 22 - 20
        return locator >= 0 && le.getInt(locator) == 0x07064b50
    }

    /**
     * One STORED entry laid out the way Ludusavi's zip crate writes with large_file(true) [LIKELY, research
     * pc-side-facts]: 0xFFFFFFFF sizes in both headers, the real sizes only in a ZIP64 extra field.
     */
    fun zip64Extra(file: File, name: String, data: ByteArray): File {
        val crc = CRC32().apply { update(data) }.value.toInt()
        val nameBytes = name.toByteArray()
        fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        fun zip64() = buffer(20).putShort(1).putShort(16).putLong(data.size.toLong()).putLong(data.size.toLong()).array()
        val local = buffer(30 + nameBytes.size + 20)
            .putInt(0x04034b50).putShort(45).putShort(0).putShort(0).putShort(0).putShort(0x21)
            .putInt(crc).putInt(-1).putInt(-1).putShort(nameBytes.size.toShort()).putShort(20)
            .put(nameBytes).put(zip64()).array()
        val central = buffer(46 + nameBytes.size + 20)
            .putInt(0x02014b50).putShort(45).putShort(45).putShort(0).putShort(0).putShort(0).putShort(0x21)
            .putInt(crc).putInt(-1).putInt(-1).putShort(nameBytes.size.toShort()).putShort(20)
            .putShort(0).putShort(0).putShort(0).putInt(0).putInt(0)
            .put(nameBytes).put(zip64()).array()
        val end = buffer(22)
            .putInt(0x06054b50).putShort(0).putShort(0).putShort(1).putShort(1)
            .putInt(central.size).putInt(local.size + data.size).putShort(0).array()
        file.writeBytes(local + data + central + end)
        return file
    }

    private fun indexOf(bytes: ByteArray, marker: ByteArray): Int =
        (0..bytes.size - marker.size).firstOrNull { i -> marker.indices.all { bytes[i + it] == marker[it] } } ?: -1
}
