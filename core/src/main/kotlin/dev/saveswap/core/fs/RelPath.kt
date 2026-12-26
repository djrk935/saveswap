package dev.saveswap.core.fs

/**
 * A path relative to a [Vfs] root, '/'-separated. It can never point outside the root:
 * no leading '/', no empty, "." or ".." segments, no '\' and no NUL. [ROOT] is the root itself.
 */
class RelPath private constructor(val value: String) {
    val isRoot: Boolean get() = value.isEmpty()
    val segments: List<String> get() = if (isRoot) emptyList() else value.split('/')

    /** Last segment; "" for the root. */
    val name: String get() = value.substringAfterLast('/')

    /** The containing folder, or null for the root. */
    val parent: RelPath? get() = if (isRoot) null else RelPath(value.substringBeforeLast('/', ""))

    fun child(name: String): RelPath {
        requireSegment(name)
        return RelPath(if (isRoot) name else "$value/$name")
    }

    fun resolve(other: RelPath): RelPath = when {
        other.isRoot -> this
        isRoot -> other
        else -> RelPath("$value/${other.value}")
    }

    /** True when this is [prefix] itself or somewhere inside it. */
    fun isInside(prefix: RelPath): Boolean =
        prefix.isRoot || value == prefix.value || value.startsWith(prefix.value + "/")

    /** This path relative to [base], which must contain it. */
    fun relativeTo(base: RelPath): RelPath {
        require(isInside(base)) { "$this is not inside $base" }
        return when {
            base.isRoot -> this
            value == base.value -> ROOT
            else -> RelPath(value.substring(base.value.length + 1))
        }
    }

    override fun equals(other: Any?): Boolean = other is RelPath && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    companion object {
        val ROOT = RelPath("")

        /** Parses [raw] strictly. Throws [IllegalArgumentException] for anything that could escape the root. */
        fun of(raw: String): RelPath {
            if (raw.isEmpty()) return ROOT
            raw.split('/').forEach(::requireSegment)
            return RelPath(raw)
        }

        /** Like [of], but returns null instead of throwing. */
        fun parseOrNull(raw: String): RelPath? = try {
            of(raw)
        } catch (e: IllegalArgumentException) {
            null
        }

        fun requireSegment(segment: String) {
            require(
                segment.isNotEmpty() && segment != "." && segment != ".." &&
                    '/' !in segment && '\\' !in segment && '\u0000' !in segment,
            ) { "Unsafe path segment: \"$segment\"" }
        }
    }
}
