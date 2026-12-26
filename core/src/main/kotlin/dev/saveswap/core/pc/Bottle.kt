package dev.saveswap.core.pc

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.isDirectory

/**
 * One Wine bottle (a GameHub Lite / BannerHub container or a Winlator container).
 * [driveC] is its drive_c folder inside [vfs]; [label] is what the UI shows.
 */
class Bottle(val vfs: Vfs, val driveC: RelPath, val label: String) {

    /**
     * The Wine user folder name, by Ludusavi's Wine rule (v0.32.0): the one non-system folder in
     * drive_c/users, or "steamuser" when there isn't exactly one.
     */
    fun user(): String {
        val users = driveC.child("users")
        if (!vfs.isDirectory(users)) return DEFAULT_USER
        return vfs.list(users)
            .filter { it.isDirectory && !it.isSymlink && it.name.lowercase() !in SYSTEM_USERS }
            .map { it.name }
            .singleOrNull() ?: DEFAULT_USER
    }

    fun userHome(): RelPath = driveC.child("users").child(user())

    companion object {
        const val DEFAULT_USER = "steamuser"
        val SYSTEM_USERS = setOf("public", "default", "all users", "default user")
    }
}
