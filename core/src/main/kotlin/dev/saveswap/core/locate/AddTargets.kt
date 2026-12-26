package dev.saveswap.core.locate

import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.catalog.KeyFormat
import dev.saveswap.core.catalog.PatternMatch
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.catalog.fill
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import java.io.IOException

/** Where a new save goes when the Thor has no save for the game yet (design §5.4). */
object AddTargets {
    /** The "profile" choice for an Eden device save: the classic layout keeps those under profile 0. */
    const val EDEN_DEVICE_PROFILE: String = EdenLayout.DEVICE_PROFILE

    /**
     * The unit, not there yet, for a new save of [gameKey] under [rule] of [entry], on [vfs] rooted at the emulator's
     * data root. [gameKey] fills the `key` capture the way [UnitRule.gameKey] reads it back (minus
     * [UnitRule.keyPrefix]); for a FILE_NAME rule it is the whole file name, for a GCI_HEADER rule the game code and
     * maker code. Hex title folders get each emulator's own case [VERIFIED in source: Azahar save folders "{:08x}",
     * extdata "{:08X}", Cemu "%08x", Dolphin Wii "{:08x}", Eden "{:016X}"].
     *
     * [choices] fill the other captures: "profile" (Eden: a profile's classic folder name, upper-cased here, or
     * [EDEN_DEVICE_PROFILE] for a device save [LIKELY: most games use account saves, design §5.4]), "region" and "file" (Dolphin GCI: see [DolphinGci]), "card" (a PS2 folder card), "core" (a
     * RetroArch core folder; with no core folder use the "{key}.srm" rule) and "user" (a PS3 user folder).
     *
     * Throws [ConvertException], with a message for the user, for Eden's account and device rules (new Switch saves
     * go in the classic layout), a capture that is missing or doesn't fit, a name the rule skips, a missing
     * [UnitRule.requires] path, a save already at the path (that is a replace), a path that can't be checked, and an
     * Eden classic folder Eden would ignore because a newer one exists. Throws [IllegalArgumentException] when [rule]
     * isn't one of [entry]'s.
     */
    fun target(entry: EmulatorEntry, vfs: Vfs, rule: UnitRule, gameKey: String, choices: Map<String, String> = emptyMap()): Target {
        require(rule in entry.units) { "That rule isn't one of ${entry.id}'s" }
        val layout = EdenLayout.kind(rule)
        if (layout == EdenLayout.Kind.ACCOUNT || layout == EdenLayout.Kind.DEVICE) {
            refuse("New Switch saves go in the classic folder layout (user/save/0000000000000000/...), not ${rule.pattern}")
        }
        // Eden writes classic profile folders "{:016X}{:016X}"; a lower-case name could become a second folder through a provider.
        val chosen = choices.mapValues { (k, v) -> if (k == "profile" && layout == EdenLayout.Kind.CLASSIC) v.uppercase() else v }
        val captures = chosen + keyCaptures(rule, gameKey)
        val path = fill(rule, captures)
        rule.skipPrefix?.let {
            if (path.name.startsWith(it)) refuse("${entry.displayName} skips names starting with \"$it\", so it would never see ${path.name}")
        }
        rule.requires?.let { template ->
            val required = PatternMatch(path, captures).fill(template) ?: refuse("SaveSwap can't tell where ${rule.pattern} needs $template")
            if (!vfs.isPresent(required)) refuse("$required is missing, so ${entry.displayName} wouldn't see a save at $path")
        }
        if (statOrRefuse(vfs, path) != null) refuse("There's already a save at $path; use Replace instead")
        if (layout == EdenLayout.Kind.CLASSIC) {
            val profile = captures.getValue("profile")
            val newer = EdenLayout.newerFolder(profile, captures.getValue("key")) ?: refuse("\"$profile\" isn't an Eden profile folder")
            if (statOrRefuse(vfs, newer) != null) {
                refuse("Eden reads this game's save from its newer folder $newer, so a save added at $path would be ignored; replace that save instead")
            }
        }
        val key = rule.gameKey(PatternMatch(path, captures)) ?: gameKey.uppercase()
        return Target(vfs, entry.id, rule.kind, path, exists = false, gameKey = key)
    }

    private fun keyCaptures(rule: UnitRule, gameKey: String): Map<String, String> = when (rule.key) {
        KeyFormat.UPPER, KeyFormat.AS_IS -> {
            if (!gameKey.startsWith(rule.keyPrefix, ignoreCase = true)) {
                refuse("A game key for ${rule.pattern} starts with \"${rule.keyPrefix}\"; \"$gameKey\" doesn't")
            }
            val rest = gameKey.substring(rule.keyPrefix.length)
            val key = when {
                rule.key == KeyFormat.AS_IS -> rest
                rule.converters.any { it in LOWER_CASE_HEX } -> rest.lowercase()
                else -> rest.uppercase()
            }
            mapOf("key" to key)
        }
        KeyFormat.FILE_NAME -> {
            val last = rule.pattern.substringAfterLast('/')
            val seg = Seg.of(last)
            val fits = gameKey.length > seg.prefix.length + seg.suffix.length &&
                gameKey.startsWith(seg.prefix, ignoreCase = true) && gameKey.endsWith(seg.suffix, ignoreCase = true)
            when {
                seg.name == null && gameKey.equals(last, ignoreCase = true) -> emptyMap()
                seg.name != null && fits -> mapOf(seg.name to gameKey.substring(seg.prefix.length, gameKey.length - seg.suffix.length))
                else -> refuse("\"$gameKey\" isn't a file name that fits ${rule.pattern}")
            }
        }
        KeyFormat.GCI_HEADER -> {
            if (!GCI_KEY.matches(gameKey)) refuse("\"$gameKey\" isn't a GameCube game code and maker code, like GALE01")
            emptyMap()
        }
    }

    /** [rule]'s pattern with every capture filled from [captures]; each filled segment must fit its type and stay one name. */
    private fun fill(rule: UnitRule, captures: Map<String, String>): RelPath {
        rule.pathPattern // throws IllegalArgumentException for a pattern the catalog check would reject
        var path = RelPath.ROOT
        for (text in rule.pattern.split('/')) {
            if (text == "*") refuse("SaveSwap can't fill the \"*\" in ${rule.pattern}")
            val seg = Seg.of(text)
            if (seg.name == null) {
                path = path.child(text)
                continue
            }
            val value = captures[seg.name] ?: refuse("Choose the ${seg.name} first")
            val type = seg.type?.let { requireNotNull(TYPES[it]) { "Unknown capture type \"$it\" in ${rule.pattern}" } }
            val filled = seg.prefix + value + seg.suffix
            if (value.isEmpty() || type?.matches(value) == false || RelPath.parseOrNull(filled)?.segments?.size != 1) {
                refuse("\"$value\" isn't a valid ${seg.name} for ${rule.pattern}")
            }
            path = path.child(filled)
        }
        return path
    }

    private fun statOrRefuse(vfs: Vfs, path: RelPath): Entry? = try {
        vfs.stat(path)
    } catch (e: IOException) {
        refuse("Can't check $path: ${e.message}")
    }

    private fun refuse(message: String): Nothing = throw ConvertException(message)

    /** One pattern segment: a literal [prefix] when [name] is null, else [prefix] + capture [name] of [type] + [suffix]. */
    private class Seg(val prefix: String, val name: String?, val type: String?, val suffix: String) {
        companion object {
            private val CAPTURE = Regex("""(.*?)\{([A-Za-z][A-Za-z0-9_]*)(?::([A-Za-z0-9]+))?}(.*)""")

            fun of(text: String): Seg =
                CAPTURE.matchEntire(text)?.destructured?.let { (p, n, t, s) -> Seg(p, n, t.ifEmpty { null }, s) } ?: Seg(text, null, null, "")
        }
    }

    // PathPattern's capture types; its table is private, and a type missing here fails loudly in fill.
    private val TYPES = mapOf(
        "hex16" to Regex("[0-9A-Fa-f]{16}"),
        "hex8" to Regex("[0-9A-Fa-f]{8}"),
        "hex" to Regex("[0-9A-Fa-f]+"),
        "digits" to Regex("[0-9]+"),
        "serial" to Regex("[A-Za-z]{4}-[0-9]{5}"),
    )

    private val GCI_KEY = Regex("[0-9A-Za-z]{6}")

    // Units whose hex title folders the emulator writes in lower case; every other UPPER key is written upper-cased.
    private val LOWER_CASE_HEX = setOf(ConverterIds.N3DS_SAVE, ConverterIds.WIIU_CEMU, ConverterIds.WII_DATA)
}
