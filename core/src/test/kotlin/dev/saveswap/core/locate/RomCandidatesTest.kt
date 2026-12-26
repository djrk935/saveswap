package dev.saveswap.core.locate

import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.GameSystem
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RomCandidatesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun lines(list: RomList) = list.roms.map { "${it.path} | ${it.gameKey}" }

    @Test
    fun dsRoms() {
        val t = Tree(tmp.newFolder())
            .file("roms/Pokemon Platinum.nds").file("roms/Pokemon Platinum.sav").file("roms/Mario.NDS")
            .file("roms/.hidden.nds").dir("roms/folder.nds")
        assertEquals(
            listOf("roms/Mario.NDS | Mario", "roms/Pokemon Platinum.nds | Pokemon Platinum"),
            lines(RomCandidates.list(t.vfs, RelPath.of("roms"), GameSystem.NDS)),
        )
    }

    @Test
    fun ps1DiscImagesAndLooseBins() {
        val t = Tree(tmp.newFolder())
            .file("Crash.cue").file("Crash.bin")
            .file("FF7 (Disc 1).chd").file("FF7.m3u")
            .file("Spyro.bin")
            .file("Tekken.cue").file("Tekken (Track 1).bin").file("Tekken (Track 2).bin")
            .file("Vib.pbp").file("Ape.iso").file("cover.png")
        assertEquals(
            listOf(
                "Ape.iso | Ape", "Crash.cue | Crash", "FF7 (Disc 1).chd | FF7 (Disc 1)", "FF7.m3u | FF7",
                "Spyro.bin | Spyro", "Tekken.cue | Tekken", "Vib.pbp | Vib",
            ),
            lines(RomCandidates.list(t.vfs, RelPath.ROOT, GameSystem.PS1)),
        )
    }

    @Test
    fun retroArchTakesAnyFileButSavesAndExtras() {
        val t = Tree(tmp.newFolder())
            .file("Pokemon Emerald.gba").file("Pokemon Emerald.srm").file("Pokemon Emerald.state").file("Pokemon Emerald.state1")
            .file("Pokemon Emerald.state.auto").file("Sonic.zip").file("readme.txt").file("box.PNG").file("core.opt")
            .file("Tetris.gb").dir("Folder.gba")
        assertEquals(
            listOf("Pokemon Emerald.gba | Pokemon Emerald", "Sonic.zip | Sonic", "Tetris.gb | Tetris"),
            lines(RomCandidates.list(t.vfs, RelPath.ROOT, GameSystem.MULTI)),
        )
    }

    @Test
    fun capsLinksAndOtherSystems() {
        val outside = tmp.newFolder("outside").resolve("Linked.nds").apply { writeBytes(byteArrayOf(1)) }
        val t = Tree(tmp.newFolder()).file("A.nds").file("B.nds").file("C.nds").link("D.nds", outside)
        val few = RomCandidates.list(t.vfs, RelPath.ROOT, GameSystem.NDS, max = 2)
        assertEquals(listOf("A.nds | A", "B.nds | B"), lines(few))
        assertTrue(few.capped)
        val all = RomCandidates.list(t.vfs, RelPath.ROOT, GameSystem.NDS)
        assertEquals(listOf("A.nds | A", "B.nds | B", "C.nds | C"), lines(all))
        assertFalse(all.capped)
        assertFailsWith<IllegalArgumentException> { RomCandidates.list(t.vfs, RelPath.ROOT, GameSystem.PS2) }
    }
}
