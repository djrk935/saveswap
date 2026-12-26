package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.DuckStationNames
import dev.saveswap.core.parse.Ps1CardFormat

private val CARD_SIZE = Ps1CardFormat.CARD_SIZE.toLong()

/** The largest file [Ps1CardFormat.toRaw] accepts: a .gme card with its 3,904-byte header. */
private val MAX_CARD_FILE = CARD_SIZE + 3904

/**
 * ps1.card: a PS1 memory card for DuckStation, either a whole shared card (CARD unit `memcards/shared_card_<n>.mcd`) or
 * a per-game card (FILE unit `memcards/<title>_1.mcd`).
 *
 * Accepts one card file, picked alone or as the only file of a picked folder, in any format [Ps1CardFormat] reads: raw
 * 131,072-byte cards pass through, a .gme loses its 3,904-byte header and a .mem or .vgs its 64-byte one [VERIFIED: design
 * §5.5]. The raw card must start with the "MC" header frame, the check DuckStation makes [VERIFIED:
 * stenzek/duckstation src/core/memory_card_image.cpp, MemoryCardImage::IsValid]. It lands at the target's path, so the
 * Thor's card name wins. A per-game card is matched by title after [DuckStationNames.normalize] on both sides, since the
 * Windows build replaces characters in titles that the Android one keeps [VERIFIED for the open core; the Android app is
 * closed source].
 */
class Ps1CardConverter : Converter {
    override val id: String = ConverterIds.PS1_CARD

    override fun detect(source: Source): Detection? = detectOrNull {
        val card = inspect(source)
        val from = if (card.header > 0) " (from .${card.file.name.substringAfterLast('.').lowercase()})" else ""
        Detection(id, "PS1 memory card$from, ${sizeText(CARD_SIZE)}", DuckStationNames.cardKey(card.file.name), 1, CARD_SIZE)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A PS1 memory card", UnitKind.CARD, UnitKind.FILE)
        val card = inspect(source)
        val warnings = listOfNotNull(
            if (target.kind == UnitKind.CARD) {
                WHOLE_CARD_WARNING
            } else {
                mismatchWarning(DuckStationNames.cardKey(card.file.name), target.gameKey) { a, b ->
                    DuckStationNames.normalize(a).equals(DuckStationNames.normalize(b), ignoreCase = true)
                }
            },
            sizeChangeWarning(target, CARD_SIZE),
        )
        val content = if (card.header == 0L) {
            Content.FromSource(source.vfs, card.file.path)
        } else {
            Content.FromSource(source.vfs, card.file.path, card.header, CARD_SIZE)
        }
        return Plans.filePlan(target, content, warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    /** The picked card file and the length of the header in front of its raw card. */
    private class Card(val file: Entry, val header: Long)

    private fun inspect(source: Source): Card {
        val file = pickedFile(source, "one PS1 memory card file")
        val bytes = if (file.size > MAX_CARD_FILE) null else readOrRefuse("the picked save") { source.vfs.readBytes(file.path, MAX_CARD_FILE) }
        if (bytes == null || Ps1CardFormat.toRaw(file.name, bytes) == null) {
            throw ConvertException(
                "\"${file.name}\" (${exactBytes(file.size)}) is not a PS1 memory card: expected a 128 KB card file " +
                    "(.mcd, .mcr, .srm…) or a .gme, .mem or .vgs card",
            )
        }
        // toRaw keeps only cards that are exactly CARD_SIZE after their header, so the header is what is left over.
        return Card(file, bytes.size - CARD_SIZE)
    }
}
