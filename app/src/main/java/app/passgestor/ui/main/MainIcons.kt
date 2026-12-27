package app.passgestor.ui.main

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Ícones de traço da Fase 4 (barra inferior e Painel), no mesmo estilo de `PassIcons`. */
internal object MainIcons {

    /** Chave: Senhas. */
    val Key: ImageVector by lazy {
        stroke(
            "Key",
            "M8 11a4 4 0 1 0 0 8a4 4 0 1 0 0-8z M10.9 12.1L20 3 M16.5 6.5l2.5 2.5 M14 9l2 2",
        )
    }

    /** Cronômetro: Códigos (TOTP). */
    val Timer: ImageVector by lazy {
        stroke(
            "Timer",
            "M12 5a8 8 0 1 0 0 16a8 8 0 1 0 0-16z M12 9v4l2.5 1.5 M9.5 2.5h5 M12 2.5V5 M18.5 6.5l1.5-1.5",
        )
    }

    private fun stroke(name: String, path: String): ImageVector =
        ImageVector.Builder(
            name = "PassGestor.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = addPathNodes(path),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}
