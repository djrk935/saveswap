package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.bytesText
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.mismatchWarning
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.reading
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.requireKind
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.sizeChangeWarning
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.sizeText
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.DesmumeFooter
import java.util.Locale

/**
 * nds.raw: melonDS and WatermelonDS keep a raw save next to the ROM, "<rom>.sav" (or "<rom>.srm") [VERIFIED].
 * Takes one picked file, or the only file of a picked folder: a raw .sav, a RetroArch .srm (also raw), or a DeSmuME
 * .dsv, cut where its footer starts [VERIFIED: desmume mc.cpp]. The save lands at the target path, so it takes the
 * Thor ROM's save name. See [NdsSave] for the checks.
 */
class NdsRawConverter : Converter {
    override val id: String = ConverterIds.NDS_RAW

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull { NdsSave.read(source).detection(id) }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.FILE, "a DS save file")
        val save = NdsSave.read(source)
        return save.plan(target, save.rawContent())
    }
}

/**
 * nds.drastic: DraStic keeps "backup/<game>.dsv". Takes the same picks as [NdsRawConverter] and writes the raw save,
 * then DeSmuME's footer with type 0, as DraStic writes it [LIKELY: decompiled DraStic]. `target.options["drastic.form"]
 * == "raw"` writes the raw save alone, which DraStic also reads [LIKELY]; the on-device check decides which form ships.
 */
class NdsDrasticConverter : Converter {
    override val id: String = ConverterIds.NDS_DRASTIC

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull { NdsSave.read(source).detection(id) }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.FILE, "a DS save file")
        val save = NdsSave.read(source)
        val content = if (target.options["drastic.form"] == "raw") {
            save.rawContent()
        } else {
            Content.Concat(
                listOf(
                    Content.FromSource(save.vfs, save.path, 0, save.rawLength.toLong()),
                    Content.Bytes(DesmumeFooter.build(save.rawBytes(), 0)),
                ),
            )
        }
        return save.plan(target, content)
    }
}

/**
 * One picked DS save: the file at [path] holds [rawLength] bytes of save, followed by DeSmuME's footer when
 * [hasFooter]. Refused: other extensions, an empty save, anything above [MAX_BYTES], a .dsv without a valid footer
 * and no$gba's own format.
 */
internal class NdsSave private constructor(
    val vfs: Vfs,
    val path: RelPath,
    private val bytes: ByteArray,
    val rawLength: Int,
    private val hasFooter: Boolean,
) {
    /** The file name without its extension: DS game keys are ROM names. */
    val gameKey: String? get() = path.name.substringBeforeLast('.').ifEmpty { null }

    /** What [converterId] reports: the kind of file by extension and the save's size. */
    fun detection(converterId: String): Detection {
        val kind = when (path.name.substringAfterLast('.').lowercase(Locale.ROOT)) {
            "dsv" -> "DeSmuME save"
            "srm" -> "RetroArch save"
            else -> "DS save"
        }
        return Detection(converterId, "$kind, ${sizeText(rawLength.toLong())}", gameKey, 1, bytes.size.toLong())
    }

    /** The raw save alone: the whole file, or the part in front of the footer. */
    fun rawContent(): Content =
        if (hasFooter) Content.FromSource(vfs, path, 0, rawLength.toLong()) else Content.FromSource(vfs, path)

    /** The raw save's bytes, as read when planning. */
    fun rawBytes(): ByteArray = if (hasFooter) bytes.copyOf(rawLength) else bytes

    /**
     * Writes [content] as the FILE unit [target]. Warns, and asks for a second confirm, when the save size isn't a
     * power of two from 512 bytes [LIKELY: DS save chips are power-of-two sized], when it differs from the current
     * save's (footers left out of both), or when the file names another game.
     */
    fun plan(target: Target, content: Content): WritePlan {
        val chipSize = rawLength >= 512 && (rawLength and (rawLength - 1)) == 0
        val warnings = listOfNotNull(
            if (chipSize) {
                null
            } else {
                "The picked save is ${bytesText(rawLength.toLong())}, which isn't a DS save chip size " +
                    "(a power of two from 512 bytes); check that it is a DS save."
            },
            sizeChangeWarning(rawLength.toLong(), currentRawLength(target)),
            mismatchWarning(gameKey, target.gameKey),
        )
        return Plans.filePlan(target, content, warnings, warnings.isNotEmpty())
    }

    private fun currentRawLength(target: Target): Long? = reading("the current save") {
        val current = if (target.exists) target.vfs.stat(target.path) else null
        when {
            current == null || current.isDirectory || current.isSymlink -> null // Plans.filePlan refuses these
            current.size > MAX_FILE_BYTES -> current.size
            else -> target.vfs.readBytes(target.path, MAX_FILE_BYTES).let { (DesmumeFooter.rawLength(it) ?: it.size).toLong() }
        }
    }

    companion object {
        /** DS saves above 16 MiB are refused. */
        const val MAX_BYTES = 16 shl 20

        private const val MAX_FILE_BYTES = (16L shl 20) + DesmumeFooter.SIZE
        private val EXTENSIONS = setOf("sav", "srm", "dsv")

        /** no$gba's header [VERIFIED: desmume mc.cpp readNoGbaSaveInfo]. */
        private val NO_GBA = "NocashGbaBackupMediaSavDataFile".toByteArray(Charsets.US_ASCII)

        /** Reads the picked save; throws [ConvertException] with the reason when it can't be used. */
        fun read(source: Source): NdsSave {
            val file = DsWiiUDolphinKit.singleFile(source, "one DS save file (.sav, .srm or .dsv)")
            val name = file.name
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension !in EXTENSIONS) throw ConvertException("Expected a DS save file (.sav, .srm or .dsv); found $name")
            if (file.size > MAX_FILE_BYTES) throw tooLarge(name, file.size)
            val bytes = reading("the picked save") { source.vfs.readBytes(file.path, MAX_FILE_BYTES) }
            if (bytes.size >= NO_GBA.size && NO_GBA.indices.all { bytes[it] == NO_GBA[it] }) {
                throw ConvertException("$name is a no\$gba save, not a raw DS save. Convert it to a raw .sav first (DeSmuME can import it and export a raw save).")
            }
            val footerAt = DesmumeFooter.rawLength(bytes)
            if (extension == "dsv" && footerAt == null) {
                throw ConvertException("$name has no valid DeSmuME footer, so SaveSwap can't tell where the save ends. Export it again from DeSmuME.")
            }
            val rawLength = footerAt ?: bytes.size
            if (rawLength == 0) throw ConvertException("$name holds an empty save")
            if (rawLength > MAX_BYTES) throw tooLarge(name, rawLength.toLong())
            return NdsSave(source.vfs, file.path, bytes, rawLength, footerAt != null)
        }

        private fun tooLarge(name: String, size: Long) =
            ConvertException("$name holds ${bytesText(size)}; a DS save is at most ${bytesText(MAX_BYTES.toLong())} (16 MB)")
    }
}
