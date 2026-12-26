package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.profilesDat
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class EdenProfilesTest {
    private val uuidA = hex("a1b2c3d4e5f60718293a4b5c6d7e8f90")
    private val uuidB = hex("00000000000000000000000000000001")

    @Test
    fun foldersForAKnownUuid() {
        val profiles = assertNotNull(EdenProfiles.parse(profilesDat(mapOf(0 to (uuidA to "Eden")))))
        val p = profiles.single()
        assertEquals(0, p.index)
        assertEquals("Eden", p.name)
        assertContentEquals(uuidA, p.uuid)
        // savedata_factory: "{:016X}{:016X}" of user_id[1], user_id[0] = the bytes reversed, upper case.
        assertEquals("908F7E6D5C4B3A291807F6E5D4C3B2A1", p.classicFolderName)
        // uuid.RawString(): the bytes in stored order, lower case.
        assertEquals("a1b2c3d4e5f60718293a4b5c6d7e8f90", p.accountFolderName)
        assertEquals("01000000000000000000000000000000", EdenProfile(1, uuidB, "x").classicFolderName)
        assertEquals("00000000000000000000000000000001", EdenProfile(1, uuidB, "x").accountFolderName)
        // The worked example in the research (pc-side-facts: how the profile UUID folder name is formed).
        val research = EdenProfile(0, hex("0123456789abcdef1032547698badcfe"), "x")
        assertEquals("FEDCBA9876543210EFCDAB8967452301", research.classicFolderName)
        assertEquals("0123456789abcdef1032547698badcfe", research.accountFolderName)
    }

    @Test
    fun skipsEmptySlotsAndIndexesTheRest() {
        val nameOf32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ012345"
        val profiles = assertNotNull(
            EdenProfiles.parse(profilesDat(mapOf(2 to (uuidA to "Zoë"), 5 to (uuidB to nameOf32)))),
        )
        assertEquals(listOf(0, 1), profiles.map { it.index })
        assertEquals(listOf("Zoë", nameOf32), profiles.map { it.name })
        assertEquals(emptyList(), EdenProfiles.parse(ByteArray(0x650)))
    }

    @Test
    fun needsExactly0x650Bytes() {
        val good = profilesDat(mapOf(0 to (uuidA to "Eden")))
        assertNull(EdenProfiles.parse(good.copyOf(0x64F)))
        assertNull(EdenProfiles.parse(good.copyOf(0x651)))
        assertNull(EdenProfiles.parse(ByteArray(0)))
    }

    @Test
    fun currentFollowsProfileManagerClampAndFallback() {
        val profiles = assertNotNull(EdenProfiles.parse(profilesDat(mapOf(0 to (uuidA to "A"), 3 to (uuidB to "B")))))
        assertSame(profiles[1], EdenProfiles.current(profiles, 1))
        assertSame(profiles[0], EdenProfiles.current(profiles, 0))
        assertSame(profiles[0], EdenProfiles.current(profiles, 5))
        assertSame(profiles[0], EdenProfiles.current(profiles, 99))
        assertSame(profiles[0], EdenProfiles.current(profiles, -3))
        assertNull(EdenProfiles.current(emptyList(), 0))
    }

    @Test
    fun accountLayoutClearsTheTitleIdsLowByte() {
        assertEquals("0100F2C0115B6000", switchAccountTitleFolder("0100f2c0115b6001"))
        assertEquals("01007EF00011E800", switchAccountTitleFolder("01007EF00011E8FF"))
        assertEquals("0100152000022000", switchAccountTitleFolder("0100152000022000"))
        assertFailsWith<IllegalArgumentException> { switchAccountTitleFolder("0100F2C0115B600") }
        assertFailsWith<IllegalArgumentException> { switchAccountTitleFolder("../../etc/passwd0") }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

class EdenConfigTest {
    @Test
    fun defaultAndroidConfig() {
        val ini = IniFile.parse(
            """
            [Data%20Storage]
            nand_directory\default=false
            nand_directory=/storage/emulated/0/Android/data/dev.eden.eden_emulator/files/nand
            save_directory\default=true
            save_directory=

            [System]
            current_user\default=true
            current_user=0

            [UI]
            Paths\gamedirs\size=0
            Paths\nand_directory\default=false
            Paths\nand_directory=/storage/emulated/0/Android/data/dev.eden.eden_emulator/files/nand
            Paths\save_directory\default=true
            Paths\save_directory=
            """.trimIndent(),
        )
        assertEquals(
            EdenConfig(0, "/storage/emulated/0/Android/data/dev.eden.eden_emulator/files/nand", null),
            EdenConfig.from(ini),
        )
    }

    @Test
    fun customPathsAndProfile() {
        val ini = IniFile.parse(
            """
            [System]
            current_user\default=false
            current_user=2
            [Data%20Storage]
            nand_directory=/storage/emulated/0/Android/data/dev.eden.eden_emulator/files/nand
            [UI]
            Paths\nand_directory="/storage/emulated/0/Eden NAND #1"
            Paths\save_directory=/storage/1234-5678/EdenSaves
            """.trimIndent(),
        )
        assertEquals(EdenConfig(2, "/storage/emulated/0/Eden NAND #1", "/storage/1234-5678/EdenSaves"), EdenConfig.from(ini))
    }

    @Test
    fun currentUserIsReadOnlyWhenItsDefaultFlagIsFalse() {
        fun user(lines: String) = EdenConfig.from(IniFile.parse("[System]\n$lines")).currentUser
        assertEquals(0, user("current_user=2"))
        assertEquals(0, user("current_user\\default=true\ncurrent_user=2"))
        assertEquals(2, user("current_user\\default=false\ncurrent_user=2"))
        assertEquals(3, user("current_user\\default=0\ncurrent_user=3"))
        assertEquals(0, user("current_user\\default=false\ncurrent_user=abc"))
        assertEquals(0, user("current_user\\default=false"))
    }

    @Test
    fun dataStorageGivesTheNandFolderButNeverTheSaveFolder() {
        // Citron and older builds keep nand_directory in Data%20Storage only. Eden's Android reader then sets the save
        // folder to the NAND folder whenever Paths\save_directory is empty, so Data%20Storage save_directory never counts.
        val dataStorageOnly = IniFile.parse(
            "[Data%20Storage]\nnand_directory=/sdcard/yuzu/nand\nsave_directory=/sdcard/yuzu/saves\n",
        )
        assertEquals(EdenConfig(0, "/sdcard/yuzu/nand", null), EdenConfig.from(dataStorageOnly))
        val emptyUiSave = IniFile.parse(
            "[Data%20Storage]\nsave_directory=/storage/1234-5678/Old\n[UI]\nPaths\\save_directory=\n",
        )
        assertEquals(EdenConfig(0, null, null), EdenConfig.from(emptyUiSave))
        assertEquals(EdenConfig(0, null, null), EdenConfig.from(IniFile.parse("")))
    }
}
