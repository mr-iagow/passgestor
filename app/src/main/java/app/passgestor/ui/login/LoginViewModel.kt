package app.passgestor.ui.login

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.BuildConfig
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.classify
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyFileResult
import app.passgestor.security.StoredAccount
import app.passgestor.security.VaultResult
import app.passgestor.ui.UiError
import app.passgestor.ui.unlock.AwayTimer
import app.passgestor.ui.unlock.KeyVault
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Primeiro acesso: Setup → conferir servidor → (MFA) → [LoginStep.EnableBiometric]
 * → ([LoginStep.KeySaved]) → [LoginStep.LoggedIn].
 *
 * Sem [keyVault] (testes da Fase 1) o login vai direto a [LoginStep.LoggedIn].
 *
 * @param scope escopo do ViewModel (teste: passe um escopo com o dispatcher de teste).
 * @param io onde ler o arquivo da chave (teste: o dispatcher de teste).
 * @param allowLoopbackHttp aceita `http://` só para `localhost`, `127.0.0.1` e `::1`
 *   (testes de ponta a ponta). Padrão: só em build de depuração. Ver [isAllowedServerUrl].
 * @param keyVault cofre para "Ativar biometria"; null pula a etapa.
 * @param awayGraceMillis tempo fora do app na tela de MFA antes de descartar tudo.
 */
class LoginViewModel(
    private val gateway: PassboltGateway,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val allowLoopbackHttp: Boolean = BuildConfig.DEBUG,
    private val keyVault: KeyVault? = null,
    awayGraceMillis: Long = AwayTimer.DEFAULT_GRACE_MILLIS,
) : ViewModel(scope) {

    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** Chave armorada só em memória, fora do estado observável. */
    private var armoredKey: String? = null
    private var job: Job? = null
    private var sessionCounter = 0L

    /** URL usada no `prepare` (a mesma do login, do subtítulo e do cofre). */
    private var preparedUrl: String? = null

    /** Chave e passphrase entre o login e "Ativar biometria"; zeradas depois. */
    private var pendingKey: String? = null
    private var pendingPassphrase: CharArray? = null
    private var pendingFingerprint: String? = null
    private var profileName: String? = null
    private var profileEmail: String? = null

    private val away = AwayTimer(awayGraceMillis)
    private val awayGrace = awayGraceMillis

    /** Descarta a MFA quando o prazo fora do app estoura, mesmo sem o app voltar (B1). */
    private var awayJob: Job? = null

    /**
     * Campo da passphrase da tela (criado na primeira chamada; os testes de JVM não usam).
     * Fica aqui, e não na composição, para ser apagado mesmo com a tela em segundo plano.
     */
    private var field: TextFieldState? = null

    fun passphraseField(): TextFieldState =
        field ?: TextFieldState(_state.value.passphrase).also { field = it }

    /**
     * Conta da sessão aberta pelo último login (dados não secretos: servidor preparado,
     * impressão digital confirmada, arquivo, nome e e-mail). Existe mesmo sem guardar a
     * chave, para o `MainShell` mostrar host e impressão digital.
     */
    var sessionAccount: StoredAccount? = null
        private set
    private var sessionFingerprint: String? = null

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

    // ---- Ativar biometria ----

    /** "Ativar biometria": guarda chave e passphrase no cofre (prompt de biometria). */
    fun onEnableBiometric() {
        val s = _state.value
        val step = s.step as? LoginStep.EnableBiometric ?: return
        val vault = keyVault ?: return
        if (s.loading || step.status != BiometricStatus.AVAILABLE) return
        val key = pendingKey
        val passphrase = pendingPassphrase
        val fingerprint = pendingFingerprint
        val url = preparedUrl
        if (key == null || passphrase == null || fingerprint == null || url == null) {
            _state.update { it.copy(step = step.copy(message = BiometricMessage.ERROR)) }
            return
        }
        _state.update { it.copy(loading = true, step = step.copy(message = null)) }
        job = viewModelScope.launch {
            val account = StoredAccount(
                serverUrl = url,
                fingerprint = fingerprint,
                keyFileName = s.keyFileName,
                displayName = profileName,
                email = profileEmail,
            )
            val result = try {
                vault.save(account, key, passphrase)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                VaultResult.Error
            }
            if (result is VaultResult.Ok) {
                dropSecrets()
                _state.update { it.copy(step = LoginStep.KeySaved(s.keyFileName), loading = false) }
            } else {
                val message = when (result) {
                    VaultResult.Cancelled -> BiometricMessage.CANCELLED
                    VaultResult.TooManyFailures, VaultResult.LockedOut -> BiometricMessage.FAILED
                    else -> BiometricMessage.ERROR
                }
                _state.update { it.copy(step = step.copy(message = message), loading = false) }
            }
        }
    }

    /** "Agora não" ou "Continuar": entra sem guardar nada. */
    fun onSkipBiometric() {
        val s = _state.value
        if (s.step !is LoginStep.EnableBiometric || s.loading) return
        finishLogin()
    }

    /** "Entendi" no lembrete de apagar o arquivo. */
    fun onKeySavedAck() {
        if (_state.value.step !is LoginStep.KeySaved) return
        finishLogin()
    }

    /** "Voltar" em "Ativar biometria": encerra a sessão e volta ao Setup só com o servidor. */
    fun onBackFromBiometric() {
        if (_state.value.step !is LoginStep.EnableBiometric) return
        job?.cancel()
        field?.clearText()
        dropPending()
        armoredKey = null
        // Sessão aberta: logout no servidor (o gateway descarta tudo da memória na hora).
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { gateway.logout() }
        val url = _state.value.serverUrl
        preparedUrl = null
        _state.value = LoginUiState(serverUrl = url)
    }

    // ---- Segundo plano (MFA no autenticador) ----

    /** A tela saiu de vista ([nowMillis] em `elapsedRealtime`). */
    fun onAppStopped(nowMillis: Long) {
        awayJob?.cancel()
        awayJob = null
        if (_state.value.step !is LoginStep.Mfa) {
            away.reset()
            return
        }
        away.stopped(nowMillis)
        // Relógio de reserva para quando o app não volta; o de onAppStarted (elapsedRealtime)
        // cobre o tempo com o aparelho dormindo, em que o delay não anda.
        awayJob = viewModelScope.launch {
            delay(awayGrace + 1)
            if (_state.value.step is LoginStep.Mfa) discardAfterAway()
        }
    }

    /** A tela voltou: na MFA, depois do prazo, descarta a tentativa e volta ao Setup. */
    fun onAppStarted(nowMillis: Long) {
        awayJob?.cancel()
        awayJob = null
        if (away.started(nowMillis) && _state.value.step is LoginStep.Mfa) discardAfterAway()
    }

    /** Prazo da MFA estourou: chave, passphrase e código saem da memória; fica só a URL. */
    private fun discardAfterAway() {
        reset(null)
    }

    // ---- Navegação ----

    /** "Cancelar" ou voltar do sistema nas telas de conferência, MFA ou erro: volta ao Setup. */
    fun onBackToSetup() {
        job?.cancel()
        awayJob?.cancel()
        awayJob = null
        gateway.clear()
        _state.update { it.copy(step = LoginStep.Setup, loading = false, mfaCode = "", error = null) }
    }

    /** A sessão terminou (sair ou expirada): volta ao Setup mantendo só a URL. */
    fun onSessionEnded(expired: Boolean) {
        reset(if (expired) LoginNotice.SESSION_EXPIRED else LoginNotice.LOGGED_OUT)
    }

    /**
     * Volta ao Setup com só a URL e o aviso [notice], descartando chave, passphrase e
     * qualquer sessão (sem rede). Quem encerra a sessão no servidor é quem chama.
     */
    fun reset(notice: LoginNotice?) {
        job?.cancel()
        awayJob?.cancel()
        awayJob = null
        field?.clearText()
        armoredKey = null
        dropPending()
        gateway.clear()
        away.reset()
        val url = preparedUrl ?: _state.value.serverUrl
        preparedUrl = null
        sessionAccount = null
        sessionFingerprint = null
        _state.value = LoginUiState(serverUrl = url, notice = notice)
    }

    override fun onCleared() {
        armoredKey = null
        dropPending()
        field?.clearText()
        field = null
        super.onCleared()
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
            gateway.clear()
            _state.update { it.copy(step = LoginStep.Setup, loading = false) }
            return
        }
        if (rejectInsecureUrl()) {
            // Nova tentativa recusada: nada do prepare anterior fica no gateway (F2-18).
            gateway.clear()
            return
        }
        val url = s.serverUrl.trim()
        try {
            val fingerprint = gateway.prepare(url, key, s.passphrase)
            preparedUrl = url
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onLoginFailure(UiError.from(classify(e)), fingerprint, retry)
            return
        }
        val vault = keyVault
        if (vault == null) {
            // Sem cofre: chave e passphrase saem da memória do app.
            sessionFingerprint = fingerprint
            armoredKey = null
            finishLogin()
            return
        }
        sessionFingerprint = fingerprint
        // Chave e passphrase ficam fora do estado observável até guardar ou recusar.
        pendingKey = armoredKey
        pendingPassphrase = _state.value.passphrase.toCharArray()
        pendingFingerprint = fingerprint
        armoredKey = null
        _state.update { it.copy(passphrase = "", mfaCode = "", hasKey = false) }
        field?.clearText()
        val me = try {
            gateway.me()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // Nome e e-mail são só para exibir; o Painel tenta de novo.
        }
        profileName = me?.fullName
        profileEmail = me?.email
        val status = try {
            vault.biometricStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            BiometricStatus.UNAVAILABLE
        }
        _state.update {
            it.copy(step = LoginStep.EnableBiometric(status), loading = false, error = null, notice = null)
        }
    }

    /** Entra no app: estado limpo, só a URL e o host preparado. */
    private fun finishLogin() {
        sessionCounter++
        val url = preparedUrl ?: _state.value.serverUrl.trim()
        sessionAccount = StoredAccount(
            serverUrl = url,
            fingerprint = sessionFingerprint.orEmpty(),
            keyFileName = _state.value.keyFileName,
            displayName = profileName,
            email = profileEmail,
        )
        dropPending()
        _state.value = LoginUiState(
            serverUrl = url,
            step = LoginStep.LoggedIn(hostOf(url), sessionCounter),
        )
    }

    /** Zera a passphrase e solta a chave guardadas para "Ativar biometria". */
    private fun dropSecrets() {
        pendingPassphrase?.fill('\u0000')
        pendingPassphrase = null
        pendingKey = null
        pendingFingerprint = null
    }

    private fun dropPending() {
        dropSecrets()
        profileName = null
        profileEmail = null
    }

    private fun onLoginFailure(error: UiError, fingerprint: String, retry: RetryAction) {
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
            if (trimmed.startsWith("https://", ignoreCase = true)) return hasHost(trimmed)
            if (!allowLoopbackHttp || !trimmed.startsWith("http://", ignoreCase = true)) return false
            val host = runCatching { URI(trimmed).host }.getOrNull() ?: return false
            return host.removeSurrounding("[", "]").lowercase() in LoopbackHosts
        }

        /** `https://` precisa de host de verdade ("https://" sozinho, "https:///x" não). */
        private fun hasHost(url: String): Boolean = runCatching {
            val uri = URI(url)
            // host é null para nomes que o java.net.URI não aceita (ex.: com "_"): usa a autoridade.
            val host = uri.host ?: uri.rawAuthority?.substringAfterLast('@')?.substringBefore(':')
            !host.isNullOrBlank()
        }.getOrDefault(false)

        /** Host para o subtítulo da barra ("pass.empresa.com · conectado"). */
        fun hostOf(url: String): String {
            val trimmed = url.trim()
            return runCatching { URI(trimmed).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: trimmed
        }
    }
}
