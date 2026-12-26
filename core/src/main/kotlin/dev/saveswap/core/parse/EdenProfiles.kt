package dev.saveswap.core.parse

import dev.saveswap.core.model.GameKeys

/**
 * One user from Eden's profiles.dat, at <NAND dir>/system/save/8000000000000010/su/avators/profiles.dat (yuzu,
 * Citron, Sudachi and Lemon use the same file). [index] counts only filled slots, which is what config.ini
 * current_user indexes [VERIFIED: ProfileManager]. [uuid] is the 16 UUID bytes as stored; [name] the user name.
 */
class EdenProfile(val index: Int, val uuid: ByteArray, val name: String) {
    /**
     * The profile folder of the classic layout, user/save/0000000000000000/<this>/<TITLEID>/: the UUID's 16 bytes
     * reversed, as upper-case hex [VERIFIED: savedata_factory "{:016X}{:016X}" of user_id[1], user_id[0]].
     */
    val classicFolderName: String get() = uuid.reversedArray().hex(upperCase = true)

    /**
     * The folder of Eden's newer layout, user/save/account/<this>/<[switchAccountTitleFolder]>/0/: the UUID bytes in
     * stored order, as lower-case hex [VERIFIED in source: UUID::RawString; which Eden builds create it is open].
     */
    val accountFolderName: String get() = uuid.hex(upperCase = false)
}

/**
 * Reader for profiles.dat: exactly 0x650 bytes, a 0x10-byte header, then 8 slots of 0xC8 bytes, each holding
 * uuid[16], uuid2[16], a u64 timestamp, a UTF-8 NUL-padded user name[0x20] at +0x28, and 0x80 bytes of extra data
 * [VERIFIED: profile_manager.cpp UserRaw / ProfileDataRaw].
 */
object EdenProfiles {
    /** The exact size of profiles.dat. */
    const val SIZE = 0x650

    /** The filled slots in file order, all-zero UUIDs skipped; null unless [bytes] is exactly [SIZE] long. */
    fun parse(bytes: ByteArray): List<EdenProfile>? {
        if (bytes.size != SIZE) return null
        val profiles = ArrayList<EdenProfile>()
        for (slot in 0 until 8) {
            val at = 0x10 + slot * 0xC8
            val uuid = bytes.copyOfRange(at, at + 16)
            if (uuid.any { it != 0.toByte() }) profiles += EdenProfile(profiles.size, uuid, bytes.cString(at + 0x28, 0x20))
        }
        return profiles
    }

    /**
     * The profile Eden runs as: [currentUser] clamped to 0..7, or the first profile when that slot is empty
     * [VERIFIED: ProfileManager constructor]. Null only when [profiles] is empty.
     */
    fun current(profiles: List<EdenProfile>, currentUser: Int): EdenProfile? =
        profiles.getOrNull(currentUser.coerceIn(0, 7)) ?: profiles.firstOrNull()
}

/**
 * Eden's settings that decide where saves live, from <data root>/config/config.ini.
 * [currentUser] indexes [EdenProfiles.parse]'s list (pick with [EdenProfiles.current]). [nandDirectory] is the
 * NAND folder as an absolute path, null when unset. Saves live under <[saveDirectory], else the NAND folder>/user/save.
 *
 * On Android, Eden writes the paths twice: in section `Data%20Storage` as `nand_directory` / `save_directory`, and
 * in section `UI` as `Paths\nand_directory` / `Paths\save_directory`, which it reads last. A non-empty
 * `Paths\nand_directory` wins over the Data Storage one; an empty or missing `Paths\save_directory` resets the save
 * folder to the NAND folder, so the Data Storage `save_directory` never takes effect on Android. The design's
 * "`[Paths]` save_directory" names the group, not the section [VERIFIED: AndroidConfig::ReadPathValues in an Eden
 * mirror of git.eden-emu.dev (sniperking1234/eden, 2026-12-23), Eden Duo and Lemon; in two Citron mirrors the config
 * has no save_directory and reads `Data%20Storage` nand_directory only]. Paths ignore their `\default` companion
 * keys, as Eden's reader does; double quotes are removed. Eden skips a configured folder that does not exist, so the
 * caller checks that it does. [currentUser] is `[System] current_user`, read only when `current_user\default` is
 * false (missing means true).
 */
data class EdenConfig(val currentUser: Int, val nandDirectory: String?, val saveDirectory: String?) {
    companion object {
        /** Reads [ini]; missing or unreadable values give the defaults (user 0, null paths). */
        fun from(ini: IniFile): EdenConfig {
            // Setting::LoadString: [System] current_user counts only when current_user\default reads false.
            val currentUser = if (isFalse(ini.get("System", "current_user\\default"))) {
                ini.get("System", "current_user")?.replace("\"", "")?.toIntOrNull() ?: 0
            } else {
                0
            }
            return EdenConfig(
                currentUser,
                path(ini.get("UI", "Paths\\nand_directory"), ini.get("Data%20Storage", "nand_directory")),
                path(ini.get("UI", "Paths\\save_directory")),
            )
        }

        private fun path(vararg values: String?): String? =
            values.map { it?.replace("\"", "")?.trim() }.firstOrNull { !it.isNullOrEmpty() }

        // SimpleIni's GetBoolValue: the first character decides ("of" for "off"); a missing key reads true.
        private fun isFalse(value: String?): Boolean = value != null &&
            (value.startsWith("f", true) || value.startsWith("n", true) || value.startsWith("0") || value.startsWith("of", true))
    }
}

/**
 * The title folder of Eden's newer account layout: the title ID with its low byte cleared, 16 upper-case hex digits
 * ("{:016X}" of title_id & ~0xFF) [VERIFIED in source: savedata_factory GetFutureSaveDataPath].
 * Throws [IllegalArgumentException] unless [titleId16] is 16 hex digits.
 */
fun switchAccountTitleFolder(titleId16: String): String {
    val titleId = requireNotNull(GameKeys.titleId16(titleId16)) { "Not a 16-hex-digit title ID: \"$titleId16\"" }
    return titleId.substring(0, 14) + "00"
}
