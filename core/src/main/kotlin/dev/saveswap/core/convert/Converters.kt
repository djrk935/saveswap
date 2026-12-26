package dev.saveswap.core.convert

import dev.saveswap.core.convert.nintendo.DsWiiUDolphinConverters
import dev.saveswap.core.convert.nintendo.SwitchAnd3dsConverters
import dev.saveswap.core.convert.sony.SonyRetroArchConverters
import java.io.IOException

/** What a pick turned into for one target: what was recognised, and the exact change. */
class Planned(val detection: Detection, val plan: WritePlan)

/** Every import converter, one per [ConverterIds] id (design §5.5), and the detect-then-plan step (§5.4 steps 2-3). */
object Converters {
    val all: List<Converter> = SwitchAnd3dsConverters.all + DsWiiUDolphinConverters.all + SonyRetroArchConverters.all

    private val byId: Map<String, Converter> = all.associateBy { it.id }

    /** The converter with [id], or null when there is none. */
    fun byId(id: String): Converter? = byId[id]

    /**
     * Detects [source] with each of [ids] (a unit's catalog converters) in order and plans it for [target] with the
     * first that recognises it. When none does, the user gets the first refusal those converters' plan() gives,
     * since detect() is silent about why (a Slot A mismatch, a PCSX2 card to convert...); a plan() that works
     * although detect() said no is not trusted, and [systemLabel] makes the generic refusal. Unreadable input is a
     * refusal too. Throws [ConvertException] with the message for the user, [IllegalArgumentException] for an id
     * no converter has.
     */
    fun plan(source: Source, target: Target, ids: List<String>, systemLabel: String): Planned =
        plan(source, target, ids.map { requireNotNull(byId[it]) { "No converter \"$it\"" } }, systemLabel)

    internal fun plan(source: Source, target: Target, converters: List<Converter>, systemLabel: String): Planned {
        require(converters.isNotEmpty()) { "No converters listed" }
        for (c in converters) {
            val detection = c.detect(source) ?: continue
            return Planned(detection, readable(source) { c.plan(source, target) })
        }
        val reason = converters.firstNotNullOfOrNull { c ->
            try {
                readable(source) { c.plan(source, target) }
                null
            } catch (e: ConvertException) {
                e.message
            }
        }
        throw ConvertException(reason ?: "${source.displayName} doesn't look like a $systemLabel save SaveSwap can use here")
    }

    private inline fun <T> readable(source: Source, block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ConvertException("Can't read ${source.displayName}: ${e.message ?: e.javaClass.simpleName}")
    } catch (e: IllegalArgumentException) {
        throw ConvertException("Can't use ${source.displayName}: ${e.message ?: "a name SaveSwap can't handle"}") // e.g. a name RelPath refuses
    }
}
