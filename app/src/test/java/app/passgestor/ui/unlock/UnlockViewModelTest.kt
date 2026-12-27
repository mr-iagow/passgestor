package app.passgestor.ui.unlock

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakeKeyVault
import app.passgestor.fakes.FakeKeyVault.Companion.isZeroed
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.FINGERPRINT
import app.passgestor.fakes.FakePassboltGateway.Companion.SERVER
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.raw
import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.security.BiometricStatus
import app.passgestor.security.KeyBundle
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
 * F2-05 · Desbloqueio com gateway e cofre falsos. Dados fictícios (@example.com).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnlockViewModelTest {

    private val fake = FakePassboltGateway()
    private val vault = FakeKeyVault(storedAccount = FakeKeyVault.account())

    private fun TestScope.newVm(): UnlockViewModel =
        UnlockViewModel(fake, vault, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), allowLoopbackHttp = false)

    /** Chega na tela e espera ler a conta. */
    private fun TestScope.entered(autoPrompt: Boolean = true, notice: UnlockNotice? = null): UnlockViewModel {
        val vm = newVm()
        vm.enter(notice, autoPrompt)
        advanceUntilIdle()
        return vm
    }

    private fun UnlockViewModel.s() = state.value

    // ------------------------------------------------------------ chegada à tela

    @Test
    fun enterLeContaEBiometria() = runTest {
        val vm = newVm()
        vm.enter()
        assertTrue("lendo o cofre", vm.s().loading)
        assertFalse(vm.s().canUseBiometric)
        advanceUntilIdle()

        val s = vm.s()
        assertEquals(FakeKeyVault.account(), s.account)
        assertTrue(s.biometricAvailable)
        assertTrue(s.canUseBiometric)
        assertFalse(s.passphraseMode)
        assertTrue(s.autoPromptPending)
        assertEquals(UnlockStep.Idle, s.step)
        assertFalse(s.loading)
        assertEquals("nada de rede ao chegar", 0, fake.prepareCalls)
        assertEquals(0, vault.unlockCalls)
    }

    @Test
    fun enterSemContaVaiParaConfigurar() = runTest {
        vault.storedAccount = null
        val vm = entered()
        assertEquals(UnlockStep.VaultGone(invalidated = false), vm.s().step)
    }

    @Test
    fun enterComErroAoLerContaTrataComoSemConta() = runTest {
        vault.accountError = IllegalStateException("prefs")
        val vm = entered()
        assertEquals(UnlockStep.VaultGone(invalidated = false), vm.s().step)
    }

    @Test
    fun semBiometriaDisponivelBotaoDesabilitadoEPassphraseFunciona() = runTest {
        for (status in listOf(BiometricStatus.NONE_ENROLLED, BiometricStatus.UNAVAILABLE)) {
            vault.status = status
            val vm = entered()
            assertFalse(vm.s().biometricAvailable)
            assertFalse(vm.s().canUseBiometric)
            assertTrue(vm.s().passphraseMode)
            assertFalse(vm.s().autoPromptPending)
            vm.onAutoPrompt()
            vm.onBiometric()
            advanceUntilIdle()
            assertEquals(0, vault.unlockCalls)
        }
        vm2PassphraseEntra()
    }

    private fun TestScope.vm2PassphraseEntra() {
        val vm = entered()
        vm.onSubmitPassphrase(FakeKeyVault.PASSPHRASE.toCharArray())
        advanceUntilIdle()
        assertTrue(vm.s().step is UnlockStep.Done)
    }

    @Test
    fun enterComAvisoESemPromptAutomatico() = runTest {
        val vm = entered(autoPrompt = false, notice = UnlockNotice.SESSION_EXPIRED)
        assertEquals(UnlockNotice.SESSION_EXPIRED, vm.s().notice)
        assertFalse(vm.s().autoPromptPending)
        vm.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(0, vault.unlockCalls)
    }

    // ------------------------------------------------------------ prompt automático

    @Test
    fun promptAutomaticoAbreUmaVezSo() = runTest {
        vault.unlockResults.addLast(VaultResult.Cancelled)
        val vm = entered()
        vm.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(1, vault.unlockCalls)
        assertEquals("cancelado: continua no Desbloqueio", UnlockStep.Idle, vm.s().step)
        assertFalse(vm.s().loading)
        assertNull(vm.s().error)
        assertFalse(vm.s().vaultError)

        vm.onAutoPrompt()
        advanceUntilIdle()
        assertEquals("depois de cancelar só abre pelo botão", 1, vault.unlockCalls)
        assertEquals(0, fake.prepareCalls)

        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(2, vault.unlockCalls)
        assertTrue(vm.s().step is UnlockStep.Done)
    }

    // ------------------------------------------------------------ biometria Ok

    @Test
    fun biometriaOkPreparaComparaELoga() = runTest {
        vault.unlockGate = CompletableDeferred()
        val vm = entered()
        val clearsAtEnter = fake.clearCalls
        vm.onBiometric()
        advanceUntilIdle()
        assertTrue("botões desabilitados", vm.s().loading)
        assertFalse(vm.s().canUseBiometric)
        vm.onBiometric() // segundo toque ignorado
        vault.unlockGate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vault.unlockCalls)
        val args = fake.prepareArgs.single()
        assertEquals(SERVER, args.serverUrl)
        assertEquals(FakeKeyVault.KEY, args.privateKey)
        assertEquals(FakeKeyVault.PASSPHRASE, args.passphrase)
        assertEquals(listOf(FINGERPRINT), fake.fingerprintsReceived)
        assertEquals(listOf(""), fake.totpsReceived)
        assertEquals(listOf("prepare", "login", "me"), fake.calls.filter { it != "clear" })
        assertEquals(UnlockStep.Done(1), vm.s().step)
        assertFalse(vm.s().loading)
        assertTrue("Secrets.close() zera a passphrase", vault.issuedSecrets.single().passphrase.isZeroed())
        assertTrue("sessão continua aberta no sucesso", fake.loggedIn)
        assertEquals("clear só na chegada", clearsAtEnter, fake.clearCalls)
    }

    @Test
    fun usaImpressaoDigitalDoCofreNaoADasPreferencias() = runTest {
        // Preferências adulteradas: a impressão digital de StoredAccount não vale.
        vault.storedAccount = FakeKeyVault.account(fingerprint = "f".repeat(40))
        vault.secretFingerprint = FINGERPRINT
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.Done(1), vm.s().step)
        assertEquals(listOf(FINGERPRINT), fake.fingerprintsReceived)
    }

    @Test
    fun impressaoDigitalComparadaSemEspacosNemMaiusculas() = runTest {
        vault.secretFingerprint = FINGERPRINT.uppercase().chunked(4).joinToString(" ")
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertTrue(vm.s().step is UnlockStep.Done)
    }

    @Test
    fun impressaoDigitalDiferenteNaoLogaELimpa() = runTest {
        val received = "9".repeat(40)
        fake.fingerprint = received
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()

        assertEquals(UnlockStep.ServerChanged(stored = FINGERPRINT, received = received), vm.s().step)
        assertEquals("login não é chamado", 0, fake.loginCalls)
        assertEquals("clear depois do prepare", "clear", fake.calls.last())
        assertFalse(fake.prepared)
        assertFalse(vm.s().loading)
        assertTrue(vault.issuedSecrets.single().passphrase.isZeroed())

        // Não existe aceitar: "Entrar com biometria" fora do Idle é ignorado; só Voltar.
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(1, vault.unlockCalls)
        vm.onBack()
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertEquals(0, fake.loginCalls)
    }

    @Test
    fun cofreAdulteradoComImpressaoDigitalDoServidorNaPreferenciaAindaAlerta() = runTest {
        // Preferência diz FINGERPRINT (igual ao servidor), mas o cofre autenticado diz outra.
        val inVault = "a".repeat(40)
        vault.secretFingerprint = inVault
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.ServerChanged(stored = inVault, received = FINGERPRINT), vm.s().step)
        assertEquals(0, fake.loginCalls)
    }

    @Test
    fun atualizaPerfilQuandoNomeOuEmailMudam() = runTest {
        vault.storedAccount = FakeKeyVault.account(displayName = "Ana Antiga", email = "antiga@example.com")
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(listOf<Pair<String?, String?>>("Ana Souza" to "ana@example.com"), vault.profileUpdates)
        assertEquals("Ana Souza", vm.s().account?.displayName)
        assertEquals("ana@example.com", vm.s().account?.email)
    }

    @Test
    fun naoAtualizaPerfilSemMudancaNemQuandoMeFalha() = runTest {
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(0, vault.updateProfileCalls)

        fake.meError = error(ErrorKind.UNREACHABLE)
        fake.meUser = user("outra@example.com")
        val vm2 = entered()
        vm2.onBiometric()
        advanceUntilIdle()
        assertEquals("me() falhando não impede", UnlockStep.Done(1), vm2.s().step)
        assertEquals(0, vault.updateProfileCalls)
    }

    // ------------------------------------------------------------ outros VaultResult

    @Test
    fun muitasTentativasOuBloqueioPedemPassphrase() = runTest {
        for (r in listOf(VaultResult.TooManyFailures, VaultResult.LockedOut)) {
            vault.unlockResults.addLast(r)
            val vm = entered()
            vm.onBiometric()
            advanceUntilIdle()
            val s = vm.s()
            assertEquals("$r", UnlockStep.Idle, s.step)
            assertTrue(s.passphraseMode)
            assertEquals(UnlockNotice.TOO_MANY_ATTEMPTS, s.notice)
            assertFalse(s.loading)
        }
        assertEquals(0, fake.prepareCalls)
    }

    @Test
    fun invalidadoApagaEVaiParaConfigurar() = runTest {
        vault.unlockResults.addLast(VaultResult.Invalidated)
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.VaultGone(invalidated = true), vm.s().step)
        assertEquals(0, fake.prepareCalls)
    }

    @Test
    fun semContaNoUnlockVaiParaConfigurar() = runTest {
        vault.unlockResults.addLast(VaultResult.NoAccount)
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.VaultGone(invalidated = false), vm.s().step)
    }

    @Test
    fun erroDoCofreMostraMensagemEPermitePassphrase() = runTest {
        vault.unlockResults.addLast(VaultResult.Error)
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertTrue(vm.s().vaultError)
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertFalse(vm.s().loading)

        vm.onUsePassphrase()
        assertTrue(vm.s().passphraseMode)
        assertFalse(vm.s().vaultError)
    }

    @Test
    fun excecaoNoCofreViraErroELimpa() = runTest {
        vault.unlockError = IllegalStateException("keystore")
        val vm = entered()
        val clears = fake.clearCalls
        vm.onBiometric()
        advanceUntilIdle()
        assertTrue(vm.s().vaultError)
        assertFalse(vm.s().loading)
        assertEquals(clears + 1, fake.clearCalls)
    }

    // ------------------------------------------------------------ passphrase

    @Test
    fun passphraseDigitadaUsaLoadKeyEZeraOArray() = runTest {
        val vm = entered()
        vm.onUsePassphrase()
        val typed = "frase-digitada".toCharArray()
        vm.onSubmitPassphrase(typed)
        advanceUntilIdle()

        assertEquals(1, vault.loadKeyCalls)
        assertEquals("sem biometria", 0, vault.unlockCalls)
        assertEquals("frase-digitada", fake.prepareArgs.single().passphrase)
        assertEquals(FakeKeyVault.KEY, fake.prepareArgs.single().privateKey)
        assertTrue("array zerado", typed.isZeroed())
        assertEquals(UnlockStep.Done(1), vm.s().step)
    }

    @Test
    fun passphraseVaziaNaoFazNada() = runTest {
        val vm = entered()
        vm.onSubmitPassphrase(CharArray(0))
        advanceUntilIdle()
        assertEquals(0, vault.loadKeyCalls)
        assertFalse(vm.s().loading)
    }

    @Test
    fun passphraseDuranteCargaEIgnoradaEZerada() = runTest {
        vault.loadKeyGate = CompletableDeferred()
        val vm = entered()
        vm.onSubmitPassphrase("primeira".toCharArray())
        advanceUntilIdle()
        val second = "segunda".toCharArray()
        vm.onSubmitPassphrase(second)
        assertTrue(second.isZeroed())
        vault.loadKeyGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, vault.loadKeyCalls)
    }

    @Test
    fun passphraseErradaMostraIncorretaEContinuaNoCampo() = runTest {
        fake.prepareResults.addLast(Result.failure(error(ErrorKind.BAD_KEY)))
        val vm = entered()
        val typed = "errada".toCharArray()
        vm.onSubmitPassphrase(typed)
        advanceUntilIdle()
        val s = vm.s()
        assertEquals(ErrorKind.BAD_KEY, s.error?.kind)
        assertTrue(s.viaPassphrase)
        assertTrue("campo continua à mostra", s.passphraseMode)
        assertEquals(UnlockStep.Idle, s.step)
        assertFalse(s.loading)
        assertTrue(typed.isZeroed())
        assertEquals("clear no erro", "clear", fake.calls.last())
        assertEquals(0, fake.loginCalls)

        // Certa entra.
        vm.onSubmitPassphrase("certa".toCharArray())
        advanceUntilIdle()
        assertEquals(UnlockStep.Done(1), vm.s().step)
        assertNull(vm.s().error)
    }

    @Test
    fun loadKeyInvalidadoSemContaOuErro() = runTest {
        val cases = listOf<Pair<VaultResult<KeyBundle>, (UnlockUiState) -> Boolean>>(
            VaultResult.Invalidated to { it.step == UnlockStep.VaultGone(true) },
            VaultResult.NoAccount to { it.step == UnlockStep.VaultGone(false) },
            VaultResult.Error to { it.vaultError && it.step == UnlockStep.Idle },
            VaultResult.Cancelled to { it.vaultError },
        )
        for ((r, check) in cases) {
            vault.loadKeyResults.addLast(r)
            val vm = entered()
            val typed = "qualquer".toCharArray()
            vm.onSubmitPassphrase(typed)
            advanceUntilIdle()
            assertTrue("$r → ${vm.s()}", check(vm.s()))
            assertFalse(vm.s().loading)
            assertTrue("$r: array zerado", typed.isZeroed())
        }
        assertEquals(0, fake.prepareCalls)
    }

    // ------------------------------------------------------------ MFA

    @Test
    fun mfaPedidoNovaTentativaSemBiometria() = runTest {
        fake.loginResults.addAll(listOf(error(ErrorKind.MFA_REQUIRED), error(ErrorKind.MFA_INVALID), null))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.Mfa(FINGERPRINT), vm.s().step)
        assertNull(vm.s().error)
        assertFalse(vm.s().canConfirmMfa)

        vm.onMfaCodeChange("12a34")
        assertEquals("1234", vm.s().mfaCode)
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals("só com 6 dígitos", 1, fake.loginCalls)

        vm.onMfaCodeChange("1234567890")
        assertEquals("000000".length, vm.s().mfaCode.length)
        vm.onConfirmMfa()
        assertTrue(vm.s().loading)
        advanceUntilIdle()
        assertEquals(UnlockStep.Mfa(FINGERPRINT), vm.s().step)
        assertEquals("código recusado", ErrorKind.MFA_INVALID, vm.s().error?.kind)
        assertEquals("campo limpo", "", vm.s().mfaCode)

        vm.onMfaCodeChange("654321")
        assertNull("digitar apaga o erro", vm.s().error)
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals(UnlockStep.Done(1), vm.s().step)
        assertEquals(listOf("", "123456", "654321"), fake.totpsReceived)
        assertEquals("sem biometria de novo", 1, vault.unlockCalls)
        assertEquals("sem prepare de novo", 1, fake.prepareCalls)
    }

    @Test
    fun voltarNaMfaDescartaTudo() = runTest {
        fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        vm.onMfaCodeChange("123")
        vm.onBack()
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertEquals("", vm.s().mfaCode)
        assertEquals("clear", fake.calls.last())
        assertFalse(fake.prepared)
    }

    @Test
    fun mfaForaDoAppMaisDeDoisMinutosVoltaAoDesbloqueio() = runTest {
        fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        vm.onAppStopped(10_000)
        vm.onAppStarted(10_000 + 120_000)
        assertEquals("2 min exatos: continua", UnlockStep.Mfa(FINGERPRINT), vm.s().step)

        val clears = fake.clearCalls
        vm.onAppStopped(200_000)
        vm.onAppStarted(200_000 + 120_001)
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertEquals(clears + 1, fake.clearCalls)
    }

    // ------------------------------------------------------------ erros do servidor

    @Test
    fun servidorInacessivelETentarDeNovoPedeBiometria() = runTest {
        fake.prepareResults.addLast(Result.failure(raw("dial tcp: lookup passbolt.example.com: no such host")))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.Unreachable, vm.s().step)
        assertFalse(vm.s().loading)
        assertEquals("clear", fake.calls.last())
        assertTrue("segredos não ficam para tentar de novo", vault.issuedSecrets.single().passphrase.isZeroed())

        vm.onRetry()
        advanceUntilIdle()
        assertEquals("pede a biometria de novo", 2, vault.unlockCalls)
        assertEquals(UnlockStep.Done(1), vm.s().step)
    }

    @Test
    fun inacessivelPelaPassphraseTentarDeNovoVoltaAoCampo() = runTest {
        fake.prepareResults.addLast(Result.failure(error(ErrorKind.UNREACHABLE)))
        val vm = entered()
        vm.onUsePassphrase()
        vm.onSubmitPassphrase("abc".toCharArray())
        advanceUntilIdle()
        assertEquals(UnlockStep.Unreachable, vm.s().step)
        vm.onRetry()
        advanceUntilIdle()
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertTrue(vm.s().passphraseMode)
        assertEquals(0, vault.unlockCalls)
    }

    @Test
    fun inacessivelNoLoginTambemVaiParaTentarDeNovo() = runTest {
        fake.loginResults.addLast(error(ErrorKind.UNREACHABLE))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.Unreachable, vm.s().step)
        assertEquals("clear", fake.calls.last())
    }

    @Test
    fun contaRecusadaNaoAdminCertificadoEErroGenerico() = runTest {
        for (kind in listOf(ErrorKind.AUTH_REFUSED, ErrorKind.NOT_ADMIN, ErrorKind.CERTIFICATE, ErrorKind.UNKNOWN)) {
            fake.loginResults.addLast(error(kind, "detalhe do servidor"))
            val vm = entered()
            vm.onBiometric()
            advanceUntilIdle()
            val s = vm.s()
            assertEquals(kind, s.error?.kind)
            assertEquals("detalhe do servidor", s.error?.detail)
            assertEquals(UnlockStep.Idle, s.step)
            assertFalse(s.loading)
            assertEquals("$kind: clear", "clear", fake.calls.last())

            // "Tentar novamente" limpa o erro e pede a biometria.
            val before = vault.unlockCalls
            vm.onRetry()
            advanceUntilIdle()
            assertNull(vm.s().error)
            assertEquals(before + 1, vault.unlockCalls)
        }
    }

    @Test
    fun sessaoExpiradaNoLoginViraErroSemTravar() = runTest {
        fake.loginResults.addLast(error(ErrorKind.SESSION_EXPIRED))
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(ErrorKind.SESSION_EXPIRED, vm.s().error?.kind)
        assertFalse(vm.s().loading)
    }

    @Test
    fun urlGuardadaInseguraNaoChamaPrepare() = runTest {
        vault.storedAccount = FakeKeyVault.account(serverUrl = "http://passbolt.example.com")
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(ErrorKind.INSECURE_URL, vm.s().error?.kind)
        assertEquals(0, fake.prepareCalls)
        assertTrue(vault.issuedSecrets.single().passphrase.isZeroed())
    }

    // ------------------------------------------------------------ abandono

    @Test
    fun enterDuranteTentativaCancelaELimpa() = runTest {
        fake.gate = CompletableDeferred()
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle() // parado no prepare
        assertTrue(vm.s().loading)
        val clears = fake.clearCalls

        vm.enter(autoPrompt = false)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(clears + 1, fake.clearCalls)
        assertEquals(0, fake.loginCalls)
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertFalse(vm.s().loading)
        assertTrue(vault.issuedSecrets.single().passphrase.isZeroed())
    }

    @Test
    fun voltarDuranteTentativaCancelaELimpa() = runTest {
        fake.gate = CompletableDeferred()
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        vm.onBack()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, fake.loginCalls)
        assertEquals(UnlockStep.Idle, vm.s().step)
        assertFalse(fake.prepared)
    }

    @Test
    fun resetVoltaAoInicioMantendoConta() = runTest {
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        val clears = fake.clearCalls
        vm.reset()
        assertEquals(UnlockUiState(account = FakeKeyVault.account()), vm.s())
        assertEquals(clears + 1, fake.clearCalls)
    }

    @Test
    fun cadaDesbloqueioTemSessaoNova() = runTest {
        val vm = entered()
        vm.onBiometric()
        advanceUntilIdle()
        assertEquals(UnlockStep.Done(1), vm.s().step)
        vm.enter()
        advanceUntilIdle()
        vm.onAutoPrompt()
        advanceUntilIdle()
        assertEquals(UnlockStep.Done(2), vm.s().step)
    }

    // ------------------------------------------------------------ puros

    @Test
    fun sameFingerprint() {
        assertTrue(UnlockViewModel.sameFingerprint(FINGERPRINT, FINGERPRINT.uppercase()))
        assertTrue(UnlockViewModel.sameFingerprint(" 0123 4567 ", "01234567"))
        assertFalse(UnlockViewModel.sameFingerprint(FINGERPRINT, FINGERPRINT.dropLast(1)))
        assertFalse("vazio nunca confere", UnlockViewModel.sameFingerprint("", ""))
        assertFalse(UnlockViewModel.sameFingerprint("   ", ""))
    }

    @Test
    fun toStringNaoMostraCodigoMfa() {
        val text = UnlockUiState(mfaCode = "123456").toString()
        assertFalse(text, "123456" in text)
    }
}
