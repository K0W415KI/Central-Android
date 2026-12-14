package com.jfedele.central.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jfedele.central.R

/*
 * Sistema de diseño (generado con ui-ux-pro-max):
 *  - Estilo: Dark Mode (OLED) / panel de control smart-home, con variante clara.
 *  - Tipografía: Plus Jakarta Sans (utility, smart home controls).
 *  - Color: azul primario, verde = encendida, ámbar = arrancando. Nunca color solo: siempre ícono + texto.
 *  - Espaciado 4/8dp, radios 12/16/24, targets táctiles >= 48dp.
 */

val Jakarta = FontFamily(
    Font(R.font.jakarta_regular, FontWeight.Normal),
    Font(R.font.jakarta_medium, FontWeight.Medium),
    Font(R.font.jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.jakarta_bold, FontWeight.Bold),
)

/** Cifras tabulares para MAC/IP, así no "bailan" los anchos. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA), onPrimary = Color(0xFF0B1220),
    primaryContainer = Color(0xFF1E3A8A), onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF94A3B8), onSecondary = Color(0xFF0B1220),
    secondaryContainer = Color(0xFF1E293B), onSecondaryContainer = Color(0xFFE2E8F0),
    background = Color(0xFF05070B), onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF05070B), onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1E293B), onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF020305), surfaceContainerLow = Color(0xFF0C1118),
    surfaceContainer = Color(0xFF111723), surfaceContainerHigh = Color(0xFF19202D),
    surfaceContainerHighest = Color(0xFF222B3A),
    outline = Color(0xFF475569), outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF87171), onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF3B0D0D), onErrorContainer = Color(0xFFFECACA),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB), onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE), onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF475569), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E8F0), onSecondaryContainer = Color(0xFF0F172A),
    background = Color(0xFFF8FAFC), onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC), onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0), onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFF1F5F9),
    surfaceContainerHighest = Color(0xFFE2E8F0),
    outline = Color(0xFF94A3B8), outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626), onError = Color.White,
    errorContainer = Color(0xFFFEE2E2), onErrorContainer = Color(0xFF7F1D1D),
)

@Immutable
data class StatusColors(
    val online: Color, val onlineContainer: Color,
    val waking: Color, val wakingContainer: Color,
)

private val DarkStatus = StatusColors(
    online = Color(0xFF4ADE80), onlineContainer = Color(0xFF06301A),
    waking = Color(0xFFFBBF24), wakingContainer = Color(0xFF33260A),
)
private val LightStatus = StatusColors(
    online = Color(0xFF15803D), onlineContainer = Color(0xFFDCFCE7),
    waking = Color(0xFFB45309), wakingContainer = Color(0xFFFEF3C7),
)

val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

/** Series del gráfico del Monitor. Validadas (banda de luminosidad, daltonismo, contraste 3:1) contra cada fondo. */
@Immutable
data class ChartColors(val cpu: Color, val ram: Color)

private val DarkChart = ChartColors(cpu = Color(0xFF3B82F6), ram = Color(0xFFEA580C))
private val LightChart = ChartColors(cpu = Color(0xFF2563EB), ram = Color(0xFFC2410C))

val LocalChartColors = staticCompositionLocalOf { DarkChart }

private val base = Typography()
private val AppTypography = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = Jakarta),
    displayMedium = base.displayMedium.copy(fontFamily = Jakarta),
    displaySmall = base.displaySmall.copy(fontFamily = Jakarta),
    headlineLarge = base.headlineLarge.copy(fontFamily = Jakarta, fontWeight = FontWeight.Bold),
    headlineMedium = base.headlineMedium.copy(fontFamily = Jakarta, fontWeight = FontWeight.Bold),
    headlineSmall = base.headlineSmall.copy(fontFamily = Jakarta, fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontFamily = Jakarta),
    bodyMedium = base.bodyMedium.copy(fontFamily = Jakarta),
    bodySmall = base.bodySmall.copy(fontFamily = Jakarta),
    labelLarge = base.labelLarge.copy(fontFamily = Jakarta, fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontFamily = Jakarta, fontWeight = FontWeight.Medium),
    labelSmall = base.labelSmall.copy(fontFamily = Jakarta, fontWeight = FontWeight.Medium),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun CentralTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalStatusColors provides if (dark) DarkStatus else LightStatus,
        LocalChartColors provides if (dark) DarkChart else LightChart,
    ) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
