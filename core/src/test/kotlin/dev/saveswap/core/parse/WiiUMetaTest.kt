package dev.saveswap.core.parse

import dev.saveswap.core.parse.ParseFixtures.metaXml
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WiiUMetaTest {
    private val typical = metaXml(
        """
  <version type="unsignedInt" length="4">33</version>
  <product_code type="string" length="32">WUP-P-ALZE</product_code>
  <title_id type="hexBinary" length="8">00050000101c9500</title_id>
  <longname_ja type="string" length="512">ゼルダの伝説
ブレス オブ ザ ワイルド</longname_ja>
  <longname_en type="string" length="512">The Legend of Zelda
Breath of the Wild</longname_en>
  <shortname_ja type="string" length="256">ゼルダの伝説</shortname_ja>
  <shortname_en type="string" length="256">Zelda &amp; Link &#x00E9;&#233;</shortname_en>
        """,
    )

    @Test
    fun readsTitleIdAndEnglishNames() {
        val meta = assertNotNull(WiiUMeta.parse(typical))
        assertEquals("00050000101C9500", meta.titleId)
        assertEquals("The Legend of Zelda Breath of the Wild", meta.longNameEn)
        assertEquals("Zelda & Link éé", meta.shortNameEn)
    }

    @Test
    fun missingOrEmptyNamesAreNull() {
        val meta = assertNotNull(
            WiiUMeta.parse(
                metaXml(
                    "<title_id type=\"hexBinary\" length=\"8\">0005000010101C00</title_id>\n" +
                        "<shortname_en type=\"string\" length=\"256\"/>\n<longname_en>  </longname_en>",
                ),
            ),
        )
        assertEquals("0005000010101C00", meta.titleId)
        assertNull(meta.shortNameEn)
        assertNull(meta.longNameEn)
    }

    @Test
    fun decodesTheFiveEntitiesAndCharacterReferencesOnly() {
        val meta = assertNotNull(
            WiiUMeta.parse(
                metaXml(
                    "<title_id>0005000010101C00</title_id><shortname_en>" +
                        "&lt;&gt;&amp;&quot;&apos;&#65;&#x42;&bogus;&#xD800;&#0;&#-5;&#x;&</shortname_en>",
                ),
            ),
        )
        assertEquals("<>&\"'AB&bogus;&#xD800;&#0;&#-5;&#x;&", meta.shortNameEn)
    }

    @Test
    fun matchesWholeTagNamesOnly() {
        val meta = assertNotNull(
            WiiUMeta.parse(
                metaXml(
                    "<shortname_enx>wrong</shortname_enx><title_id>0005000010101C00</title_id>" +
                        "<shortname_en type=\"string\">right</shortname_en>",
                ),
            ),
        )
        assertEquals("right", meta.shortNameEn)
    }

    @Test
    fun nestedMarkupOrCdataGivesNoName() {
        val meta = assertNotNull(
            WiiUMeta.parse(
                metaXml(
                    "<title_id>0005000010101C00</title_id><shortname_en><![CDATA[x]]></shortname_en>" +
                        "<longname_en>a<b>c</b></longname_en>",
                ),
            ),
        )
        assertNull(meta.shortNameEn)
        assertNull(meta.longNameEn)
    }

    @Test
    fun needsTheMenuRootAndAValidTitleId() {
        val body = "<title_id>0005000010101C00</title_id><shortname_en>Mario</shortname_en>"
        assertNull(WiiUMeta.parse("<menuitem>$body</menuitem>".toByteArray()))
        assertNull(WiiUMeta.parse(metaXml("<shortname_en>Mario</shortname_en>")))
        assertNull(WiiUMeta.parse(metaXml("<title_id>0000000000000000</title_id>")))
        assertNull(WiiUMeta.parse(metaXml("<title_id>10101C00</title_id>")))
        assertNull(WiiUMeta.parse(metaXml("<title_id>00050000101G1C00</title_id>")))
        assertNull(WiiUMeta.parse(metaXml("<title_id>0005000010101C00")))
        assertEquals("Mario", WiiUMeta.parse("\uFEFF<menu>$body</menu>".toByteArray())?.shortNameEn)
    }

    @Test
    fun refusesGarbageAndOversizedInput() {
        assertNull(WiiUMeta.parse(ByteArray(0)))
        assertNull(WiiUMeta.parse(ByteArray(300) { (it * 37).toByte() }))
        assertNull(WiiUMeta.parse(typical.copyOf(WiiUMeta.MAX_BYTES + 1)))
        for (n in typical.indices) WiiUMeta.parse(typical.copyOf(n))
    }
}
