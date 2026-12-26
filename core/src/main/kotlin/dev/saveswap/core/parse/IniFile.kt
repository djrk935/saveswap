package dev.saveswap.core.parse

/**
 * A forgiving INI reader: [Section] headers, key=value lines, ';' or '#' comment lines, optional BOM.
 * Section and key lookups ignore case; values keep their case. Keys before any header are in section "".
 * A repeated key keeps its last value.
 */
class IniFile private constructor(private val sections: Map<String, Map<String, String>>) {

    fun get(section: String, key: String): String? = sections[section.lowercase()]?.get(key.lowercase())

    /** All key=value pairs of [section], keys lower-cased. */
    fun section(section: String): Map<String, String> = sections[section.lowercase()].orEmpty()

    /** Lower-cased section names, in file order. */
    val sectionNames: Set<String> get() = sections.keys

    companion object {
        fun parse(text: String): IniFile {
            val out = LinkedHashMap<String, LinkedHashMap<String, String>>()
            var current = ""
            for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
                if (line.startsWith("[") && line.endsWith("]")) {
                    current = line.substring(1, line.length - 1).trim().lowercase()
                    if (current !in out) out[current] = LinkedHashMap()
                    continue
                }
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                out.getOrPut(current) { LinkedHashMap() }[line.substring(0, eq).trim().lowercase()] =
                    line.substring(eq + 1).trim()
            }
            return IniFile(out)
        }

        fun parse(bytes: ByteArray): IniFile = parse(bytes.toString(Charsets.UTF_8))
    }
}
