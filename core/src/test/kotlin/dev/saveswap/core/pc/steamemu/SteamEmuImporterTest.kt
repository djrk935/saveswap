package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.copyFile
import dev.saveswap.core.fs.walkFiles
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SteamEmuImporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val importer = SteamEmuImporter(DESIGN_ROOTS)
    private val codex = "c/drive_c/users/Public/Documents/Steam/CODEX"
    private val target = RelPath.of("$codex/335300")

    private fun put(rel: String, text: String = "x") = File(tmp.root, rel).apply { parentFile.mkdirs(); writeText(text) }

    private fun dir(rel: String) = File(tmp.root, rel).apply { mkdirs() }

    private val srcVfs by lazy { LocalVfs(dir("src")) }
    private val thorVfs by lazy { LocalVfs(dir("thor")) }
    private val bottle by lazy { Bottle(thorVfs, RelPath.of("c/drive_c"), "3939") }

    private fun source(root: String) = Source(srcVfs, RelPath.of(root), root)

    private fun detect(root: String) = importer.detect(source(root))

    private fun plan(root: String, to: RelPath = target, exists: Boolean = true): WritePlan {
        val source = source(root)
        return importer.plan(source, importer.detect(source)!!, bottle, to, exists, "gamehub.lite")
    }

    /** Runs a plan the way the pipeline does: deletes, then folders, then files. */
    private fun apply(plan: WritePlan) {
        val vfs = plan.target.vfs
        plan.deletes.forEach(vfs::delete)
        plan.mkdirs.forEach(vfs::mkdirs)
        for (w in plan.writes) {
            val from = w.content as Content.FromSource
            copyFile(from.vfs, from.path, vfs, w.dst)
        }
    }

    private fun unitFiles(unit: RelPath) = thorVfs.walkFiles(unit).map { it.path.relativeTo(unit).value }.toSet()

    @Test
    fun detectsEachSourceShape() {
        put("src/pick/335300/remote/DS2SOFS0000.sl2", "abc")
        put("src/zip/335300/remote/a")
        put("src/335300/335300/remote/a")
        put("src/mac/__MACOSX/335300/._a")
        put("src/mac/.DS_Store")
        put("src/mac/335300/a")
        put("src/docs/Documents/Steam/CODEX/335300/remote/a")
        put("src/docs/Documents/My Games/Foo/123456/x")
        put("src/gse/GSE Saves/1145360/remote/a")
        put("src/gse/GSE Saves/settings/configs.user.ini")
        put("src/of/OnlineFix/1174180/Saves/a")
        put("src/pd/ProgramData/Steam/STEAMRIP/335300/stats.bin")
        put("src/rip/STEAMRIP/335300/stats.bin")

        assertEquals(SteamEmuSource("335300", RelPath.of("pick/335300"), null, 1, 3L), detect("pick/335300"))
        assertEquals(RelPath.of("zip/335300"), detect("zip")?.folder)
        assertEquals(RelPath.of("335300/335300"), detect("335300")?.folder)
        assertEquals(RelPath.of("mac/335300"), detect("mac")?.folder)
        assertEquals(
            SteamEmuSource("335300", RelPath.of("docs/Documents/Steam/CODEX/335300"), "users/Public/Documents/Steam/CODEX", 1, 1L),
            detect("docs"),
        )
        assertEquals("users/{user}/AppData/Roaming/GSE Saves", detect("gse")?.rootPattern)
        assertEquals("users/{user}/AppData/Roaming/GSE Saves", detect("gse/GSE Saves")?.rootPattern)
        assertEquals("users/Public/Documents/OnlineFix", detect("of")?.rootPattern)
        assertEquals("1174180", detect("of")?.appId)
        assertEquals("ProgramData/Steam/*", detect("pd")?.rootPattern)
        assertEquals(RelPath.of("rip/STEAMRIP/335300"), detect("rip/STEAMRIP")?.folder)
    }

    @Test
    fun theRootHintIsTheLongestMatchingRoot() {
        put("src/roaming/Users/JohnDoe/AppData/Roaming/Steam/CODEX/582010/remote/a")
        put("src/public/Users/Public/Documents/Steam/CODEX/1245620/remote/a")
        put("src/bare/CODEX/1245620/remote/a")

        // Both CODEX roots end in Steam/CODEX; "add" must not offer the Public one for an AppData save.
        assertEquals("users/{user}/AppData/Roaming/Steam/CODEX", detect("roaming")?.rootPattern)
        assertEquals("users/Public/Documents/Steam/CODEX", detect("public")?.rootPattern)
        assertEquals("users/Public/Documents/Steam/CODEX", detect("bare")?.rootPattern) // a tie goes to the earlier root
    }

    @Test
    fun anythingElseIsNotRecognised() {
        put("src/two/CODEX/111111/a")
        put("src/two/CODEX/222222/b")
        put("src/rand/foo/bar.txt")
        put("src/file.sav")
        put("src/my/335300/a")
        put("src/my/readme.txt")
        put("src/ud/Steam/userdata/12345678/335300/remote/a")
        put("src/rip/STEAMRIP/335300/stats.bin")

        for (root in listOf("two/CODEX", "two", "rand", "file.sav", "my", "ud", "rip", "missing")) {
            assertNull(detect(root), root)
        }
    }

    @Test
    fun replaceWritesEverySourceFileAndDeletesStaleFilesInTheUnitOnly() {
        put("thor/$codex/335300/remote/old.sav", "old")
        put("thor/$codex/335300/keep.ini", "v1")
        put("thor/$codex/335300/stale.txt")
        put("thor/$codex/335300/remote/gone/x.bin")
        put("thor/$codex/570/remote/other.sav", "other game")
        put("src/pick/335300/keep.ini", "v2")
        put("src/pick/335300/remote/new.sav", "new")

        val plan = plan("pick/335300")

        assertEquals(UnitKind.FOLDER, plan.target.kind)
        assertEquals(BackupScope.WHOLE_UNIT, plan.target.backupScope)
        assertEquals(target, plan.target.path)
        assertTrue(plan.target.exists)
        assertEquals("335300", plan.target.gameKey)
        assertEquals("gamehub.lite", plan.target.emulatorId)
        assertTrue(plan.target.vfs === thorVfs)
        assertEquals(setOf("keep.ini", "remote/new.sav"), plan.writes.map { it.dst.relativeTo(target).value }.toSet())
        assertEquals(setOf("stale.txt", "remote/old.sav", "remote/gone/x.bin"), plan.deletes.map { it.relativeTo(target).value }.toSet())
        // The unit as previewed: the write walks it again and refuses if it changed since.
        assertEquals(
            setOf("remote/", "remote/old.sav", "keep.ini", "stale.txt", "remote/gone/", "remote/gone/x.bin").map { "$target/$it" }.toSet(),
            plan.unitEntries,
        )
        assertEquals(emptyList(), plan.warnings)
        assertFalse(plan.needsSecondConfirm)
        plan.validate()

        apply(plan)
        assertEquals(setOf("keep.ini", "remote/new.sav"), unitFiles(target))
        assertEquals("v2", File(tmp.root, "thor/$codex/335300/keep.ini").readText())
        assertEquals("other game", File(tmp.root, "thor/$codex/570/remote/other.sav").readText())
    }

    @Test
    fun theTargetNamesTheDataRootTheBottleIsIn() {
        put("thor/$codex/335300/a")
        put("src/pick/335300/a")
        val source = source("pick/335300")
        val root = "/storage/emulated/0/Android/data/gamehub.lite"
        assertEquals(root, importer.plan(source, importer.detect(source)!!, bottle, target, true, "gamehub.lite", root).target.root)
        assertNull(plan("pick/335300").target.root)
    }

    @Test
    fun replaceClearsWhatStandsWhereTheSourceHasTheOtherKind() {
        put("thor/$codex/335300/data/a", "a")
        put("thor/$codex/335300/x", "file")
        put("src/s/335300/data", "now a file")
        put("src/s/335300/x/y", "now a folder")

        val plan = plan("s/335300")

        assertEquals(setOf("data", "x"), plan.deletes.map { it.relativeTo(target).value }.toSet())
        apply(plan)
        assertEquals(setOf("data", "x/y"), unitFiles(target))
        assertEquals("now a file", File(tmp.root, "thor/$codex/335300/data").readText())
    }

    @Test
    fun addCreatesTheUnitAndSaysWhenItsRootIsNew() {
        dir("thor/c/drive_c/users/Public/Documents")
        put("src/zip/335300/remote/DS2SOFS0000.sl2", "save")
        put("src/zip/335300/achievements.ini", "1")

        val plan = plan("zip", exists = false)

        assertFalse(plan.target.exists)
        assertEquals(emptyList(), plan.deletes)
        assertNull(plan.unitEntries)
        assertEquals(listOf(target, target.child("remote")), plan.mkdirs)
        assertTrue(plan.warnings.single().contains("users/Public/Documents/Steam/CODEX"), plan.warnings.toString())
        plan.validate()

        apply(plan)
        assertEquals(setOf("achievements.ini", "remote/DS2SOFS0000.sl2"), unitFiles(target))
    }

    @Test
    fun warnsWhenTheSourceAppIdDiffersFromTheTargetFolder() {
        put("thor/$codex/570/old")
        put("src/pick/335300/a")

        val plan = plan("pick/335300", to = RelPath.of("$codex/570"))

        assertTrue(plan.needsSecondConfirm)
        assertTrue(plan.warnings.single().let { "335300" in it && "570" in it })
        assertEquals("570", plan.target.gameKey)
    }

    @Test
    fun refusesEmptySourcesAndUnsafeTargets() {
        dir("src/empty/335300/remote")
        put("src/pick/335300/a")
        put("thor/$codex/335300/old")
        put("thor/$codex/444444/old")
        Files.createSymbolicLink(File(tmp.root, "thor/$codex/444444/linked").toPath(), dir("elsewhere").toPath())

        assertEquals(0, detect("empty/335300")?.fileCount)
        assertFailsWith<ConvertException> { plan("empty/335300") }
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of("c/elsewhere/335300"), exists = false) }
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of("c/drive_c"), exists = true) }
        assertFailsWith<ConvertException> { plan("pick/335300", exists = false) }
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of("$codex/999999"), exists = true) }
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of("$codex/444444"), exists = true) }

        val self = Source(thorVfs, target, "335300")
        assertFailsWith<ConvertException> { importer.plan(self, importer.detect(self)!!, bottle, target, true, "gamehub.lite") }
    }

    @Test
    fun refusesTargetsThatAreNotOneSaveAndSourcesWithLinks() {
        put("src/pick/335300/a")
        put("thor/$codex/335300/old")
        put("thor/$codex/570/old")

        // A root or a profile folder holds other games' saves: replacing it whole is never one save.
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of(codex), exists = true) }
        assertFailsWith<ConvertException> { plan("pick/335300", to = RelPath.of("c/drive_c/users"), exists = true) }
        // A detection that isn't from this source.
        put("src/other/335300/b")
        assertFailsWith<ConvertException> {
            importer.plan(source("pick/335300"), SteamEmuSource("335300", RelPath.of("other/335300"), null, 1, 1L), bottle, target, true, "gamehub.lite")
        }
        // Skipping a linked file would make replace delete the unit's own copy of it.
        put("src/linked/335300/remote/a")
        Files.createSymbolicLink(File(tmp.root, "src/linked/335300/remote/b").toPath(), put("outside/b").toPath())
        assertEquals(1, detect("linked/335300")?.fileCount)
        assertFailsWith<ConvertException> { plan("linked/335300") }
    }

    @Test
    fun addNeverWritesThroughALinkedProfileFolder() {
        dir("thor/c/drive_c/users/Public")
        Files.createSymbolicLink(File(tmp.root, "thor/c/drive_c/users/Public/Documents").toPath(), dir("android-documents").toPath())
        put("src/pick/335300/a")

        assertFailsWith<ConvertException> { plan("pick/335300", exists = false) }
    }
}
