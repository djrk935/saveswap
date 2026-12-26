package dev.saveswap.core.locate

import dev.saveswap.core.catalog.UnitRule
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.GameKeys
import dev.saveswap.core.parse.switchAccountTitleFolder

/**
 * Eden's three save layouts and the order it reads them in [VERIFIED in source: savedata_factory GetFullPath /
 * GetFutureSaveDataPath]. A profile's save at user/save/account/<uuid>/<title & ~0xFF>/0 and a device save at
 * user/save/device/<title & ~0xFF>/0 win when that folder exists; otherwise Eden uses the classic
 * user/save/0000000000000000/<profile>/<title>, where device saves sit under profile 0 (32 zeros).
 */
internal object EdenLayout {
    enum class Kind { ACCOUNT, DEVICE, CLASSIC }

    /** The classic-layout profile folder of device saves. */
    const val DEVICE_PROFILE = "00000000000000000000000000000000"

    private val PROFILE = Regex("[0-9A-Fa-f]{32}")

    /** The layout [rule] lists, or null when it isn't an Eden-family rule. */
    fun kind(rule: UnitRule): Kind? = when {
        rule.pattern.startsWith("user/save/account/") -> Kind.ACCOUNT
        rule.pattern.startsWith("user/save/device/") -> Kind.DEVICE
        rule.pattern.startsWith("user/save/0000000000000000/") -> Kind.CLASSIC
        else -> null
    }

    /**
     * The folder Eden reads instead of the classic user/save/0000000000000000/[profile]/[titleId] when it exists,
     * relative to the save folder. Null when [profile] isn't 32 hex digits or [titleId] isn't 16.
     */
    fun newerFolder(profile: String, titleId: String): RelPath? {
        val title = GameKeys.titleId16(titleId)?.let(::switchAccountTitleFolder) ?: return null
        return when {
            profile == DEVICE_PROFILE -> RelPath.of("user/save/device/$title/0")
            // Classic folders hold the UUID bytes reversed in upper case; account folders hold them as stored, in lower case.
            PROFILE.matches(profile) ->
                RelPath.of("user/save/account/${profile.chunked(2).asReversed().joinToString("").lowercase()}/$title/0")
            else -> null
        }
    }
}
