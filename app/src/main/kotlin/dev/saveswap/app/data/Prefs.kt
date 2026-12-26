package dev.saveswap.app.data

import android.content.Context
import androidx.core.content.edit

/** Small settings kept in the app's private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("saveswap", Context.MODE_PRIVATE)

    /**
     * Design rule 8 says a route that hasn't passed the on-device check (§8) is read-only. This switch is the
     * owner's way to run that check: it allows writes through unverified routes, every write still backed up first.
     */
    var allowUnverifiedWrites: Boolean
        get() = sp.getBoolean(KEY_UNVERIFIED, false)
        set(value) = sp.edit { putBoolean(KEY_UNVERIFIED, value) }

    /** Absolute folders the user picked for an emulator ([InstalledEmulator.key]), each used as a data root. */
    fun pickedFolders(emulatorKey: String): List<String> = sp.getStringSet("folders:$emulatorKey", null).orEmpty().sorted()

    fun addPickedFolder(emulatorKey: String, path: String) =
        sp.edit { putStringSet("folders:$emulatorKey", pickedFolders(emulatorKey).toSet() + path) }

    fun removePickedFolder(emulatorKey: String, path: String) =
        sp.edit { putStringSet("folders:$emulatorKey", pickedFolders(emulatorKey).toSet() - path) }

    /**
     * Saves found the last time an emulator's list was read ([InstalledEmulator.key]). Home shows this instead of
     * listing through a provider, which would start the emulator's own process (design §5.3).
     */
    fun saveCount(emulatorKey: String): Int? = sp.getInt("count:$emulatorKey", -1).takeIf { it >= 0 }

    fun setSaveCount(emulatorKey: String, count: Int) = sp.edit { putInt("count:$emulatorKey", count) }

    /** The user's name for a game or bottle, keyed by whatever identifies it (design §5.8: "any game: a nickname"). */
    fun nickname(id: String): String? = sp.getString("nick:$id", null)

    fun setNickname(id: String, name: String?) {
        sp.edit { if (name.isNullOrBlank()) remove("nick:$id") else putString("nick:$id", name.trim()) }
    }

    /** The history id of a change cut short that the user hasn't dismissed yet: Home keeps naming it after a restart. */
    var cutShortUnseen: String?
        get() = sp.getString(KEY_CUT_SHORT, null)
        set(value) = sp.edit { if (value == null) remove(KEY_CUT_SHORT) else putString(KEY_CUT_SHORT, value) }

    private companion object {
        const val KEY_UNVERIFIED = "allow_unverified_writes"
        const val KEY_CUT_SHORT = "cut_short_unseen"
    }
}
