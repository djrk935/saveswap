package dev.saveswap.core.catalog

import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.GameKeys
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.UnitKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class CatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val catalog = Catalog.bundled()

    private fun entry(id: String) = catalog.emulators.single { it.id == id }

    @Test
    fun bundledCatalogLoadsAndIsValid() {
        assertEquals(emptyList(), catalog.validate())
        val ids = catalog.emulators.map { it.id }.toSet()
        val appendixA = listOf(
            "eden", "eden-duo", "citron-neo", "lemon", "azahar", "azahar-rf", "citra-mmj", "melonds", "watermelonds",
            "drastic", "cemu", "watermelonu", "dolphin", "nethersx2", "nethersx2-turnip", "armsx2", "aps3e", "rpcsx",
            "armsx3", "duckstation", "ppsspp", "vita3k", "retroarch", "gamehub-lite", "winlator-cmod",
            "gamenative", "gamehub", "winlator", "play", "kenji-nx",
        )
        assertEquals(appendixA.toSet(), ids)
        assertTrue(catalog.emulators.flatMap { it.routes }.none { it.verified }, "every route ships read-only")
        assertEquals(15, catalog.pcHints.size)
    }

    @Test
    fun providerSpotChecks() {
        val eden = entry("eden").routes.first()
        assertEquals(RouteKind.PROVIDER, eden.kind)
        assertEquals("{pkg}.user", eden.authority)
        assertEquals("root", eden.rootId)
        assertEquals("org.dolphinemu.dolphinemu.user", entry("dolphin").forPackage("org.dolphinemu.dolphinemu").routes.first().authority)
        assertEquals("{pkg}.core.WinlatorFilesProvider", entry("winlator-cmod").routes.first().authority)

        val ghl = entry("gamehub-lite")
        assertEquals("{pkg}.MTDataFilesProvider", ghl.routes.first().authority)
        assertEquals(
            listOf("gamehub.lite", "com.antutu.ABenchMark", "com.antutu.benchmark.full", "com.ludashi.aibench", "com.tencent.ig"),
            ghl.packages.map { it.id },
        )
        val bottles = ghl.bottles!!
        assertEquals("drive_c", bottles.driveC)
        assertEquals("steamuser", bottles.defaultUser)
        assertEquals(".wine/drive_c", entry("winlator-cmod").bottles!!.driveC)

        for (id in listOf("gamenative", "gamehub", "winlator", "play")) {
            assertEquals(RouteKind.LOCKED, entry(id).routes.single().kind, id)
        }
        assertEquals(RouteKind.NOT_SUPPORTED, entry("kenji-nx").routes.single().kind)
        assertTrue(catalog.steamEmulatorRoots.any { it.pattern == "ProgramData/Steam/*" && it.tag == "GUESS" })
        assertTrue(catalog.steamEmulatorRoots.any { it.pattern == "users/{user}/AppData/Roaming/GSE Saves" && it.tag == "VERIFIED" })
    }

    @Test
    fun sharedPackagesNeedAProviderOrALabel() {
        fun ids(pkg: String, authorities: List<String>, label: String?) = catalog.detect(pkg, authorities, label).map { it.id }

        assertEquals(emptyList(), ids("com.antutu.ABenchMark", emptyList(), "AnTuTu Benchmark"))
        assertEquals(listOf("gamehub-lite"), ids("com.antutu.ABenchMark", listOf("com.antutu.ABenchMark.MTDataFilesProvider"), null))
        assertEquals(listOf("citra-mmj"), ids("com.antutu.ABenchMark", listOf("com.antutu.ABenchMark.userpathprovider"), null))
        assertEquals(listOf("lemon"), ids("com.antutu.ABenchMark", emptyList(), "Lemon"))
        assertEquals(emptyList(), ids("com.tencent.ig", emptyList(), "PUBG MOBILE"))
        assertEquals(listOf("winlator-cmod"), ids("com.tencent.ig", listOf("com.tencent.ig.core.WinlatorFilesProvider"), "PUBG MOBILE"))
        assertEquals(listOf("eden"), ids("com.miHoYo.Yuanshen", listOf("com.miHoYo.Yuanshen.user"), "Genshin Impact"))
        assertEquals(emptyList(), ids("com.example.app", emptyList(), "Eden"))

        val ppsspp = catalog.detect("org.ppsspp.ppssppgold", emptyList(), null).single()
        assertEquals("ppsspp", ppsspp.id)
        assertEquals(listOf("Android/data/org.ppsspp.ppssppgold/files"), ppsspp.routes.single { it.kind == RouteKind.SHIZUKU }.folders)
        assertFailsWith<IllegalArgumentException> { entry("eden").forPackage("../evil") }
    }

    /** Creates each path under [root]: a trailing '/' makes a folder, anything else a small file. */
    private fun tree(root: File, vararg paths: String) {
        for (p in paths) {
            val f = File(root, p.removeSuffix("/"))
            if (p.endsWith("/")) f.mkdirs() else { f.parentFile.mkdirs(); f.writeText("x") }
        }
    }

    /**
     * Runs [id]'s unit rules on a temp tree of [paths] the way [UnitRule] describes them (kind, skipPrefix, requires,
     * earlier rules first): path -> game key.
     */
    private fun keys(id: String, vararg paths: String): Map<String, String?> {
        val vfs = LocalVfs(tmp.newFolder().also { tree(it, *paths) })
        val out = LinkedHashMap<String, String?>()
        for (rule in entry(id).units) {
            for (m in rule.pathPattern.match(vfs, RelPath.ROOT)) {
                if (m.path.value in out) continue
                if ((rule.kind == UnitKind.FOLDER) != m.entry!!.isDirectory) continue
                if (rule.skipPrefix != null && m.path.name.startsWith(rule.skipPrefix)) continue
                if (rule.requires != null && vfs.stat(m.fill(rule.requires)!!) == null) continue
                out[m.path.value] = rule.gameKey(m)
            }
        }
        return out
    }

    @Test
    fun bundledPatternsFindTheGameKeys() {
        val profile = "8E6B5A20E1DB4D0A9E7B40F1F6C1B2A3"
        val uuid = "a3b2c1f6f1407b9e0a4ddbe1205a6b8e"
        assertEquals(
            mapOf(
                // Eden's newer layout (design §5.5): the unit is the "0" folder, listed before the classic folders.
                "user/save/account/$uuid/0100F2C0115B6000/0" to "0100F2C0115B6000",
                "user/save/device/0100152000022000/0" to "0100152000022000",
                "user/save/0000000000000000/$profile/0100f2c0115b6000" to "0100F2C0115B6000",
            ),
            keys(
                "eden",
                "user/save/0000000000000000/$profile/0100f2c0115b6000/",
                "user/save/device/0100152000022000/0/",
                "user/save/account/$uuid/0100F2C0115B6000/0/",
                "user/other/",
            ),
        )
        val sd = "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000"
        assertEquals(
            mapOf("$sd/title/00040000/00055d00/data" to "0004000000055D00", "$sd/extdata/00000000/0000055D" to "000000000000055D"),
            keys("azahar", "$sd/title/00040000/00055d00/data/00000001/", "$sd/extdata/00000000/0000055D/user/"),
        )
        assertEquals(mapOf("mlc01/usr/save/00050000/101c9400" to "00050000101C9400"), keys("cemu", "mlc01/usr/save/00050000/101c9400/user/"))
        assertEquals(
            mapOf(
                "GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci" to null,
                "GC/MemoryCardA.EUR.raw" to "MemoryCardA.EUR.raw",
                "Wii/title/00010000/524d4745/data" to "00010000524D4745",
            ),
            keys("dolphin", "GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci", "GC/MemoryCardA.EUR.raw", "Wii/title/00010000/524d4745/data/"),
        )
        assertEquals(
            mapOf("memcards/slus-20946.ps2" to "SLUS-20946", "memcards/mcd001.ps2" to "mcd001.ps2", "memcards/Folder/BASLUS-20946" to "BASLUS-20946"),
            keys(
                "armsx2",
                "memcards/slus-20946.ps2", "memcards/mcd001.ps2", "memcards/Folder/_pcsx2_superblock", "memcards/Folder/BASLUS-20946/",
                "memcards/Folder/_pcsx2_index/", // never a save, even as a folder
                "memcards/NotACard/BESLES-50000/", // no superblock: not a folder card
            ),
        )
        // A folder named like a card (NetherSX2 can make one) is not a whole-card file.
        assertEquals(
            mapOf("memcards/Mcd001.ps2" to "Mcd001.ps2", "memcards/Mcd002.ps2" to "Mcd002.ps2"),
            keys("nethersx2", "memcards/Mcd001.ps2", "memcards/Mcd002.ps2", "memcards/memcard1.ps2/"),
        )
        assertEquals(
            mapOf("config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00" to "BLUS30443-SAVE00"),
            keys(
                "aps3e",
                "config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00/PARAM.SFO",
                "config/dev_hdd0/home/00000001/savedata/.backup_BLUS30443-SAVE00/", // RPCS3's working copy
            ),
        )
        assertEquals(
            mapOf("PSP/SAVEDATA/ULUS10041DATA00" to "ULUS10041DATA00"),
            keys("ppsspp", "PSP/SAVEDATA/ULUS10041DATA00/PARAM.SFO", "PSP/SYSTEM/ppsspp.ini"),
        )
        assertEquals(mapOf("Pokemon Platinum.sav" to "Pokemon Platinum"), keys("melonds", "Pokemon Platinum.sav", "Pokemon Platinum.nds", "Zelda.srm"))
        assertEquals(mapOf("A.sav" to "A", "B.srm" to "B"), keys("watermelonds", "A.sav", "B.srm", "A.nds"))
        assertEquals(
            mapOf("memcards/shared_card_1.mcd" to "shared_card_1", "memcards/Final Fantasy VII_1.mcd" to "Final Fantasy VII"),
            keys("duckstation", "memcards/shared_card_1.mcd", "memcards/Final Fantasy VII_1.mcd"),
        )
        assertEquals(
            mapOf("config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00" to "BLUS30443-SAVE00"),
            keys("rpcsx", "config/dev_hdd0/home/00000001/savedata/BLUS30443-SAVE00/PARAM.SFO"),
        )
        assertEquals(
            mapOf("mGBA/Pokemon Emerald.srm" to "Pokemon Emerald", "Zelda.srm" to "Zelda"),
            keys("retroarch", "mGBA/Pokemon Emerald.srm", "Zelda.srm"),
        )
        assertEquals(mapOf("backup/Pokemon Platinum.dsv" to "Pokemon Platinum"), keys("drastic", "backup/Pokemon Platinum.dsv"))
    }

    @Test
    fun titleIdKeysAreSixteenUpperCaseHexDigits() {
        val titleSystems = setOf(GameSystem.SWITCH, GameSystem.N3DS, GameSystem.WIIU, GameSystem.WII)
        val hexKey = Regex("""\{key:hex(16|8)}""")
        val checked = mutableSetOf<String>()
        for (e in catalog.emulators) for (u in e.units) {
            if ((u.system ?: e.systems.single()) !in titleSystems) continue
            val width = hexKey.find(u.pattern)?.groupValues?.get(1)?.toInt() ?: fail("${e.id}: \"${u.pattern}\" has no hex key")
            val key = u.gameKey(PatternMatch(RelPath.ROOT, mapOf("key" to "a".repeat(width)))) ?: fail("${e.id}: \"${u.pattern}\" gives no key")
            assertEquals(GameKeys.titleId16(key), key, "${e.id}: \"${u.pattern}\"")
            checked += e.id
        }
        assertTrue(checked.containsAll(listOf("eden", "citron-neo", "lemon", "azahar-rf", "citra-mmj", "watermelonu", "dolphin")), "$checked")
    }

    @Test
    fun bottleAndSteamRootPatternsFindTheirFolders() {
        val root = tmp.newFolder()
        val dc = "files/usr/home/virtual_containers/1245620/drive_c"
        tree(
            root,
            "$dc/users/steamuser/AppData/Roaming/GSE Saves/1245620/",
            "$dc/users/Public/Documents/Steam/CODEX/335300/",
            "$dc/ProgramData/Steam/Player/335300/",
            "files/usr/home/containers/2/drive_c/",
            "files/imagefs/home/xuser-1/.wine/drive_c/",
            "files/imagefs/home/xuser-abc/",
        )
        // Winlator links the active container as home/xuser (design §5.6: never followed).
        Files.createSymbolicLink(File(root, "files/imagefs/home/xuser").toPath(), File(root, "files/imagefs/home/xuser-1").toPath())
        val vfs = LocalVfs(root)
        fun driveCs(id: String) = entry(id).bottles!!.let { b ->
            b.containers.flatMap { PathPattern.parse(it).match(vfs, RelPath.ROOT) }.map { it.path.resolve(RelPath.of(b.driveC)) }
        }
        assertEquals(listOf(RelPath.of(dc), RelPath.of("files/usr/home/containers/2/drive_c")), driveCs("gamehub-lite"))
        assertEquals(listOf(RelPath.of("files/imagefs/home/xuser-1/.wine/drive_c")), driveCs("winlator-cmod"))

        val driveC = RelPath.of(dc)
        assertEquals(
            listOf(
                "CODEX: users/Public/Documents/Steam/CODEX",
                "GSE (gbe_fork): users/steamuser/AppData/Roaming/GSE Saves",
                "RLD: ProgramData/Steam/Player",
            ),
            catalog.steamEmulatorRoots.flatMap { r ->
                PathPattern.parse(r.pattern).match(vfs, driveC).map { "${r.name}: ${it.path.relativeTo(driveC)}" }
            },
        )
    }

    @Test
    fun unitRulesNameTheirFiles() {
        val vita = entry("vita3k").units.single()
        val m = vita.pathPattern.match(
            LocalVfs(tmp.root.also { File(it, "ux0/user/00/savedata/PCSE00082").mkdirs() }),
            RelPath.ROOT,
        ).single()
        assertEquals(NameSource.PARAM_SFO, vita.name)
        assertEquals(RelPath.of("ux0/app/PCSE00082/sce_sys/param.sfo"), m.fill(vita.nameFile!!))
        assertNull(entry("dolphin").units.first().gameKey(PatternMatch(RelPath.of("GC/USA/Card A/a.gci"), mapOf("file" to "a"))))
        assertEquals(listOf(ConverterIds.SWITCH_EDEN), entry("lemon").units.flatMap { it.converters }.distinct())
        assertEquals(listOf(GameSystem.PS2), entry("play").systems)
    }

    @Test
    fun validateReportsUnsafeOrBrokenData() {
        val eden = entry("eden")
        fun problems(vararg broken: EmulatorEntry) = catalog.copy(emulators = catalog.emulators + broken).validate()
        fun assertProblem(fragment: String, vararg broken: EmulatorEntry) {
            val found = problems(*broken)
            assertTrue(found.any { fragment in it }, "expected \"$fragment\" in $found")
        }

        assertProblem("eden: duplicate id", eden)
        assertProblem("verified", eden.copy(id = "x1", routes = eden.routes.map { it.copy(verified = true) }))
        assertProblem("unknown converter \"switch.yuzu\"", eden.copy(id = "x2", units = eden.units.map { it.copy(converters = listOf("switch.yuzu")) }))
        assertProblem("bad pattern", eden.copy(id = "x3", units = listOf(eden.units.first().copy(pattern = "user/../save"))))
        assertProblem("empty display name", eden.copy(id = "x4", displayName = " "))
        assertProblem("no {key} capture", eden.copy(id = "x5", units = listOf(eden.units.first().copy(pattern = "user/save/{tid:hex16}"))))
        assertProblem("would list a provider folder", eden.copy(id = "x6", units = listOf(eden.units.first().copy(pattern = "{key:hex16}"))))
        assertProblem(
            "SHIZUKU route folders",
            eden.copy(id = "x7", routes = listOf(AccessRoute(RouteKind.SHIZUKU, folders = listOf("Android/data/other.app/files"), verified = false))),
        )
        assertProblem(
            "need a provider authority or a label",
            eden.copy(
                id = "x8",
                packages = listOf(PackageRef("com.example.spoof", shared = true)),
                detect = DetectRule(),
                routes = listOf(AccessRoute(RouteKind.ALL_FILES, folders = listOf("x"), verified = false)),
            ),
        )
        assertProblem("not marked shared everywhere", eden.copy(id = "x9", packages = listOf(PackageRef("org.ppsspp.ppsspp"))))
        assertProblem("doesn't fit", eden.copy(id = "x10", units = listOf(eden.units.first().copy(nameFile = "{title}/x"))))
        assertProblem("locked or unsupported", entry("play").copy(id = "x11", units = eden.units))
        assertProblem("empty warning", eden.copy(id = "x12", warnings = listOf("")))
        // An empty template fills to the data root itself, which would make a "requires" check always pass.
        assertProblem("doesn't fit", eden.copy(id = "x13", units = listOf(eden.units.first().copy(requires = ""))))
        assertProblem("doesn't fit", eden.copy(id = "x14", units = listOf(eden.units.first().copy(name = NameSource.TITLEDB, nameFile = ""))))
        assertEquals(listOf("pcHints[0]: empty field"), catalog.copy(pcHints = listOf(catalog.pcHints.first().copy(tag = ""))).validate())
    }

    @Test
    fun loadIsStrict() {
        assertFailsWith<IllegalArgumentException> { Catalog.load("{}") }
        assertFailsWith<IllegalArgumentException> { Catalog.load("""{"emulators": [], "typo": 1}""") }
        assertFailsWith<IllegalArgumentException> { Catalog.load("not json") }
        val route = """{"kind": "SHIZUKU", "folders": ["Android/data/{pkg}/files"]}"""
        val entry = """{"id": "a", "displayName": "A", "systems": ["PS2"], "packages": [{"id": "a.b"}], "routes": [$route]}"""
        assertFailsWith<IllegalArgumentException>("verified must be explicit") { Catalog.load("""{"emulators": [$entry]}""") }
        assertEquals(emptyList(), Catalog.load("""{"emulators": []}""").emulators)
    }
}
