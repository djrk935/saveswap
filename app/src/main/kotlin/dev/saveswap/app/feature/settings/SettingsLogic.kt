package dev.saveswap.app.feature.settings

import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.RouteKind

/** A folder or a grant SaveSwap keeps, each removable in Settings. */
sealed interface Kept {
    /** Stable across reloads, for list keys and focus. */
    val id: String

    /** The emulator's name; a grant no installed emulator claims shows its provider instead. */
    val name: String

    /** The emulator's system code, when an installed emulator claims it. */
    val code: String?

    /** A folder picked for an emulator's All files route (Prefs.pickedFolders). */
    data class Folder(val emulatorKey: String, override val name: String, override val code: String, val path: String) : Kept {
        override val id: String get() = "folder:$emulatorKey:$path"
    }

    /** A provider's tree grant SaveSwap holds (ContentResolver.persistedUriPermissions). */
    data class Grant(
        val uri: String,
        val authority: String,
        val read: Boolean,
        val write: Boolean,
        override val name: String,
        override val code: String?,
    ) : Kept {
        override val id: String get() = "grant:$uri"
    }
}

/** A persisted tree grant as Android reports it. */
data class HeldGrant(val uri: String, val authority: String, val read: Boolean, val write: Boolean)

/** The picked folders of [installed] emulators and every grant in [grants], named by the emulator they belong to, by name. */
internal fun keptRows(installed: List<InstalledEmulator>, picked: (String) -> List<String>, grants: List<HeldGrant>): List<Kept> {
    val folders = installed.flatMap { emu ->
        picked(emu.key).map { Kept.Folder(emu.key, emu.entry.displayName, Format.code(emu.entry.systems), it) }
    }
    val owners = installed.flatMap { emu ->
        emu.entry.routes.filter { it.kind == RouteKind.PROVIDER }.mapNotNull { it.authority }.map { it to emu }
    }.toMap()
    val held = grants.map { g ->
        val emu = owners[g.authority]
        Kept.Grant(g.uri, g.authority, g.read, g.write, emu?.entry?.displayName ?: g.authority, emu?.let { Format.code(it.entry.systems) })
    }
    return (folders + held).sortedBy { it.name.lowercase() }
}

/** The question before removing [kept]: a title and what removing it does and doesn't do. */
internal fun removeText(kept: Kept): Pair<String, String> = when (kept) {
    is Kept.Folder -> "Remove ${kept.name}'s folder?" to
        "SaveSwap stops reading ${kept.path} for ${kept.name}. Nothing in the folder changes, and you can pick it again on Emulators."
    is Kept.Grant -> if (kept.code == null) {
        "Remove this grant?" to "SaveSwap gives up its access to ${kept.authority}. Nothing there changes."
    } else {
        "Remove ${kept.name}'s grant?" to
            "SaveSwap gives up its access to ${kept.name}'s files. Nothing in them changes. To allow it again, choose ${kept.name} on Emulators."
    }
}

/** The licences of what SaveSwap bundles, read from assets/licenses. */
enum class Licence(val title: String, val what: String, val licence: String, val asset: String) {
    ARCHIVO("Archivo", "Font", "SIL Open Font License 1.1", "licenses/archivo-OFL.txt"),
    SYMBOLS("Material Symbols", "Icons", "Apache License 2.0", "licenses/material-symbols-LICENSE.txt"),
}

/** One paragraph of a licence; [heading] marks its short all-caps section titles. */
data class LicencePart(val text: String, val heading: Boolean)

private val SPACES = Regex("\\s+")

/**
 * A licence as paragraphs for a narrow proportional column: hard-wrapped lines joined, ruler lines dropped, and a
 * short all-caps line that opens a paragraph ("PREAMBLE") kept as a heading.
 */
internal fun licenceParts(text: String): List<LicencePart> {
    val parts = ArrayList<LicencePart>()
    val lines = ArrayList<String>()
    fun flush() {
        if (lines.isNotEmpty()) parts += LicencePart(lines.joinToString(" ").replace(SPACES, " "), heading = false)
        lines.clear()
    }
    for (raw in text.lines()) {
        val line = raw.trim()
        when {
            line.isEmpty() || line.all { it == '-' || it == '=' } -> flush()
            lines.isEmpty() && line.length <= 40 && line.any(Char::isLetter) && line.none(Char::isLowerCase) ->
                parts += LicencePart(line, heading = true)
            else -> lines += line
        }
    }
    flush()
    return parts
}
