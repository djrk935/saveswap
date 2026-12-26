package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.gci
import dev.saveswap.core.parse.ParseFixtures.metaXml
import dev.saveswap.core.parse.ParseFixtures.profilesDat
import dev.saveswap.core.parse.ParseFixtures.ps1Card
import dev.saveswap.core.parse.ParseFixtures.psf
import dev.saveswap.core.parse.ParseFixtures.psfArray
import dev.saveswap.core.parse.ParseFixtures.psfInt
import dev.saveswap.core.parse.ParseFixtures.psfString
import dev.saveswap.core.parse.ParseFixtures.wiiBanner
import org.junit.Test
import kotlin.random.Random

/** Untrusted input (safety rule 5): truncated, mutated and random bytes must give null or a value, never an exception. */
class ParserFuzzTest {
    private val random = Random(20261225)

    private val parsers: List<Triple<String, ByteArray, (ByteArray) -> Any?>> = listOf(
        Triple(
            "ParamSfo",
            psf(psfArray("ACCOUNT_ID", ByteArray(16)), psfInt("PARENTAL_LEVEL", 1), psfString("TITLE", "Title", 128)),
            { b: ByteArray -> ParamSfo.parse(b) },
        ),
        Triple(
            "WiiUMeta",
            metaXml("<title_id>0005000010101C00</title_id><shortname_en>A &amp; B</shortname_en><longname_en>L</longname_en>"),
            { b: ByteArray -> WiiUMeta.parse(b) },
        ),
        Triple("EdenProfiles", profilesDat(mapOf(1 to (ByteArray(16) { it.toByte() } to "Eden"))), EdenProfiles::parse),
        Triple("GciHeader", gci(), { b: ByteArray -> GciHeader.parse(b) }),
        Triple("DesmumeFooter.parse", ByteArray(512) + DesmumeFooter.build(ByteArray(512), 0), DesmumeFooter::parse),
        Triple("DesmumeFooter.rawLength", ByteArray(64) + DesmumeFooter.build(ByteArray(64), 0), DesmumeFooter::rawLength),
        Triple("WiiBanner", wiiBanner("Super Mario Galaxy"), WiiBanner::title),
        Triple("RyujinxExtraData", ByteArray(0x200) { 1 }, RyujinxExtraData::programId),
        Triple("Ps1CardFormat.gme", ByteArray(3904) + ps1Card(), { b: ByteArray -> Ps1CardFormat.toRaw("a.gme", b) }),
        Triple("Ps1CardFormat.vgs", ByteArray(64) + ps1Card(), { b: ByteArray -> Ps1CardFormat.toRaw("a.vgs", b) }),
    )

    @Test
    fun truncationsNeverThrow() {
        for ((name, fixture, parse) in parsers) {
            val cuts = if (fixture.size <= 10_000) 0..fixture.size else (0..fixture.size step 997) + (fixture.size - 300..fixture.size)
            for (n in cuts) check(name, fixture.copyOf(n), parse)
        }
    }

    @Test
    fun mutationsNeverThrow() {
        for ((name, fixture, parse) in parsers) {
            repeat(if (fixture.size <= 10_000) 3000 else 300) {
                val bytes = fixture.copyOf()
                repeat(1 + random.nextInt(8)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
                check(name, bytes, parse)
            }
        }
    }

    @Test
    fun randomBytesNeverThrow() {
        val magics = listOf("\u0000PSF", "<menu>", "WIBN", "GALE01", "VgsM", "MC").map { it.toByteArray() }
        for ((name, _, parse) in parsers) {
            repeat(500) {
                val bytes = random.nextBytes(random.nextInt(2048))
                val magic = magics.random(random)
                magic.copyInto(bytes, 0, 0, minOf(bytes.size, magic.size))
                check(name, bytes, parse)
            }
        }
    }

    @Test
    fun randomTextNeverThrows() {
        val alphabet = "[]=\\\"#;:<>|?*/.\t\n\r _-1aZéゼ\u0000\u001F"
        repeat(3000) {
            val text = String(CharArray(random.nextInt(80)) { alphabet[random.nextInt(alphabet.length)] })
            try {
                EdenConfig.from(IniFile.parse(text))
                DuckStationNames.normalize(text)
                DuckStationNames.cardKey(text)
                DuckStationNames.cardKey("$text.mcd")
                WiiUMeta.parse("<menu><title_id>$text</title_id><shortname_en>$text</shortname_en></menu>".toByteArray())
            } catch (e: Exception) {
                throw AssertionError("threw on text \"$text\"", e)
            }
        }
    }

    private fun check(name: String, bytes: ByteArray, parse: (ByteArray) -> Any?) {
        try {
            val _ = parse(bytes)
        } catch (e: Exception) {
            throw AssertionError("$name threw on ${bytes.size} bytes", e)
        }
    }
}
