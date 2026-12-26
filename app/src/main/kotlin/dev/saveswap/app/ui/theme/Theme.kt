package dev.saveswap.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.saveswap.R

/**
 * The claim-check look: a warm near-black ground, warm tonal surfaces, and ticket
 * stock as the only saturated material. Stock is always printed with [StockInk], one job per colour.
 */
object Palette {
    val Ground = Color(0xFF0E0C0A)
    val Surface1 = Color(0xFF181512)
    val Surface2 = Color(0xFF221E1A)
    val Surface3 = Color(0xFF2C2722)
    val Ink = Color(0xFFF5F0EA)
    val Ink2 = Color(0xFFB5AA9E)
    val Hairline = Color(0xFF4A423B)
    val HairlineSoft = Color(0xFF332D28)

    /** Action, selection and backups. */
    val Marigold = Color(0xFFF2B53A)

    /** Access steps: Tap to allow, Needs Shizuku. */
    val Blue = Color(0xFF7AAEFF)

    /** Ready and done. */
    val Green = Color(0xFF6CCB8B)

    /** Stop and error. */
    val Red = Color(0xFFFF6B5E)

    /** The ink every stock colour is printed with. */
    val StockInk = Color(0xFF15110C)
}

private fun archivo(width: Float, weight: Int) = Font(
    R.font.archivo,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

/** Archivo ExtraCondensed Bold: titles and serial numbers. */
val ArchivoTitle = FontFamily(archivo(62.5f, 700))

/** Archivo Condensed Bold: the small words a ticket prints (FROM, TO, BACKUP) and system codes. */
val ArchivoStamp = FontFamily(archivo(75f, 700))

private val base = Typography()

/** Archivo carries what a ticket would print; Roboto (the system face) carries everything else. */
val SaveSwapTypography = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    displayMedium = base.displayMedium.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    displaySmall = base.displaySmall.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    headlineLarge = base.headlineLarge.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    headlineMedium = base.headlineMedium.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    headlineSmall = base.headlineSmall.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontFamily = ArchivoTitle, fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium),
    titleSmall = base.titleSmall,
    bodyLarge = base.bodyLarge,
    bodyMedium = base.bodyMedium,
    bodySmall = base.bodySmall,
    labelLarge = base.labelLarge,
    labelMedium = base.labelMedium,
    labelSmall = base.labelSmall,
)

/** Styles outside Material's scale, for the ticket and its stub. */
object TicketType {
    /** A stub's serial (the backup's time): Archivo ExtraCondensed with tabular figures. */
    val serial = TextStyle(
        fontFamily = ArchivoTitle,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = "tnum",
    )

    /** A smaller serial, for stubs in lists. */
    val serialSmall = serial.copy(fontSize = 20.sp, lineHeight = 22.sp)

    /** The words printed on a ticket (FROM, TO, BACKUP) and system codes (NSW, PS2). */
    val stamp = TextStyle(
        fontFamily = ArchivoStamp,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.08.em,
    )
}

/** Tabular figures, for numbers that line up in a column (sizes, dates, ids). */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

val SaveSwapShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** The 12 dp corner the whole app uses for rows, buttons and blocks. */
val Corner = RoundedCornerShape(12.dp)

private val Scheme = darkColorScheme(
    primary = Palette.Marigold,
    onPrimary = Palette.StockInk,
    primaryContainer = Color(0xFF3A2A08),
    onPrimaryContainer = Color(0xFFFFDE9E),
    secondary = Palette.Blue,
    onSecondary = Palette.StockInk,
    secondaryContainer = Color(0xFF1A2A44),
    onSecondaryContainer = Color(0xFFD7E3FF),
    tertiary = Palette.Green,
    onTertiary = Palette.StockInk,
    tertiaryContainer = Color(0xFF163423),
    onTertiaryContainer = Color(0xFFC6F0D2),
    error = Palette.Red,
    onError = Palette.StockInk,
    errorContainer = Color(0xFF4A1914),
    onErrorContainer = Color(0xFFFFDAD5),
    background = Palette.Ground,
    onBackground = Palette.Ink,
    surface = Palette.Ground,
    onSurface = Palette.Ink,
    surfaceVariant = Palette.Surface2,
    onSurfaceVariant = Palette.Ink2,
    surfaceTint = Palette.Ink2,
    inverseSurface = Palette.Ink,
    inverseOnSurface = Palette.Ground,
    inversePrimary = Color(0xFF7A5600),
    outline = Palette.Hairline,
    outlineVariant = Palette.HairlineSoft,
    scrim = Color.Black,
    surfaceBright = Palette.Surface3,
    surfaceDim = Palette.Ground,
    surfaceContainerLowest = Color(0xFF0A0807),
    surfaceContainerLow = Palette.Surface1,
    surfaceContainer = Palette.Surface1,
    surfaceContainerHigh = Palette.Surface2,
    surfaceContainerHighest = Palette.Surface3,
)

/** SaveSwap is dark only: it is used in dim rooms on an AMOLED handheld. */
@Composable
fun SaveSwapTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = SaveSwapTypography, shapes = SaveSwapShapes, content = content)
}
