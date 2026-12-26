package dev.saveswap.core.zip

import java.io.File
import java.util.zip.ZipFile

/** Re-reads a zip SaveSwap just wrote before it counts as a backup (design §5.4 step 5, safety rule 1). */
object ZipVerifier {
    /**
     * The problems found in [zip]; empty means good. Every [expected] entry (name -> uncompressed size, as
     * [ZipWriter.writeTree] returns) must exist with exactly that size, and every entry in the zip must read
     * back in full with a matching CRC-32. Never throws for a missing or broken zip: that is a problem too.
     */
    fun verify(zip: File, expected: Map<String, Long>): List<String> {
        val problems = ArrayList<String>()
        try {
            ZipFile(zip).use { zf ->
                for ((name, size) in expected) {
                    // getEntry("x") falls back to "x/", so a folder must not stand in for a file.
                    val entry = zf.getEntry(name)?.takeIf { it.name == name }
                    when {
                        entry == null -> problems += "Missing from ${zip.name}: $name"
                        entry.size != size -> problems += "$name is ${entry.size} bytes in ${zip.name}, expected $size"
                    }
                }
                val buf = ByteArray(64 * 1024)
                for (entry in zf.entries()) {
                    try {
                        val read = readEntry(zf, entry, buf) {}
                        if (read != entry.size) problems += "${entry.name} reads back as $read bytes, not ${entry.size}"
                    } catch (e: UnsafeZipException) {
                        problems += e.message ?: entry.name
                    }
                }
            }
        } catch (e: Exception) {
            problems += "Can't read ${zip.name}: ${e.message}"
        }
        return problems
    }
}
