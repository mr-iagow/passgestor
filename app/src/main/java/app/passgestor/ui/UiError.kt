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
    ErrorKind.READ_ONLY,
    ErrorKind.SELF_ACTION,
    ErrorKind.LAST_ADMIN,
    ErrorKind.CONFIRMATION_MISMATCH,
    ErrorKind.UNKNOWN_ROLE,
    ErrorKind.INVALID_INPUT,
    -> stringResource(R.string.error_not_allowed, detail)
    ErrorKind.UNKNOWN ->
        if (detail.isBlank()) stringResource(R.string.error_unknown_empty)
        else stringResource(R.string.error_unknown, detail)
}
