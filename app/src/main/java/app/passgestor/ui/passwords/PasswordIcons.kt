package app.passgestor.ui.passwords

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.ui.components.PassIcons

/**
 * Ícones de traço das telas de senha (o `material-icons-core` não tem chave nem pasta).
 * A cor vem do `tint` do `Icon`.
 */
internal object PasswordIcons {

    val Key: ImageVector by lazy {
        stroke("Key", "M8 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8z M12 12h9 M18 12v3 M21 12v2.5")
    }

    /** Chave com relógio: senha + TOTP. */
    val KeyClock: ImageVector by lazy {
        stroke(
            "KeyClock",
            "M6.5 11a3.5 3.5 0 1 0 0 7a3.5 3.5 0 1 0 0-7z M10 14.5h6 M14 14.5v2.5" +
                "M17.5 2.5a4 4 0 1 0 0 8a4 4 0 1 0 0-8z M17.5 4.5v2l1.3 1.2",
        )
    }

    val Folder: ImageVector by lazy {
        stroke(
            "Folder",
            "M3 6.5A1.5 1.5 0 0 1 4.5 5H9l2 2.5h8.5A1.5 1.5 0 0 1 21 9v9.5a1.5 1.5 0 0 1-1.5 1.5h-15" +
                "A1.5 1.5 0 0 1 3 18.5z",
        )
    }

    /** Cadeado: item protegido sem senha (notas, campos extras). */
    val Lock: ImageVector by lazy {
        stroke("Lock", "M6 10.5h12v9.5H6z M8.5 10.5V7.5a3.5 3.5 0 0 1 7 0v3")
    }

    /** Ponto de interrogação num círculo: tipo não suportado ou ilegível. */
    val Unknown: ImageVector by lazy {
        stroke("Unknown", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M9.5 9.5a2.5 2.5 0 1 1 3.5 2.3c-.6.3-1 .8-1 1.5v.7 M12 17v.01")
    }

    /** Estrela vazada: "Marcar como favorita" (F5-07). */
    val StarOutline: ImageVector by lazy {
        stroke("StarOutline", "M12 3.5l2.6 5.3l5.9.9l-4.3 4.1l1 5.8L12 16.9l-5.2 2.7l1-5.8l-4.3-4.1l5.9-.9z")
    }

    private fun stroke(name: String, path: String): ImageVector =
        ImageVector.Builder(
            name = "PassGestor.Passwords.$name",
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

internal fun iconOf(kind: ResourceKind, unreadable: Boolean): ImageVector = when {
    unreadable -> PasswordIcons.Unknown
    else -> when (kind) {
        ResourceKind.PASSWORD -> PasswordIcons.Key
        ResourceKind.PASSWORD_TOTP -> PasswordIcons.KeyClock
        ResourceKind.TOTP -> PassIcons.Clock
        ResourceKind.OTHER -> PasswordIcons.Lock
        ResourceKind.UNSUPPORTED -> PasswordIcons.Unknown
    }
}

internal fun kindLabelRes(kind: ResourceKind): Int = when (kind) {
    ResourceKind.PASSWORD -> R.string.passwords_type_password
    ResourceKind.PASSWORD_TOTP -> R.string.passwords_type_password_totp
    ResourceKind.TOTP -> R.string.passwords_type_totp
    ResourceKind.OTHER -> R.string.passwords_type_other
    ResourceKind.UNSUPPORTED -> R.string.passwords_unsupported
}

/** Ícone do tipo num quadrado liso; descrição = tipo do item (não depende só do desenho). */
@Composable
internal fun KindIcon(kind: ResourceKind, unreadable: Boolean, size: Dp = 40.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small),
    ) {
        Icon(
            iconOf(kind, unreadable),
            contentDescription = stringResource(kindLabelRes(kind)),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size * 0.55f),
        )
    }
}
