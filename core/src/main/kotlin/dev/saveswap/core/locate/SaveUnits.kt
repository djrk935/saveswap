package dev.saveswap.core.locate

import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.catalog.KeyFormat
import dev.saveswap.core.catalog.NameSource
import dev.saveswap.core.catalog.PatternMatch
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.catalog.fill
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.walk
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.parse.GciHeader
import dev.saveswap.core.parse.ParamSfo
import dev.saveswap.core.parse.WiiBanner
import dev.saveswap.core.parse.WiiUMeta
import java.io.IOException

/** The save units found for one emulator. */
data class UnitListing(
    /** The units, in rule order and then in path order. */
    val units: List<SaveUnit>,
    /** For the user: skipped files, folders SaveSwap couldn't read, other profiles' saves, caps hit. */
    val notes: List<String>,
    /** True when a cap cut the list or a folder's size count short. */
    val capped: Boolean,
)

/** Lists an emulator's save units on its data-root [Vfs] (design §5.4, names §5.8). */
object SaveUnits {
    /** The most units listed for one emulator. */
    const val MAX_UNITS = 5_000

    /** The most files and folders counted inside one folder unit for its size and last change. */
    const val MAX_FOLDER_ENTRIES = 10_000

    /** The most bytes read from one name file. */
    const val MAX_NAME_BYTES = 1L shl 20

    /**
     * Every unit of [entry] in [vfs], which is rooted at the emulator's data root ([DataRoots.locate]). Each rule's
     * pattern is searched in turn: FOLDER rules count only folders, FILE and CARD rules only files; a path an earlier
     * rule made a unit is skipped, and so are names starting with [UnitRule.skipPrefix] and matches whose
     * [UnitRule.requires] path is missing. A match whose game key can't be formed (a broken .gci) is skipped with a
     * note. Symlinks are never followed. A name file that is missing, broken or over [MAX_NAME_BYTES] gives no name.
     *
     * Eden family: classic folders that Eden ignores because a newer one exists ([EdenLayout]) are hidden. With
     * [edenProfile] (see [EdenUsers.current]), only that profile's saves and device saves are listed and the others are
     * counted in a note; without it every profile's saves are listed, with a note. Folder names are compared ignoring
     * case [LIKELY: Android's shared storage ignores case].
     *
     * At most [maxUnits] units are listed and [maxFolderEntries] entries counted per folder; hitting either sets
     * [UnitListing.capped] and adds a note. A rule whose search fails is noted and the other rules still run.
     */
    fun list(
        entry: EmulatorEntry,
        vfs: Vfs,
        edenProfile: EdenProfile? = null,
        maxUnits: Int = MAX_UNITS,
        maxFolderEntries: Int = MAX_FOLDER_ENTRIES,
    ): UnitListing {
        require(maxUnits > 0 && maxFolderEntries > 0) { "Caps must be positive" }
        return Lister(entry, vfs, maxFolderEntries).run(edenProfile, maxUnits)
    }
}

private const val MAX_GCI_BYTES = 0x40L + GciHeader.MAX_BLOCKS * 0x2000L

private class Candidate(val rule: UnitRule, val match: PatternMatch, val entry: Entry, val key: String, val gci: GciHeader?)

private class Lister(val emulator: EmulatorEntry, val vfs: Vfs, val maxFolderEntries: Int) {
    val notes = ArrayList<String>()
    var capped = false

    fun run(edenProfile: EdenProfile?, maxUnits: Int): UnitListing {
        val found = ArrayList<Candidate>()
        val taken = HashSet<RelPath>()
        var full = false
        for (rule in emulator.units) {
            val matches = try {
                rule.pathPattern.match(vfs, RelPath.ROOT, maxUnits + 1)
            } catch (e: IOException) {
                notes += "Couldn't search ${rule.pattern}: ${e.message}"
                continue
            }
            if (matches.size > maxUnits) full = true
            for (m in matches.take(maxUnits)) {
                if (m.path in taken) continue
                candidate(rule, m)?.let { found += it; taken += m.path }
            }
        }
        var kept = edenView(found, edenProfile)
        if (kept.size > maxUnits) full = true
        kept = kept.take(maxUnits)
        val units = kept.map(::unit)
        if (full) {
            capped = true
            notes += "Only the first $maxUnits saves are listed: SaveSwap stops looking after that many"
        }
        return UnitListing(units, notes, capped)
    }

    private fun candidate(rule: UnitRule, m: PatternMatch): Candidate? {
        val e = m.entry ?: return null
        if (e.isDirectory != (rule.kind == UnitKind.FOLDER)) return null
        if (rule.skipPrefix?.let { m.path.name.startsWith(it) } == true) return null
        val required = rule.requires?.let { m.fill(it) ?: return null }
        if (required != null && !vfs.isPresent(required)) return null
        val gci = if (rule.key == KeyFormat.GCI_HEADER || rule.name == NameSource.GCI) {
            vfs.readSmall(m.path, MAX_GCI_BYTES)?.let(GciHeader::parse)
        } else {
            null
        }
        val key = rule.gameKey(m) ?: gci?.gameKey
        if (key == null) {
            notes += "Skipped ${m.path}: SaveSwap can't tell which game it belongs to"
            return null
        }
        return Candidate(rule, m, e, key, gci)
    }

    /** What Eden itself shows: no classic folder it ignores, and only [profile]'s and device saves when it is known. */
    private fun edenView(found: List<Candidate>, profile: EdenProfile?): List<Candidate> {
        if (found.none { EdenLayout.kind(it.rule) != null }) return found
        val visible = found.filterNot(::ignoredByEden)
        val profiled = visible.filter { owner(it) != null }
        if (profile == null) {
            if (profiled.isNotEmpty()) notes += "SaveSwap doesn't know which profile is in use, so the saves of every profile are listed"
            return visible
        }
        val others = profiled.filterNot { belongsTo(it, profile) }.toSet()
        if (others.size == 1) notes += "1 save belongs to another Eden profile"
        if (others.size > 1) notes += "${others.size} saves belong to other Eden profiles"
        return visible.filterNot { it in others }
    }

    private fun ignoredByEden(c: Candidate): Boolean {
        if (EdenLayout.kind(c.rule) != EdenLayout.Kind.CLASSIC) return false
        val newer = EdenLayout.newerFolder(c.match.captures["profile"] ?: return false, c.match.captures["key"] ?: return false)
        return newer != null && vfs.isRealFolder(newer)
    }

    /** The profile folder a save belongs to; null for device saves and non-Eden rules. */
    private fun owner(c: Candidate): String? =
        c.match.captures["profile"]?.takeIf { EdenLayout.kind(c.rule) != null && it != EdenLayout.DEVICE_PROFILE }

    private fun belongsTo(c: Candidate, profile: EdenProfile): Boolean {
        val folder = owner(c) ?: return true
        val mine = if (EdenLayout.kind(c.rule) == EdenLayout.Kind.ACCOUNT) profile.accountFolderName else profile.classicFolderName
        return folder.equals(mine, ignoreCase = true)
    }

    private fun unit(c: Candidate): SaveUnit {
        val (size, newest) = totals(c.entry)
        return SaveUnit(
            emulatorId = emulator.id,
            system = c.rule.system ?: emulator.systems.single(),
            kind = c.rule.kind,
            path = c.match.path,
            key = c.key,
            name = name(c),
            sizeBytes = size,
            lastModified = newest,
            converterIds = c.rule.converters,
        )
    }

    private fun name(c: Candidate): String? {
        val raw = when (c.rule.name) {
            NameSource.NONE -> null
            NameSource.TITLEDB -> null // shortcut: no title list ships in v1; add one when the Switch name list exists.
            NameSource.FILENAME -> c.match.path.name.substringBeforeLast('.')
            NameSource.GCI -> c.gci?.comment1
            NameSource.PARAM_SFO, NameSource.META_XML, NameSource.BANNER_BIN -> {
                val bytes = c.rule.nameFile?.let { c.match.fill(it) }?.let { vfs.readSmall(it, SaveUnits.MAX_NAME_BYTES) }
                when {
                    bytes == null -> null
                    c.rule.name == NameSource.PARAM_SFO -> ParamSfo.parse(bytes)?.string("TITLE")
                    c.rule.name == NameSource.META_XML -> WiiUMeta.parse(bytes)?.let { it.longNameEn ?: it.shortNameEn }
                    else -> WiiBanner.title(bytes)
                }
            }
        }
        return raw?.trim()?.ifEmpty { null }
    }

    /** Size and newest change: the file's own, or a folder's totals over at most [maxFolderEntries] entries. */
    private fun totals(e: Entry): Pair<Long, Long> {
        if (!e.isDirectory) return e.size to e.lastModified
        var size = 0L
        var newest = e.lastModified
        var count = 0
        try {
            for (child in vfs.walk(e.path)) {
                if (++count > maxFolderEntries) {
                    capped = true
                    notes += "Stopped counting ${e.path} after $maxFolderEntries files and folders, so its size is too low"
                    break
                }
                if (child.isSymlink) continue
                if (!child.isDirectory) size += child.size
                newest = maxOf(newest, child.lastModified)
            }
        } catch (ex: IOException) {
            notes += "Couldn't read all of ${e.path}: ${ex.message}"
        }
        return size to newest
    }
}
