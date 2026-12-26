package dev.saveswap.app.feature.emulator

import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.catalog.PcHint
import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.locate.AddTargets
import dev.saveswap.core.locate.DolphinGci
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.parse.GciHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The emulator screens' pure logic: write-job labels, names, profiles, and the Add a save form for the catalog's rules. */
class EmulatorLogicTest {
    private val catalog = Catalog.bundled()

    private fun units(id: String): List<UnitRule> = catalog.emulators.first { it.id == id }.units

    private fun unit(kind: UnitKind = UnitKind.FOLDER, name: String? = "Zelda", key: String = "0100F2C0115B6000") =
        SaveUnit("eden", GameSystem.SWITCH, kind, RelPath.of("user/save/x/$key"), key, name, 13_002_342, 1_766_000_000_000, listOf("switch.eden"))

    @Test
    fun aFolderIsOfferedOnlyWhenEveryRootWasLeftOutAsUnused() {
        val note = listOf("RetroArch is set to keep saves next to your games, so it doesn't use its saves folder. Add your ROM folders.")
        fun opened(id: String, roots: List<DataRootView> = emptyList(), unused: List<String> = note): Opened {
            val entry = catalog.emulators.first { it.id == id }
            return Opened(InstalledEmulator(entry, entry.packages.first().id, id), RouteState(entry.routes[0], Status.READY), roots, note, unused)
        }
        assertTrue(canPickFolder(opened("retroarch"), allFiles = true))
        assertFalse(canPickFolder(opened("retroarch"), allFiles = false))
        assertFalse(canPickFolder(opened("retroarch", roots = listOf(DataRootView(LocalVfs(File(".")), "/storage/emulated/0/roms", null, emptyList()))), allFiles = true))
        // Missing for another reason, or an emulator whose folders aren't picked: Retry is the way.
        assertFalse(canPickFolder(opened("retroarch", unused = emptyList()), allFiles = true))
        assertFalse(canPickFolder(opened("dolphin"), allFiles = true))
    }

    @Test
    fun labelsJoinNamesAndIds() {
        assertEquals("Eden › Zelda", toLabel("Eden", null, " ", "Zelda"))
        val target = Target(LocalVfs(File(".")), "eden", UnitKind.FOLDER, RelPath.of("user/save/0000000000000000/AB/0100F2C0115B6000"), true, "0100F2C0115B6000")
        assertEquals("0100F2C0115B6000 · user/save/0000000000000000/AB/0100F2C0115B6000", toDetail(target))
    }

    @Test
    fun fromDetailTradesTheConvertersCountsForTheApps() {
        val tail = " · 14 files · " + Format.size(13_212_057)
        assertEquals("Ryujinx save$tail", fromDetail(Detection("switch.eden", "Ryujinx save, 14 files, 12.6 MB", null, 14, 13_212_057)))
        assertEquals("Eden save$tail", fromDetail(Detection("switch.eden", "Eden save, 14 files, 312.5 KB", null, 14, 13_212_057)))
        assertEquals(
            "GameCube save for Wind Waker (GZLE01) · 1 file · " + Format.size(65_600),
            fromDetail(Detection("gc.gci", "GameCube save for Wind Waker (GZLE01), 8 blocks", "GZLE01", 1, 65_600)),
        )
        // A comma inside the game's own title stays.
        assertEquals(
            "PS3 save Persona 5, Slot 1 · 3 files · " + Format.size(2048),
            fromDetail(Detection("ps3.savedata", "PS3 save Persona 5, Slot 1, 3 files, 2 KB", "BLUS30443", 3, 2048)),
        )
        assertEquals("PS2 memory card with ECC · 1 file · " + Format.size(8_650_752), fromDetail(Detection("ps2.card", "PS2 memory card with ECC, 8 MB", null, 1, 8_650_752)))
    }

    @Test
    fun titlesPreferTheNicknameThenTheNameThenTheKey() {
        assertEquals("Mine", gameTitle("Mine", unit()))
        assertEquals("Zelda", gameTitle(" ", unit()))
        assertEquals("0100F2C0115B6000", gameTitle(null, unit(name = null)))
        assertEquals("eden/0100F2C0115B6000", nicknameKey("eden", "0100F2C0115B6000"))
    }

    @Test
    fun profileOfFindsBothEdenLayouts() {
        val uuid = ByteArray(16) { (it + 1).toByte() }
        val player = EdenProfile(0, uuid, "Player")
        val other = EdenProfile(1, ByteArray(16) { 0x7F }, "Kid")
        val profiles = listOf(other, player)
        assertEquals("Player", profileOf(profiles, RelPath.of("user/save/0000000000000000/${player.classicFolderName}/0100F2C0115B6000"))?.name)
        assertEquals("Player", profileOf(profiles, RelPath.of("user/save/account/${player.accountFolderName}/0100f2c0115b6000/0"))?.name)
        assertNull(profileOf(profiles, RelPath.of("user/save/device/0100F2C0115B6000/0")))
        assertNull(profileOf(null, RelPath.of("user/save/x")))
    }

    @Test
    fun rowsAndFactsReadForTheUser() {
        val row = saveRow("0:a", unit(UnitKind.CARD), nickname = "Main card")
        assertEquals("Main card", row.title)
        assertEquals("0100F2C0115B6000", row.key)
        assertTrue(row.card)
        assertEquals(Format.size(13_002_342), row.size)
        val facts = gameFacts("/storage/emulated/0/Dolphin/", unit(UnitKind.CARD)).toMap()
        assertEquals("/storage/emulated/0/Dolphin/user/save/x/0100F2C0115B6000", facts["Where"])
        assertEquals("Memory card, shared by every game on it", facts["Kind"])
    }

    @Test
    fun hintsCapitaliseAndSkipAMissingMenu() {
        val hint = hintUi(PcHint(listOf(GameSystem.SWITCH), "Eden", "%APPDATA%\\eden", "right-click the game", "the <TITLEID> folder", "VERIFIED"))
        assertEquals(listOf("Menu" to "Right-click the game", "Copy" to "The <TITLEID> folder", "Where" to "%APPDATA%\\eden"), hint.facts)
        val none = hintUi(PcHint(listOf(GameSystem.MULTI), "RetroArch", "saves", null, "the .srm", "VERIFIED"))
        assertEquals(listOf("Copy", "Where"), none.facts.map { it.first })
        // Every catalog hint for a system the screens show has the facts the card needs.
        catalog.pcHints.filter { GameSystem.PC !in it.systems }.map(::hintUi).forEach { assertTrue(it.facts.size >= 2) }
    }

    @Test
    fun onlyEdensClassicLayoutTakesNewSaves() {
        val rules = addableRules(units("eden"))
        assertEquals(listOf("user/save/0000000000000000/{profile:hex}/{key:hex16}"), rules.map { it.pattern })
        // Every other rule is offered: only the four Eden-like emulators' account and device rules drop out.
        val all = catalog.emulators.flatMap { it.units }
        assertEquals(all.size - 8, catalog.emulators.flatMap { addableRules(it.units) }.size)
    }

    @Test
    fun kindsNameEachRuleOfAnEmulator() {
        assertEquals(listOf("GameCube save (.gci)", "GameCube memory card", "Wii save"), addableRules(units("dolphin")).map(::kindLabel))
        assertEquals(listOf("Save file (.sav)", "Save file (.srm)"), addableRules(units("watermelonds")).map(::kindLabel))
        assertEquals(listOf("Game save", "Extra data"), addableRules(units("azahar")).map(::kindLabel))
        assertEquals(listOf("Shared memory card", "Per-game memory card"), addableRules(units("duckstation")).map(::kindLabel))
        assertEquals(listOf("Per-game memory card", "Memory card", "Save in a folder memory card"), addableRules(units("armsx2")).map(::kindLabel))
        assertEquals(listOf("Save in a core folder", "Save in the saves folder"), addableRules(units("retroarch")).map(::kindLabel))
        // No two kinds of one emulator read the same.
        catalog.emulators.forEach { e -> addableRules(e.units).map(::kindLabel).let { assertEquals(e.id, it.size, it.toSet().size) } }
    }

    @Test
    fun titleIdsAreCheckedBeforeContinuing() {
        val save = addableRules(units("azahar"))[0]
        assertEquals("Enter a title ID starting 00040000, like 0004000000055D00", fieldProblem(save, "key", ""))
        assertNull(fieldProblem(save, "key", "0004000000055d00"))
        assertNotNull(fieldProblem(save, "key", "0004000100055D00")) // another title ID high half
        assertNotNull(fieldProblem(save, "key", "00040000055D00")) // too short
        val eden = addableRules(units("eden")).single()
        assertNull(fieldProblem(eden, "key", "0100F2C0115B6000"))
        assertEquals("Enter a title ID, like 0100F2C0115B6000", fieldProblem(eden, "key", "0100F2C0115B600G"))
    }

    @Test
    fun edenAsksForAProfileThenTheTitleId() {
        val eden = addableRules(units("eden")).single()
        val profiles = listOf(Option("AB", "Player"), Option(AddTargets.EDEN_DEVICE_PROFILE, "Device save"))
        val empty = addFields(eden, emptyMap(), profiles)
        assertEquals(listOf("profile", "key"), empty.map { it.id })
        assertEquals(listOf("Choose a profile", "Enter a title ID, like 0100F2C0115B6000"), empty.map { it.problem })
        val values = prefill(eden, "0100f2c0115b6000", "0100F2C0115B6000.zip", null, "AB")
        assertEquals(mapOf("profile" to "AB", "key" to "0100F2C0115B6000"), values)
        assertTrue(addFields(eden, values, profiles).all { it.problem == null })
        assertEquals("0100F2C0115B6000", gameKeyOf(eden, values, null))
        assertEquals(mapOf("profile" to "AB"), choicesOf(eden, values, null))
    }

    @Test
    fun aKeyThatDoesNotFitIsNotPrefilled() {
        val save = addableRules(units("azahar"))[0]
        assertEquals(emptyMap<String, String>(), prefill(save, "0100F2C0115B6000", "save.zip", null, null))
    }

    @Test
    fun aGciTakesItsKeyAndFileFromTheHeader() {
        val gci = addableRules(units("dolphin")).first { it.converters == listOf("gc.gci") }
        val header = GciHeader("GALE", "01", "SuperSmashBros0110290334", 11, "Super Smash Bros. Melee", null)
        assertEquals(listOf("region"), addFields(gci, emptyMap(), emptyList()).map { it.id })
        val values = prefill(gci, header.gameKey, "melee.gci", header, null)
        assertEquals(mapOf("region" to "USA"), values)
        assertEquals("GALE01", gameKeyOf(gci, values, header))
        assertEquals(mapOf("region" to "USA", "file" to DolphinGci.fileName(header).removeSuffix(".gci")), choicesOf(gci, values, header))
        assertNull(gameKeyOf(gci, values, null))
    }

    @Test
    fun wholeCardsTakeTheirNameFromThePick() {
        val raw = addableRules(units("dolphin")).first { it.converters == listOf("gc.rawcard") }
        val region = prefill(raw, null, "MemoryCardA.EUR.raw", null, null)
        assertEquals(mapOf("region" to "EUR"), region)
        assertEquals("MemoryCardA.EUR.raw", gameKeyOf(raw, region, null))
        assertEquals("Choose a region", addFields(raw, emptyMap(), emptyList()).single().problem)

        val card = addableRules(units("nethersx2")).single()
        assertEquals(mapOf("card" to "Mcd002"), prefill(card, "Mcd002.ps2", "Mcd002.ps2", null, null))
        assertEquals(mapOf("card" to "SLUS-21274"), prefill(card, "SLUS-21274", "SLUS-21274.ps2", null, null))
        assertEquals(mapOf("card" to "Mcd001"), prefill(card, null, "card.zip", null, null))
        assertEquals("Mcd001.ps2", gameKeyOf(card, mapOf("card" to "Mcd001"), null))
        assertNotNull(fieldProblem(card, "card", "a/b"))
    }

    @Test
    fun folderCardsUsersAndCoresAreAskedFor() {
        val folder = addableRules(units("armsx2")).first { it.converters == listOf("ps2.foldercard") }
        assertEquals(listOf("card", "key"), addFields(folder, emptyMap(), emptyList()).map { it.id })
        assertEquals("Mcd001.ps2", prefill(folder, "BASLUS-21274", "BASLUS-21274", null, null)["card"])
        assertNotNull(fieldProblem(folder, "key", "_pcsx2_index")) // ARMSX2 skips these names
        assertNull(fieldProblem(folder, "key", "BASLUS-21274"))

        val rpcsx = addableRules(units("rpcsx")).single()
        assertEquals(mapOf("user" to "00000001", "key" to "BLUS30443-SAVE00"), prefill(rpcsx, "BLUS30443-SAVE00", "x", null, null))
        assertEquals("Enter the user folder's number, like 00000001", fieldProblem(rpcsx, "user", "one"))
        assertNotNull(fieldProblem(addableRules(units("aps3e")).single(), "key", ".hidden"))

        val core = addableRules(units("retroarch")).first { '/' in it.pattern }
        assertEquals(listOf("Core folder", "ROM name"), addFields(core, emptyMap(), emptyList()).map { it.label })

        val shared = addableRules(units("duckstation")).first { it.kind == UnitKind.CARD }
        assertNull(fieldProblem(shared, "key", "shared_card_1"))
        assertNotNull(fieldProblem(shared, "key", "shared_card_x"))
        assertNotNull(fieldProblem(shared, "key", "card_1"))
    }

    @Test
    fun everyAddableRuleHasAFormThatCanBeFilled() {
        for (e in catalog.emulators) {
            for (r in addableRules(e.units)) {
                val fields = addFields(r, emptyMap(), listOf(Option("AB", "Player")))
                assertTrue("${e.id} ${r.pattern}", fields.all { it.label.isNotBlank() && it.hint.isNotBlank() })
            }
        }
    }
}
