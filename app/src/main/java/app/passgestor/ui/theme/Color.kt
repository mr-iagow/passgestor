package app.passgestor.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Único lugar com cores fixas do app (docs/ESPECIFICACAO.md, seção 16).
// As telas usam só MaterialTheme.colorScheme e PassGestorTheme.colors.

private val Navy = Color(0xFF101828)
private val NavyStripe = Color(0xFFC8102E)
private val White = Color(0xFFFFFFFF)

internal val LightColors = lightColorScheme(
    primary = Navy,
    onPrimary = White,
    primaryContainer = Color(0xFFEAEEF6),
    onPrimaryContainer = Navy,
    secondary = Color(0xFF566074),
    onSecondary = White,
    secondaryContainer = Color(0xFFEAEEF6),
    onSecondaryContainer = Navy,
    tertiary = Color(0xFFA30D22), // destaque
    onTertiary = White,
    tertiaryContainer = Color(0xFFFDE5E7),
    onTertiaryContainer = Color(0xFF6D0916),
    background = Color(0xFFF4F5F7), // fundo
    onBackground = Navy, // texto
    surface = White, // superfície
    onSurface = Navy,
    surfaceVariant = Color(0xFFEAEEF6),
    onSurfaceVariant = Color(0xFF566074), // texto secundário
    surfaceContainerLowest = White,
    surfaceContainerLow = White,
    surfaceContainer = White,
    surfaceContainerHigh = Color(0xFFF8F9FB),
    surfaceContainerHighest = Color(0xFFEAEEF6),
    outline = Color(0xFF8A93A6),
    outlineVariant = Color(0xFFD9DDE5),
    error = Color(0xFFA30D22),
    onError = White,
    errorContainer = Color(0xFFFDE5E7),
    onErrorContainer = Color(0xFF6D0916),
    inverseSurface = Navy,
    inverseOnSurface = Color(0xFFEEF1F7),
    scrim = Color(0xFF000000),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFE6EAF3),
    onPrimary = Navy,
    primaryContainer = Color(0xFF232C45),
    onPrimaryContainer = Color(0xFFEEF1F7),
    secondary = Color(0xFFA7B0C4),
    onSecondary = Navy,
    secondaryContainer = Color(0xFF232C45),
    onSecondaryContainer = Color(0xFFEEF1F7),
    tertiary = Color(0xFFFF8A98), // destaque
    onTertiary = Navy,
    tertiaryContainer = Color(0xFF3A1220),
    onTertiaryContainer = Color(0xFFFFD9DD),
    background = Color(0xFF0B1020), // fundo
    onBackground = Color(0xFFEEF1F7), // texto
    surface = Color(0xFF151C2F), // superfície
    onSurface = Color(0xFFEEF1F7),
    surfaceVariant = Color(0xFF232C45),
    onSurfaceVariant = Color(0xFFA7B0C4), // texto secundário
    surfaceContainerLowest = Color(0xFF0B1020),
    surfaceContainerLow = Color(0xFF151C2F),
    surfaceContainer = Color(0xFF151C2F),
    surfaceContainerHigh = Color(0xFF1B2338),
    surfaceContainerHighest = Color(0xFF232C45),
    outline = Color(0xFF6B768F),
    outlineVariant = Color(0xFF2C3651),
    error = Color(0xFFFF8A98),
    onError = Navy,
    errorContainer = Color(0xFF3A1220),
    onErrorContainer = Color(0xFFFFD9DD),
    inverseSurface = Color(0xFFEEF1F7),
    inverseOnSurface = Navy,
    scrim = Color(0xFF000000),
)

/**
 * Tokens da identidade que o [androidx.compose.material3.ColorScheme] não cobre.
 * Pares fundo/texto com contraste de pelo menos 4,5:1; status sempre com texto.
 */
@Immutable
data class PassGestorColors(
    /** Barra superior azul-marinho. */
    val navy: Color,
    val onNavy: Color,
    val onNavyMuted: Color,
    /** Filete vermelho embaixo da barra. */
    val navyStripe: Color,
    val activeContainer: Color,
    val onActiveContainer: Color,
    val pendingContainer: Color,
    val onPendingContainer: Color,
    val suspendedContainer: Color,
    val onSuspendedContainer: Color,
    val avatarContainer: Color,
    val onAvatarContainer: Color,
    /** Contorno de cartões e campos lisos. */
    val line: Color,
    /** Marca do app (fundo do logo), igual nos dois modos. */
    val brand: Color,
    val onBrand: Color,
)

internal val LightExtraColors = PassGestorColors(
    navy = Navy,
    onNavy = White,
    onNavyMuted = Color(0xFFC3CAD8), // 10,8:1 sobre a barra
    navyStripe = NavyStripe,
    activeContainer = Color(0xFFE3F4E8),
    onActiveContainer = Color(0xFF14602C), // 6,7:1
    pendingContainer = Color(0xFFFFF1D6),
    onPendingContainer = Color(0xFF7C4A03), // 6,6:1
    suspendedContainer = Color(0xFFFDE5E7),
    onSuspendedContainer = Color(0xFFA30D22), // 6,7:1
    avatarContainer = Color(0xFFEAEEF6),
    onAvatarContainer = Navy,
    line = Color(0xFFD9DDE5),
    brand = Color(0xFFA30D22),
    onBrand = White, // 7,6:1
)

internal val DarkExtraColors = PassGestorColors(
    navy = Navy,
    onNavy = White,
    onNavyMuted = Color(0xFFC3CAD8),
    navyStripe = NavyStripe,
    activeContainer = Color(0xFF173A25),
    onActiveContainer = Color(0xFF9BE5B0), // 8,5:1
    pendingContainer = Color(0xFF3D2E0A),
    onPendingContainer = Color(0xFFFFD58A), // 9,5:1
    suspendedContainer = Color(0xFF3A1220),
    onSuspendedContainer = Color(0xFFFF8A98), // 7,3:1
    avatarContainer = Color(0xFF232C45),
    onAvatarContainer = Color(0xFFEEF1F7),
    line = Color(0xFF2C3651),
    brand = Color(0xFFA30D22),
    onBrand = White,
)
