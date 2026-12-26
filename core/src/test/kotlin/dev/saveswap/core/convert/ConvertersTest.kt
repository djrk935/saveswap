package dev.saveswap.core.convert

import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ConvertersTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun everyIdHasExactlyOneConverterAndEveryCatalogIdIsKnown() {
        assertEquals(ConverterIds.ALL.sorted(), Converters.all.map { it.id }.sorted())
        for (id in ConverterIds.ALL) assertEquals(id, Converters.byId(id)!!.id)
        val used = Catalog.bundled().emulators.flatMap { e -> e.units.flatMap { it.converters } }.toSet()
        assertTrue(used.isNotEmpty())
        assertEquals(emptySet(), used - ConverterIds.ALL.toSet())
    }

    @Test
    fun aRecognisedPickIsPlannedAndARefusedOneSaysWhy() {
        val src = LocalVfs(tmp.newFolder("src"))
        src.writeBytes(RelPath.of("Game.sav"), ByteArray(65536) { 1 })
        src.writeBytes(RelPath.of("Game.txt"), ByteArray(65536) { 1 })
        val target = Target(LocalVfs(tmp.newFolder("data")), "melonds", UnitKind.FILE, RelPath.of("roms/Game.sav"), false, "Game")

        val planned = Converters.plan(Source(src, RelPath.of("Game.sav"), "Game.sav"), target, listOf(ConverterIds.NDS_RAW), "DS")
        assertEquals(ConverterIds.NDS_RAW, planned.detection.converterId)
        assertEquals(listOf(RelPath.of("roms/Game.sav")), planned.plan.writes.map { it.dst })

        val refused = assertFailsWith<ConvertException> {
            Converters.plan(Source(src, RelPath.of("Game.txt"), "Game.txt"), target, listOf(ConverterIds.NDS_RAW), "DS")
        }
        assertTrue("doesn't look like" !in refused.message!!, refused.message) // the converter's own reason reaches the user
    }

    @Test
    fun aPlanThatWorksWithoutADetectionIsNotTrusted() {
        val src = LocalVfs(tmp.newFolder("src"))
        src.writeBytes(RelPath.of("x.bin"), byteArrayOf(1))
        val target = Target(LocalVfs(tmp.newFolder("data")), "e", UnitKind.FILE, RelPath.of("x.bin"), false, null)
        val lenient = object : Converter {
            override val id = "test.lenient"

            override fun detect(source: Source): Detection? = null

            override fun plan(source: Source, target: Target) = Plans.filePlan(target, Content.Bytes(byteArrayOf(1)))
        }
        val pick = Source(src, RelPath.of("x.bin"), "x.bin")

        val refused = assertFailsWith<ConvertException> { Converters.plan(pick, target, listOf(lenient), "PS1") }
        assertEquals("x.bin doesn't look like a PS1 save SaveSwap can use here", refused.message)
        assertFailsWith<IllegalArgumentException> { Converters.plan(pick, target, listOf("nope"), "PS1") }
    }
}
