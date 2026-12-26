package dev.saveswap.core.catalog

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs

/** One path that [PathPattern.match] found. */
data class PatternMatch(
    /** The path, relative to the [Vfs] root. */
    val path: RelPath,
    /** Each capture's name and the text it matched. */
    val captures: Map<String, String>,
    /** What the file system reported for [path]; [PathPattern.match] always sets it. */
    val entry: Entry? = null,
)

private val PLACEHOLDER = Regex("""\{([A-Za-z][A-Za-z0-9_]*)}""")

/**
 * Fills each "{name}" in [template] with this match's capture and parses the result as a [RelPath],
 * e.g. "PSP/SAVEDATA/{key}/PARAM.SFO". Null when the template names a capture this match doesn't have,
 * has a stray brace, or doesn't make a safe path.
 */
fun PatternMatch.fill(template: String): RelPath? {
    if (PLACEHOLDER.replace(template, "").any { it == '{' || it == '}' }) return null
    if (PLACEHOLDER.findAll(template).any { it.groupValues[1] !in captures }) return null
    return RelPath.parseOrNull(PLACEHOLDER.replace(template) { captures.getValue(it.groupValues[1]) })
}

/**
 * A path pattern relative to a base folder, '/'-separated. Each segment is one of:
 * - a literal name. It is reached with [Vfs.stat], so its parent is never listed;
 * - `*`: any name;
 * - a capture, `{name}` or `{name:type}`, with an optional literal prefix and suffix in the same segment,
 *   e.g. `{rom}.sav` or `Mcd{n:digits}.ps2`. The prefix and suffix match ignoring case (emulators differ on
 *   "Mcd001.ps2" vs "mcd001.ps2"); the captured text keeps its case and is never empty.
 *
 * Types: `hex16` and `hex8` (exactly 16 or 8 hex digits), `hex` (one or more), `digits`, and `serial`
 * (a PS2 serial such as "SLUS-21274", any case). Without a type any name matches.
 * A capture named `key` is the game key (see [UnitRule.gameKey]).
 */
class PathPattern private constructor(private val text: String, private val segments: List<Segment>) {

    /** Capture names, in order. */
    val captureNames: List<String> = segments.mapNotNull { (it as? Segment.Wild)?.capture }

    /** True when the first segment is a literal, so [match] never lists the base folder itself. */
    val startsWithLiteral: Boolean get() = segments.first() is Segment.Literal

    /**
     * Every path under [base] that fits this pattern, depth-first in name order, at most [maxMatches].
     * Symlinks are skipped everywhere and never walked through, and a missing [base] gives no matches.
     * Folders are listed only where a segment is `*` or a capture. Throws a VfsException when [vfs] fails.
     */
    fun match(vfs: Vfs, base: RelPath, maxMatches: Int = 10_000): List<PatternMatch> {
        require(maxMatches > 0) { "maxMatches must be positive" }
        val start = vfs.stat(base)
        if (start == null || !start.isDirectory || start.isSymlink) return emptyList()
        val out = ArrayList<PatternMatch>()
        walk(vfs, base, 0, emptyMap(), out, maxMatches)
        return out
    }

    private fun walk(
        vfs: Vfs,
        dir: RelPath,
        index: Int,
        captures: Map<String, String>,
        out: MutableList<PatternMatch>,
        maxMatches: Int,
    ) {
        val candidates = when (val segment = segments[index]) {
            is Segment.Literal -> listOfNotNull(vfs.stat(dir.child(segment.name))?.let { it to captures })
            is Segment.Wild -> vfs.list(dir).sortedBy { it.name }.mapNotNull { entry ->
                val value = segment.valueOf(entry.name) ?: return@mapNotNull null
                entry to if (segment.capture == null) captures else captures + (segment.capture to value)
            }
        }
        val last = index == segments.lastIndex
        for ((entry, entryCaptures) in candidates) {
            if (out.size >= maxMatches) return
            when {
                entry.isSymlink -> continue
                last -> out += PatternMatch(entry.path, entryCaptures, entry)
                entry.isDirectory -> walk(vfs, entry.path, index + 1, entryCaptures, out, maxMatches)
            }
        }
    }

    /** The pattern text, as given to [parse]. */
    override fun toString(): String = text

    private sealed class Segment {
        class Literal(val name: String) : Segment()

        /** `*` when [capture] is null, otherwise a capture with its [type], [prefix] and [suffix]. */
        class Wild(val capture: String?, val type: Regex?, val prefix: String, val suffix: String) : Segment() {
            /** The captured text when [name] fits this segment, else null. */
            fun valueOf(name: String): String? {
                if (name.length <= prefix.length + suffix.length) return null
                if (!name.startsWith(prefix, ignoreCase = true) || !name.endsWith(suffix, ignoreCase = true)) return null
                return name.substring(prefix.length, name.length - suffix.length).takeIf { type == null || type.matches(it) }
            }
        }
    }

    companion object {
        private val NAME = Regex("[A-Za-z][A-Za-z0-9_]*")
        private val TYPES = mapOf(
            "hex16" to Regex("[0-9A-Fa-f]{16}"),
            "hex8" to Regex("[0-9A-Fa-f]{8}"),
            "hex" to Regex("[0-9A-Fa-f]+"),
            "digits" to Regex("[0-9]+"),
            "serial" to Regex("[A-Za-z]{4}-[0-9]{5}"),
        )

        /** Parses [text]. Throws [IllegalArgumentException] for an empty or unsafe segment, a bad brace or type, or a repeated name. */
        fun parse(text: String): PathPattern {
            val segments = text.split('/').map(::parseSegment)
            val names = segments.mapNotNull { (it as? Segment.Wild)?.capture }
            require(names.size == names.toSet().size) { "Repeated capture name in \"$text\"" }
            return PathPattern(text, segments)
        }

        private fun parseSegment(s: String): Segment {
            if (s == "*") return Segment.Wild(null, null, "", "")
            val open = s.indexOf('{')
            if (open < 0) {
                require('}' !in s && '*' !in s) { "Bad segment \"$s\"" }
                RelPath.requireSegment(s)
                return Segment.Literal(s)
            }
            val close = s.indexOf('}', open)
            require(close > open) { "Unclosed '{' in \"$s\"" }
            val prefix = s.substring(0, open)
            val suffix = s.substring(close + 1)
            require((prefix + suffix).none { it in "{}*\\\u0000" }) { "Bad segment \"$s\"" }
            val body = s.substring(open + 1, close)
            val name = body.substringBefore(':')
            require(NAME.matches(name)) { "Bad capture name in \"$s\"" }
            val type = if (':' in body) {
                val typeName = body.substringAfter(':')
                requireNotNull(TYPES[typeName]) { "Unknown capture type \"$typeName\" in \"$s\"" }
            } else {
                null
            }
            return Segment.Wild(name, type, prefix, suffix)
        }
    }
}
