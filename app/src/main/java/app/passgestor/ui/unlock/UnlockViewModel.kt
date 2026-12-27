package app.passgestor.ui.unlock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.BuildConfig
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.classify
import app.passgestor.security.BiometricStatus
import app.passgestor.security.StoredAccount
import app.passgestor.security.VaultResult
import app.passgestor.ui.UiError
import app.passgestor.ui.login.LoginViewModel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Desbloqueio com a conta guardada (F2-05):
 * biometria ([KeyVault.unlock]) ou passphrase ([KeyVault.loadKey]) → `prepare` com o servidor
 * guardado → impressão digital igual à do cofre → `login` → (MFA) → `me()` → [UnlockStep.Done].
 *
 * - A impressão digital usada é sempre a autenticada do cofre (`Secrets`/`KeyBundle`), nunca
 *   a de [StoredAccount].
 * - Impressão digital diferente: [UnlockStep.ServerChanged], sem `login`.
 * - `Secrets.close()` logo depois de passar a passphrase ao gateway; `gateway.clear()` em todo
 *   erro e abandono. Nada fica guardado para "Tentar novamente": ele pede a biometria de novo.
 *
 * @param scope escopo do ViewModel (teste: escopo com o dispatcher de teste).
 */
class UnlockViewModel(
    private val gateway: PassboltGateway,
    private val vault: KeyVault,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val allowLoopbackHttp: Boolean = BuildConfig.DEBUG,
    awayGraceMillis: Long = AwayTimer.DEFAULT_GRACE_MILLIS,
) : ViewModel(scope) {

    private val _state = MutableStateFlow(UnlockUiState())
    val state: StateFlow<UnlockUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var sessionCounter = 0L
    private val away = AwayTimer(awayGraceMillis)
    private val awayGrace = awayGraceMillis

    /** Descarta a MFA quando o prazo fora do app estoura, mesmo sem o app voltar (B1). */
    private var awayJob: Job? = null

    /**
     * Chegada à tela (abertura do app, bloqueio, sessão expirada): descarta qualquer tentativa,
     * relê a conta e a biometria. [autoPrompt]: o prompt abre sozinho uma vez.
     */
    fun enter(notice: UnlockNotice? = null, autoPrompt: Boolean = true) {
        job?.cancel()
        gateway.clear()
        away.reset()
        cancelAwayJob()
        _state.value = UnlockUiState(
            account = _state.value.account,
            loading = true,
            notice = notice,
        )
        job = viewModelScope.launch {
            val account = runCatching { vault.account() }.getOrNull()
            if (account == null) {
                _state.update { it.copy(step = UnlockStep.VaultGone(invalidated = false), loading = false) }
                return@launch
            }
            val available = runCatching { vault.biometricStatus() }.getOrNull() == BiometricStatus.AVAILABLE
            _state.update {
                it.copy(
                    account = account,
                    biometricAvailable = available,
                    passphraseMode = !available,
                    loading = false,
                    autoPromptPending = autoPrompt && available,
                )
            }
        }
    }

    /** Chamado pela tela quando está à frente: abre o prompt automático, se ainda pendente. */
    fun onAutoPrompt() {
        val s = _state.value
        if (!s.autoPromptPending) return
        _state.update { it.copy(autoPromptPending = false) }
        if (s.step == UnlockStep.Idle && !s.loading) onBiometric()
    }

    /** "Entrar com biometria". */
    fun onBiometric() {
        val s = _state.value
        if (!s.canUseBiometric || s.step != UnlockStep.Idle) return
        launchAction(viaPassphrase = false) {
            when (val r = vault.unlock()) {
                is VaultResult.Ok -> {
                    // O núcleo só aceita String; o CharArray é zerado já (close()).
                    val (key, passphrase, fingerprint) = r.value.use {
                        Triple(it.armoredKey, String(it.passphrase), it.fingerprint)
                    }
                    prepareAndLogin(key, passphrase, fingerprint, viaPassphrase = false)
                }
                VaultResult.Cancelled -> idle()
                VaultResult.TooManyFailures, VaultResult.LockedOut -> _state.update {
                    it.copy(loading = false, passphraseMode = true, notice = UnlockNotice.TOO_MANY_ATTEMPTS)
                }
                VaultResult.Invalidated -> vaultGone(invalidated = true)
                VaultResult.NoAccount -> vaultGone(invalidated = false)
                VaultResult.Error -> _state.update { it.copy(loading = false, vaultError = true) }
            }
        }
    }

    /** "Usar passphrase": mostra o campo. */
    fun onUsePassphrase() {
        if (_state.value.loading) return
        _state.update { it.copy(passphraseMode = true, vaultError = false, error = null) }
    }

    /**
     * "Entrar" com a passphrase digitada. O ViewModel zera [passphrase] depois de usar
     * (quem chama não precisa guardar cópia).
     */
    fun onSubmitPassphrase(passphrase: CharArray) {
        val s = _state.value
        if (passphrase.isEmpty() || s.loading || s.step != UnlockStep.Idle) {
            passphrase.fill('\u0000')
            return
        }
        launchAction(viaPassphrase = true) {
            try {
                when (val r = vault.loadKey()) {
                    is VaultResult.Ok -> prepareAndLogin(
                        key = r.value.armoredKey,
                        passphrase = String(passphrase),
                        fingerprint = r.value.fingerprint,
                        viaPassphrase = true,
                    )
                    VaultResult.Invalidated -> vaultGone(invalidated = true)
                    VaultResult.NoAccount -> vaultGone(invalidated = false)
                    else -> _state.update { it.copy(loading = false, vaultError = true) }
                }
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun onMfaCodeChange(value: String) {
        val digits = value.filter { it in '0'..'9' }.take(UnlockUiState.MFA_LENGTH)
        _state.update { it.copy(mfaCode = digits, error = null) }
    }

    fun onConfirmMfa() {
        val s = _state.value
        val step = s.step as? UnlockStep.Mfa ?: return
        if (!s.canConfirmMfa) return
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch { login(step.fingerprint, s.mfaCode) }
    }

    /** "Tentar novamente": no inacessível pede a biometria de novo; no erro, limpa e repete. */
    fun onRetry() {
        val s = _state.value
        if (s.loading) return
        _state.update { it.copy(step = UnlockStep.Idle, error = null, vaultError = false) }
        if (!s.passphraseMode && !s.viaPassphrase && s.biometricAvailable) onBiometric()
    }

    /** "Voltar" (MFA, servidor mudou, inacessível, erro): descarta tudo e volta à tela inicial. */
    fun onBack() {
        job?.cancel()
        gateway.clear()
        away.reset()
        cancelAwayJob()
        _state.update {
            it.copy(step = UnlockStep.Idle, loading = false, mfaCode = "", error = null, vaultError = false)
        }
    }

    private fun cancelAwayJob() {
        // Não cancela a si mesmo no meio (onBack chamado pelo próprio timer termina sem suspender).
        awayJob?.cancel()
        awayJob = null
    }

    /** A tela saiu de vista ([nowMillis] em `elapsedRealtime`). */
    fun onAppStopped(nowMillis: Long) {
        awayJob?.cancel()
        awayJob = null
        if (_state.value.step !is UnlockStep.Mfa) {
            away.reset()
            return
        }
        away.stopped(nowMillis)
        // Relógio de reserva para quando o app não volta; o de onAppStarted (elapsedRealtime)
        // cobre o tempo com o aparelho dormindo, em que o delay não anda.
        awayJob = viewModelScope.launch {
            delay(awayGrace + 1)
            if (_state.value.step is UnlockStep.Mfa) onBack()
        }
    }

    /** A tela voltou: na MFA, depois do prazo, descarta os segredos e volta ao Desbloqueio. */
    fun onAppStarted(nowMillis: Long) {
        awayJob?.cancel()
        awayJob = null
        if (away.started(nowMillis) && _state.value.step is UnlockStep.Mfa) onBack()
    }

    /** Descarta tudo (sem rede) e volta ao estado inicial; usado pela raiz depois de sair da tela. */
    fun reset() {
        job?.cancel()
        gateway.clear()
        away.reset()
        cancelAwayJob()
        _state.value = UnlockUiState(account = _state.value.account)
    }

    // ---- Interno ----

    private fun launchAction(viaPassphrase: Boolean, block: suspend () -> Unit) {
        if (_state.value.loading) return
        _state.update {
            it.copy(loading = true, error = null, vaultError = false, viaPassphrase = viaPassphrase, notice = null)
        }
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                gateway.clear()
                _state.update { it.copy(loading = false, vaultError = true) }
            }
        }
    }

    private suspend fun prepareAndLogin(key: String, passphrase: String, fingerprint: String, viaPassphrase: Boolean) {
        val account = _state.value.account ?: run {
            vaultGone(invalidated = false)
            return
        }
        val url = account.serverUrl.trim()
        if (!LoginViewModel.isAllowedServerUrl(url, allowLoopbackHttp)) {
            fail(UiError(ErrorKind.INSECURE_URL, LoginViewModel.INSECURE_URL_DETAIL))
            return
        }
        val received = try {
            gateway.prepare(url, key, passphrase)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(UiError.from(classify(e)), viaPassphrase)
            return
        }
        if (!sameFingerprint(received, fingerprint)) {
            // Alerta de segurança: o login não é chamado e nada fica na memória.
            gateway.clear()
            _state.update {
                it.copy(step = UnlockStep.ServerChanged(stored = fingerprint, received = received), loading = false)
            }
            return
        }
        login(fingerprint, "")
    }

    private suspend fun login(fingerprint: String, totp: String) {
        try {
            gateway.login(fingerprint, totp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = UiError.from(classify(e))
            when (error.kind) {
                // A chave continua no gateway: o próximo código abre sessão nova sem biometria.
                ErrorKind.MFA_REQUIRED -> _state.update {
                    it.copy(step = UnlockStep.Mfa(fingerprint), loading = false, mfaCode = "", error = null)
                }
                ErrorKind.MFA_INVALID -> _state.update {
                    it.copy(step = UnlockStep.Mfa(fingerprint), loading = false, mfaCode = "", error = error)
                }
                else -> fail(error)
            }
            return
        }
        updateProfile()
        sessionCounter++
        away.reset()
        cancelAwayJob()
        _state.update {
            it.copy(step = UnlockStep.Done(sessionCounter), loading = false, mfaCode = "", error = null, notice = null)
        }
    }

    /** Nome e e-mail do cartão do Desbloqueio. Falha é ignorada (o Painel carrega de novo). */
    private suspend fun updateProfile() {
        val me = try {
            gateway.me()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val account = _state.value.account ?: return
        val name = me.fullName
        if (name == account.displayName && me.email == account.email) return
        runCatching { vault.updateProfile(name, me.email) }
        _state.update { it.copy(account = account.copy(displayName = name, email = me.email)) }
    }

    private fun fail(error: UiError, viaPassphrase: Boolean = _state.value.viaPassphrase) {
        gateway.clear()
        when (error.kind) {
            ErrorKind.UNREACHABLE -> _state.update {
                it.copy(step = UnlockStep.Unreachable, loading = false, mfaCode = "", error = null)
            }
            else -> _state.update {
                it.copy(
                    step = UnlockStep.Idle,
                    loading = false,
                    mfaCode = "",
                    error = error,
                    // Passphrase recusada: o campo continua à mostra para tentar de novo.
                    passphraseMode = it.passphraseMode || (viaPassphrase && error.kind == ErrorKind.BAD_KEY),
                )
            }
        }
    }

    private fun idle() {
        _state.update { it.copy(loading = false) }
    }

    private fun vaultGone(invalidated: Boolean) {
        gateway.clear()
        _state.update { it.copy(step = UnlockStep.VaultGone(invalidated), loading = false) }
    }

    companion object {
        /** Compara impressões digitais sem espaços e sem diferenciar maiúsculas. */
        fun sameFingerprint(a: String, b: String): Boolean {
            val na = a.filterNot { it.isWhitespace() }
            val nb = b.filterNot { it.isWhitespace() }
            return na.isNotEmpty() && na.equals(nb, ignoreCase = true)
        }
    }
}
