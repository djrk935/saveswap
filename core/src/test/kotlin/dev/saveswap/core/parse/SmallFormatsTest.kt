package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.le64
import dev.saveswap.core.parse.ParseFixtures.wiiBanner
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WiiBannerTest {
    @Test
    fun readsTheUtf16TitleAfterTheMagic() {
        assertEquals("Super Mario Galaxy", WiiBanner.title(wiiBanner("Super Mario Galaxy")))
        assertEquals("ゼルダの伝説 トワイライトプリンセス", WiiBanner.title(wiiBanner("ゼルダの伝説 トワイライトプリンセス")))
        val full = "N".repeat(32)
        assertEquals(full, WiiBanner.title(wiiBanner(full, description = "Next field")))
        assertEquals("Kirby", WiiBanner.title(wiiBanner("  Kirby ")))
    }

    @Test
    fun refusesWrongMagicShortHeaderOrBlankName() {
        assertNull(WiiBanner.title(wiiBanner("Mario", magic = "WIBX")))
        assertNull(WiiBanner.title(wiiBanner("Mario").copyOf(0x9F)))
        assertEquals("Mario", WiiBanner.title(wiiBanner("Mario").copyOf(0xA0)))
        assertNull(WiiBanner.title(wiiBanner("")))
        assertNull(WiiBanner.title(wiiBanner("   ")))
        assertNull(WiiBanner.title(ByteArray(0)))
    }
}

class RyujinxExtraDataTest {
    @Test
    fun programIdIsTheFirstU64LittleEndian() {
        val extraData = ByteArray(0x200).also { le64(0x0100F2C0115B6000L).copyInto(it) }
        assertEquals("0100F2C0115B6000", RyujinxExtraData.programId(extraData))
        assertEquals("0100F2C0115B6000", RyujinxExtraData.programId(extraData.copyOf(8)))
        assertEquals("8000000000000001", RyujinxExtraData.programId(le64(Long.MIN_VALUE + 1)))
        assertEquals("0000000000000001", RyujinxExtraData.programId(le64(1)))
    }

    @Test
    fun zeroOrShortIsNull() {
        assertNull(RyujinxExtraData.programId(ByteArray(0x200)))
        assertNull(RyujinxExtraData.programId(le64(0x0100F2C0115B6000L).copyOf(7)))
        assertNull(RyujinxExtraData.programId(ByteArray(0)))
    }
}
