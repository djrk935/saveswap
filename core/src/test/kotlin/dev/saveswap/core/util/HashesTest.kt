package dev.saveswap.core.util

import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals

class HashesTest {
    @Test
    fun knownVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashes.sha256("abc".byteInputStream()),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Hashes.sha256(ByteArrayInputStream(ByteArray(0))),
        )
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Hashes.sha1("abc".byteInputStream()))
    }

    @Test
    fun streamsLongerThanOneBuffer() {
        val million = ByteArray(1_000_000) { 'a'.code.toByte() }
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            Hashes.sha256(ByteArrayInputStream(million)),
        )
        assertEquals("34aa973cd4c4daa4f61eeb2bdbad27316534016f", Hashes.sha1(ByteArrayInputStream(million)))
    }

    @Test
    fun hexIsLowerCaseAndKeepsLeadingZeros() {
        assertEquals("00017f80ff", Hashes.toHex(byteArrayOf(0, 1, 0x7f, 0x80.toByte(), 0xff.toByte())))
        assertEquals("", Hashes.toHex(ByteArray(0)))
    }
}
