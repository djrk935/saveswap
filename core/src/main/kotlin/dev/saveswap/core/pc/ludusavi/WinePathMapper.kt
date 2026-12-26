package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pc.Bottle

/** Where one backed-up Windows file goes in a bottle. */
sealed interface WineMapping {
    /** Write to [path] (in the bottle's Vfs) after creating [newFolders], the missing folders on the way, parents first. */
    data class Mapped(val path: RelPath, val newFolders: List<RelPath>) : WineMapping

    /** Not restored; [reason] is shown in the preview. */
    data class Skipped(val reason: String) : WineMapping
}

/**
 * Maps Ludusavi's rendered Windows paths ("C:/Users/...") into [bottle] by Ludusavi's own Wine rule, v0.32.0
 * (src/scan/semantic/convert.rs) [VERIFIED], with design §5.6 step 5 on top:
 * - `C:/Users/Public/<rest>` goes to `drive_c/users/Public/<rest>`.
 * - `C:/Users/<anyone>/<rest>` goes to `drive_c/users/<bottle user>/<rest>`, [Bottle.user] being the bottle user
 *   ("steamuser" on GameHub Lite [LIKELY], "xuser" on Winlator). Ludusavi's old profile names are folded the way it
 *   does ("My Documents" to Documents, "Application Data" to AppData/Roaming, "Local Settings/Application Data" to
 *   AppData/Local, ".../Low" to AppData/LocalLow). The system profiles Default, Default User and All Users fall to the
 *   generic rule, as in Ludusavi. When the bottle has no such user folder (no single user and none is steamuser),
 *   these files are skipped: Ludusavi refuses such a prefix too.
 * - `C:/ProgramData/<rest>` goes to `drive_c/ProgramData/<rest>`.
 * - `C:/Program Files (x86)/Steam/userdata/<id>/<appid>/remote/<rest>` goes to `<appid folder>/remote/<rest>`, where
 *   [steamEmuFolderFor] gives the bottle's existing `<appid>` folder of a Steam emulator (route B's unit, a path in the
 *   bottle's Vfs inside drive_c). Only when [allowSteamUserdata] is set: that the emulator keeps the same files under
 *   `<appid>/remote/` is a [GUESS] (design §5.6 step 5, §8; Goldberg/GSE does [VERIFIED, gbe_fork local_storage]), so
 *   it stays off until checked on the device. Steam screenshots (app 760) are never restored.
 * - Any other `C:/<rest>` goes to `drive_c/<rest>` only when the top folder of `<rest>` exists in the bottle.
 * - Other drives, network paths, non-Windows paths and unsafe paths are skipped.
 *
 * Windows names match ignoring case, like Wine: an existing folder or file is reused under its own name, and a name
 * that matches several entries ignoring case is skipped. Every existing folder on the way must be a real folder: Wine
 * can turn profile folders (Documents and others) into links to Android folders, so a link is skipped, never followed.
 * Create one mapper per restore plan: it caches folder listings.
 */
class WinePathMapper(
    private val bottle: Bottle,
    private val steamEmuFolderFor: (appId: String) -> RelPath?,
    private val allowSteamUserdata: Boolean,
) {
    private val driveC = bottle.driveC
    private val user by lazy { bottle.user() }
    private val listings = HashMap<RelPath, List<Entry>>()

    /** Where [windowsPath], a key of mapping.yaml's `files`, goes in the bottle, or why it is skipped. */
    fun map(windowsPath: String): WineMapping {
        val drive = DRIVE.find(windowsPath) ?: return WineMapping.Skipped(
            when {
                windowsPath.startsWith("\\\\") || windowsPath.startsWith("//") -> "Network path: not restored"
                else -> "Not a Windows path: not restored"
            },
        )
        val letter = drive.groupValues[1].uppercase()
        if (letter != "C") return WineMapping.Skipped("Drive $letter: is not restored (only C: is)")
        val p = RelPath.parseOrNull(windowsPath.substring(3))?.takeUnless { it.isRoot }?.segments
            ?: return WineMapping.Skipped("Unsafe path: not restored")
        return when {
            p.size >= 3 && p[0].eq("Users") && p[1].eq("Public") -> place(0, listOf("users", "Public") + p.drop(2))
            p.size >= 3 && p[0].eq("Users") && p[1].lowercase() !in Bottle.SYSTEM_USERS ->
                place(2, listOf("users", user) + withoutOldProfileNames(p.drop(2)))
            p.size >= 2 && p[0].eq("ProgramData") -> place(0, p)
            p.size >= 7 && STEAM_REMOTE.zip(p).all { (pattern, s) -> pattern?.eq(s) ?: s.all { it in '0'..'9' } } -> steam(p[4], p.drop(6))
            p.size >= 2 -> place(1, p)
            else -> WineMapping.Skipped("A file directly in C:\\ is not restored")
        }
    }

    private fun steam(appId: String, rest: List<String>): WineMapping {
        if (appId == "760") return WineMapping.Skipped("Steam screenshots, not a save")
        if (!allowSteamUserdata) {
            return WineMapping.Skipped("Steam cloud save: not restored until the Steam-emulator folders are checked on this device")
        }
        val folder = steamEmuFolderFor(appId) ?: return WineMapping.Skipped("No Steam-emulator folder for app $appId in this bottle")
        if (folder == driveC || !folder.isInside(driveC)) return WineMapping.Skipped("The Steam-emulator folder for app $appId is outside drive_c")
        val inside = folder.relativeTo(driveC).segments
        return place(inside.size, inside + "remote" + rest)
    }

    /**
     * Resolves [segments] (folders, then the file) under drive_c. The first [mustExist] folders must already exist;
     * later missing folders are listed to create.
     */
    private fun place(mustExist: Int, segments: List<String>): WineMapping {
        var dir = driveC
        val newFolders = ArrayList<RelPath>()
        for ((i, name) in segments.withIndex()) {
            val last = i == segments.lastIndex
            if (newFolders.isNotEmpty()) {
                dir = dir.child(name)
                if (!last) newFolders += dir
                continue
            }
            val matches = entries(dir).filter { it.name.eq(name) }
            val entry = matches.firstOrNull { it.name == name } ?: matches.singleOrNull()
            when {
                entry == null && matches.isNotEmpty() -> return WineMapping.Skipped("More than one entry matches ${show(dir.child(name))} when case is ignored")
                entry == null && i < mustExist -> return WineMapping.Skipped("${show(dir.child(name))} does not exist in this bottle")
                entry == null -> {
                    dir = dir.child(name)
                    if (!last) newFolders += dir
                }
                entry.isSymlink -> return WineMapping.Skipped("${show(entry.path)} is a link: not followed")
                entry.isDirectory == last -> return WineMapping.Skipped("A ${if (last) "folder" else "file"} is in the way: ${show(entry.path)}")
                else -> dir = entry.path
            }
        }
        return WineMapping.Mapped(dir, newFolders)
    }

    private fun entries(dir: RelPath): List<Entry> = listings.getOrPut(dir) { bottle.vfs.list(dir) }

    private fun show(path: RelPath): String = if (path == driveC) "drive_c" else "drive_c/${path.relativeTo(driveC)}"

    private companion object {
        val DRIVE = Regex("^([A-Za-z]):/")

        /** `Program Files (x86)/Steam/userdata/<digits>/<digits>/remote`; null stands for digits. */
        val STEAM_REMOTE = listOf("Program Files (x86)", "Steam", "userdata", null, null, "remote")

        /** Ludusavi's old profile names and what it folds them into, longest first where they overlap. */
        val OLD_PROFILE_NAMES = listOf(
            listOf("my documents") to listOf("Documents"),
            listOf("appdata", "local", "low") to listOf("AppData", "LocalLow"),
            listOf("local settings", "application data", "low") to listOf("AppData", "LocalLow"),
            listOf("local settings", "application data") to listOf("AppData", "Local"),
            listOf("application data") to listOf("AppData", "Roaming"),
        )

        fun String.eq(other: String) = equals(other, ignoreCase = true)

        fun withoutOldProfileNames(rest: List<String>): List<String> {
            for ((old, new) in OLD_PROFILE_NAMES) {
                if (rest.size > old.size && old.indices.all { rest[it].eq(old[it]) }) return new + rest.drop(old.size)
            }
            return rest
        }
    }
}
