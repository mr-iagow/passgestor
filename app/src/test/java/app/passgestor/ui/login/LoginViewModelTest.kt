package app.passgestor.ui.login

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.FINGERPRINT
import app.passgestor.fakes.FakePassboltGateway.Companion.SERVER
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.raw
import app.passgestor.security.KeyFileResult
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F1-05 · Login, com núcleo falso. Dados fictícios: nenhuma chave, passphrase ou código real. */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private val fake = FakePassboltGateway()

    private fun TestScope.newVm(io: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
        LoginViewModel(fake, vmScope(), io, allowLoopbackHttp = false)

    /**
     * Escopo do ViewModel no relógio do teste. Não usar `backgroundScope`:
     * `advanceUntilIdle` não roda tarefas de fundo.
     */
    private fun TestScope.vmScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    private fun LoginViewModel.fillSetup(url: String = SERVER) {
        onServerUrlChange(url)
        onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, "chave-ficticia.asc"))
        onPassphraseChange(PASS)
    }

    /** Setup preenchido → "Verificar" → ConfirmServer. */
    private fun TestScope.toConfirm(vm: LoginViewModel) {
        vm.fillSetup()
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
    }

    /** ... → "Confere, entrar" com MFA_REQUIRED → Mfa. */
    private fun TestScope.toMfa(vm: LoginViewModel) {
        fake.loginResults.addLast(error(ErrorKind.MFA_REQUIRED))
        toConfirm(vm)
        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals(LoginStep.Mfa(FINGERPRINT), vm.state.value.step)
    }

    // ------------------------------------------------------------ canVerify

    @Test
    fun canVerifyExigeUrlChaveEPassphrase() = runTest {
        val vm = newVm()
        assertFalse(vm.state.value.canVerify)

        vm.onServerUrlChange(SERVER)
        assertFalse("só URL", vm.state.value.canVerify)
        vm.onPassphraseChange(PASS)
        assertFalse("URL + passphrase, sem chave", vm.state.value.canVerify)
        vm.onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, "chave-ficticia.asc"))
        assertTrue(vm.state.value.canVerify)

        vm.onServerUrlChange("   ")
        assertFalse("URL em branco", vm.state.value.canVerify)
        vm.onServerUrlChange(SERVER)
        vm.onPassphraseChange("")
        assertFalse("passphrase vazia", vm.state.value.canVerify)
    }

    @Test
    fun onVerifySemCamposNaoChamaGateway() = runTest {
        val vm = newVm()
        vm.onServerUrlChange(SERVER)
        vm.onPassphraseChange(PASS)
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(0, fake.prepareCalls)
        assertEquals(LoginStep.Setup, vm.state.value.step)
    }

    @Test
    fun verificarMostraImpressaoDigitalAntesDoLogin() = runTest {
        val vm = newVm()
        vm.fillSetup(url = "  $SERVER  ")
        vm.onVerify()
        advanceUntilIdle()

        assertEquals(1, fake.prepareCalls)
        assertEquals(0, fake.loginCalls)
        val args = fake.prepareArgs.single()
        assertEquals("URL sem espaços", SERVER, args.serverUrl)
        assertEquals(FAKE_KEY, args.privateKey)
        assertEquals(PASS, args.passphrase)
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)
    }

    // ------------------------------------------------------------ erros → Setup

    @Test
    fun errosDoPrepareVoltamAoSetupComErroEClear() = runTest {
        val kinds = listOf(
            ErrorKind.BAD_KEY, ErrorKind.INSECURE_URL, ErrorKind.SERVER_MISMATCH,
            ErrorKind.AUTH_REFUSED, ErrorKind.NOT_ADMIN, ErrorKind.CERTIFICATE, ErrorKind.UNKNOWN,
        )
        for (kind in kinds) {
            val gw = FakePassboltGateway().apply { prepareError = error(kind) }
            val vm = LoginViewModel(gw, vmScope(), StandardTestDispatcher(testScheduler), allowLoopbackHttp = false)
            vm.fillSetup()
            vm.onVerify()
            advanceUntilIdle()

            val s = vm.state.value
            assertEquals("$kind: step", LoginStep.Setup, s.step)
            assertEquals("$kind: erro", kind, s.error?.kind)
            assertFalse("$kind: loading", s.loading)
            assertEquals("$kind: clear()", 1, gw.clearCalls)
            assertEquals("$kind: não tenta login", 0, gw.loginCalls)
            // O usuário corrige e tenta de novo sem escolher a chave outra vez.
            assertTrue("$kind: pode tentar de novo", s.canVerify)
        }
    }

    @Test
    fun errosDoLoginVoltamAoSetupComErroEClear() = runTest {
        val kinds = listOf(
            ErrorKind.BAD_KEY, ErrorKind.SERVER_MISMATCH, ErrorKind.AUTH_REFUSED,
            ErrorKind.NOT_ADMIN, ErrorKind.CERTIFICATE, ErrorKind.INSECURE_URL,
        )
        for (kind in kinds) {
            val gw = FakePassboltGateway().apply { loginError = error(kind) }
            val vm = LoginViewModel(gw, vmScope(), StandardTestDispatcher(testScheduler), allowLoopbackHttp = false)
            vm.fillSetup()
            vm.onVerify()
            advanceUntilIdle()
            vm.onConfirmServer()
            advanceUntilIdle()

            val s = vm.state.value
            assertEquals("$kind: step", LoginStep.Setup, s.step)
            assertEquals("$kind: erro", kind, s.error?.kind)
            assertFalse("$kind: loading", s.loading)
            assertEquals("$kind: clear()", 1, gw.clearCalls)
        }
    }

    @Test
    fun erroCruDoNucleoEhClassificado() = runTest {
        fake.prepareError = raw("Get \"https://passbolt.example.com\": x509: certificate signed by unknown authority")
        val vm = newVm()
        vm.fillSetup()
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(ErrorKind.CERTIFICATE, vm.state.value.error?.kind)
        assertEquals(LoginStep.Setup, vm.state.value.step)
    }

    @Test
    fun editarCampoLimpaErro() = runTest {
        fake.prepareError = error(ErrorKind.BAD_KEY)
        val vm = newVm()
        vm.fillSetup()
        vm.onVerify()
        advanceUntilIdle()
        assertNotNull(vm.state.value.error)

        vm.onPassphraseChange("outra-frase-ficticia")
        assertNull(vm.state.value.error)
    }

    // ------------------------------------------------------------ MFA

    @Test
    fun mfaPedidoInvalidoENovaTentativa() = runTest {
        fake.loginResults.addAll(
            listOf(error(ErrorKind.MFA_REQUIRED), error(ErrorKind.MFA_INVALID), null),
        )
        val vm = newVm()
        toConfirm(vm)

        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals("1ª tentativa sem código", listOf(""), fake.totpsReceived)
        var s = vm.state.value
        assertEquals(LoginStep.Mfa(FINGERPRINT), s.step)
        assertNull("MFA_REQUIRED não é erro", s.error)
        assertFalse(s.canConfirmMfa)

        vm.onMfaCodeChange("123456")
        assertTrue(vm.state.value.canConfirmMfa)
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals(listOf("", "123456"), fake.totpsReceived)
        s = vm.state.value
        assertEquals(LoginStep.Mfa(FINGERPRINT), s.step)
        assertEquals("código recusado", ErrorKind.MFA_INVALID, s.error?.kind)
        assertEquals("código limpo", "", s.mfaCode)
        assertFalse(s.loading)
        assertEquals("MFA_INVALID não descarta a sessão", 0, fake.clearCalls)

        vm.onMfaCodeChange("654321")
        assertNull("digitar limpa o erro", vm.state.value.error)
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals(listOf("", "123456", "654321"), fake.totpsReceived)
        assertEquals(List(3) { FINGERPRINT }, fake.fingerprintsReceived)
        assertTrue(vm.state.value.step is LoginStep.LoggedIn)
    }

    @Test
    fun codigoMfaSoDigitosEMaximoSeis() = runTest {
        val vm = newVm()
        vm.onMfaCodeChange("12a 3-4")
        assertEquals("1234", vm.state.value.mfaCode)
        vm.onMfaCodeChange("123456789")
        assertEquals("123456", vm.state.value.mfaCode)
        vm.onMfaCodeChange("abc")
        assertEquals("", vm.state.value.mfaCode)
    }

    @Test
    fun confirmarMfaIncompletoNaoChamaGateway() = runTest {
        val vm = newVm()
        toMfa(vm)
        vm.onMfaCodeChange("12345")
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals(1, fake.loginCalls)
    }

    @Test
    fun mfaForaDaEtapaMfaNaoChamaGateway() = runTest {
        val vm = newVm()
        vm.onMfaCodeChange("123456")
        vm.onConfirmMfa()
        vm.onConfirmServer()
        vm.onRetry()
        advanceUntilIdle()
        assertEquals(0, fake.loginCalls)
        assertEquals(0, fake.prepareCalls)
    }

    // ------------------------------------------------------------ servidor inacessível

    @Test
    fun inacessivelNoPrepareRepetePrepare() = runTest {
        fake.prepareResults.addLast(Result.failure(raw("dial tcp: lookup passbolt.example.com: no such host")))
        val vm = newVm()
        vm.fillSetup()
        vm.onVerify()
        advanceUntilIdle()

        assertEquals(LoginStep.Unreachable(RetryAction.PREPARE, null), vm.state.value.step)
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertEquals("rede caída não descarta a chave", 0, fake.clearCalls)

        vm.onRetry()
        advanceUntilIdle()
        assertEquals(2, fake.prepareCalls)
        assertEquals(0, fake.loginCalls)
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
    }

    @Test
    fun inacessivelNoLoginRepeteLoginSemCodigo() = runTest {
        fake.loginResults.addAll(listOf(error(ErrorKind.UNREACHABLE), null))
        val vm = newVm()
        toConfirm(vm)
        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals(LoginStep.Unreachable(RetryAction.LOGIN, FINGERPRINT), vm.state.value.step)

        vm.onRetry()
        advanceUntilIdle()
        assertEquals(1, fake.prepareCalls)
        assertEquals(listOf("", ""), fake.totpsReceived)
        assertTrue(vm.state.value.step is LoginStep.LoggedIn)
    }

    @Test
    fun inacessivelNoMfaRepeteLoginComOCodigo() = runTest {
        fake.loginResults.addAll(listOf(error(ErrorKind.MFA_REQUIRED), raw("context deadline exceeded (Client.Timeout exceeded)"), null))
        val vm = newVm()
        toConfirm(vm)
        vm.onConfirmServer()
        advanceUntilIdle()
        vm.onMfaCodeChange("246810")
        vm.onConfirmMfa()
        advanceUntilIdle()
        assertEquals(LoginStep.Unreachable(RetryAction.LOGIN_MFA, FINGERPRINT), vm.state.value.step)

        vm.onRetry()
        advanceUntilIdle()
        assertEquals(listOf("", "246810", "246810"), fake.totpsReceived)
        assertTrue(vm.state.value.step is LoginStep.LoggedIn)
    }

    // ------------------------------------------------------------ carregando

    @Test
    fun loadingEnquantoGatewaySeguraEBloqueiaRepeticao() = runTest {
        val vm = newVm()
        vm.fillSetup()
        fake.gate = CompletableDeferred()

        vm.onVerify()
        runCurrent()
        assertTrue(vm.state.value.loading)
        assertFalse("botão desabilitado", vm.state.value.canVerify)
        vm.onVerify()
        runCurrent()
        assertEquals("toque duplo ignorado", 1, fake.prepareCalls)

        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.step is LoginStep.ConfirmServer)

        fake.gate = CompletableDeferred()
        vm.onConfirmServer()
        runCurrent()
        assertTrue(vm.state.value.loading)
        vm.onConfirmServer()
        runCurrent()
        assertEquals(1, fake.loginCalls)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun loadingNoMfaDesabilitaConfirmar() = runTest {
        val vm = newVm()
        toMfa(vm)
        vm.onMfaCodeChange("135790")
        fake.gate = CompletableDeferred()
        vm.onConfirmMfa()
        runCurrent()
        assertTrue(vm.state.value.loading)
        assertFalse(vm.state.value.canConfirmMfa)
        vm.onConfirmMfa()
        runCurrent()
        assertEquals(2, fake.loginCalls)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
    }

    // ------------------------------------------------------------ voltar

    @Test
    fun voltarDaConferenciaChamaClear() = runTest {
        val vm = newVm()
        toConfirm(vm)
        vm.onBackToSetup()
        assertEquals(LoginStep.Setup, vm.state.value.step)
        assertEquals(1, fake.clearCalls)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun voltarDoMfaChamaClearELimpaCodigo() = runTest {
        val vm = newVm()
        toMfa(vm)
        vm.onMfaCodeChange("123")
        vm.onBackToSetup()
        val s = vm.state.value
        assertEquals(LoginStep.Setup, s.step)
        assertEquals("", s.mfaCode)
        assertEquals(1, fake.clearCalls)
    }

    @Test
    fun voltarDuranteCarregamentoCancelaAcao() = runTest {
        val vm = newVm()
        vm.fillSetup()
        fake.gate = CompletableDeferred()
        vm.onVerify()
        runCurrent()
        assertTrue(vm.state.value.loading)

        vm.onBackToSetup()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("resposta tardia não muda de tela", LoginStep.Setup, vm.state.value.step)
        assertFalse(vm.state.value.loading)
        assertEquals(1, fake.clearCalls)
    }

    @Test
    fun voltarDoInacessivelChamaClear() = runTest {
        fake.prepareError = error(ErrorKind.UNREACHABLE)
        val vm = newVm()
        vm.fillSetup()
        vm.onVerify()
        advanceUntilIdle()
        vm.onBackToSetup()
        assertEquals(LoginStep.Setup, vm.state.value.step)
        assertEquals(1, fake.clearCalls)
    }

    // ------------------------------------------------------------ arquivo da chave

    @Test
    fun arquivoComExcecaoViraUnreadable() = runTest {
        val vm = newVm()
        vm.onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, "antiga.asc"))
        vm.onKeyFileChosen { throw IOException("falha de leitura fictícia") }
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(KeyFileError.UNREADABLE, s.keyFileError)
        assertFalse(s.hasKey)
        assertNull(s.keyFileName)
    }

    @Test
    fun arquivoLidoNoDispatcherDeIo() = runTest {
        val io = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val vm = newVm(io)
        vm.onKeyFileChosen { KeyFileResult.Ok(FAKE_KEY, "chave-ficticia.asc") }
        advanceUntilIdle()
        assertTrue("leitura passou pelo dispatcher de IO", io.dispatches > 0)
        assertTrue(vm.state.value.hasKey)
        assertEquals("chave-ficticia.asc", vm.state.value.keyFileName)
        assertNull(vm.state.value.keyFileError)
    }

    @Test
    fun resultadosDoArquivo() = runTest {
        val vm = newVm()
        vm.fillSetup()
        assertTrue(vm.state.value.canVerify)

        vm.onKeyFileResult(KeyFileResult.TooLarge)
        assertEquals(KeyFileError.TOO_LARGE, vm.state.value.keyFileError)
        assertFalse("chave anterior descartada", vm.state.value.canVerify)

        vm.onKeyFileResult(KeyFileResult.NotPrivateKey)
        assertEquals(KeyFileError.NOT_PRIVATE_KEY, vm.state.value.keyFileError)

        vm.onKeyFileResult(KeyFileResult.Unreadable)
        assertEquals(KeyFileError.UNREADABLE, vm.state.value.keyFileError)

        vm.onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, null))
        assertNull(vm.state.value.keyFileError)
        assertTrue(vm.state.value.hasKey)
        assertTrue(vm.state.value.canVerify)
    }

    // ------------------------------------------------------------ depois do login

    @Test
    fun estadoAposLoginNaoGuardaSegredos() = runTest {
        val vm = newVm()
        toConfirm(vm)
        vm.onConfirmServer()
        advanceUntilIdle()

        val s = vm.state.value
        assertEquals(LoginStep.LoggedIn("passbolt.example.com", 1), s.step)
        assertEquals("", s.passphrase)
        assertEquals("", s.mfaCode)
        assertFalse(s.hasKey)
        assertNull(s.keyFileName)
        assertNull(s.error)
        assertFalse(s.loading)
        assertEquals(SERVER, s.serverUrl)

        // A chave saiu da memória do ViewModel: mesmo repondo a passphrase, não há o que verificar.
        vm.onPassphraseChange(PASS)
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(1, fake.prepareCalls)
    }

    @Test
    fun fimDeSessaoVoltaAoSetupComAvisoENovoId() = runTest {
        val vm = newVm()
        toConfirm(vm)
        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals(1L, (vm.state.value.step as LoginStep.LoggedIn).sessionId)

        vm.onSessionEnded(expired = true)
        var s = vm.state.value
        assertEquals(LoginStep.Setup, s.step)
        assertEquals(LoginNotice.SESSION_EXPIRED, s.notice)
        assertEquals(SERVER, s.serverUrl)
        assertFalse(s.hasKey)
        assertEquals(1, fake.clearCalls)

        toConfirm(vm)
        assertNull("aviso some ao agir", vm.state.value.notice)
        vm.onConfirmServer()
        advanceUntilIdle()
        assertEquals(2L, (vm.state.value.step as LoginStep.LoggedIn).sessionId)

        vm.onSessionEnded(expired = false)
        s = vm.state.value
        assertEquals(LoginNotice.LOGGED_OUT, s.notice)
        assertEquals(2, fake.clearCalls)
    }

    @Test
    fun toStringNaoMostraPassphraseNemCodigo() = runTest {
        val vm = newVm()
        vm.fillSetup()
        vm.onMfaCodeChange("987654")
        val text = vm.state.value.toString()
        assertFalse(text, PASS in text)
        assertFalse(text, "987654" in text)
        assertFalse(text, "PGP" in text)
        assertTrue(text, "passphrase=***" in text)
        assertTrue(text, "mfaCode=***" in text)
    }

    /** Conta os despachos para provar que o trabalho passou pelo dispatcher injetado. */
    private class CountingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        var dispatches = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches++
            delegate.dispatch(context, block)
        }
    }

    private companion object {
        const val PASS = "frase-ficticia-de-teste"
        const val FAKE_KEY =
            "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\nconteudo-ficticio\n-----END PGP PRIVATE KEY BLOCK-----"
    }
}
