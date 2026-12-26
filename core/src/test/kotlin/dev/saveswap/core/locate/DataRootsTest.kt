package dev.saveswap.core.locate

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.locate.LocateKit.entry
import dev.saveswap.core.locate.LocateKit.hex
import dev.saveswap.core.parse.ParseFixtures.profilesDat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataRootsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pkg = "dev.eden.eden_emulator"
    private val eden = entry("eden").forPackage(pkg)

    /** Eden's provider folder: its root is the app's external files folder. */
    private val files = "/storage/emulated/0/Android/data/$pkg/files"
    private val profiles = profilesDat(
        mapOf(0 to (hex("a1b2c3d4e5f60718293a4b5c6d7e8f90") to "Ana"), 1 to (hex("0123456789abcdef1032547698badcfe") to "Ben")),
    )

    /** An Eden provider folder whose config.ini makes profile 1 current and holds [ui] in its [UI] section (no file when null). */
    private fun edenFiles(ui: String?, vararg folders: String, name: String = "files"): Tree {
        val t = Tree(tmp.newFolder(name))
        if (ui != null) t.text("config/config.ini", "[System]\ncurrent_user\\default=false\ncurrent_user=1\n[UI]\n$ui\n")
        folders.forEach { t.dir(it) }
        return t
    }

    private fun locate(t: Tree, base: String? = files) = DataRoots.locate(eden, t.vfs, RelPath.ROOT, base)

    private fun inRoute(path: String) = Place.InRoute(RelPath.of(path))

    @Test
    fun fixedIsTheBaseFolderPlusThePath() {
        val t = Tree(tmp.newFolder("p"))
        val dolphin = DataRoots.locate(entry("dolphin").forPackage("org.dolphinemu.dolphinemu"), t.vfs, RelPath.of("files"), null)
        assertEquals(DataRootResult(inRoute("files"), emptyList()), dolphin)
        val ppsspp = DataRoots.locate(entry("ppsspp").forPackage("org.ppsspp.ppsspp"), t.vfs, RelPath.of("memstick"), "/sdcard/memstick")
        assertEquals(DataRootResult(inRoute("memstick"), emptyList()), ppsspp)
    }

    private val citron = entry("citron-neo").forPackage("org.citron.citron_emu")

    @Test
    fun citronsFixedNandStillGivesItsProfiles() {
        // Citron's Android build has no folder settings: a NAND path in its config.ini changes nothing, current_user still counts.
        val t = Tree(tmp.newFolder("citron"))
        t.text("files/config/config.ini", "[System]\ncurrent_user\\default=false\ncurrent_user=1\n[UI]\nPaths\\nand_directory=/storage/1234-5678/x\n")
        t.file("files/nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r = DataRoots.locate(citron, t.vfs, RelPath.of("files"), null)
        assertEquals(inRoute("files/nand"), r.root)
        assertEquals(emptyList(), r.notes)
        assertEquals(inRoute("files/nand"), r.eden?.nand)
        assertEquals("Ben", r.eden?.current?.name)

        // No settings: the first profile, with a note that names Citron, not Eden.
        val bare = Tree(tmp.newFolder("citron2"))
        bare.file("nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r2 = DataRoots.locate(citron, bare.vfs, RelPath.ROOT, null)
        assertEquals(inRoute("nand"), r2.root)
        assertEquals("Ana", r2.eden?.current?.name)
        assertTrue(r2.notes.single().startsWith("Couldn't read Citron Neo's settings (config/config.ini)"), r2.notes.toString())
    }

    @Test
    fun edenRouteBelowTheVfsRoot() {
        // The Shizuku route: a Vfs on internal storage, Eden's folder as the base.
        val t = Tree(tmp.newFolder("storage"))
        val base = "Android/data/$pkg/files"
        t.text("$base/config/config.ini", "[System]\ncurrent_user\\default=false\ncurrent_user=1\n[UI]\nPaths\\nand_directory=$files/nand\n")
        t.file("$base/nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r = DataRoots.locate(eden, t.vfs, RelPath.of(base), files)
        assertEquals(inRoute("$base/nand"), r.root)
        assertEquals(inRoute("$base/nand"), r.eden?.nand)
        assertEquals("Ben", r.eden?.current?.name)
        assertEquals(emptyList(), r.notes)
    }

    @Test
    fun symlinkedSettingsAreNeverRead() {
        val outside = tmp.newFolder("outside")
        val ini = outside.resolve("config.ini").apply { writeText("[System]\ncurrent_user\\default=false\ncurrent_user=1\n") }
        val dat = outside.resolve("profiles.dat").apply { writeBytes(profiles) }
        val t = Tree(tmp.newFolder("files")).link("config/config.ini", ini).link("nand/${DataRoots.EDEN_PROFILES}", dat)
        val r = locate(t)
        assertEquals(inRoute("nand"), r.root)
        assertEquals(0, r.eden?.currentUser)
        assertNull(r.eden?.profiles)
        assertEquals(2, r.notes.size, r.notes.toString())

        val cfg = tmp.newFolder("cfg").resolve("retroarch.cfg").apply { writeText("savefile_directory = \"/storage/emulated/0/RetroArch/x\"\n") }
        val s = storage(null, name = "linked-storage").dir("RetroArch/x").link("Android/data/com.retroarch.aarch64/files/retroarch.cfg", cfg)
        assertEquals(inRoute("RetroArch/saves"), locateRetroArch(s, s).root)
    }

    @Test
    fun edenSaveFolderSetAndPresent() {
        val t = edenFiles("Paths\\nand_directory=$files/nand\nPaths\\save_directory=$files/saves", "saves")
        t.file("nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r = locate(t)
        assertEquals(inRoute("saves"), r.root)
        assertEquals(emptyList(), r.notes)
        val users = assertNotNull(r.eden)
        assertEquals(inRoute("nand"), users.nand)
        assertEquals(1, users.currentUser)
        assertEquals(listOf("Ana", "Ben"), users.profiles?.map { it.name })
        assertEquals("Ben", users.current?.name)
    }

    @Test
    fun edenSkipsAMissingSaveFolder() {
        val r = locate(edenFiles("Paths\\nand_directory=$files/nand\nPaths\\save_directory=$files/gone", "nand"))
        assertEquals(inRoute("nand"), r.root)
        assertTrue(r.notes.any { "$files/gone" in it && "doesn't exist" in it }, r.notes.toString())

        // Even with a moved NAND: a missing save folder leaves Eden's starting value, <user dir>/nand.
        val moved = edenFiles(
            "Paths\\nand_directory=$files/moved\nPaths\\save_directory=$files/gone", "moved", "nand", name = "files2",
        )
        moved.file("moved/${DataRoots.EDEN_PROFILES}", profiles)
        val r2 = locate(moved)
        assertEquals(inRoute("nand"), r2.root)
        assertEquals(inRoute("moved"), r2.eden?.nand)
        assertEquals("Ben", r2.eden?.current?.name)
    }

    @Test
    fun edenNandFolderOnly() {
        val t = edenFiles("Paths\\nand_directory=$files/Moved NAND\nPaths\\save_directory=", "Moved NAND")
        t.file("Moved NAND/${DataRoots.EDEN_PROFILES}", profiles)
        val r = locate(t)
        assertEquals(inRoute("Moved NAND"), r.root)
        assertEquals(inRoute("Moved NAND"), r.eden?.nand)
        assertEquals("Ben", r.eden?.current?.name)
        assertEquals(emptyList(), r.notes)

        // A configured NAND that is gone: Eden keeps its default NAND.
        val gone = locate(edenFiles("Paths\\nand_directory=$files/gone", name = "files2"))
        assertEquals(inRoute("nand"), gone.root)
        assertEquals(inRoute("nand"), gone.eden?.nand)
        assertTrue(gone.notes.any { "$files/gone" in it }, gone.notes.toString())
    }

    @Test
    fun edenWithoutAReadableConfigUsesTheDefaults() {
        val t = edenFiles(null)
        t.file("nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r = locate(t)
        assertEquals(inRoute("nand"), r.root)
        assertEquals(0, r.eden?.currentUser)
        assertEquals("Ana", r.eden?.current?.name)
        assertTrue(r.notes.single().contains("config/config.ini"), r.notes.toString())

        // A config.ini that is a folder is unreadable too; so is a broken profiles.dat.
        val odd = edenFiles(null, "config/config.ini", name = "files2")
        odd.file("nand/${DataRoots.EDEN_PROFILES}", profiles.copyOf(0x64F))
        val r2 = locate(odd)
        assertEquals(inRoute("nand"), r2.root)
        assertNull(r2.eden?.profiles)
        assertNull(r2.eden?.current)
        assertEquals(2, r2.notes.size, r2.notes.toString())
    }

    @Test
    fun edenFolderOutsideTheRouteIsElsewhere() {
        val t = edenFiles("Paths\\nand_directory=$files/nand\nPaths\\save_directory=/storage/1234-5678/Eden Saves/")
        t.file("nand/${DataRoots.EDEN_PROFILES}", profiles)
        val r = locate(t)
        assertEquals(Place.Elsewhere("/storage/1234-5678/Eden Saves"), r.root)
        assertEquals("Ben", r.eden?.current?.name)
        assertEquals(emptyList(), r.notes)

        // profiles.dat lives in the NAND: when that is elsewhere, the current profile is unknown here.
        val r2 = locate(edenFiles("Paths\\nand_directory=/storage/1234-5678/EdenNand", name = "files2"))
        assertEquals(Place.Elsewhere("/storage/1234-5678/EdenNand"), r2.root)
        assertEquals(Place.Elsewhere("/storage/1234-5678/EdenNand"), r2.eden?.nand)
        assertNull(r2.eden?.profiles)
        assertTrue(r2.notes.any { "/storage/1234-5678/EdenNand" in it }, r2.notes.toString())
    }

    @Test
    fun edenPathAliasesAndSlashesAreNormalised() {
        val prefixes = listOf("/sdcard", "/storage/self/primary", "/mnt/sdcard", "/storage/emulated/0")
        for ((i, prefix) in prefixes.withIndex()) {
            val t = edenFiles("Paths\\save_directory=$prefix/Android/data/$pkg/files//saves/", "saves", name = "f$i")
            assertEquals(inRoute("saves"), locate(t).root, prefix)
        }
        val t = edenFiles("Paths\\save_directory=$files/saves", "saves", name = "base-alias")
        assertEquals(inRoute("saves"), locate(t, base = "/sdcard/Android/data/$pkg/files/").root)
        // A sibling whose name only starts like the base is outside it.
        val sibling = edenFiles("Paths\\save_directory=${files}2/saves", name = "sibling")
        assertEquals(Place.Elsewhere("${files}2/saves"), locate(sibling).root)
    }

    @Test
    fun edenNeedsTheBaseAbsolutePathAndRefusesDotSegments() {
        // Eden always writes its NAND path; without the base's absolute path it can't be mapped into the route.
        val unknown = locate(edenFiles("Paths\\nand_directory=$files/nand", "nand"), base = null)
        assertEquals(Place.Elsewhere("$files/nand"), unknown.root)

        for ((i, bad) in listOf("$files/nand/../../../../Download", "saves", "$files/./saves").withIndex()) {
            val r = locate(edenFiles("Paths\\save_directory=$bad", "nand", "saves", name = "bad$i"))
            assertEquals(inRoute("nand"), r.root, bad)
            assertTrue(r.notes.any { "isn't a plain absolute path" in it }, r.notes.toString())
        }
        assertFailsWith<IllegalArgumentException> { locate(edenFiles(null, name = "x"), base = "relative/base") }
    }

    private val retroArch = entry("retroarch").forPackage("com.retroarch.aarch64")

    /** Internal storage holding RetroArch's folder and, unless null, its retroarch.cfg. */
    private fun storage(cfg: String?, name: String = "storage"): Tree {
        val t = Tree(tmp.newFolder(name)).dir("RetroArch/saves")
        if (cfg != null) t.text("Android/data/com.retroarch.aarch64/files/retroarch.cfg", cfg)
        return t
    }

    private fun locateRetroArch(t: Tree?, route: Tree) =
        DataRoots.locate(retroArch, route.vfs, RelPath.of("RetroArch"), "/storage/emulated/0/RetroArch", internal = t?.vfs)

    @Test
    fun retroArchSaveFolderFromItsConfig() {
        val t = storage("video_driver = \"vulkan\"\nsavefile_directory = \"/storage/emulated/0/RetroArch/saves/custom/\"\n")
        t.dir("RetroArch/saves/custom")
        assertEquals(DataRootResult(inRoute("RetroArch/saves/custom"), emptyList()), locateRetroArch(t, t))

        // RetroArch ignores a save folder that doesn't exist.
        val gone = storage("savefile_directory = \"/storage/emulated/0/RetroArch/gone\"\n", name = "storage3")
        val r = locateRetroArch(gone, gone)
        assertEquals(inRoute("RetroArch/saves"), r.root)
        assertTrue(r.notes.single().contains("/storage/emulated/0/RetroArch/gone"), r.notes.toString())

        val outside = storage("savefile_directory = \"/sdcard/Saves\"\n", name = "storage2")
        assertEquals(Place.Elsewhere("/storage/emulated/0/Saves"), locateRetroArch(outside, outside).root)
    }

    @Test
    fun retroArchSavingNextToTheGamesHasNoSaveFolder() {
        // RetroArch then ignores savefile_directory: this route holds no data root, only the note that says why.
        val on = storage("savefile_directory = \"/storage/emulated/0/RetroArch/saves/custom\"\nsavefiles_in_content_dir = \"true\"\n")
        on.dir("RetroArch/saves/custom")
        val r = locateRetroArch(on, on)
        assertTrue(r.unused)
        assertTrue(r.notes.single().endsWith("Add your ROM folders."), r.notes.toString())

        // Off, the save folder counts as before.
        val off = storage("savefile_directory = \"/storage/emulated/0/RetroArch/saves/custom\"\nsavefiles_in_content_dir = \"false\"\n", name = "off")
        off.dir("RetroArch/saves/custom")
        assertEquals(DataRootResult(inRoute("RetroArch/saves/custom"), emptyList()), locateRetroArch(off, off))
    }

    @Test
    fun retroArchDefaultOrEmptyMeansUnset() {
        for ((i, value) in listOf("\"default\"", "\"\"", "").withIndex()) {
            val t = storage("savefile_directory = $value\n", name = "s$i")
            assertEquals(DataRootResult(inRoute("RetroArch/saves"), emptyList()), locateRetroArch(t, t), value)
        }
        // "default" counts only in lower case; "DEFAULT" is a relative path, which RetroArch can't use either.
        val upper = storage("savefile_directory = \"DEFAULT\"\n", name = "upper")
        val r = locateRetroArch(upper, upper)
        assertEquals(inRoute("RetroArch/saves"), r.root)
        assertTrue(r.notes.single().contains("isn't a plain absolute path"), r.notes.toString())
    }

    @Test
    fun retroArchUnreadableConfigMeansTheDefault() {
        val route = storage(null)
        for (internal in listOf(null, route)) {
            val r = locateRetroArch(internal, route)
            assertEquals(inRoute("RetroArch/saves"), r.root)
            assertTrue(r.notes.single().contains("retroarch.cfg"), r.notes.toString())
        }
        assertFailsWith<IllegalArgumentException> {
            DataRoots.locate(entry("retroarch"), route.vfs, RelPath.of("RetroArch"), null, route.vfs)
        }
    }
}
