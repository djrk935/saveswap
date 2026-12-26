package dev.saveswap.app.ui

import androidx.annotation.DrawableRes
import dev.saveswap.R
import dev.saveswap.app.access.Status
import dev.saveswap.core.model.GameSystem
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Material Symbols (outlined, Apache 2.0, assets/licenses), one consistent stroke. */
object Ic {
    @DrawableRes val back = R.drawable.ic_arrow_back
    @DrawableRes val emulators = R.drawable.ic_sports_esports
    @DrawableRes val backups = R.drawable.ic_confirmation_number
    @DrawableRes val settings = R.drawable.ic_settings
    @DrawableRes val ready = R.drawable.ic_check_circle
    @DrawableRes val lock = R.drawable.ic_lock
    @DrawableRes val warning = R.drawable.ic_warning
    @DrawableRes val error = R.drawable.ic_error
    @DrawableRes val info = R.drawable.ic_info
    @DrawableRes val folder = R.drawable.ic_folder_open
    @DrawableRes val file = R.drawable.ic_upload_file
    @DrawableRes val undo = R.drawable.ic_undo
    @DrawableRes val export = R.drawable.ic_file_export
    @DrawableRes val delete = R.drawable.ic_delete
    @DrawableRes val restore = R.drawable.ic_restore
    @DrawableRes val chevron = R.drawable.ic_chevron_right
    @DrawableRes val add = R.drawable.ic_add
    @DrawableRes val edit = R.drawable.ic_edit
    @DrawableRes val pc = R.drawable.ic_desktop_windows
    @DrawableRes val refresh = R.drawable.ic_refresh
    @DrawableRes val stop = R.drawable.ic_stop_circle
    @DrawableRes val key = R.drawable.ic_key
    @DrawableRes val open = R.drawable.ic_open_in_new
}

/** How numbers, dates, systems and statuses read everywhere in the app. */
object Format {
    // Built per use, so a locale change while the app runs takes effect.
    private val day get() = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
    private val dayYear get() = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
    private val time get() = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)

    /** "12.4 MB", "48 KB", "512 B". */
    fun size(bytes: Long): String = when {
        bytes < 0 -> "?"
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> "${(bytes + 512) / 1024} KB"
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    /** "Dec 20" this year, "Dec 20, 2025" before; "?" for an unknown time. */
    fun date(millis: Long): String {
        if (millis <= 0) return "?"
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())
        return if (at.year == LocalDateTime.now().year) day.format(at) else dayYear.format(at)
    }

    /** "Dec 20, 21:14". */
    fun dateTime(millis: Long): String {
        if (millis <= 0) return "?"
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())
        return "${date(millis)}, ${time.format(at)}"
    }

    /**
     * A backup's serial as its stub prints it: the time ("21:14") and the day ("Dec 25, 2026"), read from the zip's
     * name (yyyy-MM-dd_HH-mm-ss, maybe with "-2"). Null for a name in another form.
     */
    fun serial(backup: File): Pair<String, String>? {
        val name = backup.name.removeSuffix(".zip").take(19)
        val at = try {
            LocalDateTime.parse(name, stamp)
        } catch (e: Exception) {
            return null
        }
        return time.format(at) to dayYear.format(at)
    }

    /**
     * A path as the ticket prints it: each 32-digit hex folder (a Switch profile, a 3DS console ID) shortened to its
     * ends, "7B1A…E8F9", so the folders after it, which name the save, fit. The end of a path is never cut.
     */
    fun displayPath(path: String): String = LONG_HEX.replace(path, "$1…$2")

    private val LONG_HEX = Regex("(?<=^|/)([0-9A-Fa-f]{4})[0-9A-Fa-f]{24}([0-9A-Fa-f]{4})(?=/|$)")

    /**
     * [path] free to break after each "/" (a zero-width space: Android won't break between "/" and a digit, so it cut
     * folder names in two), with the "…" of a shortened id ([displayPath]) joined to its end.
     */
    fun breakable(path: String): String = path.replace("/", "/\u200B").replace("…", "…\u2060")

    /** The boxed code a row leads with. */
    fun code(system: GameSystem): String = when (system) {
        GameSystem.SWITCH -> "NSW"
        GameSystem.N3DS -> "3DS"
        GameSystem.NDS -> "DS"
        GameSystem.WIIU -> "WII U"
        GameSystem.GAMECUBE -> "GC"
        GameSystem.WII -> "WII"
        GameSystem.PS1 -> "PS1"
        GameSystem.PS2 -> "PS2"
        GameSystem.PS3 -> "PS3"
        GameSystem.PSP -> "PSP"
        GameSystem.VITA -> "VITA"
        GameSystem.MULTI -> "MULTI"
        GameSystem.PC -> "PC"
    }

    /** The code for an emulator that runs several systems ("GC·WII"). */
    fun code(systems: List<GameSystem>): String = systems.joinToString("·") { code(it) }

    fun status(status: Status): String = when (status) {
        Status.READY -> "Ready"
        Status.TAP_TO_ALLOW -> "Tap to allow"
        Status.NEEDS_SHIZUKU -> "Needs Shizuku"
        Status.LOCKED -> "Locked"
        Status.NOT_SUPPORTED -> "Not supported"
    }

    /** A count with its noun: "1 save", "14 saves". */
    fun count(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"

    /** What went wrong, for the user: the exception's own message when it has one. */
    fun problem(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: "Something went wrong (${e::class.java.simpleName})"
}
