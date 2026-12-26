package dev.saveswap.core.locate

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.locate.LocateKit.bytes
import dev.saveswap.core.locate.LocateKit.entry
import dev.saveswap.core.locate.LocateKit.hex
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.parse.ParseFixtures.gci
import dev.saveswap.core.parse.ParseFixtures.metaXml
import dev.saveswap.core.parse.ParseFixtures.psf
import dev.saveswap.core.parse.ParseFixtures.psfString
import dev.saveswap.core.parse.ParseFixtures.wiiBanner
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SaveUnitsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tree(name: String = "root") = Tree(tmp.newFolder(name))

    /** One line per unit: kind, path, key, name and size. */
    private fun UnitListing.lines() = units.map { "${it.kind} ${it.path} | ${it.key} | ${it.name} | ${it.sizeBytes}" }

    private fun sfo(title: String) = psf(psfString("TITLE", title), psfString("SAVEDATA_DIRECTORY", "X"))

    private val ana = EdenProfile(0, hex("a1b2c3d4e5f60718293a4b5c6d7e8f90"), "Ana")
    private val ben = EdenProfile(1, hex("0123456789abcdef1032547698badcfe"), "Ben")
    private val zeros = "00000000000000000000000000000000"

    /** An Eden NAND with saves of two profiles, device saves, and two classic folders hidden by newer ones. */
    private fun edenNand(): Tree = tree("nand")
        .file("user/save/0000000000000000/${ana.classicFolderName}/0100F2C0115B6000/main.sav", bytes(3))
        .file("user/save/0000000000000000/${ana.classicFolderName}/0100152000022000/old.sav", bytes(5))
        .file("user/save/account/${ana.accountFolderName}/0100152000022000/0/new.sav", bytes(7))
        .file("user/save/0000000000000000/${ben.classicFolderName}/01007EF00011E000/b.sav", bytes(1))
        .file("user/save/account/${ben.accountFolderName}/0100ABCD12340000/0/b.sav", bytes(1))
        .file("user/save/0000000000000000/$zeros/0100AAAA00000000/d.sav", bytes(2))
        .file("user/save/0000000000000000/$zeros/0100BBBB00000000/old.sav", bytes(2))
        .file("user/save/device/0100BBBB00000000/0/d.sav", bytes(4))

    @Test
    fun edenListsTheCurrentProfileAndDeviceSaves() {
        val nand = edenNand()
        val listing = SaveUnits.list(entry("eden"), nand.vfs, ana)
        assertEquals(
            listOf(
                "FOLDER user/save/account/${ana.accountFolderName}/0100152000022000/0 | 0100152000022000 | null | 7",
                "FOLDER user/save/device/0100BBBB00000000/0 | 0100BBBB00000000 | null | 4",
                "FOLDER user/save/0000000000000000/$zeros/0100AAAA00000000 | 0100AAAA00000000 | null | 2",
                "FOLDER user/save/0000000000000000/${ana.classicFolderName}/0100F2C0115B6000 | 0100F2C0115B6000 | null | 3",
            ),
            listing.lines(),
        )
        assertEquals(listOf("2 saves belong to other Eden profiles"), listing.notes)
        assertFalse(listing.capped)
        assertTrue(listing.units.all { it.emulatorId == "eden" && it.system == GameSystem.SWITCH && it.converterIds == listOf("switch.eden") })

        val asBen = SaveUnits.list(entry("eden"), nand.vfs, ben)
        assertEquals(
            listOf(
                "user/save/account/${ben.accountFolderName}/0100ABCD12340000/0",
                "user/save/device/0100BBBB00000000/0",
                "user/save/0000000000000000/$zeros/0100AAAA00000000",
                "user/save/0000000000000000/${ben.classicFolderName}/01007EF00011E000",
            ),
            asBen.units.map { it.path.value },
        )
        assertEquals(listOf("2 saves belong to other Eden profiles"), asBen.notes)
    }

    @Test
    fun edenWithoutTheCurrentProfileListsEveryProfile() {
        val nand = edenNand()
        val listing = SaveUnits.list(entry("eden"), nand.vfs)
        assertEquals(6, listing.units.size, listing.lines().toString())
        assertTrue(listing.units.none { it.path.value.endsWith("$zeros/0100BBBB00000000") }) // still hidden
        assertTrue(listing.units.none { it.path.value.endsWith("${ana.classicFolderName}/0100152000022000") })
        assertTrue(listing.notes.single().contains("every profile"), listing.notes.toString())

        // Citron's data root is fixed, so SaveSwap never knows its profile: every profile is listed there too.
        assertEquals(6, SaveUnits.list(entry("citron-neo"), nand.vfs).units.size)
    }

    @Test
    fun edenAccountFolderHidesTheClassicTitleWithItsLowByteCleared() {
        val t = tree()
            .file("user/save/0000000000000000/${ana.classicFolderName}/0100F2C0115B6001/a.sav")
            .file("user/save/account/${ana.accountFolderName}/0100F2C0115B6000/0/a.sav")
        assertEquals(
            listOf("user/save/account/${ana.accountFolderName}/0100F2C0115B6000/0"),
            SaveUnits.list(entry("lemon"), t.vfs, ana).units.map { it.path.value },
        )
    }

    @Test
    fun azaharSavesAndExtdata() {
        val sd = "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000"
        val t = tree()
            .file("$sd/title/00040000/00055d00/data/00000001/save.bin", bytes(10))
            .file("$sd/title/00040000/00055d00/data/00000001.metadata", bytes(4))
            .file("$sd/extdata/00000000/0000055D/user/x.bin", bytes(6))
            .file("$sd/title/00040000/notatitle/data/x.bin")
        val listing = SaveUnits.list(entry("azahar"), t.vfs)
        assertEquals(
            listOf(
                "FOLDER $sd/title/00040000/00055d00/data | 0004000000055D00 | null | 14",
                "FOLDER $sd/extdata/00000000/0000055D | 000000000000055D | null | 6",
            ),
            listing.lines(),
        )
        assertEquals(listOf("3ds.save"), listing.units[0].converterIds)
        assertEquals(listOf("3ds.extdata"), listing.units[1].converterIds)
    }

    @Test
    fun melonDsSavesNextToTheRoms() {
        val t = tree()
            .file("Pokemon Platinum.nds", bytes(100))
            .file("Pokemon Platinum.sav", bytes(512))
            .file("Mario.sav", bytes(8), modified = 1_700_000_000_000)
            .file("notes.txt")
            .dir("folder.sav")
        val listing = SaveUnits.list(entry("melonds"), t.vfs)
        assertEquals(
            SaveUnit("melonds", GameSystem.NDS, UnitKind.FILE, RelPath.of("Mario.sav"), "Mario", "Mario", 8, 1_700_000_000_000, listOf("nds.raw")),
            listing.units.first(),
        )
        assertEquals(listOf("FILE Pokemon Platinum.sav | Pokemon Platinum | Pokemon Platinum | 512"), listing.lines().drop(1))
    }

    @Test
    fun drasticBackupFolder() {
        val t = tree().file("backup/Mario Kart DS.dsv", bytes(20)).file("backup/readme.txt")
        assertEquals(listOf("FILE backup/Mario Kart DS.dsv | Mario Kart DS | Mario Kart DS | 20"), SaveUnits.list(entry("drastic"), t.vfs).lines())
    }

    @Test
    fun cemuSavesNamedByMetaXml() {
        val meta = metaXml(
            "<title_id type=\"hexBinary\" length=\"8\">0005000010101C00</title_id>\n" +
                "<longname_en type=\"string\" length=\"512\">Mario Kart 8</longname_en>",
        )
        val t = tree()
            .file("mlc01/usr/save/00050000/10101c00/meta/meta.xml", meta)
            .file("mlc01/usr/save/00050000/10101c00/user/80000001/save.dat", bytes(9))
            .file("mlc01/usr/save/00050000/1010ed00/meta/meta.xml", "not xml".toByteArray())
        assertEquals(
            listOf(
                "FOLDER mlc01/usr/save/00050000/10101c00 | 0005000010101C00 | Mario Kart 8 | ${meta.size + 9}",
                "FOLDER mlc01/usr/save/00050000/1010ed00 | 000500001010ED00 | null | 7",
            ),
            SaveUnits.list(entry("cemu"), t.vfs).lines(),
        )
    }

    @Test
    fun dolphinGciRawCardAndWii() {
        val save = gci()
        val banner = wiiBanner("Super Smash Bros. Brawl")
        val t = tree()
            .file("GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci", save)
            .file("GC/USA/Card A/broken.gci", bytes(10))
            .file("GC/MemoryCardA.USA.raw", bytes(16))
            .file("Wii/title/00010000/52534245/data/banner.bin", banner)
            .file("Wii/title/00010000/52534245/data/data.bin", bytes(3))
        val listing = SaveUnits.list(entry("dolphin"), t.vfs)
        assertEquals(
            listOf(
                "FILE GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci | GALE01 | Super Smash Bros. Melee | ${save.size}",
                "CARD GC/MemoryCardA.USA.raw | MemoryCardA.USA.raw | null | 16",
                "FOLDER Wii/title/00010000/52534245/data | 0001000052534245 | Super Smash Bros. Brawl | ${banner.size + 3}",
            ),
            listing.lines(),
        )
        assertEquals(listOf(GameSystem.GAMECUBE, GameSystem.GAMECUBE, GameSystem.WII), listing.units.map { it.system })
        assertEquals(1, listing.notes.size)
        assertTrue(listing.notes.single().contains("GC/USA/Card A/broken.gci"), listing.notes.toString())
    }

    @Test
    fun duckStationSharedAndPerGameCards() {
        val t = tree()
            .file("memcards/shared_card_1.mcd", bytes(4))
            .file("memcards/Crash Bandicoot_1.mcd", bytes(5))
            .file("memcards/notes.txt")
        assertEquals(
            listOf(
                "CARD memcards/shared_card_1.mcd | shared_card_1 | null | 4",
                "FILE memcards/Crash Bandicoot_1.mcd | Crash Bandicoot | Crash Bandicoot_1 | 5",
            ),
            SaveUnits.list(entry("duckstation"), t.vfs).lines(),
        )
    }

    @Test
    fun netherSx2WholeCards() {
        val t = tree()
            .file("memcards/Mcd001.ps2", bytes(6))
            .file("memcards/Mcd002.ps2/_pcsx2_superblock")
            .file("memcards/readme.txt")
        assertEquals(listOf("CARD memcards/Mcd001.ps2 | Mcd001.ps2 | null | 6"), SaveUnits.list(entry("nethersx2"), t.vfs).lines())
    }

    @Test
    fun armSx2PerGameCardsWholeCardsAndFolderCards() {
        val t = tree()
            .file("memcards/SLUS-21274.ps2", bytes(3))
            .file("memcards/Mcd001.ps2", bytes(4))
            .file("memcards/Mcd002.ps2/_pcsx2_superblock", bytes(2))
            .file("memcards/Mcd002.ps2/_pcsx2_index", bytes(2))
            .file("memcards/Mcd002.ps2/BASLUS-21274GAME/icon.sys", bytes(5))
            .dir("memcards/Mcd002.ps2/_pcsx2_cache")
            .file("memcards/loose/SAVE/x.bin")
        assertEquals(
            listOf(
                "FILE memcards/SLUS-21274.ps2 | SLUS-21274 | null | 3",
                "CARD memcards/Mcd001.ps2 | Mcd001.ps2 | null | 4",
                "FOLDER memcards/Mcd002.ps2/BASLUS-21274GAME | BASLUS-21274GAME | null | 5",
            ),
            SaveUnits.list(entry("armsx2"), t.vfs).lines(),
        )
    }

    @Test
    fun rpcsxSkipsBackupFolders() {
        val sfo = sfo("Demon's Souls")
        val t = tree()
            .file("config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00/PARAM.SFO", sfo)
            .file("config/dev_hdd0/home/00000001/savedata/.backup_BLUS30443-SAVE00/PARAM.SFO", sfo)
            .file("config/dev_hdd0/home/notauser/savedata/BLUS30443-SAVE01/PARAM.SFO", sfo)
        assertEquals(
            listOf("FOLDER config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00 | BLUS30443-SAVE00 | Demon's Souls | ${sfo.size}"),
            SaveUnits.list(entry("rpcsx"), t.vfs).lines(),
        )
    }

    @Test
    fun ppssppNamesFromParamSfoAndABrokenOneMeansNoName() {
        val sfo = sfo("Lumines")
        val t = tree()
            .file("PSP/SAVEDATA/ULUS10041DATA00/PARAM.SFO", sfo)
            .file("PSP/SAVEDATA/ULUS10041DATA01/PARAM.SFO", bytes(40))
        assertEquals(
            listOf(
                "FOLDER PSP/SAVEDATA/ULUS10041DATA00 | ULUS10041DATA00 | Lumines | ${sfo.size}",
                "FOLDER PSP/SAVEDATA/ULUS10041DATA01 | ULUS10041DATA01 | null | 40",
            ),
            SaveUnits.list(entry("ppsspp"), t.vfs).lines(),
        )
    }

    @Test
    fun vita3kNamesFromTheInstalledGame() {
        val t = tree()
            .file("ux0/user/00/savedata/PCSE00082/sdslot.dat", bytes(12))
            .file("ux0/app/PCSE00082/sce_sys/param.sfo", sfo("Persona 4 Golden"))
            .file("ux0/user/00/savedata/PCSE00120/sdslot.dat", bytes(1))
        assertEquals(
            listOf(
                "FOLDER ux0/user/00/savedata/PCSE00082 | PCSE00082 | Persona 4 Golden | 12",
                "FOLDER ux0/user/00/savedata/PCSE00120 | PCSE00120 | null | 1",
            ),
            SaveUnits.list(entry("vita3k"), t.vfs).lines(),
        )
    }

    @Test
    fun retroArchWithAndWithoutCoreFolders() {
        val t = tree()
            .file("mGBA/Pokemon Emerald.srm", bytes(7))
            .file("mGBA/notes.txt")
            .file("Tetris.srm", bytes(2))
        val listing = SaveUnits.list(entry("retroarch"), t.vfs)
        assertEquals(
            listOf("FILE mGBA/Pokemon Emerald.srm | Pokemon Emerald | Pokemon Emerald | 7", "FILE Tetris.srm | Tetris | Tetris | 2"),
            listing.lines(),
        )
        assertTrue(listing.units.all { it.system == GameSystem.MULTI })
    }

    @Test
    fun folderSizeAndNewestChange() {
        val t = tree()
            .file("PSP/SAVEDATA/A/one.bin", bytes(3), modified = 1_650_000_000_000)
            .file("PSP/SAVEDATA/A/sub/two.bin", bytes(4), modified = 1_700_000_000_000)
            .dir("PSP/SAVEDATA/A/sub", modified = 1_600_000_000_000)
            .dir("PSP/SAVEDATA/A", modified = 1_600_000_000_000)
        val unit = SaveUnits.list(entry("ppsspp"), t.vfs).units.single()
        assertEquals(7, unit.sizeBytes)
        assertEquals(1_700_000_000_000, unit.lastModified)
    }

    @Test
    fun nameFilesAreCappedAtOneMebibyte() {
        val big = wiiBanner("Too Big").copyOf((1 shl 20) + 1)
        val t = tree()
            .file("Wii/title/00010000/52534245/data/banner.bin", big)
            .file("Wii/title/00010000/524d4745/data/banner.bin", wiiBanner("Mario Galaxy"))
        // "524d4745" sorts before "52534245".
        assertEquals(listOf("Mario Galaxy", null), SaveUnits.list(entry("dolphin"), t.vfs).units.map { it.name })
    }

    @Test
    fun capsAreHitAndNoted() {
        val t = tree()
            .file("PSP/SAVEDATA/A/x.bin").file("PSP/SAVEDATA/B/x.bin").file("PSP/SAVEDATA/C/x.bin")
            .file("PSP/SAVEDATA/B/y.bin").file("PSP/SAVEDATA/B/z.bin")
        val few = SaveUnits.list(entry("ppsspp"), t.vfs, maxUnits = 2)
        assertEquals(listOf("PSP/SAVEDATA/A", "PSP/SAVEDATA/B"), few.units.map { it.path.value })
        assertTrue(few.capped)
        assertTrue(few.notes.single().contains("first 2"), few.notes.toString())

        val shallow = SaveUnits.list(entry("ppsspp"), t.vfs, maxFolderEntries = 2)
        assertEquals(listOf(1L, 2L, 1L), shallow.units.map { it.sizeBytes })
        assertTrue(shallow.capped)
        assertTrue(shallow.notes.single().contains("PSP/SAVEDATA/B"), shallow.notes.toString())

        val all = SaveUnits.list(entry("ppsspp"), t.vfs)
        assertFalse(all.capped)
        assertEquals(emptyList(), all.notes)
    }

    @Test
    fun symlinksAreNeverFollowed() {
        val outside = tmp.newFolder("outside")
        outside.resolve("PARAM.SFO").writeBytes(sfo("Stolen"))
        outside.resolve("big.bin").writeBytes(bytes(1000))
        val t = tree()
            .link("PSP/SAVEDATA/LINKED", outside)
            .file("PSP/SAVEDATA/REAL/data.bin", bytes(5))
            .link("PSP/SAVEDATA/REAL/PARAM.SFO", outside.resolve("PARAM.SFO"))
            .link("PSP/SAVEDATA/REAL/big.bin", outside.resolve("big.bin"))
        assertEquals(listOf("FOLDER PSP/SAVEDATA/REAL | REAL | null | 5"), SaveUnits.list(entry("ppsspp"), t.vfs).lines())
    }

    @Test
    fun oneUnreadableFolderDoesNotHideTheOtherRules() {
        val t = tree()
            .file("GC/USA/Card A/bad\\name.gci", gci())
            .file("GC/MemoryCardA.EUR.raw", bytes(8))
            .file("Wii/title/00010000/52534245/data/sub/bad\\name.bin", bytes(2))
        val listing = SaveUnits.list(entry("dolphin"), t.vfs)
        assertEquals(listOf("GC/MemoryCardA.EUR.raw", "Wii/title/00010000/52534245/data"), listing.units.map { it.path.value })
        assertEquals(2, listing.notes.size, listing.notes.toString())
        assertTrue(listing.notes[0].contains("GC/{region}/Card A/{file}.gci"), listing.notes.toString())
        assertTrue(listing.notes[1].contains("Wii/title/00010000/52534245/data"), listing.notes.toString())
    }
}
