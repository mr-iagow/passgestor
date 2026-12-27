package app.passgestor.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Ícones de traço desenhados aqui (o `material-icons-core` não tem grade, grupo, relógio,
 * pausa nem pulso, e o `-extended` não é usado). A cor vem do `tint` do `Icon`.
 */
object PassIcons {

    /** Grade 2×2: Ações. */
    val Grid: ImageVector by lazy {
        stroke("Grid", "M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z")
    }

    /** Duas pessoas: Grupos. */
    val Group: ImageVector by lazy {
        stroke(
            "Group",
            "M9 4.5a3.25 3.25 0 1 0 0 6.5a3.25 3.25 0 1 0 0-6.5z" +
                "M2.5 19.5v-.5a5 5 0 0 1 5-5h3a5 5 0 0 1 5 5v.5" +
                "M15.5 4.6a3.25 3.25 0 0 1 0 6.3" +
                "M18 14.2a5 5 0 0 1 3.5 4.8v.5",
        )
    }

    /** Relógio: Atividade. */
    val Clock: ImageVector by lazy {
        stroke("Clock", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M12 7.5v4.5l3 2")
    }

    /** Pausa num círculo: Suspensos. */
    val Pause: ImageVector by lazy {
        stroke("Pause", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M10 9v6 M14 9v6")
    }

    /** Pulso: Saúde do servidor. */
    val Pulse: ImageVector by lazy {
        stroke("Pulse", "M3 12h4l2.5-6 5 12 2.5-6h4")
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
