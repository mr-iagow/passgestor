package app.passgestor.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Health
import app.passgestor.data.HealthLevel
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.OutlinedCard
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme

@Composable
fun healthItemLabel(item: HealthItem): String = stringResource(
    when (item) {
        HealthItem.APPLICATION -> R.string.main_health_application
        HealthItem.DATABASE -> R.string.main_health_database
        HealthItem.GPG -> R.string.main_health_gpg
        HealthItem.SSL -> R.string.main_health_ssl
        HealthItem.SMTP -> R.string.main_health_smtp
    },
)

@Composable
fun healthItemsText(items: List<HealthItem>): String {
    val sep = stringResource(R.string.main_list_separator)
    return items.map { healthItemLabel(it) }.joinToString(sep)
}

fun HealthLevel.tone(): PillTone = when (this) {
    HealthLevel.OK -> PillTone.POSITIVE
    HealthLevel.WARN -> PillTone.WARNING
    HealthLevel.FAIL -> PillTone.NEGATIVE
    HealthLevel.UNKNOWN -> PillTone.NEUTRAL
}

/** Selo do item: "OK", "Atenção", "Falha", "Não informado" (texto e cor). */
@Composable
fun HealthLevelPill(level: HealthLevel) {
    val label = when (level) {
        HealthLevel.OK -> R.string.main_health_level_ok
        HealthLevel.WARN -> R.string.main_health_level_warn
        HealthLevel.FAIL -> R.string.main_health_level_fail
        HealthLevel.UNKNOWN -> R.string.main_health_level_unknown
    }
    Pill(stringResource(label), level.tone())
}

/** Saúde do servidor (F2-13). Sem "Testar e-mail" (Fase 6). */
@Composable
fun HealthContent(
    health: Loadable<Health>,
    onCheckAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val data = health.data
    val error = health.error
    when {
        data == null && error?.kind == ErrorKind.HEALTH_UNAVAILABLE ->
            Unavailable(health.loading, onCheckAgain, modifier)
        data == null && error != null ->
            LoadErrorContent(error, onRetry = onCheckAgain, loading = health.loading, modifier = modifier)
        data == null -> CenteredProgress(modifier)
        else -> Column(
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            if (error != null) {
                if (error.kind == ErrorKind.HEALTH_UNAVAILABLE) {
                    MessageCard(
                        text = stringResource(R.string.main_health_unavailable_text),
                        title = stringResource(R.string.main_health_unavailable_title),
                        tone = MessageTone.INFO,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    )
                } else {
                    InlineError(
                        prefix = stringResource(R.string.main_refresh_failed),
                        error = error,
                        onRetry = onCheckAgain,
                        enabled = !health.loading,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    )
                }
            }
            SectionHeader(stringResource(R.string.main_health_section))
            OutlinedCard(Modifier.padding(horizontal = 16.dp)) {
                HealthItem.entries.forEachIndexed { i, item ->
                    val level = data.levelOf(item)
                    val fixed = stringResource(
                        when (level) {
                            HealthLevel.OK -> R.string.main_health_text_ok
                            HealthLevel.WARN -> R.string.main_health_text_warn
                            HealthLevel.FAIL -> R.string.main_health_text_fail
                            HealthLevel.UNKNOWN -> R.string.main_health_text_unknown
                        },
                    )
                    val detail = data.detailOf(item)
                    ListRow(
                        title = healthItemLabel(item),
                        subtitle = if (detail != null) stringResource(R.string.main_health_text_detail, fixed, detail) else fixed,
                        trailing = { HealthLevelPill(level) },
                        divider = i < HealthItem.entries.lastIndex,
                    )
                }
            }
            formatClock(data.checkedAt)?.let { time ->
                Text(
                    stringResource(R.string.main_health_checked, time),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            SecondaryButton(
                text = stringResource(R.string.main_health_check_again),
                onClick = onCheckAgain,
                enabled = !health.loading,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun Unavailable(loading: Boolean, onCheckAgain: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(16.dp)) {
        MessageCard(
            text = stringResource(R.string.main_health_unavailable_text),
            title = stringResource(R.string.main_health_unavailable_title),
            tone = MessageTone.INFO,
        )
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(R.string.main_health_check_again), onCheckAgain, loading = loading)
    }
}

// ---- Previews (dados fictícios) ----

internal val previewHealth = Health(
    application = HealthLevel.OK,
    database = HealthLevel.OK,
    gpg = HealthLevel.OK,
    ssl = HealthLevel.WARN,
    smtp = HealthLevel.UNKNOWN,
    checkedAt = "2026-12-27T10:00:00Z",
    details = mapOf("ssl" to "warn: notSelfSigned"),
)

@ThemePreviews
@Composable
private fun HealthPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            HealthContent(Loadable(previewHealth), {})
        }
    }
}

@ThemePreviews
@Composable
private fun HealthUnavailablePreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            HealthContent(Loadable(error = UiError(ErrorKind.HEALTH_UNAVAILABLE)), {})
        }
    }
}
