package app.passgestor.ui.login

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.FINGERPRINT
import app.passgestor.fakes.FakePassboltGateway.Companion.SERVER
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.KeyFileResult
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
 * Revisão de segurança da Fase 1, achado M2 (seção 8.4, só HTTPS): o app recusa
 * `http://` antes de chamar o núcleo; loopback só com `allowLoopbackHttp`.
 * Dados fictícios (`example.com`), nenhuma chave ou passphrase real.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerUrlPolicyTest {

    private val fake = FakePassboltGateway()

    /** Não usar `backgroundScope`: `advanceUntilIdle` não roda tarefas de fundo. */
    private fun TestScope.newVm(allowLoopbackHttp: Boolean) = LoginViewModel(
        fake,
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        StandardTestDispatcher(testScheduler),
        allowLoopbackHttp = allowLoopbackHttp,
    )

    private fun LoginViewModel.fillSetup(url: String) {
        onServerUrlChange(url)
        onKeyFileResult(KeyFileResult.Ok(FAKE_KEY, "chave-ficticia.asc"))
        onPassphraseChange(PASS)
    }

    private fun LoginViewModel.assertInsecureRejected(msg: String) {
        val s = state.value
        assertEquals("$msg: step", LoginStep.Setup, s.step)
        assertFalse("$msg: loading", s.loading)
        assertEquals("$msg: erro", ErrorKind.INSECURE_URL, s.error?.kind)
        assertEquals("$msg: detalhe", LoginViewModel.INSECURE_URL_DETAIL, s.error?.detail)
    }

    // ------------------------------------------------------------ função pura

    @Test
    fun httpsSempreAceito() {
        val urls = listOf(
            "https://pass.example.com",
            "HTTPS://PASS.EXAMPLE.COM",
            "HtTpS://pass.example.com:8443/caminho",
            "  https://pass.example.com  ",
            "\thttps://pass.example.com\n",
        )
        for (url in urls) for (allow in listOf(false, true)) {
            assertTrue("'$url' allow=$allow", LoginViewModel.isAllowedServerUrl(url, allow))
        }
    }

    @Test
    fun httpLoopbackSoComPermissao() {
        val urls = listOf(
            "http://localhost",
            "http://localhost:8080/",
            "http://127.0.0.1:8080",
            "http://[::1]:8080",
            "HTTP://LOCALHOST",
            "  http://127.0.0.1  ",
        )
        for (url in urls) {
            assertTrue("'$url' com permissão", LoginViewModel.isAllowedServerUrl(url, allowLoopbackHttp = true))
            assertFalse("'$url' sem permissão", LoginViewModel.isAllowedServerUrl(url, allowLoopbackHttp = false))
        }
    }

    @Test
    fun enderecosSempreRecusados() {
        val urls = listOf(
            "http://pass.example.com",
            "HTTP://PASS.EXAMPLE.COM",
            "http://127.0.0.2",
            "http://127.0.0.1.example.com",
            "http://localhost.example.com",
            "http://localhost@evil.example.com",
            "http://127.0.0.1@evil.example.com",
            "http://localhost\\@evil.example.com",
            "http://localhost\\",
            "http://loc\\alhost",
            "http://",
            "http:/localhost",
            "http:localhost",
            "ftp://x",
            "ftp://localhost",
            "file:///etc/hosts",
            "ws://localhost",
            "pass.example.com",
            "localhost",
            "//localhost",
            "",
            "   ",
        )
        for (url in urls) for (allow in listOf(false, true)) {
            assertFalse("'$url' allow=$allow", LoginViewModel.isAllowedServerUrl(url, allow))
        }
    }

    // ------------------------------------------------------------ onVerify

    @Test
    fun onVerifyComHttpNaoChamaGateway() = runTest {
        for (allow in listOf(false, true)) {
            fake.resetCounters()
            fake.prepareArgs.clear()
            val vm = newVm(allowLoopbackHttp = allow)
            vm.fillSetup("http://pass.example.com")
            vm.onVerify()
            advanceUntilIdle()

            assertEquals("allow=$allow: prepare", 0, fake.prepareCalls)
            assertEquals("allow=$allow: clear", 0, fake.clearCalls)
            assertEquals("allow=$allow: login", 0, fake.loginCalls)
            vm.assertInsecureRejected("allow=$allow")
            assertTrue("allow=$allow: chave mantida para corrigir a URL", vm.state.value.hasKey)
        }
    }

    @Test
    fun onVerifyComLoopbackSemPermissaoRecusa() = runTest {
        val vm = newVm(allowLoopbackHttp = false)
        vm.fillSetup("http://localhost:8080")
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(0, fake.prepareCalls)
        vm.assertInsecureRejected("loopback sem permissão")
    }

    @Test
    fun onVerifyComLoopbackPermitidoChamaPrepare() = runTest {
        val vm = newVm(allowLoopbackHttp = true)
        vm.fillSetup("  http://127.0.0.1:8080  ")
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(1, fake.prepareCalls)
        assertEquals("URL sem espaços", "http://127.0.0.1:8080", fake.prepareArgs.single().serverUrl)
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
        assertNull(vm.state.value.error)
    }

    @Test
    fun corrigirUrlLimpaErroEPermiteVerificar() = runTest {
        val vm = newVm(allowLoopbackHttp = false)
        vm.fillSetup("http://pass.example.com")
        vm.onVerify()
        advanceUntilIdle()
        vm.assertInsecureRejected("http")

        vm.onServerUrlChange(SERVER)
        assertNull("editar a URL limpa o erro", vm.state.value.error)
        assertTrue(vm.state.value.canVerify)
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(1, fake.prepareCalls)
        assertEquals(SERVER, fake.prepareArgs.single().serverUrl)
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
    }

    // ------------------------------------------------------------ onRetry

    /**
     * Pela UI não se chega aqui com `http` (a tela "inacessível" não mostra o campo de URL
     * e `onVerify` já recusa antes). Pela API do ViewModel dá: Unreachable(PREPARE) →
     * trocar a URL → "Tentar novamente". O `doPrepare` confere de novo.
     */
    @Test
    fun retryDoPrepareTambemRecusaHttp() = runTest {
        fake.prepareResults.addLast(Result.failure(error(ErrorKind.UNREACHABLE)))
        val vm = newVm(allowLoopbackHttp = false)
        vm.fillSetup(SERVER)
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(LoginStep.Unreachable(RetryAction.PREPARE, null), vm.state.value.step)
        assertEquals(1, fake.prepareCalls)

        vm.onServerUrlChange("http://pass.example.com")
        vm.onRetry()
        advanceUntilIdle()

        assertEquals("retry não chama prepare", 1, fake.prepareCalls)
        assertEquals(0, fake.loginCalls)
        vm.assertInsecureRejected("retry")

        // Corrigida a URL, segue normalmente.
        vm.onServerUrlChange(SERVER)
        vm.onVerify()
        advanceUntilIdle()
        assertEquals(2, fake.prepareCalls)
        assertEquals(LoginStep.ConfirmServer(FINGERPRINT), vm.state.value.step)
    }

    @Test
    fun retryDoPrepareComLoopbackSemPermissaoRecusa() = runTest {
        fake.prepareResults.addLast(Result.failure(error(ErrorKind.UNREACHABLE)))
        val vm = newVm(allowLoopbackHttp = false)
        vm.fillSetup(SERVER)
        vm.onVerify()
        advanceUntilIdle()
        vm.onServerUrlChange("http://localhost")
        vm.onRetry()
        advanceUntilIdle()
        assertEquals(1, fake.prepareCalls)
        vm.assertInsecureRejected("retry loopback")
    }

    private companion object {
        const val PASS = "frase-ficticia-de-teste"
        const val FAKE_KEY =
            "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\nconteudo-ficticio\n-----END PGP PRIVATE KEY BLOCK-----"
    }
}
