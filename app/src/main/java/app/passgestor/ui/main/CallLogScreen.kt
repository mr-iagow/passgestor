package app.passgestor.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.security.CallEntry
import app.passgestor.security.CallLog
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.SecondaryButton
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.FilterChoice
import java.time.Instant

private val RETENTION = CallLog.RETENTION_DAYS.toInt()

fun CallOutcome.tone(): PillTone = when (this) {
    CallOutcome.OK -> PillTone.POSITIVE
    CallOutcome.TIMEOUT, CallOutcome.NETWORK_ERROR -> PillTone.WARNING
    CallOutcome.HTTP_ERROR, CallOutcome.TLS_ERROR -> PillTone.NEGATIVE
    CallOutcome.OTHER -> PillTone.NEUTRAL
}

@Composable
fun outcomeLabel(outcome: String): String = when (CallOutcome.of(outcome)) {
    CallOutcome.OK -> stringResource(R.string.main_calls_outcome_ok)
    CallOutcome.HTTP_ERROR -> stringResource(R.string.main_calls_outcome_http_error)
    CallOutcome.TIMEOUT -> stringResource(R.string.main_calls_outcome_timeout)
    CallOutcome.TLS_ERROR -> stringResource(R.string.main_calls_outcome_tls_error)
    CallOutcome.NETWORK_ERROR -> stringResource(R.string.main_calls_outcome_network_error)
    CallOutcome.OTHER -> stringResource(R.string.main_calls_outcome_other, outcome)
}

@Composable
fun durationLabel(ms: Long): String {
    val d = durationText(ms)
    return stringResource(if (d.seconds) R.string.main_calls_duration_s else R.string.main_calls_duration_ms, d.value)
}

/** Registro de chamadas à API (F2-17). Só lê o registro local; funciona sem VPN. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallLogContent(
    state: CallLogUiState,
    onRefresh: () -> Unit,
    onOnlyErrors: (Boolean) -> Unit,
    onAskClear: () -> Unit,
    onConfirmClear: () -> Unit,
    onDismissClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                stringResource(R.string.main_calls_intro, RETENTION),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChoice(
                    stringResource(R.string.main_calls_filter_all, state.entries.size),
                    selected = !state.onlyErrors,
                    onClick = { onOnlyErrors(false) },
                )
                FilterChoice(
                    stringResource(R.string.main_calls_filter_errors, state.errorCount),
                    selected = state.onlyErrors,
                    onClick = { onOnlyErrors(true) },
                )
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)

        if (state.loading && !state.loaded) {
            CenteredProgress(Modifier.weight(1f))
        } else {
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.weight(1f),
            ) {
                val visible = state.visible
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
                    if (state.failed) {
                        item(key = "error") {
                            MessageCard(
                                text = stringResource(R.string.main_calls_error),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                TextButton(onClick = onRefresh, contentPadding = PaddingValues(0.dp)) {
                                    Text(stringResource(R.string.action_retry))
                                }
                            }
                        }
                    }
                    if (visible.isEmpty()) {
                        item(key = "empty") {
                            EmptyText(
                                stringResource(
                                    if (state.onlyErrors) R.string.main_calls_empty_errors else R.string.main_calls_empty,
                                    RETENTION,
                                ),
                            )
                        }
                    } else {
                        itemsIndexed(visible) { _, entry -> CallRow(entry) }
                    }
                }
            }
        }

        HorizontalDivider(color = PassGestorTheme.colors.line)
        SecondaryButton(
            text = stringResource(R.string.main_calls_clear),
            onClick = onAskClear,
            enabled = state.canClear,
            modifier = Modifier.padding(16.dp),
        )
    }

    if (state.confirmingClear) {
        AlertDialog(
            onDismissRequest = onDismissClear,
            title = { Text(stringResource(R.string.main_calls_clear_title)) },
            text = {
                Text(pluralStringResource(R.plurals.main_calls_clear_text, state.entries.size, state.entries.size))
            },
            confirmButton = {
                TextButton(onClick = onConfirmClear) {
                    Text(stringResource(R.string.main_calls_clear_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissClear) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun CallRow(entry: CallEntry) {
    val outcome = CallOutcome.of(entry.outcome)
    val status = if (entry.status == 0) stringResource(R.string.main_calls_no_status) else entry.status.toString()
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.main_calls_request, entry.method, entry.path),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.main_calls_meta, formatCallTime(entry.at), status, durationLabel(entry.durationMs)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(8.dp))
            Pill(outcomeLabel(entry.outcome), outcome.tone())
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

// ---- Previews (dados fictícios) ----

private val previewCalls = listOf(
    CallEntry(Instant.parse("2026-12-27T13:02:10.120Z"), "GET", "/users.json", 200, 182, "ok"),
    CallEntry(Instant.parse("2026-12-27T13:02:09.900Z"), "GET", "/healthcheck.json", 403, 95, "http_error"),
    CallEntry(Instant.parse("2026-12-27T12:40:00Z"), "GET", "/groups.json", 0, 10_000, "timeout"),
    CallEntry(Instant.parse("2026-12-27T12:39:00Z"), "POST", "/auth/jwt/login.json", 0, 1_240, "network_error"),
    CallEntry(Instant.parse("2026-12-26T09:00:00Z"), "GET", "/auth/verify.json", 0, 310, "tls_error"),
)

@ThemePreviews
@Composable
private fun CallLogPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            CallLogContent(CallLogUiState(entries = previewCalls, loaded = true), {}, {}, {}, {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun CallLogEmptyPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            CallLogContent(CallLogUiState(loaded = true, onlyErrors = true), {}, {}, {}, {}, {})
        }
    }
}
