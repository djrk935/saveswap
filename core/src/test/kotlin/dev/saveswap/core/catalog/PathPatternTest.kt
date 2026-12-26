package dev.saveswap.core.catalog

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathPatternTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root: File get() = File(tmp.root, "root")

    /**
     * Creates each path under [root]: a trailing '/' makes a folder, anything else a small file.
     * No two names may differ only by case: the temp folder can be case-insensitive (macOS).
     */
    private fun tree(vararg paths: String): LocalVfs {
        root.mkdirs()
        for (p in paths) {
            val f = File(root, p.removeSuffix("/"))
            if (p.endsWith("/")) f.mkdirs() else { f.parentFile.mkdirs(); f.writeText("x") }
        }
        return LocalVfs(root)
    }

    private fun found(pattern: String, vfs: Vfs, base: String = ""): Set<String> =
        PathPattern.parse(pattern).match(vfs, RelPath.of(base)).map { it.path.value }.toSet()

    @Test
    fun typedCaptures() {
        val names = listOf(
            "0100F2C0115B6000", "0100f2c0115b6001", "0100F2C0115B600", "0100F2C0115B600G",
            "00055d00", "abc", "335300", "SLUS-21274", "slps-25001", "SLUS-2127", "Mcd001",
        )
        val vfs = tree(*names.map { "d/$it/" }.toTypedArray())
        fun d(vararg n: String) = n.map { "d/$it" }.toSet()

        assertEquals(d("0100F2C0115B6000", "0100f2c0115b6001"), found("d/{x:hex16}", vfs))
        assertEquals(d("00055d00"), found("d/{x:hex8}", vfs))
        assertEquals(
            d("0100F2C0115B6000", "0100f2c0115b6001", "0100F2C0115B600", "00055d00", "abc", "335300"),
            found("d/{x:hex}", vfs),
        )
        assertEquals(d("335300"), found("d/{x:digits}", vfs))
        assertEquals(d("SLUS-21274", "slps-25001"), found("d/{x:serial}", vfs))
        assertEquals(d(*names.toTypedArray()), found("d/{x}", vfs))
        assertEquals(d(*names.toTypedArray()), found("d/*", vfs))

        val m = PathPattern.parse("d/{key:hex16}").match(vfs, RelPath.ROOT)
        assertEquals(listOf("0100F2C0115B6000", "0100f2c0115b6001"), m.map { it.captures.getValue("key") })
        assertTrue(m.all { it.entry!!.isDirectory })
    }

    @Test
    fun prefixAndSuffixCapturesIgnoreCaseButKeepTheCapturedCase() {
        val vfs = tree(
            "nds/Pokemon.sav", "nds/Zelda.SAV", "nds/.sav", "nds/Pokemon.sav.bak", "nds/notes.txt",
            "mc/Mcd001.ps2", "mc/mcd002.PS2", "mc/McdX.ps2", "mc/Mcd.ps2",
            "pcards/Final Fantasy VII_1.mcd", "pcards/shared_card_1.mcd", "pcards/_1.mcd", "pcards/Game_2.mcd",
        )
        val sav = PathPattern.parse("nds/{rom}.sav").match(vfs, RelPath.ROOT)
        assertEquals(mapOf("nds/Pokemon.sav" to "Pokemon", "nds/Zelda.SAV" to "Zelda"), sav.associate { it.path.value to it.captures.getValue("rom") })

        val cards = PathPattern.parse("mc/Mcd{n:digits}.ps2").match(vfs, RelPath.ROOT)
        assertEquals(mapOf("mc/Mcd001.ps2" to "001", "mc/mcd002.PS2" to "002"), cards.associate { it.path.value to it.captures.getValue("n") })

        assertEquals(
            setOf("pcards/Final Fantasy VII_1.mcd", "pcards/shared_card_1.mcd"),
            found("pcards/{title}_1.mcd", vfs),
        )
    }

    @Test
    fun neverMatchesOrWalksThroughSymlinks() {
        val outside = tmp.newFolder("outside")
        File(outside, "core").mkdirs()
        File(outside, "core/stolen.srm").writeText("x")
        File(outside, "secret.srm").writeText("x")
        val vfs = tree("saves/real/game.srm")
        Files.createSymbolicLink(File(root, "saves/link").toPath(), File(outside, "core").toPath())
        Files.createSymbolicLink(File(root, "saves/real/linked.srm").toPath(), File(outside, "secret.srm").toPath())

        assertEquals(setOf("saves/real/game.srm"), found("saves/{core}/{key}.srm", vfs))
        assertEquals(setOf("saves/real/game.srm"), found("{core}/{key}.srm", vfs, base = "saves"))
        assertEquals(emptySet(), found("saves/link/{key}.srm", vfs)) // literal step onto a link
        assertEquals(emptySet(), found("{key}.srm", vfs, base = "saves/link")) // base is a link
        assertEquals(emptySet(), found("saves/real/linked.srm", vfs)) // literal last step onto a link
    }

    /** Fails the test when a literal parent is listed; everything else goes to [inner]. */
    private class NoListVfs(private val inner: Vfs, private val forbidden: Set<String>) : Vfs by inner {
        val listed = mutableListOf<String>()

        override fun list(dir: RelPath): List<Entry> {
            if (dir.value in forbidden) throw AssertionError("listed the literal parent \"${dir.value}\"")
            listed += dir.value
            return inner.list(dir)
        }
    }

    @Test
    fun literalSegmentsAreReachedWithStatNotListing() {
        val profile = "8E6B5A20E1DB4D0A9E7B40F1F6C1B2A3"
        val local = tree(
            "user/save/0000000000000000/$profile/0100F2C0115B6000/save.bin",
            "user/save/0000000000000000/$profile/0100152000022000/save.bin",
            "user/other/",
            "system/",
        )
        val vfs = NoListVfs(local, forbidden = setOf("", "user", "user/save"))
        val matches = PathPattern.parse("user/save/0000000000000000/{profile:hex}/{key:hex16}").match(vfs, RelPath.ROOT)

        assertEquals(listOf("0100152000022000", "0100F2C0115B6000"), matches.map { it.captures.getValue("key") })
        assertEquals(listOf("user/save/0000000000000000", "user/save/0000000000000000/$profile"), vfs.listed)
        // An all-literal pattern lists nothing at all.
        assertEquals(1, PathPattern.parse("user/save/0000000000000000/$profile/0100F2C0115B6000/save.bin").match(vfs, RelPath.ROOT).size)
        assertEquals(2, vfs.listed.size)
    }

    @Test
    fun theCapStopsTheWalkAndStarCapturesNothing() {
        val vfs = NoListVfs(tree("a/x/1.sav", "a/x/2.sav", "a/y/3.sav"), forbidden = setOf("a/y"))
        val m = PathPattern.parse("a/*/{rom}.sav").match(vfs, RelPath.ROOT, maxMatches = 2)
        assertEquals(listOf("a/x/1.sav", "a/x/2.sav"), m.map { it.path.value })
        assertEquals(listOf(mapOf("rom" to "1"), mapOf("rom" to "2")), m.map { it.captures })
        assertEquals(listOf("rom"), PathPattern.parse("a/*/{rom}.sav").captureNames)
    }

    @Test
    fun capsTheNumberOfMatchesAndToleratesAMissingBase() {
        val vfs = tree("d/a.sav", "d/b.sav", "d/c.sav", "d/e.sav", "file")
        assertEquals(listOf("d/a.sav", "d/b.sav"), PathPattern.parse("d/{rom}.sav").match(vfs, RelPath.ROOT, maxMatches = 2).map { it.path.value })
        assertFailsWith<IllegalArgumentException> { PathPattern.parse("d/*").match(vfs, RelPath.ROOT, maxMatches = 0) }
        assertEquals(emptySet(), found("{rom}.sav", vfs, base = "missing"))
        assertEquals(emptySet(), found("{rom}.sav", vfs, base = "file"))
        assertEquals(emptySet(), found("d/{rom}.sav/x", vfs)) // a file can't be walked into
    }

    @Test
    fun rejectsMalformedPatterns() {
        val bad = listOf(
            "", "/a", "a/", "a//b", "..", "a/./b", "a\\b", "a/{x", "a/x}", "{x}{y}", "a/{x:bad}", "{1x}", "{}",
            "{x}/{x}", "a*b", "{x}*", "**", "{x:}", "pre{x}su}f", "{x-y}",
        )
        for (p in bad) assertFailsWith<IllegalArgumentException>("\"$p\"") { PathPattern.parse(p) }
        assertEquals("a/{x:hex16}.sav", PathPattern.parse("a/{x:hex16}.sav").toString())
    }

    @Test
    fun fillsTemplatesFromCaptures() {
        val m = PatternMatch(RelPath.of("a/b"), mapOf("user" to "00000001", "key" to "BLUS30443"))
        assertEquals(RelPath.of("config/00000001/BLUS30443/PARAM.SFO"), m.fill("config/{user}/{key}/PARAM.SFO"))
        assertNull(m.fill("{card}/_pcsx2_superblock"))
        assertNull(m.fill("../{key}"))
    }
}
