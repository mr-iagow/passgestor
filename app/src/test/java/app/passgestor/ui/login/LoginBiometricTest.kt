package app.passgestor.ui.login

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakeKeyVault
import app.passgestor.fakes.FakeKeyVault.Companion.isZeroed
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.FINGERPRINT
import app.passgestor.fakes.FakePassboltGateway.Companion.SERVER
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyFileResult
import app.passgestor.security.StoredAccount
import app.passgestor.security.VaultResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F2-04 · Primeiro acesso com "Ativar biometria" (LoginViewModel com cofre falso).
 * Dados fictícios: nenhuma chave, passphrase ou código real.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginBiometricTest {

    private val fake = FakePassboltGateway()
    private val vault = FakeKeyVault()

    private fun TestScope.vmScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private fun TestScope.newVm() =
        LoginViewModel(fake, vmScope(), StandardTestDispatcher(testScheduler), allowLoopbackHttp = false, keyVault = vault)

    /** Setup → conferir → login (com MFA opcional) → "Ativar biometria". */
    private fun TestScope.toEnableBiometric(vm: LoginViewModel, mfa: Boolean = false): LoginStep.EnableBiometric {
        if (mfa) fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        vm.onServerUrlChange(SERVER)
        vm.onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, FILE))
        vm.onPassphraseChange(PASS)
        vm.onVerify()
        advanceUntilIdle()
        vm.onConfirmServer()
        advanceUntilIdle()
        if (mfa) {
            assertEquals(LoginStep.Mfa(FINGERPRINT), vm.state.value.step)
            vm.onMfaCodeChange("123456")
            vm.onConfirmMfa()
            advanceUntilIdle()
        }
        val step = vm.state.value.step
        assertTrue("esperava EnableBiometric, veio $step", step is LoginStep.EnableBiometric)
        return step as LoginStep.EnableBiometric
    }

    private val expectedAccount = StoredAccount(SERVER, FINGERPRINT, FILE, "Ana Souza", "ana@example.com")

    // ------------------------------------------------------------ login → me() → Ativar biometria

    @Test
    fun loginChamaMeEAbreAtivarBiometria() = runTest {
        val vm = newVm()
        val step = toEnableBiometric(vm)

        assertEquals(LoginStep.EnableBiometric(BiometricStatus.AVAILABLE), step)
        assertEquals(listOf("prepare", "login", "me"), fake.calls)
        assertEquals(1, vault.biometricStatusCalls)
        assertEquals(0, vault.saveCalls)
        val s = vm.state.value
        assertFalse(s.loading)
        assertEquals("passphrase sai do estado observável", "", s.passphrase)
        assertFalse("chave sai do estado observável", s.hasKey)
        assertTrue("sessão aberta: o bloqueio passa a valer", s.step.hasOpenSession)
        assertNull("conta da sessão só existe depois de entrar", vm.sessionAccount)
    }

    @Test
    fun comMfaTambemChegaEmAtivarBiometria() = runTest {
        val vm = newVm()
        toEnableBiometric(vm, mfa = true)
        assertEquals(listOf("", "123456"), fake.totpsReceived)
        assertEquals("", vm.state.value.mfaCode)
    }

    @Test
    fun meFalhandoNaoImpedeEMantemNomeVazio() = runTest {
        fake.meError = error(ErrorKind.UNREACHABLE)
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onEnableBiometric()
        advanceUntilIdle()
        assertEquals(StoredAccount(SERVER, FINGERPRINT, FILE, null, null), vault.saves.single().account)
    }

    // ------------------------------------------------------------ resultados do save

    @Test
    fun ativarBiometriaOkGuardaContaEMostraLembrete() = runTest {
        val vm = newVm()
        toEnableBiometric(vm)

        vm.onEnableBiometric()
        assertTrue("botões desabilitados durante o prompt", vm.state.value.loading)
        advanceUntilIdle()

        val save = vault.saves.single()
        assertEquals(expectedAccount, save.account)
        assertEquals(FAKE_KEY, save.armoredKey)
        assertEquals(PASS, save.passphraseAtCall)
        assertTrue("passphrase zerada depois do save", save.passphraseRef.isZeroed())
        assertEquals(LoginStep.KeySaved(FILE), vm.state.value.step)
        assertFalse(vm.state.value.loading)
        assertEquals(expectedAccount, vault.storedAccount)

        vm.onKeySavedAck()
        val done = vm.state.value.step as LoginStep.LoggedIn
        assertEquals("passbolt.example.com", done.host)
        assertEquals(1L, done.sessionId)
        assertEquals(expectedAccount, vm.sessionAccount)
        assertEquals("nenhuma chamada de escrita nem extra", listOf("prepare", "login", "me"), fake.calls)
    }

    @Test
    fun canceladoContinuaNaTelaComMensagemENadaGravado() = runTest {
        vault.saveResults.addLast(VaultResult.Cancelled)
        val vm = newVm()
        toEnableBiometric(vm)

        vm.onEnableBiometric()
        advanceUntilIdle()
        assertEquals(
            LoginStep.EnableBiometric(BiometricStatus.AVAILABLE, BiometricMessage.CANCELLED),
            vm.state.value.step,
        )
        assertFalse(vm.state.value.loading)
        assertNull("nada gravado sem Ok", vault.storedAccount)
        assertFalse("passphrase guardada para tentar de novo", vault.saves.single().passphraseRef.isZeroed())

        // Os dois botões continuam: tentar de novo funciona.
        vm.onEnableBiometric()
        advanceUntilIdle()
        assertEquals(2, vault.saveCalls)
        assertEquals(PASS, vault.saves[1].passphraseAtCall)
        assertEquals(LoginStep.KeySaved(FILE), vm.state.value.step)
    }

    @Test
    fun muitasTentativasEBloqueioMostramFalha() = runTest {
        for (r in listOf(VaultResult.TooManyFailures, VaultResult.LockedOut)) {
            vault.saveResults.addLast(r)
            val vm = newVm()
            toEnableBiometric(vm)
            vm.onEnableBiometric()
            advanceUntilIdle()
            assertEquals(
                "$r",
                LoginStep.EnableBiometric(BiometricStatus.AVAILABLE, BiometricMessage.FAILED),
                vm.state.value.step,
            )
            assertNull(vault.storedAccount)
        }
    }

    @Test
    fun erroDoCofreOuExcecaoMostramNaoFoiPossivelGuardar() = runTest {
        for (variant in 0..2) {
            vault.saveError = null
            when (variant) {
                0 -> vault.saveResults.addLast(VaultResult.Error)
                1 -> vault.saveResults.addLast(VaultResult.NoAccount)
                else -> vault.saveError = IllegalStateException("keystore falhou")
            }
            val vm = newVm()
            toEnableBiometric(vm)
            vm.onEnableBiometric()
            advanceUntilIdle()
            assertEquals(
                "variante $variant",
                LoginStep.EnableBiometric(BiometricStatus.AVAILABLE, BiometricMessage.ERROR),
                vm.state.value.step,
            )
            assertFalse(vm.state.value.loading)
            assertNull(vault.storedAccount)
        }
    }

    @Test
    fun ativarDuasVezesDuranteOPromptChamaSaveUmaVez() = runTest {
        vault.saveGate = CompletableDeferred()
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onEnableBiometric()
        advanceUntilIdle()
        vm.onEnableBiometric()
        vm.onSkipBiometric() // "Agora não" desabilitado durante o prompt
        advanceUntilIdle()
        assertEquals(1, vault.saveCalls)
        assertTrue(vm.state.value.step is LoginStep.EnableBiometric)
        vault.saveGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(LoginStep.KeySaved(FILE), vm.state.value.step)
    }

    // ------------------------------------------------------------ biometria indisponível

    @Test
    fun semDigitalCadastradaSoContinuarSemGravar() = runTest {
        for (status in listOf(BiometricStatus.NONE_ENROLLED, BiometricStatus.UNAVAILABLE)) {
            vault.status = status
            val vm = newVm()
            assertEquals(LoginStep.EnableBiometric(status), toEnableBiometric(vm))

            vm.onEnableBiometric()
            advanceUntilIdle()
            assertEquals("$status: save não pode ser chamado", 0, vault.saveCalls)

            vm.onSkipBiometric() // "Continuar"
            assertTrue(vm.state.value.step is LoginStep.LoggedIn)
            assertNull(vault.storedAccount)
            assertEquals(expectedAccount, vm.sessionAccount)
        }
    }

    @Test
    fun falhaAoLerBiometriaViraIndisponivel() = runTest {
        vault.statusError = IllegalStateException("sem BiometricManager")
        val vm = newVm()
        assertEquals(LoginStep.EnableBiometric(BiometricStatus.UNAVAILABLE), toEnableBiometric(vm))
    }

    // ------------------------------------------------------------ Agora não / recusa

    @Test
    fun agoraNaoEntraSemGravarEZeraPassphrase() = runTest {
        vault.saveResults.addLast(VaultResult.Cancelled)
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onEnableBiometric() // cancelado: a passphrase continua na memória
        advanceUntilIdle()
        val ref = vault.saves.single().passphraseRef

        vm.onSkipBiometric()
        assertTrue("passphrase zerada na recusa (F2-04 item 10)", ref.isZeroed())
        val step = vm.state.value.step as LoginStep.LoggedIn
        assertEquals(1L, step.sessionId)
        assertNull(vault.storedAccount)
        assertEquals(1, vault.saveCalls)
        assertEquals(expectedAccount, vm.sessionAccount)
        assertEquals("", vm.state.value.passphrase)
    }

    @Test
    fun entendiSoValeNoLembrete() = runTest {
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onKeySavedAck()
        assertTrue(vm.state.value.step is LoginStep.EnableBiometric)
    }

    // ------------------------------------------------------------ Voltar

    @Test
    fun voltarEncerraSessaoEVoltaAoSetupSoComUrl() = runTest {
        vault.saveResults.addLast(VaultResult.Cancelled)
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onEnableBiometric()
        advanceUntilIdle()
        val ref = vault.saves.single().passphraseRef

        vm.onBackFromBiometric()
        advanceUntilIdle()
        assertEquals(1, fake.logoutCalls)
        assertEquals(LoginUiState(serverUrl = SERVER), vm.state.value)
        assertTrue("passphrase zerada", ref.isZeroed())
        assertNull(vm.sessionAccount)
        assertNull(vault.storedAccount)

        // Precisa escolher a chave de novo.
        vm.onPassphraseChange(PASS)
        assertFalse(vm.state.value.canVerify)
    }

    @Test
    fun voltarDuranteOPromptCancelaESaveNaoAvanca() = runTest {
        vault.saveGate = CompletableDeferred()
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onEnableBiometric()
        advanceUntilIdle()
        vm.onBackFromBiometric()
        vault.saveGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(LoginStep.Setup, vm.state.value.step)
        assertEquals(1, fake.logoutCalls)
    }

    @Test
    fun voltarForaDeAtivarBiometriaNaoFazNada() = runTest {
        val vm = newVm()
        vm.onServerUrlChange(SERVER)
        vm.onBackFromBiometric()
        assertEquals(0, fake.logoutCalls)
    }

    // ------------------------------------------------------------ MFA fora do app

    private fun TestScope.toMfa(vm: LoginViewModel) {
        fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        vm.onServerUrlChange(SERVER)
        vm.onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, FILE))
        vm.onPassphraseChange(PASS)
        vm.onVerify()
        advanceUntilIdle()
        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals(LoginStep.Mfa(FINGERPRINT), vm.state.value.step)
    }

    @Test
    fun mfaForaDoAppAteDoisMinutosContinua() = runTest {
        val vm = newVm()
        toMfa(vm)
        val clears = fake.clearCalls
        vm.onAppStopped(1_000)
        vm.onAppStarted(1_000 + 120_000)
        assertEquals(LoginStep.Mfa(FINGERPRINT), vm.state.value.step)
        assertEquals(clears, fake.clearCalls)
    }

    @Test
    fun mfaForaDoAppMaisDeDoisMinutosVoltaAoSetup() = runTest {
        val vm = newVm()
        toMfa(vm)
        val clears = fake.clearCalls
        vm.onAppStopped(1_000)
        vm.onAppStarted(1_000 + 120_001)
        assertEquals(LoginStep.Setup, vm.state.value.step)
        assertEquals(clears + 1, fake.clearCalls)
        assertEquals("", vm.state.value.mfaCode)
    }

    // BUG corrigido (LoginViewModel.discardAfterAway).
    @Test
    fun mfaForaDoAppMaisDeDoisMinutosDescartaChaveEPassphrase() = runTest {
        val vm = newVm()
        toMfa(vm)
        vm.onAppStopped(0)
        vm.onAppStarted(120_001)
        assertEquals(LoginStep.Setup, vm.state.value.step)
        // F2-05 item 11 (aplicado ao primeiro acesso por F2-06 item 5): segredos descartados.
        assertEquals("passphrase descartada", "", vm.state.value.passphrase)
        assertFalse("chave descartada", vm.state.value.hasKey)
    }

    @Test
    fun foraDoAppForaDaMfaNaoMexe() = runTest {
        val vm = newVm()
        vm.onServerUrlChange(SERVER)
        vm.onAppStopped(0)
        vm.onAppStarted(10 * 60_000)
        assertEquals(LoginStep.Setup, vm.state.value.step)
        assertEquals(SERVER, vm.state.value.serverUrl)

        // Saiu fora da MFA e voltou já na MFA: não conta.
        toMfa(vm)
        vm.onAppStarted(20 * 60_000)
        assertEquals(LoginStep.Mfa(FINGERPRINT), vm.state.value.step)
    }

    // ------------------------------------------------------------ avisos e reset

    @Test
    fun resetComAvisoMantemSoAUrlPreparada() = runTest {
        val vm = newVm()
        toEnableBiometric(vm)
        vm.onSkipBiometric()
        assertTrue(vm.sessionAccount != null)

        for (notice in LoginNotice.entries) {
            vm.reset(notice)
            assertEquals(LoginUiState(serverUrl = SERVER, notice = notice), vm.state.value)
            assertNull(vm.sessionAccount)
        }
        vm.onServerUrlChange("https://outro.example.com")
        assertNull("digitar apaga o aviso", vm.state.value.notice)
    }

    @Test
    fun onSessionEndedEscolheAviso() = runTest {
        val vm = newVm()
        vm.onSessionEnded(expired = true)
        assertEquals(LoginNotice.SESSION_EXPIRED, vm.state.value.notice)
        vm.onSessionEnded(expired = false)
        assertEquals(LoginNotice.LOGGED_OUT, vm.state.value.notice)
    }

    @Test
    fun hasOpenSessionSoEmAtivarBiometriaELembrete() {
        assertTrue(LoginStep.EnableBiometric(BiometricStatus.AVAILABLE).hasOpenSession)
        assertTrue(LoginStep.KeySaved(null).hasOpenSession)
        assertFalse(LoginStep.Setup.hasOpenSession)
        assertFalse(LoginStep.Mfa(FINGERPRINT).hasOpenSession)
        assertFalse(LoginStep.ConfirmServer(FINGERPRINT).hasOpenSession)
        assertFalse(LoginStep.LoggedIn("h", 1).hasOpenSession)
    }

    @Test
    fun estadoNaoMostraSegredosNoToString() = runTest {
        val vm = newVm()
        toEnableBiometric(vm)
        val text = vm.state.value.toString() + vault.saves.toString()
        assertFalse(text, PASS in text)
        assertFalse(text, "PGP" in text)
    }

    private companion object {
        const val PASS = "frase-ficticia-biometria"
        const val FILE = "chave-ficticia.asc"
        const val FAKE_KEY =
            "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\nconteudo-ficticio-bio\n-----END PGP PRIVATE KEY BLOCK-----"
    }
}
