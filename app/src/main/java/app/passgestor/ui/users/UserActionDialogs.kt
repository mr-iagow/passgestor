package app.passgestor.ui.users

import android.content.res.Resources
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.passgestor.R
import app.passgestor.ui.WriteKind
import app.passgestor.ui.writeMessage

// Partes das ações de usuário usadas pelo Detalhe e pelo menu "⋮" da lista (F3-13 item 4):
// mesma confirmação, mesmas mensagens. A regra fica no UserDetailActionsViewModel.

/** Tipo da mensagem de erro (F3-09 item 5) conforme a ação. */
internal fun writeKindOf(action: DetailAction?): WriteKind = when (action) {
    DetailAction.RESEND_INVITE -> WriteKind.RESEND_INVITE
    DetailAction.RESET_MFA -> WriteKind.RESET_MFA
    else -> WriteKind.GENERIC
}

/** Mensagem de sucesso (snackbar). Reenviar não promete que o e-mail chegou (contrato 6.2). */
internal fun detailDoneMessage(resources: Resources, done: DetailDone): String {
    val name = done.target.name
    return when (done.action) {
        DetailAction.SUSPEND -> resources.getString(R.string.users_suspend_done, name)
        DetailAction.REACTIVATE -> resources.getString(R.string.users_reactivate_done, name)
        DetailAction.RESEND_INVITE -> resources.getString(R.string.users_resend_done, done.target.email)
        DetailAction.RESET_MFA -> resources.getString(R.string.users_mfa_done, name)
    }
}

/**
 * Confirmação de suspender ou redefinir MFA (aberta em [DetailActionsState.confirm]). O erro da
 * chamada aparece dentro dela; durante a chamada não fecha (C12).
 */
@Composable
internal fun DetailConfirmDialog(
    state: DetailActionsState,
    targetName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val confirm = state.confirm ?: return
    val error = state.error?.writeMessage(targetName, writeKindOf(confirm))
    when (confirm) {
        DetailAction.SUSPEND -> ConfirmDialog(
            title = stringResource(R.string.users_suspend_title, targetName),
            text = stringResource(R.string.users_suspend_text),
            confirmText = stringResource(R.string.users_suspend_confirm),
            destructive = true,
            busy = state.busy,
            error = error,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
        DetailAction.RESET_MFA -> ConfirmDialog(
            title = stringResource(R.string.users_mfa_title, targetName),
            text = stringResource(R.string.users_mfa_text),
            confirmText = stringResource(R.string.users_mfa_confirm),
            destructive = true,
            busy = state.busy,
            error = error,
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
        else -> Unit
    }
}

/**
 * Erro de uma ação sem confirmação aberta (reativar, reenviar) iniciada pelo menu da lista:
 * a lista não tem área fixa para o cartão de erro do Detalhe, então vai num diálogo (C2, C12).
 * Sem "Tentar novamente": o usuário toca a ação de novo.
 */
@Composable
internal fun WriteErrorDialog(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.users_menu_error_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.users_menu_error_ok)) }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}
