package dev.saveswap.core.parse

import dev.saveswap.core.model.GameKeys

/**
 * The title ID and English names from a Wii U meta.xml; Cemu copies the game's meta.xml into each save's meta/ folder
 * [VERIFIED: Cemu IOSU/legacy/iosu_acp.cpp CreateSaveMetaFiles; parse rules from TitleList/ParsedMetaXml.h].
 * [titleId] is in GameKeys form (16 hex digits, upper case).
 * [shortNameEn] and [longNameEn] are null when absent or blank; line breaks in them become spaces, as Cemu does.
 */
data class WiiUMeta(val titleId: String, val shortNameEn: String?, val longNameEn: String?) {
    companion object {
        /** Real meta.xml files are tens of KiB; anything larger is refused. */
        const val MAX_BYTES = 1024 * 1024

        /**
         * Null unless the UTF-8 document has a `<menu>` element and a non-zero 16-hex-digit `<title_id>` (Cemu's own
         * rule). This is a small tag reader, not an XML parser: no DTDs or external entities. It decodes the five
         * predefined entities and numeric character references, leaves any other `&...;` as written, and gives no
         * value for an element that holds markup, CDATA or a comment.
         */
        fun parse(bytes: ByteArray): WiiUMeta? {
            if (bytes.size > MAX_BYTES) return null
            val xml = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            if (startTag(xml, "menu") < 0) return null
            val titleId = text(xml, "title_id")?.let(GameKeys::titleId16) ?: return null
            if (titleId.all { it == '0' }) return null
            return WiiUMeta(titleId, name(xml, "shortname_en"), name(xml, "longname_en"))
        }
    }
}

/** Index of the first `<tag` whose name is exactly [tag], or -1. */
private fun startTag(xml: String, tag: String): Int {
    var at = xml.indexOf("<$tag")
    while (at >= 0) {
        val next = xml.getOrNull(at + 1 + tag.length)
        if (next == '>' || next == '/' || next?.isWhitespace() == true) return at
        at = xml.indexOf("<$tag", at + 1)
    }
    return -1
}

/** Decoded text of the first [tag] element; null when missing, self-closing, unterminated or holding markup. */
private fun text(xml: String, tag: String): String? {
    val start = startTag(xml, tag)
    if (start < 0) return null
    val gt = xml.indexOf('>', start)
    if (gt < 0 || xml[gt - 1] == '/') return null
    val lt = xml.indexOf('<', gt + 1)
    if (lt < 0 || !xml.startsWith("</$tag>", lt)) return null
    return decodeEntities(xml.substring(gt + 1, lt))
}

private fun name(xml: String, tag: String): String? =
    text(xml, tag)?.replace('\r', ' ')?.replace('\n', ' ')?.trim()?.ifEmpty { null }

// Bounded length keeps the scan linear on hostile input.
private val ENTITY = Regex("&(#?[0-9A-Za-z]{1,8});")

private fun decodeEntities(s: String): String = ENTITY.replace(s) { entity(it.groupValues[1]) ?: it.value }

private fun entity(name: String): String? = when {
    name == "lt" -> "<"
    name == "gt" -> ">"
    name == "amp" -> "&"
    name == "quot" -> "\""
    name == "apos" -> "'"
    name.startsWith("#x") || name.startsWith("#X") -> codePoint(name.substring(2).toIntOrNull(16))
    name.startsWith("#") -> codePoint(name.substring(1).toIntOrNull(10))
    else -> null
}

private fun codePoint(cp: Int?): String? =
    if (cp == null || cp < 1 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) null else String(Character.toChars(cp))
