package app.passgestor.ui.unlock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.PassboltGateway
import app.passgestor.security.AutoLock
import app.passgestor.security.StoredAccount
import app.passgestor.ui.login.LoginNotice
import app.passgestor.ui.login.LoginStep
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.login.hasOpenSession
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Tela raiz do app. */
sealed interface AccessRoute {
    /** Lendo o cofre ou saindo: nada de dados na tela. */
    data object Busy : AccessRoute

    /** "Configurar este aparelho" (primeiro acesso), ver [LoginViewModel]. */
    data object Setup : AccessRoute

    /** Desbloqueio com a conta guardada, ver [UnlockViewModel]. */
    data object Unlock : AccessRoute

    /**
     * Sessão aberta: `MainShell`. [account] é a conta do cofre ou, se a chave não foi
     * guardada ([saved] = false), a da sessão montada só em memória (host e impressão digital).
     */
    data class Main(val sessionId: Long, val account: StoredAccount?, val saved: Boolean) : AccessRoute
}

/**
 * Decide a tela raiz e aplica as regras de bloqueio e sessão (F2-04, F2-05, F2-06, F2-16).
 *
 * - Início: conta no cofre → Desbloqueio (prompt automático); sem conta → Setup.
 * - Login (Setup ou Desbloqueio) → `autoLock.unlocked()` → [AccessRoute.Main].
 * - `autoLock.locked` vira true com sessão aberta → `gateway.logout()` em segundo plano e
 *   Desbloqueio (ou Setup, sem conta guardada).
 * - Sessão expirada → Desbloqueio com aviso (ou Setup, sem conta guardada).
 * - Sair e apagar chave → `logout` (até [signOutTimeoutMillis]), `vault.wipe()`,
 *   [clearCallLog], [clearActivityLog], Setup.
 *
 * @param clearCallLog apaga o registro de chamadas (esperando as gravações pendentes).
 * @param clearActivityLog apaga a atividade deste aparelho (F3-05 item 12).
 * @param clearSecrets "Sair e apagar chave": limpa na hora a área de transferência (se ainda
 *   for a cópia sensível do app) e o segredo revelado (F4-04 item 3, contrato 9.3).
 * @param onSessionClosed chamado na thread principal sempre que a sessão aberta termina
 *   (bloqueio, sessão expirada, sair), inclusive com o app em segundo plano, quando a
 *   composição está pausada: a raiz limpa ali o ViewModelStore do `MainShell` (dados da
 *   área logada saem da memória na hora, sem esperar o app voltar).
 */
class AccessViewModel(
    private val gateway: PassboltGateway,
    private val vault: KeyVault,
    private val autoLock: AutoLock,
    private val clearCallLog: suspend () -> Unit,
    val login: LoginViewModel,
    val unlock: UnlockViewModel,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val signOutTimeoutMillis: Long = SIGN_OUT_TIMEOUT_MILLIS,
    private val onSessionClosed: () -> Unit = {},
    private val clearActivityLog: suspend () -> Unit = {},
    private val clearSecrets: () -> Unit = {},
) : ViewModel(scope) {

    private val _route = MutableStateFlow<AccessRoute>(AccessRoute.Busy)
    val route: StateFlow<AccessRoute> = _route.asStateFlow()

    private var sessionCounter = 0L

    /** Sessão aberta no gateway (Main ou "Ativar biometria" do primeiro acesso). */
    private var sessionOpen = false
    private var handledLogin = 0L
    private var handledUnlock = 0L

    /**
     * Token do último "Sair" cujo logout ainda pode terminar atrasado. Vira null quando o
     * usuário começa uma tentativa nova: o segundo apagamento do registro não pode levar as
     * chamadas dessa tentativa.
     */
    private var lateLogClearToken: Long? = null
    private var signOutGeneration = 0L

    init {
        // Sem sessão aberta o app começa travado (o AutoLock é do processo e sobrevive à tela).
        autoLock.lockNow()
        viewModelScope.launch {
            val account = readAccount()
            if (_route.value != AccessRoute.Busy) return@launch
            if (account != null) toUnlock(notice = null, autoPrompt = true) else toSetup(notice = null)
        }
        viewModelScope.launch { autoLock.locked.collect { if (it) onLocked() } }
        viewModelScope.launch {
            login.state.collect {
                if (it.loading) lateLogClearToken = null // tentativa nova depois de sair
                onLoginStep(it.step)
            }
        }
        viewModelScope.launch { unlock.state.collect { onUnlockStep(it.step) } }
    }

    /** "Bloquear agora" (Ajustes, Central de ações). */
    fun onLockNow() {
        autoLock.lockNow()
    }

    /** SESSION_EXPIRED em qualquer aba (C5). */
    fun onSessionExpired() {
        if (!sessionOpen) return
        val saved = (route.value as? AccessRoute.Main)?.saved == true
        endSession()
        if (saved) {
            toUnlock(notice = UnlockNotice.SESSION_EXPIRED, autoPrompt = false)
        } else {
            toSetup(LoginNotice.SESSION_EXPIRED)
        }
    }

    /** "Sair e apagar chave", depois da confirmação (Ajustes ou Desbloqueio). */
    fun onSignOut() {
        if (_route.value == AccessRoute.Busy && !sessionOpen) return
        sessionOpen = false
        _route.value = AccessRoute.Busy
        closed()
        clearSecretsQuietly()
        autoLock.lockNow()
        // Logout primeiro: ele descarta a sessão da memória na hora; o clear() de reset() não
        // pode vir antes, senão a sessão some sem avisar o servidor.
        val logoutJob = launchLogout()
        unlock.reset()
        viewModelScope.launch {
            // Termina mesmo se a tela for fechada no meio: o cofre não pode ficar para trás.
            withContext(NonCancellable) {
                // Sem VPN o logout pode demorar: o apagamento local não espera mais que alguns segundos.
                withTimeoutOrNull(signOutTimeoutMillis) { logoutJob.join() }
                try {
                    vault.wipe()
                } catch (_: Exception) {
                    // Vault.wipe() não lança; por garantia, segue para apagar o registro.
                }
                clearLogQuietly()
                clearActivityQuietly()
                if (!logoutJob.isCompleted) {
                    // A chamada de logout terminou depois: apaga o registro de novo, se o
                    // usuário ainda não começou outra tentativa (token deste "Sair").
                    val token = ++signOutGeneration
                    lateLogClearToken = token
                    logoutJob.invokeOnCompletion {
                        viewModelScope.launch {
                            if (lateLogClearToken == token) {
                                lateLogClearToken = null
                                clearLogQuietly()
                                // M1 (revisão da Fase 3): reforço da época do ActivityLog.
                                clearActivityQuietly()
                            }
                        }
                    }
                }
            }
            toSetup(LoginNotice.LOGGED_OUT)
        }
    }

    // ---- Interno ----

    private fun onLoginStep(step: LoginStep) {
        when {
            step is LoginStep.LoggedIn && step.sessionId != handledLogin -> {
                handledLogin = step.sessionId
                if (_route.value == AccessRoute.Setup) openSession(fallback = login.sessionAccount)
            }
            // "Ativar biometria" já tem sessão aberta: o bloqueio passa a valer.
            step.hasOpenSession && !sessionOpen && _route.value == AccessRoute.Setup -> {
                sessionOpen = true
                autoLock.unlocked()
            }
            // "Voltar" em "Ativar biometria": a sessão já foi encerrada pelo LoginViewModel.
            step == LoginStep.Setup && sessionOpen && _route.value == AccessRoute.Setup -> {
                sessionOpen = false
                autoLock.lockNow()
            }
        }
    }

    private fun onUnlockStep(step: UnlockStep) {
        if (_route.value != AccessRoute.Unlock) return
        when (step) {
            is UnlockStep.Done -> if (step.sessionId != handledUnlock) {
                handledUnlock = step.sessionId
                openSession()
            }
            is UnlockStep.VaultGone -> {
                unlock.reset()
                toSetup(if (step.invalidated) LoginNotice.BIOMETRIC_CHANGED else null)
            }
            else -> Unit
        }
    }

    /** [fallback]: conta da sessão quando a chave não foi guardada (host e impressão digital). */
    private fun openSession(fallback: StoredAccount? = null) {
        sessionOpen = true
        autoLock.unlocked()
        _route.value = AccessRoute.Busy
        viewModelScope.launch {
            val stored = readAccount()
            val account = stored ?: fallback
            // Bloqueou enquanto lia o cofre: não abre o Painel.
            if (!sessionOpen || _route.value != AccessRoute.Busy) return@launch
            sessionCounter++
            _route.value = AccessRoute.Main(sessionCounter, account, saved = stored != null)
        }
    }

    private fun onLocked() {
        if (!sessionOpen) return
        val route = _route.value
        val hadAccount = (route as? AccessRoute.Main)?.saved == true
        endSession()
        when {
            hadAccount -> toUnlock(notice = null, autoPrompt = true)
            // "Ativar biometria"/"Chave guardada" (a chave pode já estar no cofre) ou entre o
            // login e o Painel: decide pelo cofre.
            route is AccessRoute.Setup || route is AccessRoute.Busy -> resolveAfterLock()
            else -> toSetup(LoginNotice.LOCKED)
        }
    }

    /** Bloqueou entre o login e o Painel: decide pelo cofre. */
    private fun resolveAfterLock() {
        // Segredos do primeiro acesso saem da memória já, sem esperar a leitura do cofre.
        login.reset(null)
        viewModelScope.launch {
            if (readAccount() != null) toUnlock(notice = null, autoPrompt = true) else toSetup(LoginNotice.LOCKED)
        }
    }

    /** Encerra a sessão aberta: logout em segundo plano (o gateway descarta tudo na hora). */
    private fun endSession() {
        sessionOpen = false
        _route.value = AccessRoute.Busy
        closed()
        autoLock.lockNow()
        launchLogout()
    }

    /** Começa na hora (o gateway descarta tudo antes de suspender); a rede segue em segundo plano. */
    private fun launchLogout() = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { gateway.logout() }

    /** Avisa a raiz (nunca lança: falha ao limpar não pode impedir o bloqueio). */
    private fun closed() {
        try {
            onSessionClosed()
        } catch (_: Exception) {
        }
    }

    /** Nunca lança: falha ao limpar a área de transferência não pode impedir sair. */
    private fun clearSecretsQuietly() {
        try {
            clearSecrets()
        } catch (_: Exception) {
        }
    }

    private fun toUnlock(notice: UnlockNotice?, autoPrompt: Boolean) {
        login.reset(null)
        unlock.enter(notice, autoPrompt)
        _route.value = AccessRoute.Unlock
    }

    private fun toSetup(notice: LoginNotice?) {
        login.reset(notice)
        _route.value = AccessRoute.Setup
    }

    private suspend fun readAccount(): StoredAccount? =
        try {
            vault.account()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private suspend fun clearLogQuietly() {
        try {
            clearCallLog()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // O registro é só histórico; falha ao apagar não impede sair.
        }
    }

    private suspend fun clearActivityQuietly() {
        try {
            clearActivityLog()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Mesmo critério do registro de chamadas: falha ao apagar não impede sair.
        }
    }

    companion object {
        const val SIGN_OUT_TIMEOUT_MILLIS = 5_000L
    }
}
