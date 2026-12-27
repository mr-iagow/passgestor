package app.passgestor.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

private val LocalPassGestorColors = staticCompositionLocalOf { LightExtraColors }

private val PassGestorShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/** Tema do app. Padrão: segue o sistema (claro/escuro). Sem cor dinâmica: a identidade é fixa. */
@Composable
fun PassGestorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalPassGestorColors provides if (darkTheme) DarkExtraColors else LightExtraColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = PassGestorTypography,
            shapes = PassGestorShapes,
            content = content,
        )
    }
}

object PassGestorTheme {
    /** Tokens extras (barra azul-marinho, status, avatar). */
    val colors: PassGestorColors
        @Composable get() = LocalPassGestorColors.current
}
