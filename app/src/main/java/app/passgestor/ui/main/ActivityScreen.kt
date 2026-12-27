package app.passgestor.ui.main

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.passgestor.R
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityLog
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PrimaryButton
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.components.ThemePreviews
import app.passgestor.ui.theme.PassGestorTheme
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

private val RETENTION = ActivityLog.RETENTION_DAYS.toInt()

/**
 * Aba Atividade com o seletor do sistema para o CSV (F3-05 itens 13-18). Antes de abrir o
 * seletor chama [onExpectExternal] (AutoLock.expectExternal). O arquivo é gravado pelo
 * ViewModel fora da thread principal; o resultado aparece no snackbar do MainShell.
 */
@Composable
fun ActivityTab(vm: ActivityViewModel, onExpectExternal: () -> Unit, modifier: Modifier = Modifier) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val resources = context.resources
    val resolver = context.contentResolver
    val currentExpect by rememberUpdatedState(onExpectExternal)
    LaunchedEffect(vm) { vm.open() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CSV_MIME)) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult // cancelou o seletor: nada é gravado
        vm.export(
            encode = { encodeActivityCsv(it, resources) },
            write = { bytes ->
                val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("sem saída")
                out.use { it.write(bytes) }
            },
        )
    }

    ActivityContent(
        state = state,
        now = Instant.now(),
        onRefresh = vm::refresh,
        onExport = vm::askExport,
        onConfirmExport = {
            if (vm.confirmExport()) {
                currentExpect()
                picker.launch(activityCsvFileName(LocalDate.now()))
            }
        },
        onDismissExport = vm::dismissExport,
        modifier = modifier,
    )
}

private const val CSV_MIME = "text/csv"

/** Atividade (F3-05 itens 8, 9 e 13): o que foi feito neste aparelho, a mais recente primeiro. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityContent(
    state: ActivityUiState,
    now: Instant,
    onRefresh: () -> Unit,
    onExport: () -> Unit,
    onConfirmExport: () -> Unit,
    onDismissExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background),
        ) {
            SectionHeader(stringResource(R.string.main_activity_section))
            Text(
                stringResource(R.string.main_activity_intro, RETENTION),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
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
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
                    if (state.entries.isEmpty()) {
                        item(key = "empty") { EmptyText(stringResource(R.string.main_activity_empty, RETENTION)) }
                    } else {
                        itemsIndexed(state.entries) { _, entry -> ActivityRow(entry, now) }
                    }
                }
            }
        }

        HorizontalDivider(color = PassGestorTheme.colors.line)
        PrimaryButton(
            text = stringResource(R.string.main_activity_export),
            onClick = onExport,
            enabled = state.canExport,
            loading = state.exporting,
            modifier = Modifier.padding(16.dp),
        )
    }

    if (state.confirmingExport) {
        AlertDialog(
            onDismissRequest = onDismissExport,
            title = { Text(stringResource(R.string.main_activity_export_title)) },
            text = { Text(stringResource(R.string.main_activity_export_warning)) },
            confirmButton = {
                TextButton(onClick = onConfirmExport) { Text(stringResource(R.string.main_activity_export_continue)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissExport) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** Uma linha: ação, "Hoje, 01:12 · Ana Souza" (com o motivo da falha, se houver) e o selo por texto. */
@Composable
fun ActivityRow(entry: ActivityEntry, now: Instant, divider: Boolean = true) {
    ListRow(
        title = activityActionText(entry).resolve(),
        subtitle = activityMetaText(entry, now),
        trailing = { Pill(stringResource(activityOutcomeText(entry.outcome)), entry.outcome.tone()) },
        showChevron = false,
        divider = divider,
    )
}

@Composable
private fun activityMetaText(entry: ActivityEntry, now: Instant): String {
    var text = activityWhenText(activityWhen(entry.at, now)).resolve()
    activityActorLabel(entry)?.let { text = stringResource(R.string.main_activity_meta, text, it) }
    activityReasonText(entry)?.let { text = stringResource(R.string.main_activity_meta, text, stringResource(it)) }
    return text
}

// ---- Previews (dados fictícios) ----

private val previewNow: Instant = Instant.parse("2026-12-27T15:00:00Z")

internal val previewActivity = listOf(
    ActivityEntry(
        Instant.parse("2026-12-27T04:12:00Z"), "Ana Souza", "ana.souza@example.com", ActivityAction.INVITE,
        "u-4", "Diego Rocha", "diego.rocha@example.com", "papel user", ActivityOutcome.SUCCESS, "",
    ),
    ActivityEntry(
        Instant.parse("2026-12-27T03:40:00Z"), "Ana Souza", "ana.souza@example.com", ActivityAction.SUSPEND,
        "u-5", "Elisa Prado", "elisa.prado@example.com", "", ActivityOutcome.FAILED, "SESSION_EXPIRED",
    ),
    ActivityEntry(
        Instant.parse("2026-12-26T18:05:00Z"), "Ana Souza", "ana.souza@example.com", ActivityAction.UPDATE,
        "u-2", "Carla Mendes", "carla.mendes@example.com", "papel user → admin", ActivityOutcome.SUCCESS, "",
    ),
    ActivityEntry(
        Instant.parse("2026-12-20T12:00:00Z"), "Ana Souza", "ana.souza@example.com", ActivityAction.RESET_MFA,
        "u-3", "Bruno Lima", "bruno.lima@example.com", "", ActivityOutcome.NO_RESPONSE, "UNREACHABLE",
    ),
    ActivityEntry(
        Instant.parse("2026-12-19T12:00:00Z"), "Ana Souza", "ana.souza@example.com", ActivityAction.SUSPEND,
        "u-1", "Ana Souza", "ana.souza@example.com", "", ActivityOutcome.BLOCKED, "SELF_ACTION",
    ),
)

@ThemePreviews
@Composable
private fun ActivityPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActivityContent(ActivityUiState(entries = previewActivity, loaded = true), previewNow, {}, {}, {}, {})
        }
    }
}

@ThemePreviews
@Composable
private fun ActivityEmptyPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            ActivityContent(ActivityUiState(loaded = true), previewNow, {}, {}, {}, {})
        }
    }
}
