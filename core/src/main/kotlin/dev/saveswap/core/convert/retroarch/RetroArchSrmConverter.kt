package dev.saveswap.core.convert.retroarch

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.convert.sony.detectOrNull
import dev.saveswap.core.convert.sony.mismatchWarning
import dev.saveswap.core.convert.sony.pickedFile
import dev.saveswap.core.convert.sony.requireKind
import dev.saveswap.core.convert.sony.sizeChangeWarning
import dev.saveswap.core.convert.sony.sizeText
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.model.UnitKind

/** No core's save memory comes near this; it only stops a wrong pick from being copied. */
private const val MAX_SRM_BYTES = 64L shl 20

private const val SAV_WARNING = "Made outside RetroArch: most cores read it as is, but check in game."

/**
 * retroarch.srm: a RetroArch save file (FILE unit `<core>/<rom>.srm`, or `<rom>.srm` when saves aren't sorted by core).
 * RetroArch names it after the content file, so it lands at the target's path and the Thor's ROM name wins [VERIFIED:
 * design §5.5]. Accepts one `.srm`, alone or as the only file of a picked folder. A `.sav` from another emulator is
 * accepted with a warning and a second tap [GUESS: a core's .srm is its raw save memory, so a raw .sav usually reads the
 * same; not checked per core]. The game key is the file name without its extension.
 */
class RetroArchSrmConverter : Converter {
    override val id: String = ConverterIds.RETROARCH_SRM

    override fun detect(source: Source): Detection? = detectOrNull {
        val file = inspect(source)
        val kind = if (isSav(file)) "Save file from outside RetroArch (.sav)" else "RetroArch save"
        Detection(id, "$kind, ${sizeText(file.size)}", gameKey(file), 1, file.size)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        target.requireKind("A RetroArch save file", UnitKind.FILE)
        val file = inspect(source)
        val warnings = listOfNotNull(
            SAV_WARNING.takeIf { isSav(file) },
            mismatchWarning(gameKey(file), target.gameKey),
            sizeChangeWarning(target, file.size),
        )
        return Plans.filePlan(target, Content.FromSource(source.vfs, file.path), warnings, needsSecondConfirm = warnings.isNotEmpty())
    }

    private fun inspect(source: Source): Entry {
        val file = pickedFile(source, "one RetroArch save file (.srm)")
        val ext = file.name.substringAfterLast('.', "").lowercase()
        if (ext != "srm" && ext != "sav") throw ConvertException("Expected a RetroArch save file (.srm), found \"${file.name}\"")
        if (file.size == 0L) throw ConvertException("\"${file.name}\" is empty")
        if (file.size > MAX_SRM_BYTES) throw ConvertException("\"${file.name}\" is ${sizeText(file.size)}, too large for a save file")
        return file
    }

    private fun isSav(file: Entry) = file.name.endsWith(".sav", ignoreCase = true)

    private fun gameKey(file: Entry): String? = file.name.substringBeforeLast('.').ifEmpty { null }
}
