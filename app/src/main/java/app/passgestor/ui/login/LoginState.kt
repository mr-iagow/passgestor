package app.passgestor.ui.login

import androidx.compose.runtime.Immutable
import app.passgestor.ui.UiError

/** Impressão digital em grupos de 4 caracteres, maiúsculos ("ABCD 1234 ..."). */
fun formatFingerprint(fingerprint: String): String =
    fingerprint.filterNot { it.isWhitespace() }.uppercase().chunked(4).joinToString(" ")

/** Problema com o arquivo da chave escolhido. */
enum class KeyFileError { TOO_LARGE, NOT_PRIVATE_KEY, UNREADABLE }

/** O que "Tentar novamente" repete na tela de servidor inacessível. */
enum class RetryAction { PREPARE, LOGIN, LOGIN_MFA }

/** Aviso mostrado no Setup ao voltar de uma sessão. */
enum class LoginNotice { SESSION_EXPIRED, LOGGED_OUT }

/** Etapas do fluxo de entrada. */
sealed interface LoginStep {
    /** Configurar este aparelho: servidor, chave e passphrase. */
    data object Setup : LoginStep

    /** Conferir a impressão digital da chave do servidor (40 hex, sem espaços). */
    data class ConfirmServer(val fingerprint: String) : LoginStep

    /** Código de 6 dígitos pedido pelo servidor. */
    data class Mfa(val fingerprint: String) : LoginStep

    /** Servidor inacessível (VPN desligada ou timeout). */
    data class Unreachable(val retry: RetryAction, val fingerprint: String?) : LoginStep

    /** Login feito. [sessionId] muda a cada login. */
    data class LoggedIn(val host: String, val sessionId: Long) : LoginStep
}

@Immutable
data class LoginUiState(
    val step: LoginStep = LoginStep.Setup,
    val serverUrl: String = "",
    /** Nome do arquivo da chave escolhido, se o seletor informou. */
    val keyFileName: String? = null,
    /** Há uma chave válida carregada na memória (o conteúdo nunca fica no estado). */
    val hasKey: Boolean = false,
    val keyFileError: KeyFileError? = null,
    val passphrase: String = "",
    val mfaCode: String = "",
    val loading: Boolean = false,
    val error: UiError? = null,
    val notice: LoginNotice? = null,
) {
    val canVerify: Boolean
        get() = serverUrl.isNotBlank() && hasKey && passphrase.isNotEmpty() && !loading

    val canConfirmMfa: Boolean
        get() = mfaCode.length == MFA_LENGTH && !loading

    // Nunca mostra passphrase nem código MFA.
    override fun toString(): String =
        "LoginUiState(step=$step, serverUrl=$serverUrl, keyFileName=$keyFileName, hasKey=$hasKey, " +
            "keyFileError=$keyFileError, passphrase=***, mfaCode=***, loading=$loading, " +
            "error=$error, notice=$notice)"

    companion object {
        const val MFA_LENGTH = 6
    }
}
