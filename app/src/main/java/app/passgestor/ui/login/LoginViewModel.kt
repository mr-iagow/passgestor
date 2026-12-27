package app.passgestor.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.BuildConfig
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.classify
import app.passgestor.security.KeyFileResult
import app.passgestor.ui.UiError
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fluxo de entrada: Setup → conferir servidor → (MFA) → [LoginStep.LoggedIn].
 *
 * @param scope escopo do ViewModel (teste: passe um escopo com o dispatcher de teste).
 * @param io onde ler o arquivo da chave (teste: o dispatcher de teste).
 * @param allowLoopbackHttp aceita `http://` só para `localhost`, `127.0.0.1` e `::1`
 *   (testes de ponta a ponta). Padrão: só em build de depuração. Ver [isAllowedServerUrl].
 */
class LoginViewModel(
    private val gateway: PassboltGateway,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val allowLoopbackHttp: Boolean = BuildConfig.DEBUG,
) : ViewModel(scope) {

    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** Chave armorada só em memória, fora do estado observável. */
    private var armoredKey: String? = null
    private var job: Job? = null
    private var sessionCounter = 0L

    // ---- Setup ----

    fun onServerUrlChange(value: String) {
        if (value == _state.value.serverUrl) return
        _state.update { it.copy(serverUrl = value, error = null, notice = null) }
    }

    fun onPassphraseChange(value: String) {
        if (value == _state.value.passphrase) return
        _state.update { it.copy(passphrase = value, error = null, notice = null) }
    }

    /** Lê o arquivo escolhido fora da thread principal; [read] chama `KeyFileReader.read`. */
    fun onKeyFileChosen(read: () -> KeyFileResult) {
        viewModelScope.launch {
            val result = withContext(io) {
                runCatching { read() }.getOrElse { KeyFileResult.Unreadable }
            }
            onKeyFileResult(result)
        }
    }

    fun onKeyFileResult(result: KeyFileResult) {
        val error = when (result) {
            is KeyFileResult.Ok -> null
            KeyFileResult.TooLarge -> KeyFileError.TOO_LARGE
            KeyFileResult.NotPrivateKey -> KeyFileError.NOT_PRIVATE_KEY
            KeyFileResult.Unreadable -> KeyFileError.UNREADABLE
        }
        if (result is KeyFileResult.Ok) {
            armoredKey = result.armoredKey
            _state.update {
                it.copy(keyFileName = result.fileName, hasKey = true, keyFileError = null, error = null, notice = null)
            }
        } else {
            armoredKey = null
            _state.update { it.copy(keyFileName = null, hasKey = false, keyFileError = error) }
        }
    }

    /** "Verificar e continuar": abre a chave e busca a impressão digital do servidor. */
    fun onVerify() {
        if (!_state.value.canVerify || armoredKey == null) return
        if (rejectInsecureUrl()) return
        launchAction { doPrepare() }
    }

    // ---- Conferir servidor ----

    /** "Confere, entrar". */
    fun onConfirmServer() {
        val step = _state.value.step as? LoginStep.ConfirmServer ?: return
        launchAction { doLogin(step.fingerprint, "", RetryAction.LOGIN) }
    }

    // ---- MFA ----

    fun onMfaCodeChange(value: String) {
        val digits = value.filter { it in '0'..'9' }.take(LoginUiState.MFA_LENGTH)
        _state.update { it.copy(mfaCode = digits, error = null) }
    }

    fun onConfirmMfa() {
        val s = _state.value
        val step = s.step as? LoginStep.Mfa ?: return
        if (!s.canConfirmMfa) return
        launchAction { doLogin(step.fingerprint, s.mfaCode, RetryAction.LOGIN_MFA) }
    }

    // ---- Servidor inacessível ----

    /** Repete a última ação que falhou por rede. */
    fun onRetry() {
        val step = _state.value.step as? LoginStep.Unreachable ?: return
        val fingerprint = step.fingerprint
        launchAction {
            when {
                step.retry == RetryAction.PREPARE || fingerprint == null -> doPrepare()
                step.retry == RetryAction.LOGIN -> doLogin(fingerprint, "", RetryAction.LOGIN)
                else -> doLogin(fingerprint, _state.value.mfaCode, RetryAction.LOGIN_MFA)
            }
        }
    }

    // ---- Navegação ----

    /** "Cancelar" ou voltar do sistema nas telas de conferência, MFA ou erro: volta ao Setup. */
    fun onBackToSetup() {
        job?.cancel()
        gateway.clear()
        _state.update { it.copy(step = LoginStep.Setup, loading = false, mfaCode = "", error = null) }
    }

    /** A sessão terminou (sair ou expirada): volta ao Setup mantendo só a URL. */
    fun onSessionEnded(expired: Boolean) {
        job?.cancel()
        armoredKey = null
        gateway.clear()
        val url = _state.value.serverUrl
        _state.value = LoginUiState(
            serverUrl = url,
            notice = if (expired) LoginNotice.SESSION_EXPIRED else LoginNotice.LOGGED_OUT,
        )
    }

    // ---- Interno ----

    private fun launchAction(block: suspend () -> Unit) {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, error = null, notice = null) }
        job = viewModelScope.launch { block() }
    }

    /**
     * Seção 8.4 (só HTTPS): o núcleo aceita `http` em loopback e o Go ignora a
     * `network_security_config`, então o app recusa antes de chamar o gateway.
     * @return true se recusou (estado já mostra [ErrorKind.INSECURE_URL]).
     */
    private fun rejectInsecureUrl(): Boolean {
        if (isAllowedServerUrl(_state.value.serverUrl, allowLoopbackHttp)) return false
        _state.update {
            it.copy(
                step = LoginStep.Setup,
                loading = false,
                error = UiError(ErrorKind.INSECURE_URL, INSECURE_URL_DETAIL),
                notice = null,
            )
        }
        return true
    }

    private suspend fun doPrepare() {
        val s = _state.value
        val key = armoredKey
        if (key == null) {
            _state.update { it.copy(step = LoginStep.Setup, loading = false) }
            return
        }
        if (rejectInsecureUrl()) return
        try {
            val fingerprint = gateway.prepare(s.serverUrl.trim(), key, s.passphrase)
            _state.update {
                it.copy(step = LoginStep.ConfirmServer(fingerprint), loading = false, error = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure(UiError.from(classify(e)), RetryAction.PREPARE, null)
        }
    }

    private suspend fun doLogin(fingerprint: String, totp: String, retry: RetryAction) {
        try {
            gateway.login(fingerprint, totp)
            // Sucesso: chave e passphrase saem da memória do app.
            armoredKey = null
            sessionCounter++
            val url = _state.value.serverUrl.trim()
            _state.value = LoginUiState(
                serverUrl = url,
                step = LoginStep.LoggedIn(hostOf(url), sessionCounter),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = UiError.from(classify(e))
            when (error.kind) {
                ErrorKind.MFA_REQUIRED -> _state.update {
                    it.copy(step = LoginStep.Mfa(fingerprint), loading = false, mfaCode = "", error = null)
                }
                ErrorKind.MFA_INVALID -> _state.update {
                    it.copy(step = LoginStep.Mfa(fingerprint), loading = false, mfaCode = "", error = error)
                }
                else -> onFailure(error, retry, fingerprint)
            }
        }
    }

    private fun onFailure(error: UiError, retry: RetryAction, fingerprint: String?) {
        if (error.kind == ErrorKind.UNREACHABLE) {
            _state.update {
                it.copy(step = LoginStep.Unreachable(retry, fingerprint), loading = false, error = null)
            }
        } else {
            gateway.clear()
            _state.update {
                it.copy(step = LoginStep.Setup, loading = false, mfaCode = "", error = error)
            }
        }
    }

    companion object {
        /** Texto técnico do erro (a tela mostra `error_insecure_url`). */
        const val INSECURE_URL_DETAIL = "Use https://"

        private val LoopbackHosts = setOf("localhost", "127.0.0.1", "::1")

        /**
         * Regra de endereço do servidor (função pura): só `https://` (sem diferenciar
         * maiúsculas, após `trim`). Com [allowLoopbackHttp], aceita também `http://`
         * cujo host seja exatamente `localhost`, `127.0.0.1` ou `::1`.
         */
        fun isAllowedServerUrl(url: String, allowLoopbackHttp: Boolean): Boolean {
            val trimmed = url.trim()
            if (trimmed.startsWith("https://", ignoreCase = true)) return true
            if (!allowLoopbackHttp || !trimmed.startsWith("http://", ignoreCase = true)) return false
            val host = runCatching { URI(trimmed).host }.getOrNull() ?: return false
            return host.removeSurrounding("[", "]").lowercase() in LoopbackHosts
        }

        /** Host para o subtítulo da barra ("pass.empresa.com · conectado"). */
        fun hostOf(url: String): String {
            val trimmed = url.trim()
            return runCatching { URI(trimmed).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: trimmed
        }
    }
}
