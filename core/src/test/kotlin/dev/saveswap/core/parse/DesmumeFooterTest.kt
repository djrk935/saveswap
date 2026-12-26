package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.le32
import dev.saveswap.core.parse.ParseFixtures.patch
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesmumeFooterTest {
    private val text = "|<--Snip above here to create a raw sav by excluding this DeSmuME savedata footer:".toByteArray()
    private val cookie = "|-DESMUME SAVE-|".toByteArray()

    @Test
    fun roundTripsTheCommonSaveSizes() {
        for ((size, addr) in listOf(512 to 1, 8 * 1024 to 2, 64 * 1024 to 2, 512 * 1024 to 3)) {
            val raw = Random(size).nextBytes(size)
            val footer = DesmumeFooter.build(raw, 0)
            assertEquals(122, footer.size)
            assertContentEquals(text, footer.copyOf(82))
            assertContentEquals(cookie, footer.copyOfRange(106, 122))
            val dsv = raw + footer
            assertEquals(size, DesmumeFooter.rawLength(dsv), "size $size")
            assertEquals(DesmumeFooter.Footer(size, size, 0, addr, size), DesmumeFooter.parse(dsv))
            assertContentEquals(raw, dsv.copyOf(DesmumeFooter.rawLength(dsv)!!))
        }
    }

    @Test
    fun fieldsAreInDesmumeOrder() {
        val footer = DesmumeFooter.build(ByteArray(8192), 3)
        val f = ByteBuffer.wrap(footer, 82, 24).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(8192, 8192, 3, 2, 8192, 0), List(6) { f.int })
    }

    @Test
    fun readsAFooterDesmumeWroteWithPadding() {
        // ensure(): size = bytes actually written, padSize = the standard size it padded to, type = index + 1.
        val footer = ByteBuffer.allocate(122).order(ByteOrder.LITTLE_ENDIAN)
            .put(text).putInt(300).putInt(512).putInt(1).putInt(1).putInt(512).putInt(0).put(cookie).array()
        val dsv = ByteArray(512) { 0xFF.toByte() } + footer
        assertEquals(DesmumeFooter.Footer(300, 512, 1, 1, 512), DesmumeFooter.parse(dsv))
        assertEquals(512, DesmumeFooter.rawLength(dsv))
    }

    @Test
    fun refusesAnythingButAWellFormedFooter() {
        val good = ByteArray(512) + DesmumeFooter.build(ByteArray(512), 0)
        val footerAt = good.size - 122
        assertNull(DesmumeFooter.rawLength(ByteArray(512)), "raw save, no footer")
        assertNull(DesmumeFooter.rawLength(good.patch(good.size - 1, byteArrayOf('x'.code.toByte()))), "cookie")
        assertNull(DesmumeFooter.rawLength(good.patch(footerAt + 3, byteArrayOf('x'.code.toByte()))), "text")
        assertNull(DesmumeFooter.rawLength(good.patch(footerAt + 82 + 20, le32(1))), "version")
        assertNull(DesmumeFooter.rawLength(good.patch(footerAt + 82 + 4, le32(511))), "padSize")
        assertNull(DesmumeFooter.parse(good.patch(footerAt + 82, le32(-1))), "size above Int range")
        assertNull(DesmumeFooter.rawLength(good + byteArrayOf(0)), "trailing byte")
        assertNull(DesmumeFooter.rawLength(good.copyOfRange(1, good.size)), "short raw part")
        for (n in 0 until 122) assertNull(DesmumeFooter.parse(good.copyOfRange(good.size - n, good.size)))
        assertEquals(0, DesmumeFooter.rawLength(DesmumeFooter.build(ByteArray(0), 0)))
    }

    @Test
    fun addressSizeBySaveSize() {
        assertEquals(1, DesmumeFooter.addrSizeFor(0))
        assertEquals(1, DesmumeFooter.addrSizeFor(512))
        assertEquals(2, DesmumeFooter.addrSizeFor(513))
        assertEquals(2, DesmumeFooter.addrSizeFor(32 * 1024))
        assertEquals(2, DesmumeFooter.addrSizeFor(64 * 1024))
        assertEquals(3, DesmumeFooter.addrSizeFor(64 * 1024 + 1))
        assertEquals(3, DesmumeFooter.addrSizeFor(256 * 1024))
        assertEquals(3, DesmumeFooter.addrSizeFor(8 * 1024 * 1024))
    }
}
