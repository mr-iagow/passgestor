package app.passgestor.ui.unlock

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakeKeyVault
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.FINGERPRINT
import app.passgestor.fakes.FakePassboltGateway.Companion.SERVER
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.AutoLock
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyFileResult
import app.passgestor.security.StoredAccount
import app.passgestor.security.VaultResult
import app.passgestor.ui.login.LoginNotice
import app.passgestor.ui.login.LoginStep
import app.passgestor.ui.login.LoginViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F2-04/F2-05/F2-06/F2-16 · Tela raiz com gateway e cofre falsos e `AutoLock` real com relógio falso.
 * Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccessViewModelTest {

    private val fake = FakePassboltGateway()
    private val vault = FakeKeyVault()
    private var now = 1_000_000L
    private val autoLock = AutoLock(clock = { now })
    private var clearLogCalls = 0
    private var clearActivityCalls = 0
    private var clearActivityError: RuntimeException? = null

    private lateinit var login: LoginViewModel
    private lateinit var unlock: UnlockViewModel

    private fun TestScope.newAccess(): AccessViewModel {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        login = LoginViewModel(
            fake, scope, StandardTestDispatcher(testScheduler), allowLoopbackHttp = false, keyVault = vault,
        )
        unlock = UnlockViewModel(fake, vault, scope, allowLoopbackHttp = false)
        return AccessViewModel(
            fake, vault, autoLock, clearCallLog = { clearLogCalls++ }, login, unlock, scope,
            clearActivityLog = { clearActivityCalls++; clearActivityError?.let { throw it } },
        )
    }

    private val AccessViewModel.r get() = route.value

    /** Conta guardada → Desbloqueio → biometria → Main. */
    private fun TestScope.toMainSaved(): AccessViewModel {
        vault.storedAccount = FakeKeyVault.account()
        val vm = newAccess()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        unlock.onAutoPrompt()
        advanceUntilIdle()
        val main = vm.r as AccessRoute.Main
        assertTrue(main.saved)
        return vm
    }

    /** Sem conta → Setup → login → "Ativar biometria". */
    private fun TestScope.toEnableBiometric(vm: AccessViewModel) {
        login.onServerUrlChange(SERVER)
        login.onKeyFileResult(KeyFileResult.Ok(KEY, FILE))
        login.onPassphraseChange(PASS)
        login.onVerify()
        advanceUntilIdle()
        login.onConfirmServer()
        advanceUntilIdle()
        assertTrue(login.state.value.step is LoginStep.EnableBiometric)
        assertEquals(AccessRoute.Setup, vm.r)
    }

    // ------------------------------------------------------------ início

    @Test
    fun inicioComContaVaiAoDesbloqueioComPrompt() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        val vm = newAccess()
        assertEquals(AccessRoute.Busy, vm.r)
        assertTrue("começa travado", autoLock.locked.value)
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertTrue(unlock.state.value.autoPromptPending)
        assertNull(unlock.state.value.notice)
        assertEquals("nada de rede no início", 0, fake.prepareCalls + fake.logoutCalls)
    }

    @Test
    fun inicioSemContaVaiAoSetup() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertNull(login.state.value.notice)
    }

    // ------------------------------------------------------------ desbloqueio → Main

    @Test
    fun desbloqueioAbreMainEDestrava() = runTest {
        val vm = toMainSaved()
        val main = vm.r as AccessRoute.Main
        assertEquals(1L, main.sessionId)
        assertEquals(FakeKeyVault.account(), main.account)
        assertFalse(autoLock.locked.value)
    }

    @Test
    fun bloqueioComContaFazLogoutEVoltaAoDesbloqueio() = runTest {
        val vm = toMainSaved()
        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(1, fake.logoutCalls)
        assertEquals(AccessRoute.Unlock, vm.r)
        assertTrue(unlock.state.value.autoPromptPending)
        assertNull(unlock.state.value.notice)
        assertTrue(autoLock.locked.value)
        assertFalse(fake.loggedIn)

        // Desbloquear de novo: sessão nova.
        unlock.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(2L, (vm.r as AccessRoute.Main).sessionId)
    }

    @Test
    fun inatividadeDeDoisMinutosBloqueia() = runTest {
        val vm = toMainSaved()
        now += 119_999
        autoLock.tick()
        advanceUntilIdle()
        assertTrue(vm.r is AccessRoute.Main)
        now += 1
        autoLock.tick()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertEquals(1, fake.logoutCalls)
    }

    @Test
    fun segundoPlanoBloqueia() = runTest {
        val vm = toMainSaved()
        autoLock.onProcessStop()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertEquals(1, fake.logoutCalls)
    }

    @Test
    fun bloqueioSemSessaoNaoFazNada() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        val vm = newAccess()
        advanceUntilIdle()
        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertEquals(0, fake.logoutCalls)
    }

    @Test
    fun bloqueioEnquantoLeOCofreNaoAbreOPainel() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        val vm = newAccess()
        advanceUntilIdle()
        vault.accountGate = CompletableDeferred()
        unlock.onBiometric()
        advanceUntilIdle()
        assertEquals("lendo a conta depois do login", AccessRoute.Busy, vm.r)

        vm.onLockNow()
        runCurrent()
        vault.accountGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertEquals(1, fake.logoutCalls)
    }

    // ------------------------------------------------------------ primeiro acesso

    @Test
    fun primeiroAcessoAtivarBiometriaAbreMainSalvo() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        assertFalse("sessão aberta já vale para o bloqueio", autoLock.locked.value)

        login.onEnableBiometric()
        advanceUntilIdle()
        assertEquals(LoginStep.KeySaved(FILE), login.state.value.step)
        assertEquals(AccessRoute.Setup, vm.r)
        login.onKeySavedAck()
        advanceUntilIdle()
        val main = vm.r as AccessRoute.Main
        assertTrue(main.saved)
        assertEquals(StoredAccount(SERVER, FINGERPRINT, FILE, "Ana Souza", "ana@example.com"), main.account)
    }

    @Test
    fun agoraNaoAbreMainSemSalvarEBloqueioVaiAoSetup() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        login.onSkipBiometric()
        advanceUntilIdle()
        val main = vm.r as AccessRoute.Main
        assertFalse(main.saved)
        assertEquals("conta da sessão (host e impressão digital)", SERVER, main.account?.serverUrl)
        assertEquals(FINGERPRINT, main.account?.fingerprint)
        assertNull(vault.storedAccount)

        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginNotice.LOCKED, login.state.value.notice)
        assertEquals(SERVER, login.state.value.serverUrl)
        assertEquals(1, fake.logoutCalls)
    }

    @Test
    fun bloqueioEmAtivarBiometriaEncerraSessao() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginStep.Setup, login.state.value.step)
        assertEquals(LoginNotice.LOCKED, login.state.value.notice)
        assertEquals(1, fake.logoutCalls)
    }

    // BUG corrigido (AccessViewModel.onLocked consulta o cofre).
    @Test
    fun bloqueioNoLembreteComChaveJaGuardadaVaiAoDesbloqueio() = runTest {
        // Cenário real: o lembrete manda apagar o .asc dos Downloads; o usuário aperta Home
        // para abrir o gerenciador de arquivos e o app bloqueia.
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        login.onEnableBiometric()
        advanceUntilIdle()
        assertEquals(LoginStep.KeySaved(FILE), login.state.value.step)
        assertTrue(vault.storedAccount != null)

        autoLock.onProcessStop()
        advanceUntilIdle()
        assertEquals(1, fake.logoutCalls)
        // F2-06 itens 2 e 4: com conta guardada, o bloqueio leva ao Desbloqueio.
        assertEquals(AccessRoute.Unlock, vm.r)
    }

    @Test
    fun voltarEmAtivarBiometriaTravaDeNovo() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        login.onBackFromBiometric()
        advanceUntilIdle()
        assertTrue(autoLock.locked.value)
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(1, fake.logoutCalls)
        // Bloquear depois não chama logout de novo.
        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(1, fake.logoutCalls)
    }

    @Test
    fun bloqueioAntesDoLoginNaoReiniciaOFluxo() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        login.onServerUrlChange(SERVER)
        login.onKeyFileResult(KeyFileResult.Ok(KEY, FILE))
        login.onPassphraseChange(PASS)
        login.onVerify()
        advanceUntilIdle()
        vm.onLockNow()
        advanceUntilIdle()
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), login.state.value.step)
        assertEquals(0, fake.logoutCalls)
    }

    // ------------------------------------------------------------ sessão expirada (C5)

    @Test
    fun sessaoExpiradaComContaVaiAoDesbloqueioComAvisoSemPrompt() = runTest {
        val vm = toMainSaved()
        vm.onSessionExpired()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertEquals(UnlockNotice.SESSION_EXPIRED, unlock.state.value.notice)
        assertFalse(unlock.state.value.autoPromptPending)
        assertEquals(1, fake.logoutCalls)
        assertTrue(autoLock.locked.value)
    }

    @Test
    fun sessaoExpiradaSemContaVaiAoSetup() = runTest {
        val vm = newAccess()
        advanceUntilIdle()
        toEnableBiometric(vm)
        login.onSkipBiometric()
        advanceUntilIdle()
        vm.onSessionExpired()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginNotice.SESSION_EXPIRED, login.state.value.notice)
    }

    @Test
    fun sessaoExpiradaSemSessaoNaoFazNada() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        val vm = newAccess()
        advanceUntilIdle()
        vm.onSessionExpired()
        advanceUntilIdle()
        assertEquals(AccessRoute.Unlock, vm.r)
        assertNull(unlock.state.value.notice)
        assertEquals(0, fake.logoutCalls)
    }

    // ------------------------------------------------------------ cofre sumiu

    @Test
    fun biometriaAlteradaVaiAoSetupComAviso() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        vault.unlockResults.addLast(VaultResult.Invalidated)
        val vm = newAccess()
        advanceUntilIdle()
        unlock.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginNotice.BIOMETRIC_CHANGED, login.state.value.notice)
        assertEquals(UnlockStep.Idle, unlock.state.value.step)
    }

    @Test
    fun semContaNoDesbloqueioVaiAoSetupSemAviso() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        vault.unlockResults.addLast(VaultResult.NoAccount)
        val vm = newAccess()
        advanceUntilIdle()
        unlock.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertNull(login.state.value.notice)
    }

    // ------------------------------------------------------------ sair e apagar chave (F2-16)

    @Test
    fun sairApagaCofreERegistroEVaiAoSetup() = runTest {
        val vm = toMainSaved()
        fake.resetCounters()
        vm.onSignOut()
        assertEquals(AccessRoute.Busy, vm.r)
        assertEquals("logout antes do clear(): avisa o servidor", "logout", fake.calls.first())
        advanceUntilIdle()
        assertEquals(1, fake.logoutCalls)
        assertEquals(1, vault.wipeCalls)
        assertNull(vault.storedAccount)
        assertEquals(1, clearLogCalls)
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginNotice.LOGGED_OUT, login.state.value.notice)
        assertTrue(autoLock.locked.value)

    }

    @Test
    fun sairApagaTambemAAtividade() = runTest {
        val vm = toMainSaved()
        assertEquals(0, clearActivityCalls)
        vm.onSignOut()
        advanceUntilIdle()
        assertEquals("F3-05 item 12", 1, clearActivityCalls)
        assertEquals(1, clearLogCalls)
        assertEquals(AccessRoute.Setup, vm.r)
    }

    @Test
    fun sairComLogoutLentoApagaAtividadeDepoisDeCincoSegundos() = runTest {
        val vm = toMainSaved()
        fake.gate = CompletableDeferred()
        vm.onSignOut()
        runCurrent()
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(0, clearActivityCalls)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, clearActivityCalls)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
    }

    @Test
    fun falhaAoApagarAtividadeNaoImpedeSair() = runTest {
        clearActivityError = IllegalStateException("disco (fictício)")
        val vm = toMainSaved()
        vm.onSignOut()
        advanceUntilIdle()
        assertEquals(1, clearActivityCalls)
        assertEquals(AccessRoute.Setup, vm.r)
        assertNull(vault.storedAccount)
        assertEquals(1, clearLogCalls)
    }

    @Test
    fun bloqueioNaoApagaAtividade() = runTest {
        toMainSaved()
        autoLock.lockNow()
        advanceUntilIdle()
        assertEquals("só o logoff apaga", 0, clearActivityCalls)
    }

    @Test
    fun sairComLogoutLentoApagaDepoisDeCincoSegundos() = runTest {
        val vm = toMainSaved()
        fake.gate = CompletableDeferred()
        vm.onSignOut()
        runCurrent()
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(AccessRoute.Busy, vm.r)
        assertEquals("ainda esperando o logout", 0, vault.wipeCalls)
        assertEquals(0, clearLogCalls)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, vault.wipeCalls)
        assertEquals(1, clearLogCalls)
        assertEquals(AccessRoute.Setup, vm.r)
        assertEquals(LoginNotice.LOGGED_OUT, login.state.value.notice)

        // O logout termina depois: o registro é apagado de novo (a chamada atrasada não fica).
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, clearLogCalls)
        assertEquals(AccessRoute.Setup, vm.r)
    }

    @Test
    fun sairDoDesbloqueioTambemApaga() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        vault.unlockResults.addLast(VaultResult.Error)
        val vm = newAccess()
        advanceUntilIdle()
        unlock.onAutoPrompt()
        advanceUntilIdle()
        assertTrue(unlock.state.value.vaultError)

        vm.onSignOut()
        advanceUntilIdle()
        assertEquals(1, vault.wipeCalls)
        assertEquals(1, clearLogCalls)
        assertEquals(AccessRoute.Setup, vm.r)
    }

    @Test
    fun falhaAoApagarRegistroNaoImpedeSair() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        login = LoginViewModel(fake, scope, StandardTestDispatcher(testScheduler), false, vault)
        unlock = UnlockViewModel(fake, vault, scope, allowLoopbackHttp = false)
        val vm = AccessViewModel(
            fake, vault, autoLock, clearCallLog = { throw IllegalStateException("disco") }, login, unlock, scope,
        )
        advanceUntilIdle()
        vm.onSignOut()
        advanceUntilIdle()
        assertEquals(AccessRoute.Setup, vm.r)
        assertNull(vault.storedAccount)
    }

    @Test
    fun mfaNoDesbloqueioEBloqueioNaoEncerraNada() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        val vm = newAccess()
        advanceUntilIdle()
        unlock.onAutoPrompt()
        advanceUntilIdle()
        assertTrue(unlock.state.value.step is UnlockStep.Mfa)
        autoLock.onProcessStop() // foi ao autenticador
        advanceUntilIdle()
        assertTrue("MFA segue F2-05 item 11", unlock.state.value.step is UnlockStep.Mfa)
        assertEquals(AccessRoute.Unlock, vm.r)

        unlock.onMfaCodeChange("123456")
        unlock.onConfirmMfa()
        advanceUntilIdle()
        assertTrue(vm.r is AccessRoute.Main)
        assertFalse(autoLock.locked.value)
    }

    @Test
    fun semBiometriaNoAparelhoDesbloqueioPelaPassphrase() = runTest {
        vault.storedAccount = FakeKeyVault.account()
        vault.status = BiometricStatus.NONE_ENROLLED
        val vm = newAccess()
        advanceUntilIdle()
        assertTrue(unlock.state.value.passphraseMode)
        unlock.onSubmitPassphrase("frase".toCharArray())
        advanceUntilIdle()
        assertTrue(vm.r is AccessRoute.Main)
    }

    private companion object {
        const val PASS = "frase-ficticia-acesso"
        const val FILE = "chave-ficticia.asc"
        const val KEY = "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\nficticia\n-----END PGP PRIVATE KEY BLOCK-----"
    }
}
