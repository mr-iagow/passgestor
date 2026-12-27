package app.passgestor.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.ui.UiError
import app.passgestor.ui.message
import app.passgestor.ui.theme.PassGestorTheme

/** Tom do selo: sempre acompanhado de texto (status não depende só da cor). */
enum class PillTone { POSITIVE, WARNING, NEGATIVE, NEUTRAL }

/** Selo curto com texto e cor (Ativo, Saudável, Falha...). */
@Composable
fun Pill(text: String, tone: PillTone, modifier: Modifier = Modifier) {
    val c = PassGestorTheme.colors
    val (container, content) = when (tone) {
        PillTone.POSITIVE -> c.activeContainer to c.onActiveContainer
        PillTone.WARNING -> c.pendingContainer to c.onPendingContainer
        PillTone.NEGATIVE -> c.suspendedContainer to c.onSuspendedContainer
        PillTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.extraSmall, modifier = modifier) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** Título de seção em caixa alta, como no mockup ("CONTA", "SERVIDOR"). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

/** Círculo com iniciais (decorativo para leitores de tela: o nome vem ao lado). */
@Composable
fun InitialsAvatar(initials: String, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .background(PassGestorTheme.colors.avatarContainer, CircleShape)
            .clearAndSetSemantics { },
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelLarge,
            color = PassGestorTheme.colors.onAvatarContainer,
        )
    }
}

/**
 * Linha de lista densa sobre superfície lisa. Com [onClick], mostra a seta à direita.
 * [titleColor] serve para a linha "Sair e apagar chave" (vermelha).
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    showChevron: Boolean = onClick != null,
    divider: Boolean = true,
    enabled: Boolean = true,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .then(
                    if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                    else Modifier,
                )
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
            if (showChevron) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (divider) HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

/** Ícone à esquerda das linhas da Central de ações. */
@Composable
fun RowIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp))
}

/** Cartão liso com contorno fino (Painel, Saúde). */
@Composable
fun OutlinedCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, PassGestorTheme.colors.line),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(content = content)
    }
}

@Composable
fun CenteredProgress(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

/** Texto de estado vazio, centralizado. */
@Composable
fun EmptyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 40.dp),
    )
}

/**
 * Erro de carga sem dados na tela: servidor inacessível com aviso de VPN (C3) ou a mensagem
 * do servidor (C2/C4), sempre com "Tentar novamente".
 */
@Composable
fun LoadErrorContent(
    error: UiError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    title: String? = null,
) {
    if (error.kind == ErrorKind.UNREACHABLE) {
        UnreachableContent(onRetry = onRetry, loading = loading, modifier = modifier.fillMaxSize())
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        MessageCard(text = error.message(), title = title)
        Spacer(Modifier.padding(top = 16.dp))
        PrimaryButton(stringResource(R.string.action_retry), onRetry, loading = loading)
    }
}

/** Erro com dados já na tela (atualização que falhou): cartão com "Tentar novamente". */
@Composable
fun InlineError(
    prefix: String,
    error: UiError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    MessageCard(
        text = if (error.kind == ErrorKind.UNREACHABLE) {
            stringResource(R.string.unreachable_title) + ". " + stringResource(R.string.unreachable_text)
        } else {
            prefix + " " + error.message()
        },
        modifier = modifier,
    ) {
        TextButton(onClick = onRetry, enabled = enabled, contentPadding = PaddingValues(0.dp)) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

/** Marca do PassGestor (arco de porta) sobre o vermelho da identidade. */
@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    Surface(
        color = PassGestorTheme.colors.brand,
        contentColor = PassGestorTheme.colors.onBrand,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.size(72.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = null,
                tint = PassGestorTheme.colors.onBrand,
                modifier = Modifier.size(72.dp),
            )
        }
    }
}
