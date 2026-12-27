package app.passgestor.ui.passwords

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import app.passgestor.data.CustomField
import app.passgestor.data.ErrorKind
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.SecretData
import app.passgestor.data.TotpCode
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.fakes.FakePassboltGateway.Companion.raw
import app.passgestor.fakes.TestStrings
import app.passgestor.R
import kotlin.reflect.KClass
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** Detalhe da senha (F4-08 a F4-10, F4-13, C18 a C21). Segredos fictícios. */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordDetailViewModelTest {

    private val id = "res-1"
    private val secret = SecretData("s3nha-ficticia", "notas fictícias", listOf(CustomField("PIN", "0000")))
    private val fake = FakePassboltGateway().apply {
        strict = false
        secrets = mapOf(id to secret)
        permissions = mapOf(
            id to listOf(
                perm("Zélia", PermissionLevel.READ),
                perm("NOC", PermissionLevel.UPDATE, PermissionKind.GROUP),
                perm("Ana", PermissionLevel.OWNER),
            ),
        )
        totp = mapOf(id to TotpCode(id, "123456", 6, 30, 17, null))
    }
    private val clipboard = FakeClipboard()
    private val holder = FakeHolder()
    private var goneCalls = 0
    private var expiredCalls = 0

    private fun TestScope.newVm() = PasswordDetailViewModel(
        resourceId = id,
        gateway = fake,
        clipboard = clipboard,
        onResourceGone = { goneCalls++ },
        onSessionExpired = { expiredCalls++ },
        holder = holder,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    )

    private val secretReads get() = fake.secretReads.size

    // ------------------------------------------------------------ abrir

    @Test
    fun abrirCarregaAcessoECodigoSemDecifrarSegredo() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(listOf("Ana", "NOC", "Zélia"), s.permissions.data!!.map { it.name })
        assertEquals("123456", s.totp.data!!.code)
        assertEquals(0, secretReads)
        assertFalse("getSecret" in fake.calls)
        assertNull(vm.secret())
    }

    @Test
    fun itemSemTotpNaoCalculaCodigo() = runTest {
        val vm = newVm()
        vm.start(hasTotp = false)
        advanceUntilIdle()
        assertFalse("totpCode" in fake.calls)
    }

    // ------------------------------------------------------------ mostrar e copiar (F4-09)

    @Test
    fun mostrarECopiarFazemUmaChamadaSo() = runTest {
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        assertEquals(SecretBusy(SecretPart.PASSWORD, copy = false), vm.state.value.busy)
        advanceUntilIdle()
        assertTrue(SecretPart.PASSWORD in vm.state.value.revealed)
        assertEquals("s3nha-ficticia", vm.secret()!!.password)
        vm.copy(SecretPart.PASSWORD)
        vm.toggle(SecretPart.NOTES)
        vm.copy(SecretPart.FIELDS, 0)
        advanceUntilIdle()
        assertEquals(1, secretReads)
        assertEquals(listOf(true, true), clipboard.copies.map { it.sensitive })
        assertEquals(listOf("s3nha-ficticia", "0000"), clipboard.copies.map { it.text })
        assertEquals(PasswordDetailViewModel.CLIP_LABEL, clipboard.copies.first().label)
        vm.toggle(SecretPart.PASSWORD)
        assertFalse("Ocultar", SecretPart.PASSWORD in vm.state.value.revealed)
    }

    @Test
    fun copiarSemMostrarDecifraUmaVezENaoRevela() = runTest {
        val vm = newVm()
        vm.copy(SecretPart.PASSWORD)
        assertEquals(SecretBusy(SecretPart.PASSWORD, copy = true), vm.state.value.busy)
        advanceUntilIdle()
        assertTrue(vm.state.value.revealed.isEmpty())
        assertEquals(CopyKind.PASSWORD, vm.state.value.message)
        assertEquals(
            "Senha copiada. A área de transferência será limpa em 30 s.",
            TestStrings.get(copyMessageRes(CopyKind.PASSWORD)),
        )
        vm.consumeMessage()
        vm.copy(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(1, secretReads)
        assertEquals(2, clipboard.copies.size)
    }

    @Test
    fun androidNovoNaoRepeteAConfirmacao() = runTest {
        clipboard.systemShowsCopyConfirmation = true
        val vm = newVm()
        vm.copy(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(1, clipboard.copies.size)
        assertNull(vm.state.value.message)
    }

    @Test
    fun toqueDuranteADecifragemEIgnorado() = runTest {
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        runCurrent()
        vm.copy(SecretPart.PASSWORD)
        vm.toggle(SecretPart.NOTES)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, secretReads)
        assertTrue(clipboard.copies.isEmpty())
        assertEquals(setOf(SecretPart.PASSWORD), vm.state.value.revealed)
    }

    @Test
    fun usuarioEUrlSaoCopiaNormal() = runTest {
        val vm = newVm()
        vm.copyPlain("ana", CopyKind.USERNAME)
        assertEquals(CopyKind.USERNAME, vm.state.value.message)
        vm.copyPlain("https://x.example.test", CopyKind.URL)
        assertEquals(listOf(false, false), clipboard.copies.map { it.sensitive })
        assertEquals(0, secretReads)
        assertEquals("Usuário copiado.", TestStrings.get(copyMessageRes(CopyKind.USERNAME)))
        assertEquals("URL copiada.", TestStrings.get(copyMessageRes(CopyKind.URL)))
    }

    @Test
    fun copiarCodigoESensivel() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true)
        advanceUntilIdle()
        vm.copyCode()
        assertEquals(FakeClipboard.Copy(true, PasswordDetailViewModel.CLIP_LABEL, "123456"), clipboard.copies.single())
        assertEquals(CopyKind.CODE, vm.state.value.message)
        assertEquals(0, secretReads)
    }

    @Test
    fun trocaDoCodigoBuscaDeNovo() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true)
        advanceUntilIdle()
        fake.totp = mapOf(id to TotpCode(id, "654321", 6, 30, 30, null))
        vm.loadTotp()
        advanceUntilIdle()
        assertEquals("654321", vm.state.value.totp.data!!.code)
        assertEquals(2, fake.calls.count { it == "totpCode" })
    }

    // ------------------------------------------------------------ descarte (F4-04 item 6)

    @Test
    fun sairDescartaEVoltarDecifraDeNovo() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true)
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertFalse(holder.isEmpty)
        vm.leave()
        assertTrue(holder.isEmpty)
        assertNull(vm.secret())
        assertTrue(vm.state.value.revealed.isEmpty())
        assertNull("código descartado", vm.state.value.totp.data)
        assertNotNull("quem tem acesso fica", vm.state.value.permissions.data)
        vm.start(hasTotp = true)
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(2, secretReads)
        assertTrue(SecretPart.PASSWORD in vm.state.value.revealed)
    }

    @Test
    fun sairDuranteADecifragemNaoGuardaOSegredo() = runTest {
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        runCurrent()
        vm.leave()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(holder.isEmpty)
        assertTrue(vm.state.value.revealed.isEmpty())
        assertNull(vm.state.value.busy)
    }

    @Test
    fun onClearedEsvaziaOGuardador() = runTest {
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = ViewModelProvider.create(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T =
                    PasswordDetailViewModel(id, fake, clipboard, {}, {}, holder, scope) as T
            },
        )[PasswordDetailViewModel::class]
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertFalse(holder.isEmpty)
        store.clear()
        assertTrue(holder.isEmpty)
        assertTrue(vm.state.value.revealed.isEmpty())
    }

    // ------------------------------------------------------------ erros (F4-13)

    @Test
    fun itemIndisponivelRecarregaAListaUmaVez() = runTest {
        fake.secrets = emptyMap()
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.gone)
        assertEquals(ErrorKind.RESOURCE_GONE, s.secretError!!.kind)
        assertEquals(SecretPart.PASSWORD, s.secretErrorPart)
        assertTrue(s.revealed.isEmpty())
        assertEquals(1, goneCalls)
        assertEquals(0, expiredCalls)
        vm.copy(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(1, goneCalls)
        assertTrue(clipboard.copies.isEmpty())
        assertEquals("Este item não está mais disponível para você.", TestStrings.get(passwordErrorRes(ErrorKind.RESOURCE_GONE)!!))
    }

    @Test
    fun itemIndisponivelEmQuemTemAcessoENoCodigo() = runTest {
        fake.readErrors["resourcePermissions"] = error(ErrorKind.RESOURCE_GONE)
        val vm = newVm()
        vm.start(hasTotp = false)
        advanceUntilIdle()
        assertEquals(ErrorKind.RESOURCE_GONE, vm.state.value.permissions.error!!.kind)
        assertTrue(vm.state.value.gone)
        assertEquals(1, goneCalls)

        fake.readErrors.clear()
        fake.readErrors["totpCode"] = error(ErrorKind.RESOURCE_GONE)
        val vm2 = newVm()
        vm2.start(hasTotp = true)
        advanceUntilIdle()
        assertEquals(ErrorKind.RESOURCE_GONE, vm2.state.value.totp.error!!.kind)
        assertEquals(2, goneCalls)
    }

    @Test
    fun sessaoExpiradaDescartaEAvisa() = runTest {
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertFalse(holder.isEmpty)
        fake.readErrors["totpCode"] = error(ErrorKind.SESSION_EXPIRED)
        vm.start(hasTotp = true)
        advanceUntilIdle()
        assertEquals(1, expiredCalls)
        assertTrue(holder.isEmpty)
        assertEquals(PasswordDetailState(), vm.state.value)
        // Depois disso nada mais chama o núcleo.
        val before = fake.calls.size
        vm.toggle(SecretPart.PASSWORD)
        vm.loadTotp()
        vm.retryPermissions()
        advanceUntilIdle()
        assertEquals(before, fake.calls.size)
    }

    @Test
    fun sessaoExpiradaAoMostrar() = runTest {
        fake.readErrors["getSecret"] = error(ErrorKind.SESSION_EXPIRED)
        val vm = newVm()
        vm.copy(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(1, expiredCalls)
        assertEquals(0, goneCalls)
        assertNull(vm.state.value.secretError)
        assertTrue(clipboard.copies.isEmpty())
    }

    @Test
    fun servidorInacessivelNaoMostraSenhaETentarDeNovoFunciona() = runTest {
        fake.readErrors["getSecret"] = raw("dial tcp: i/o timeout")
        val vm = newVm()
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.secretError!!.kind)
        assertTrue(vm.state.value.revealed.isEmpty())
        assertNull(vm.secret())
        fake.readErrors.clear()
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertNull(vm.state.value.secretError)
        assertTrue(SecretPart.PASSWORD in vm.state.value.revealed)
    }

    @Test
    fun falhaAoDecifrarETotpInvalido() = runTest {
        fake.readErrors["getSecret"] = error(ErrorKind.DECRYPT_FAILED, "texto fixo")
        val vm = newVm()
        vm.start(hasTotp = true)
        fake.totp = emptyMap() // o falso responde TOTP_INVALID
        vm.toggle(SecretPart.NOTES)
        advanceUntilIdle()
        assertEquals(ErrorKind.DECRYPT_FAILED, vm.state.value.secretError!!.kind)
        assertEquals(SecretPart.NOTES, vm.state.value.secretErrorPart)
        assertEquals(ErrorKind.TOTP_INVALID, vm.state.value.totp.error!!.kind)
        assertFalse(vm.state.value.gone)
        assertEquals(
            "Não foi possível decifrar este item com a sua chave.",
            TestStrings.get(passwordErrorRes(ErrorKind.DECRYPT_FAILED)!!),
        )
        assertEquals(
            "Os dados do TOTP deste item são inválidos. Corrija no Passbolt pelo computador.",
            TestStrings.get(passwordErrorRes(ErrorKind.TOTP_INVALID)!!),
        )
        assertEquals(0, goneCalls + expiredCalls)
    }

    @Test
    fun erroEmQuemTemAcessoFicaSoNaSecao() = runTest {
        fake.readErrors["resourcePermissions"] = raw("dial tcp: connection refused")
        val vm = newVm()
        vm.start(hasTotp = true)
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.permissions.error!!.kind)
        assertEquals("123456", vm.state.value.totp.data!!.code)
        assertNull(vm.state.value.secretError)
        fake.readErrors.clear()
        vm.retryPermissions()
        advanceUntilIdle()
        assertEquals(3, vm.state.value.permissions.data!!.size)
    }

    @Test
    fun estadoESegredoSemTextoNoToString() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true)
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        val text = vm.state.value.toString() + vm.secret().toString()
        assertFalse(text.contains("s3nha"))
        assertFalse(text.contains("123456"))
        assertEquals(R.string.passwords_copied_code, copyMessageRes(CopyKind.CODE))
    }
}
