package dev.saveswap.core.locate

import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.catalog.KeyFormat
import dev.saveswap.core.catalog.PackageRef
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Target
import dev.saveswap.core.locate.LocateKit.entry
import dev.saveswap.core.locate.LocateKit.hex
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.parse.GciHeader
import dev.saveswap.core.parse.ParseFixtures.gci
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AddTargetsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tree() = Tree(tmp.newFolder())

    /** The entry's rule whose pattern is [fragment], or else the one rule containing it. */
    private fun rule(id: String, fragment: String): UnitRule =
        entry(id).units.let { units -> units.singleOrNull { it.pattern == fragment } ?: units.single { fragment in it.pattern } }

    private fun add(id: String, fragment: String, key: String, choices: Map<String, String> = emptyMap(), t: Tree = tree()): Target =
        AddTargets.target(entry(id), t.vfs, rule(id, fragment), key, choices)

    private fun refused(block: () -> Unit): String = assertFailsWith<ConvertException> { block() }.message.orEmpty()

    private val ana = EdenProfile(0, hex("a1b2c3d4e5f60718293a4b5c6d7e8f90"), "Ana")
    private val classic = "user/save/0000000000000000/"

    @Test
    fun switchAddsGoInTheClassicFolderOfAProfile() {
        val t = tree()
        val target = add("eden", classic, "0100f2c0115b6000", mapOf("profile" to ana.classicFolderName), t)
        assertEquals("user/save/0000000000000000/${ana.classicFolderName}/0100F2C0115B6000", target.path.value)
        assertEquals(UnitKind.FOLDER, target.kind)
        assertFalse(target.exists)
        assertEquals("0100F2C0115B6000", target.gameKey)
        assertEquals("eden", target.emulatorId)
        assertSame(t.vfs, target.vfs)

        val device = add("eden", classic, "0100F2C0115B6000", mapOf("profile" to AddTargets.EDEN_DEVICE_PROFILE), t)
        assertEquals("user/save/0000000000000000/00000000000000000000000000000000/0100F2C0115B6000", device.path.value)

        // Eden names classic profile folders in upper case, so a lower-case choice lands in the same folder.
        val lower = add("citron-neo", classic, "0100F2C0115B6000", mapOf("profile" to ana.classicFolderName.lowercase()), t)
        assertEquals(target.path, lower.path)
    }

    @Test
    fun choicesThatWouldLeaveTheirSegmentAreRefused() {
        val t = tree().file("memcards/Mcd001.ps2/_pcsx2_superblock")
        for (bad in listOf("..", ".", "a/b", "a\\b", "x\u0000", "")) {
            // Captures that are a whole folder name.
            refused { add("retroarch", "{core}/{key}.srm", "Tetris", mapOf("core" to bad), t) }
            refused { add("dolphin", "Card A", "GALE01", mapOf("region" to bad, "file" to "x"), t) }
            refused { add("armsx2", "memcards/{card}/{key}", "BASLUS-21274GAME", mapOf("card" to bad), t) }
            refused { add("armsx2", "memcards/{card}/{key}", bad, mapOf("card" to "Mcd001.ps2"), t) }
            refused { add("eden", classic, "0100F2C0115B6000", mapOf("profile" to bad), t) }
        }
        // Captures with a suffix: "..gci" is a plain name, but nothing may split or escape the segment.
        for (bad in listOf("a/b", "../x", "a\\b", "x\u0000", "")) {
            refused { add("dolphin", "Card A", "GALE01", mapOf("region" to "USA", "file" to bad), t) }
            refused { add("drastic", "backup/", bad, t = t) }
        }
        refused { add("rpcsx", "savedata", "BLUS30443-SAVE00", mapOf("user" to "1/2"), t) }
    }

    @Test
    fun switchAddRefusals() {
        val t = tree()
        for (newer in listOf("user/save/account/", "user/save/device/")) {
            val message = refused { add("eden", newer, "0100F2C0115B6000", mapOf("profile" to ana.accountFolderName), t) }
            assertTrue(message.contains("classic"), message)
        }
        assertTrue(refused { add("eden", classic, "0100F2C0115B6000", t = t) }.contains("profile"))
        assertTrue(refused { add("eden", classic, "0100F2C0115B600", mapOf("profile" to ana.classicFolderName), t) }.contains("0100F2C0115B600"))
        assertTrue(refused { add("eden", classic, "0100F2C0115B6000", mapOf("profile" to "not-hex"), t) }.contains("not-hex", ignoreCase = true))

        // Already there: that is a replace.
        t.dir("user/save/0000000000000000/${ana.classicFolderName}/0100F2C0115B6000")
        assertTrue(refused { add("eden", classic, "0100F2C0115B6000", mapOf("profile" to ana.classicFolderName), t) }.contains("Replace"))

        // Eden reads a newer folder first (title ID with its low byte cleared), so a classic add would never be seen.
        t.dir("user/save/account/${ana.accountFolderName}/0100152000022000/0")
        assertTrue(refused { add("eden", classic, "0100152000022001", mapOf("profile" to ana.classicFolderName), t) }.contains("newer"))
        t.dir("user/save/device/0100AAAA00000000/0")
        assertTrue(refused { add("eden", classic, "0100AAAA00000000", mapOf("profile" to AddTargets.EDEN_DEVICE_PROFILE), t) }.contains("newer"))
    }

    @Test
    fun hexFoldersUseEachEmulatorsCase() {
        val sd = "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000"
        val save = add("azahar", "/title/", "0004000000055D00")
        assertEquals("$sd/title/00040000/00055d00/data", save.path.value)
        assertEquals("0004000000055D00", save.gameKey)
        val extdata = add("azahar", "/extdata/", "000000000000055d")
        assertEquals("$sd/extdata/00000000/0000055D", extdata.path.value)
        assertEquals("000000000000055D", extdata.gameKey)
        assertEquals("mlc01/usr/save/00050000/10101c00", add("cemu", "mlc01/", "0005000010101C00").path.value)
        assertEquals("Wii/title/00010000/52534245/data", add("dolphin", "Wii/", "0001000052534245").path.value)

        assertTrue(refused { add("azahar", "/title/", "0005000010101C00") }.contains("00040000"))
        assertTrue(refused { add("azahar", "/title/", "00040000055D00") }.contains("055D00", ignoreCase = true))
    }

    @Test
    fun romNamedFiles() {
        val sav = add("melonds", "{key}.sav", "Pokemon Platinum")
        assertEquals("Pokemon Platinum.sav", sav.path.value)
        assertEquals(UnitKind.FILE, sav.kind)
        assertEquals("Pokemon Platinum", sav.gameKey)
        assertEquals("backup/Pokemon Platinum.dsv", add("drastic", "backup/", "Pokemon Platinum").path.value)
        assertEquals("mGBA/Pokemon Emerald.srm", add("retroarch", "{core}/{key}.srm", "Pokemon Emerald", mapOf("core" to "mGBA")).path.value)
        assertEquals("Pokemon Emerald.srm", add("retroarch", "{key}.srm", "Pokemon Emerald").path.value)

        assertTrue(refused { add("retroarch", "{core}/{key}.srm", "Pokemon Emerald") }.contains("core"))
        assertTrue(refused { add("melonds", "{key}.sav", "Pokemon/Platinum") }.contains("Pokemon/Platinum"))
        refused { add("melonds", "{key}.sav", "") }
    }

    @Test
    fun dolphinGciAndRawCard() {
        val header = assertNotNull(GciHeader.parse(gci()))
        assertEquals("01-GALE-SuperSmashBros0110290334.gci", DolphinGci.fileName(header))
        assertEquals("USA", DolphinGci.regionFolder(header))
        val choices = mapOf("region" to "USA", "file" to DolphinGci.fileName(header).removeSuffix(".gci"))
        val target = add("dolphin", "Card A", "GALE01", choices)
        assertEquals("GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci", target.path.value)
        assertEquals(UnitKind.FILE, target.kind)
        assertEquals("GALE01", target.gameKey)

        val card = add("dolphin", "MemoryCardA", "MemoryCardA.EUR.raw")
        assertEquals("GC/MemoryCardA.EUR.raw", card.path.value)
        assertEquals(UnitKind.CARD, card.kind)
        assertEquals("MemoryCardA.EUR.raw", card.gameKey)
        assertTrue(refused { add("dolphin", "MemoryCardA", "MemoryCardB.EUR.raw") }.contains("MemoryCardB"))
    }

    @Test
    fun dolphinGciNamesAndRegionsFollowDolphin() {
        fun header(gameCode: String, fileName: String = "save") = GciHeader(gameCode, "8P", fileName, 1, null, null)
        assertEquals(
            "8P-GSAE-a__3a__b__5f____5f__c__2a____3f____5c____01__.gci",
            DolphinGci.fileName(header("GSAE", "a:b__c*?\\\u0001")),
        )
        assertEquals("8P-GSAJ-ドラえもん.gci", DolphinGci.fileName(header("GSAJ", "ドラえもん")))
        val regions = mapOf(
            "GSAE" to "USA", "GSAB" to "USA", "GSAP" to "EUR", "GSAD" to "EUR", "GSAX" to "EUR",
            "GSAJ" to "JAP", "GSAK" to "JAP", "GSAW" to "JAP",
        )
        for ((code, region) in regions) assertEquals(region, DolphinGci.regionFolder(header(code)), code)
        assertNull(DolphinGci.regionFolder(header("GSA1")))
        assertNull(DolphinGci.regionFolder(header("GSAA")))
    }

    @Test
    fun ps1Cards() {
        val perGame = add("duckstation", "{key}_1.mcd", "Crash Bandicoot")
        assertEquals("memcards/Crash Bandicoot_1.mcd", perGame.path.value)
        assertEquals(UnitKind.FILE, perGame.kind)
        assertEquals("Crash Bandicoot", perGame.gameKey)
        val shared = add("duckstation", "shared_card_", "shared_card_2")
        assertEquals("memcards/shared_card_2.mcd", shared.path.value)
        assertEquals(UnitKind.CARD, shared.kind)
        assertEquals("shared_card_2", shared.gameKey)
        assertTrue(refused { add("duckstation", "shared_card_", "shared_card_x") }.contains("\"x\""))
        assertTrue(refused { add("duckstation", "shared_card_", "card_2") }.contains("shared_card_"))
    }

    @Test
    fun ps2Cards() {
        val card = add("nethersx2", "memcards/", "Mcd002.ps2")
        assertEquals("memcards/Mcd002.ps2", card.path.value)
        assertEquals(UnitKind.CARD, card.kind)
        assertEquals("Mcd002.ps2", card.gameKey)
        assertTrue(refused { add("nethersx2", "memcards/", "Mcd002.bin") }.contains("Mcd002.bin"))

        val perGame = add("armsx2", "memcards/{key:serial}.ps2", "slus-21274")
        assertEquals("memcards/SLUS-21274.ps2", perGame.path.value)
        assertEquals("SLUS-21274", perGame.gameKey)
        assertTrue(refused { add("armsx2", "memcards/{key:serial}.ps2", "SLUS-2127") }.contains("SLUS-2127"))

        // A save folder goes only into a PCSX2 folder card, and never under its own _pcsx2_ names.
        val t = tree().file("memcards/Mcd001.ps2/_pcsx2_superblock")
        val folder = add("armsx2", "memcards/{card}/{key}", "BASLUS-21274GAME", mapOf("card" to "Mcd001.ps2"), t)
        assertEquals("memcards/Mcd001.ps2/BASLUS-21274GAME", folder.path.value)
        assertEquals(UnitKind.FOLDER, folder.kind)
        val notACard = refused { add("armsx2", "memcards/{card}/{key}", "BASLUS-21274GAME", mapOf("card" to "Mcd002.ps2"), t) }
        assertTrue(notACard.contains("_pcsx2_superblock"), notACard)
        assertTrue(refused { add("armsx2", "memcards/{card}/{key}", "_pcsx2_x", mapOf("card" to "Mcd001.ps2"), t) }.contains("_pcsx2_"))
    }

    @Test
    fun ps3PspAndVitaSaveFolders() {
        assertEquals("config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00", add("aps3e", "savedata", "BLUS30443-SAVE00").path.value)
        val rpcsx = add("rpcsx", "savedata", "BLUS30443-SAVE00", mapOf("user" to "00000002"))
        assertEquals("config/dev_hdd0/home/00000002/savedata/BLUS30443-SAVE00", rpcsx.path.value)
        assertTrue(refused { add("rpcsx", "savedata", "BLUS30443-SAVE00") }.contains("user"))
        assertTrue(refused { add("rpcsx", "savedata", "BLUS30443-SAVE00", mapOf("user" to "me")) }.contains("\"me\""))
        refused { add("rpcsx", "savedata", ".backup_BLUS30443-SAVE00", mapOf("user" to "00000001")) }
        assertEquals("PSP/SAVEDATA/ULUS10041DATA00", add("ppsspp", "PSP/", "ULUS10041DATA00").path.value)
        assertEquals("ux0/user/00/savedata/PCSE00082", add("vita3k", "ux0/", "PCSE00082").path.value)
    }

    @Test
    fun existingSavesLinksAndWildcardsAreRefused() {
        val t = tree().file("Mario.sav")
        assertTrue(refused { add("melonds", "{key}.sav", "Mario", t = t) }.contains("Replace"))

        // The way in goes through a link: never followed.
        val outside = tmp.newFolder("outside")
        val linked = tree().link("backup", outside)
        assertTrue(refused { add("drastic", "backup/", "Mario", t = linked) }.contains("Can't check"))

        val wild = EmulatorEntry(
            id = "test", displayName = "Test", systems = listOf(GameSystem.NDS), packages = listOf(PackageRef("a.b")),
            routes = listOf(AccessRoute(RouteKind.ALL_FILES, folders = listOf("x"), verified = false)),
            units = listOf(UnitRule(UnitKind.FILE, pattern = "saves/*/{key}.sav", key = KeyFormat.AS_IS, converters = listOf("nds.raw"))),
        )
        assertTrue(refused { AddTargets.target(wild, tree().vfs, wild.units.single(), "Mario") }.contains("*"))
        assertFailsWith<IllegalArgumentException> { AddTargets.target(entry("melonds"), tree().vfs, entry("drastic").units.single(), "Mario") }
    }
}
