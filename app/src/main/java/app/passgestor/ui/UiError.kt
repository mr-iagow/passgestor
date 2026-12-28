package app.passgestor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import app.passgestor.R
import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind

/** Erro pronto para a tela: o tipo decide a mensagem em pt-BR; [detail] é o texto do servidor. */
@Immutable
data class UiError(val kind: ErrorKind, val detail: String = "") {
    companion object {
        fun from(e: CoreException) = UiError(e.kind, e.detail)
    }
}

/** Alerta de segurança: mostrar com destaque e sem opção de ignorar. */
val UiError.isSecurityAlert: Boolean
    get() = kind == ErrorKind.SERVER_MISMATCH || kind == ErrorKind.CERTIFICATE

@Composable
fun UiError.title(): String? = when (kind) {
    ErrorKind.SERVER_MISMATCH, ErrorKind.CERTIFICATE -> stringResource(R.string.error_title_security)
    else -> null
}

@Composable
fun UiError.message(): String = when (kind) {
    ErrorKind.INSECURE_URL -> stringResource(R.string.error_insecure_url)
    ErrorKind.BAD_KEY -> stringResource(R.string.error_bad_key)
    ErrorKind.SERVER_MISMATCH -> stringResource(R.string.error_server_mismatch)
    ErrorKind.AUTH_REFUSED -> stringResource(R.string.error_auth_refused)
    ErrorKind.NOT_ADMIN -> stringResource(R.string.error_not_admin)
    ErrorKind.MFA_REQUIRED -> stringResource(R.string.error_mfa_required)
    ErrorKind.MFA_INVALID -> stringResource(R.string.error_mfa_invalid)
    ErrorKind.SESSION_EXPIRED -> stringResource(R.string.error_session_expired)
    ErrorKind.UNREACHABLE -> stringResource(R.string.error_unreachable)
    ErrorKind.CERTIFICATE -> stringResource(R.string.error_certificate)
    ErrorKind.HEALTH_UNAVAILABLE -> stringResource(R.string.error_health_unavailable)
    ErrorKind.READ_ONLY -> stringResource(R.string.users_error_read_only)
    ErrorKind.SELF_ACTION -> stringResource(R.string.users_error_self_action)
    ErrorKind.LAST_ADMIN -> stringResource(R.string.users_error_last_admin_generic)
    ErrorKind.UNKNOWN_ROLE -> stringResource(R.string.users_error_unknown_role)
    ErrorKind.INVALID_INPUT ->
        if (detail.isBlank()) stringResource(R.string.users_error_invalid_input_empty)
        else stringResource(R.string.users_error_invalid_input, detail.trim().trimEnd('.'))
    ErrorKind.NOT_PENDING -> stringResource(R.string.users_error_not_pending)
    ErrorKind.ACTION_UNAVAILABLE -> stringResource(R.string.users_error_action_unavailable)
    ErrorKind.RESOURCE_GONE -> stringResource(R.string.error_resource_gone)
    ErrorKind.DECRYPT_FAILED -> stringResource(R.string.error_decrypt_failed)
    ErrorKind.TOTP_INVALID -> stringResource(R.string.error_totp_invalid)
    ErrorKind.CONFLICT -> stringResource(R.string.error_conflict)
    ErrorKind.PERMISSION_DENIED -> stringResource(R.string.error_permission_denied)
    ErrorKind.NO_OWNER -> stringResource(R.string.error_no_owner)
    ErrorKind.METADATA_KEY_UNTRUSTED -> stringResource(R.string.error_metadata_key_untrusted)
    ErrorKind.METADATA_KEY_UNAVAILABLE -> stringResource(R.string.error_metadata_key_unavailable)
    ErrorKind.DELETE_BLOCKED -> stringResource(R.string.error_delete_blocked)
    ErrorKind.NO_MANAGER -> stringResource(R.string.error_no_manager)
    ErrorKind.NOT_EMPTY -> stringResource(R.string.error_not_empty)
    ErrorKind.CONFIRMATION_MISMATCH -> stringResource(R.string.error_not_allowed, detail)
    ErrorKind.UNKNOWN ->
        if (detail.isBlank()) stringResource(R.string.error_unknown_empty)
        else stringResource(R.string.error_unknown, detail)
}

/** De onde veio o erro de escrita: muda o texto de [ErrorKind.ACTION_UNAVAILABLE]. */
enum class WriteKind { GENERIC, RESEND_INVITE, RESET_MFA }

/**
 * Mensagem de erro de uma ação de escrita (contrato 7.2):
 * - [ErrorKind.UNREACHABLE] (inclusive timeout): "Sem resposta do servidor..." (C12), porque a
 *   alteração pode ter sido feita;
 * - [ErrorKind.LAST_ADMIN] com o nome de [targetName];
 * - [ErrorKind.ACTION_UNAVAILABLE] conforme [kind];
 * - o resto igual a [message] (C2: texto do servidor quando houver).
 */
@Composable
fun UiError.writeMessage(targetName: String, kind: WriteKind = WriteKind.GENERIC): String = when (this.kind) {
    ErrorKind.UNREACHABLE -> stringResource(R.string.users_error_no_response)
    ErrorKind.LAST_ADMIN ->
        if (targetName.isBlank()) stringResource(R.string.users_error_last_admin_generic)
        else stringResource(R.string.users_error_last_admin, targetName)
    ErrorKind.ACTION_UNAVAILABLE -> when (kind) {
        WriteKind.RESEND_INVITE -> stringResource(R.string.users_error_action_unavailable_resend)
        WriteKind.RESET_MFA -> stringResource(R.string.users_error_action_unavailable_mfa)
        WriteKind.GENERIC -> stringResource(R.string.users_error_action_unavailable)
    }
    else -> message()
}
