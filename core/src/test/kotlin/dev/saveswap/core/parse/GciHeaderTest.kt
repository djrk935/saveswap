package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.gci
import dev.saveswap.core.parse.ParseFixtures.patch
import dev.saveswap.core.parse.ParseFixtures.shiftJis
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GciHeaderTest {
    @Test
    fun readsIdentityAndComments() {
        val h = assertNotNull(GciHeader.parse(gci()))
        assertEquals("GALE", h.gameCode)
        assertEquals("01", h.makerCode)
        assertEquals("GALE01", h.gameKey)
        assertEquals("SuperSmashBros0110290334", h.fileName)
        assertEquals(1, h.blockCount)
        assertEquals(0x2040L, h.expectedSize)
        assertEquals("Super Smash Bros. Melee", h.comment1)
        assertEquals("Données de jeu", h.comment2)
    }

    @Test
    fun commentsCanSitInAnyBlock() {
        val bytes = gci(blocks = 3, commentsAddress = 0x4010, comment1 = "Block three", comment2 = "Second line")
        val h = assertNotNull(GciHeader.parse(bytes))
        assertEquals(3, h.blockCount)
        assertEquals(0x6040L, h.expectedSize)
        assertEquals("Block three", h.comment1)
        assertEquals("Second line", h.comment2)
    }

    @Test
    fun japaneseSavesUseShiftJis() {
        val title = "大乱闘スマッシュブラザーズＤＸ"
        val bytes = gci(gameCode = "GALJ", fileName = "スマブラ", comment1 = title, comment2 = "ゲームデータ", charset = shiftJis)
        val h = assertNotNull(GciHeader.parse(bytes))
        assertEquals("GALJ01", h.gameKey)
        assertEquals("スマブラ", h.fileName)
        assertEquals(title, h.comment1)
        assertEquals("ゲームデータ", h.comment2)
    }

    @Test
    fun missingOrOutOfRangeCommentsAreNull() {
        for (address in listOf(0xFFFFFFFFL, 0x2000L - 0x3F, 0x2000L, 0x7FFFFFFFL)) {
            val h = assertNotNull(GciHeader.parse(gci(commentsAddress = address)), "address $address")
            assertNull(h.comment1)
            assertNull(h.comment2)
            assertEquals("GALE01", h.gameKey)
        }
        val lastFit = assertNotNull(GciHeader.parse(gci(commentsAddress = 0x2000L - 0x40, comment1 = "End")))
        assertEquals("End", lastFit.comment1)
    }

    @Test
    fun fileSizeMustMatchTheBlockCount() {
        val good = gci(blocks = 2)
        assertNull(GciHeader.parse(good + byteArrayOf(0)))
        assertNull(GciHeader.parse(good.copyOf(good.size - 1)))
        assertNull(GciHeader.parse(good.copyOf(0x40 + 0x2000)))
        assertNull(GciHeader.parse(good.copyOf(0x3F)))
        assertNull(GciHeader.parse(ByteArray(0)))
    }

    @Test
    fun blockCountMustBeOneTo2043() {
        assertNull(GciHeader.parse(gci(blocks = 0)))
        assertNotNull(GciHeader.parse(gci(blocks = 2043)))
        assertNull(GciHeader.parse(gci(blocks = 2044)))
    }

    @Test
    fun codesMustBeUpperCaseAlphanumeric() {
        assertNull(GciHeader.parse(gci(gameCode = "gale")))
        assertNull(GciHeader.parse(gci(maker = " 1")))
        assertNull(GciHeader.parse(gci(gameCode = "GA/E")))
        assertNull(GciHeader.parse(gci().patch(0, byteArrayOf(-1, -1, -1, -1))))
        assertNotNull(GciHeader.parse(gci(gameCode = "G2ME", maker = "8P")))
    }
}
