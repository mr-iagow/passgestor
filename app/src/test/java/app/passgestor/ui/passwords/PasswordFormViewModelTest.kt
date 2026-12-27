package app.passgestor.ui.passwords

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import app.passgestor.data.ErrorKind
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import app.passgestor.data.SecretData
import app.passgestor.data.TotpChange
import app.passgestor.data.TotpInfo
import app.passgestor.data.TotpInput
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.CharClass
import app.passgestor.security.GeneratorOptions
import app.passgestor.security.PasswordGenerator
import app.passgestor.ui.UiError
import app.passgestor.ui.main.MetadataKeyCheck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.passgestor.data.ResourceKind as FormKind

/**
 * Formulário Nova senha / Editar (F5-01, F5-02, F5-04, F5-13, F5-14, F5-17, C24, C26 a C28) com
 * gateway falso, `ActivityLog` real em pasta temporária e seção TOTP falsa. Segredos fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordFormViewModelTest {

    private val h = WriteHarness()
    private val fake = h.fake
    private val secretPassword = "S3nha-Ficticia!"
    private val secretNotes = "notas ficticias protegidas"
    private val secretTotp = "JBSWY3DPEHPK3PXP"
    private val secrets get() = listOf(secretPassword, secretNotes, secretTotp)

    private val created = res("new-1", "PG teste 1", folder = "f1").copy(permission = PermissionLevel.OWNER)
    private val existing = res(
        "r1", "PG teste 1", username = "noc", uris = listOf("https://a.example.test"),
        modified = "2026-12-20T10:00:00+00:00",
    ).copy(permission = PermissionLevel.OWNER)

    @After
    fun cleanup() = h.activity.delete()

    private fun TestScope.newVm() = PasswordFormViewModel(
        clock = { h.now },
        totpFactory = h.totpFactory,
        generator = PasswordGenerator(),
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    )

    private val newMode = PasswordFormMode.New("f1")
    private val editMode = PasswordFormMode.Edit("r1")

    private fun PasswordFormViewModel.fillNew(name: String = "PG teste 1") {
        startNew(newMode, "f1")
        onNameChange(name)
        onUsernameChange(" noc ")
        onUriChange(0, " https://a.example.test ")
        addUri()
        onUriChange(1, "  ")
        password.setTextAndPlaceCursorAtEnd(secretPassword)
        notes.setTextAndPlaceCursorAtEnd(secretNotes)
    }

    private suspend fun TestScope.openEdit(vm: PasswordFormViewModel, r: Resource = existing) {
        fake.secrets = mapOf(r.id to SecretData(secretPassword, secretNotes, emptyList()))
        vm.bindEdit(fake, PasswordFormMode.Edit(r.id), r, listLoading = false) { h.expired++ }
        advanceUntilIdle()
    }

    // ================================================================ Nova senha (F5-01)

    @Test
    fun criarEnviaCamposAparadosEGravaAtividade() = runTest {
        fake.writtenResource = created
        val vm = newVm()
        vm.fillNew()
        assertTrue(vm.canSave())
        vm.save(h.env()) { if (it == "f1") "Infra" else null }
        advanceUntilIdle()

        assertEquals(1, h.keyCalls)
        assertEquals(listOf("createResource"), h.resourceCalls)
        val input = fake.resourceInputs.single()
        assertEquals(FormKind.PASSWORD, input.kind)
        assertEquals("PG teste 1", input.name)
        assertEquals("noc", input.username)
        assertEquals(listOf("https://a.example.test"), input.uris)
        assertEquals("f1", input.folderParentId)
        assertEquals(secretPassword, input.password)
        assertEquals(secretNotes, input.note)
        assertEquals(TotpChange.Keep, input.totp)
        assertFalse("toString mascarado", input.toString().contains(secretPassword))

        val s = vm.state.value
        assertEquals("new-1", s.doneId)
        assertEquals(FormDone.CREATED, s.doneKind)
        assertEquals("C26", 1, h.refreshes)
        assertEquals("", vm.password.text.toString())
        assertEquals("", vm.notes.text.toString())

        val e = h.entries().single()
        assertEquals(ActivityAction.RESOURCE_CREATE, e.action)
        assertEquals(ActivityOutcome.SUCCESS, e.outcome)
        assertEquals("new-1", e.targetId)
        assertEquals("PG teste 1", e.targetName)
        assertEquals("tipo Senha; pasta Infra", e.detail)
        assertEquals("", e.targetEmail)
        assertFalse(e.containsAny(secrets))
        assertFalse(vm.state.value.toString().contains("PG teste"))
    }

    @Test
    fun soTotpNaoMandaSenhaNemUsuarioNemNotas() = runTest {
        fake.writtenResource = created
        val vm = newVm()
        vm.fillNew()
        vm.onKindChange(FormKind.TOTP)
        val port = h.totpPorts.last()
        assertTrue(port.required)
        assertEquals("", port.itemName)
        assertFalse("segredo TOTP exigido", vm.canSave())
        port.change = TotpChange.Replace(TotpInput(secretTotp))
        port.valid = true
        assertTrue(vm.canSave())
        vm.save(h.env()) { null }
        advanceUntilIdle()
        val input = fake.resourceInputs.single()
        assertEquals(FormKind.TOTP, input.kind)
        assertNull(input.password)
        assertNull(input.username)
        assertNull(input.note)
        assertTrue(input.totp is TotpChange.Replace)
        assertEquals("tipo Só TOTP; pasta Raiz", h.entries().single().detail)
        assertFalse(h.entries().single().containsAny(secrets))
    }

    @Test
    fun validacaoDesabilitaSalvar() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "")
        assertFalse("vazio", vm.canSave())
        vm.onNameChange("   ")
        vm.password.setTextAndPlaceCursorAtEnd("x")
        assertFalse("nome só com espaços", vm.canSave())
        vm.onNameChange("PG")
        assertTrue(vm.canSave())
        vm.password.setTextAndPlaceCursorAtEnd("")
        assertFalse("senha vazia", vm.canSave())
        assertEquals(FieldIssue.Required, vm.validation.password)
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue(h.resourceCalls.isEmpty())
        assertEquals(0, h.keyCalls)
    }

    @Test
    fun sugestaoDoLinkSoComCampoVazio() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "")
        vm.suggestName("Exemplo")
        vm.suggestUsername("conta@example.com")
        assertEquals("Exemplo", vm.state.value.name)
        assertEquals("conta@example.com", vm.state.value.username)
        vm.suggestName("Outro")
        vm.suggestUsername("outra@example.com")
        assertEquals("Exemplo", vm.state.value.name)
        assertEquals("conta@example.com", vm.state.value.username)
    }

    // ================================================================ chave de metadados (F5-17)

    @Test
    fun chaveCanceladaNaoGravaNemRegistra() = runTest {
        h.keyResult = MetadataKeyCheck.Cancelled
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue(h.resourceCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertFalse(vm.state.value.submitting)
        assertNull(vm.state.value.error)
        assertEquals("formulário continua", secretPassword, vm.password.text.toString())
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun chaveMudadaUnavailableEFalhaNaoGravam() = runTest {
        val vm = newVm()
        vm.fillNew()
        h.keyResult = MetadataKeyCheck.Changed(current = "B".repeat(40), trusted = "A".repeat(40))
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertNotNull(vm.state.value.metadataChanged)

        h.keyResult = MetadataKeyCheck.Unavailable
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.METADATA_KEY_UNAVAILABLE, vm.state.value.error?.kind)

        h.keyResult = MetadataKeyCheck.Failed(UiError(ErrorKind.UNREACHABLE))
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.error?.kind)

        assertTrue(h.resourceCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(secretPassword, vm.password.text.toString())
    }

    @Test
    fun chaveRecusadaPeloNucleoEhFalhaComCodigo() = runTest {
        for (kind in listOf(ErrorKind.METADATA_KEY_UNTRUSTED, ErrorKind.METADATA_KEY_UNAVAILABLE)) {
            fake.writeResults.add(error(kind))
        }
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.METADATA_KEY_UNTRUSTED, vm.state.value.error?.kind)
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.METADATA_KEY_UNAVAILABLE, vm.state.value.error?.kind)
        assertEquals(listOf("METADATA_KEY_UNAVAILABLE", "METADATA_KEY_UNTRUSTED"), h.entries().map { it.errorCode })
        assertTrue(h.entries().all { it.outcome == ActivityOutcome.FAILED })
        assertEquals("o que foi digitado fica", secretPassword, vm.password.text.toString())
    }

    // ================================================================ C28

    @Test
    fun modoDesligadoAntesDoGatewayNaoChamaNemRegistra() = runTest {
        val vm = newVm()
        vm.fillNew()
        h.enabled = false
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue("conferido depois da chave e antes do gateway", h.enabledChecks >= 1)
        assertEquals(1, h.keyCalls)
        assertTrue(h.resourceCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
    }

    @Test
    fun readOnlyDoNucleoGravaFalha() = runTest {
        fake.readOnly = true
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.READ_ONLY, vm.state.value.error?.kind)
        val e = h.entries().single()
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("READ_ONLY", e.errorCode)
    }

    @Test
    fun umaEscritaPorVez() = runTest {
        fake.writtenResource = created
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        runCurrent()
        assertTrue(vm.state.value.submitting)
        assertTrue(h.lock.busy.value)
        assertFalse("botão desabilitado", vm.canSave())
        // Outra tela tenta escrever: a trava está ocupada.
        val other = newVm()
        other.fillNew("PG teste 2")
        assertFalse(other.canSave(lockBusy = h.lock.busy.value))
        other.save(h.env()) { null }
        runCurrent()
        assertEquals(1, h.resourceCalls.size)
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(h.lock.busy.value)
        assertEquals(1, h.entries().size)
    }

    @Test
    fun semRespostaGravaSemRespostaERecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.UNREACHABLE, vm.state.value.error?.kind)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertEquals(1, h.refreshes)
        assertEquals(secretPassword, vm.password.text.toString())
    }

    @Test
    fun canceladoNoMeioGravaSemResposta() = runTest {
        fake.gate = CompletableDeferred()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = PasswordFormViewModel(clock = { h.now }, totpFactory = h.totpFactory, scope = scope)
        vm.fillNew()
        vm.save(h.env()) { null }
        runCurrent()
        assertEquals(1, h.resourceCalls.size)
        vm.viewModelScopeCancel(scope)
        advanceUntilIdle()
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun canceladoNoDialogoDaChaveNaoGrava() = runTest {
        val wait = CompletableDeferred<MetadataKeyCheck>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val vm = PasswordFormViewModel(clock = { h.now }, totpFactory = h.totpFactory, scope = scope)
        vm.fillNew()
        val env = PasswordWriteEnv(fake, { true }, h.activity.log, h.actor, { wait.await() }, {}, {}, h.lock)
        vm.save(env) { null }
        runCurrent()
        vm.viewModelScopeCancel(scope)
        advanceUntilIdle()
        assertTrue(h.resourceCalls.isEmpty())
        assertTrue(h.entries().isEmpty())
        assertFalse(h.lock.busy.value)
    }

    @Test
    fun erroDePermissaoNaPastaRecarrega() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertEquals(PasswordWriteContext.CREATE_IN_FOLDER, vm.state.value.errorContext)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun sessaoExpiradaDescartaOFormulario() = runTest {
        fake.writeResults.add(error(ErrorKind.SESSION_EXPIRED))
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(1, h.expired)
        assertEquals("", vm.password.text.toString())
        assertFalse(vm.state.value.ready)
    }

    // ================================================================ B6 (REVISAO-FASE5)

    @Test
    fun sairDuranteOEnvioComFalhaApagaOSegredo() = runTest {
        fake.gate = CompletableDeferred()
        fake.writeResults.add(error(ErrorKind.UNREACHABLE))
        val vm = newVm()
        vm.fillNew()
        h.totpPorts.last().dirty = true
        vm.save(h.env()) { null }
        runCurrent()
        assertTrue(vm.state.value.submitting)
        vm.discard() // tela saiu (troca de aba, modo desligado)
        assertEquals("nada apagado no meio do envio", secretPassword, vm.password.text.toString())
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.password.text.toString())
        assertEquals("", vm.notes.text.toString())
        assertTrue("seção TOTP limpa", h.totpPorts.any { it.clears > 0 })
        assertFalse(vm.state.value.ready)
        assertNull(vm.state.value.error)
        // Reabrir o mesmo formulário começa vazio.
        vm.startNew(newMode, "f1")
        assertEquals("", vm.password.text.toString())
        assertEquals("", vm.state.value.name)
        assertEquals(ActivityOutcome.NO_RESPONSE, h.entries().single().outcome)
    }

    @Test
    fun sairDuranteOEnvioComSucessoTambemApaga() = runTest {
        fake.writtenResource = created
        fake.gate = CompletableDeferred()
        val vm = newVm()
        vm.fillNew()
        vm.save(h.env()) { null }
        runCurrent()
        vm.discard()
        fake.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.password.text.toString())
        assertNull("sem tela para mostrar o sucesso", vm.state.value.doneId)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun sairDuranteOEnvioComChaveCanceladaApaga() = runTest {
        h.keyResult = MetadataKeyCheck.Cancelled
        val wait = CompletableDeferred<Unit>()
        val vm = newVm()
        vm.fillNew()
        val env = PasswordWriteEnv(fake, { true }, h.activity.log, h.actor, { wait.await(); MetadataKeyCheck.Cancelled }, {}, {}, h.lock)
        vm.save(env) { null }
        runCurrent()
        vm.discard()
        wait.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.password.text.toString())
        assertTrue(h.entries().isEmpty())
    }

    // ================================================================ C27

    @Test
    fun voltarSemMudancaSaiDireto() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "f1")
        assertFalse(vm.dirty)
        assertTrue(vm.requestBack())
        assertFalse(vm.state.value.confirmDiscard)
    }

    @Test
    fun voltarComMudancaPergunta() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "f1")
        vm.notes.setTextAndPlaceCursorAtEnd(secretNotes)
        assertTrue(vm.dirty)
        assertFalse(vm.requestBack())
        assertTrue(vm.state.value.confirmDiscard)
        vm.dismissDiscard()
        assertEquals("Continuar editando mantém", secretNotes, vm.notes.text.toString())
        assertFalse(vm.requestBack())
        vm.discard()
        assertEquals("", vm.notes.text.toString())
        assertFalse(vm.state.value.ready)
        assertTrue(h.resourceCalls.isEmpty())
    }

    @Test
    fun trocarSoOTipoNaoContaComoMudanca() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "f1")
        vm.onKindChange(FormKind.PASSWORD_TOTP)
        assertFalse(vm.dirty)
        h.totpPorts.last().dirty = true
        assertTrue(vm.dirty)
    }

    // ================================================================ Gerador (F5-04)

    @Test
    fun gerarEUsarPreencheOCampoMascarado() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "")
        vm.setPasswordRevealed(true)
        vm.openGenerator(GeneratorOptions())
        val g = vm.state.value.generator!!
        assertEquals(20, g.options.length)
        val text = vm.generatedText()!!
        assertEquals(20, text.length)
        vm.setGeneratorOptions(g.options.withLength(12).withClass(CharClass.SYMBOLS, false))
        val twelve = vm.generatedText()!!
        assertEquals(12, twelve.length)
        assertTrue(twelve.none { it in PasswordGenerator.SYMBOLS })
        assertTrue(vm.state.value.generator!!.strength.bits < g.strength.bits)
        vm.useGenerated()
        assertEquals(twelve, vm.password.text.toString())
        assertNull(vm.state.value.generator)
        assertNull("senha da folha zerada", vm.generatedText())
        assertFalse("volta mascarado", vm.state.value.passwordRevealed)
        assertFalse(vm.state.value.toString().contains(twelve))
    }

    @Test
    fun fecharOGeradorDescarta() = runTest {
        val vm = newVm()
        vm.startNew(newMode, "")
        vm.openGenerator(GeneratorOptions())
        vm.regenerate()
        vm.closeGenerator()
        assertNull(vm.generatedText())
        assertEquals("", vm.password.text.toString())
    }

    // ================================================================ Editar (F5-02)

    @Test
    fun abrirEditarBuscaOSegredoUmaVez() = runTest {
        fake.permissions = mapOf("r1" to listOf(perm("Ana", PermissionLevel.OWNER)))
        val vm = newVm()
        openEdit(vm)
        assertEquals(listOf("r1"), fake.secretReads)
        val s = vm.state.value
        assertTrue(s.ready)
        assertEquals("PG teste 1", s.name)
        assertEquals(secretPassword, vm.password.text.toString())
        assertEquals(secretNotes, vm.notes.text.toString())
        assertFalse(vm.dirty)
        assertFalse("Salvar só com mudança", vm.canSave())
        // Recarga da lista não reabre nem apaga o que foi digitado.
        vm.onUsernameChange("outro")
        vm.bindEdit(fake, editMode, existing, listLoading = false) {}
        advanceUntilIdle()
        assertEquals(1, fake.secretReads.size)
        assertEquals("outro", vm.state.value.username)
    }

    @Test
    fun soMetadadosNaoMandaSegredo() = runTest {
        fake.writtenResource = existing
        val vm = newVm()
        openEdit(vm)
        vm.onUsernameChange("noc2")
        assertTrue(vm.canSave())
        vm.save(h.env()) { null }
        advanceUntilIdle()
        val input = fake.resourceInputs.single()
        assertEquals("noc2", input.username)
        assertNull(input.name)
        assertNull(input.uris)
        assertNull("segredo não enviado", input.password)
        assertNull(input.note)
        assertEquals(TotpChange.Keep, input.totp)
        assertEquals(listOf("r1", existing.modified), fake.writes.single().args)
        val e = h.entries().single()
        assertEquals(ActivityAction.RESOURCE_UPDATE, e.action)
        assertEquals("usuário", e.detail)
        assertEquals(FormDone.SAVED, vm.state.value.doneKind)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun trocarSenhaENotasMandaSegredoEDetalheSoComNomes() = runTest {
        fake.writtenResource = existing
        val vm = newVm()
        openEdit(vm)
        vm.password.setTextAndPlaceCursorAtEnd("Outra-S3nha")
        vm.notes.setTextAndPlaceCursorAtEnd("outras notas ficticias")
        vm.save(h.env()) { null }
        advanceUntilIdle()
        val input = fake.resourceInputs.single()
        assertEquals("Outra-S3nha", input.password)
        assertEquals("outras notas ficticias", input.note)
        val e = h.entries().single()
        assertEquals("senha, notas", e.detail)
        assertFalse(e.containsAny(secrets + listOf("Outra-S3nha", "outras notas ficticias")))
    }

    @Test
    fun senhaApagadaNaEdicaoEhObrigatoria() = runTest {
        val vm = newVm()
        openEdit(vm)
        vm.password.setTextAndPlaceCursorAtEnd("")
        assertEquals(FieldIssue.Required, vm.validation.password)
        assertFalse(vm.canSave())
    }

    @Test
    fun adicionarTotpViraSenhaMaisTotp() = runTest {
        fake.writtenResource = existing
        val vm = newVm()
        openEdit(vm)
        val port = h.totpPorts.last()
        assertNull(port.current)
        assertFalse(port.canRemove)
        assertFalse(port.required)
        port.change = TotpChange.Replace(TotpInput(secretTotp))
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(FormKind.PASSWORD_TOTP, fake.resourceInputs.single().kind)
        assertEquals("TOTP", h.entries().single().detail)
        assertFalse(h.entries().single().containsAny(secrets))
    }

    @Test
    fun removerTotpViraSenha() = runTest {
        val withTotp = existing.copy(type = "v5-default-with-totp", hasTotp = true)
        fake.writtenResource = withTotp
        fake.totpInfos = mapOf("r1" to TotpInfo("SHA1", 6, 30))
        val vm = newVm()
        openEdit(vm, withTotp)
        val port = h.totpPorts.last()
        assertEquals(TotpInfo("SHA1", 6, 30), port.current)
        assertTrue(port.canRemove)
        assertEquals("Remover o TOTP de <nome>?", "PG teste 1", port.itemName)
        port.change = TotpChange.Remove
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(FormKind.PASSWORD, fake.resourceInputs.single().kind)
        assertEquals(TotpChange.Remove, fake.resourceInputs.single().totp)
    }

    @Test
    fun soTotpEditaSemBuscarSenha() = runTest {
        val totpOnly = existing.copy(type = "v5-totp-standalone", hasPassword = false, hasTotp = true, username = "")
        fake.totpInfos = mapOf("r1" to TotpInfo("SHA256", 8, 60))
        val vm = newVm()
        vm.bindEdit(fake, editMode, totpOnly, listLoading = false) {}
        advanceUntilIdle()
        assertTrue(fake.secretReads.isEmpty())
        assertTrue(vm.state.value.ready)
        assertFalse(h.totpPorts.last().canRemove)
    }

    @Test
    fun tipoNaoEditavelNaoAbre() = runTest {
        val vm = newVm()
        vm.bindEdit(fake, editMode, existing.copy(type = "v5-password-string"), listLoading = false) {}
        advanceUntilIdle()
        assertTrue(vm.state.value.unsupported)
        assertTrue(fake.secretReads.isEmpty())
    }

    @Test
    fun falhaAoAbrirNaoAbreOFormulario() = runTest {
        fake.readErrors["getSecret"] = error(ErrorKind.DECRYPT_FAILED)
        val vm = newVm()
        vm.bindEdit(fake, editMode, existing, listLoading = false) {}
        advanceUntilIdle()
        assertEquals(ErrorKind.DECRYPT_FAILED, vm.state.value.openError?.kind)
        assertFalse(vm.state.value.ready)
        fake.readErrors.clear()
        fake.secrets = mapOf("r1" to SecretData(secretPassword, "", emptyList()))
        vm.retryOpen(fake, existing) {}
        advanceUntilIdle()
        assertTrue(vm.state.value.ready)
    }

    @Test
    fun abrirComSessaoExpirada() = runTest {
        fake.readErrors["getSecret"] = error(ErrorKind.SESSION_EXPIRED)
        val vm = newVm()
        var expired = 0
        vm.bindEdit(fake, editMode, existing, listLoading = false) { expired++ }
        advanceUntilIdle()
        assertEquals(1, expired)
        assertFalse(vm.state.value.ready)
    }

    @Test
    fun abrirItemQueSumiu() = runTest {
        val vm = newVm()
        vm.bindEdit(fake, editMode, null, listLoading = false) {}
        assertTrue(vm.state.value.gone)
        val vm2 = newVm()
        vm2.bindEdit(fake, editMode, existing, listLoading = false) {} // sem segredo no falso: RESOURCE_GONE
        advanceUntilIdle()
        assertTrue(vm2.state.value.gone)
    }

    @Test
    fun avisoDeRecifragemComPermissoes() = runTest {
        fake.permissions = mapOf(
            "r1" to listOf(perm("Ana", PermissionLevel.OWNER, id = "u1"), perm("NOC", PermissionLevel.READ, PermissionKind.GROUP, id = "g1")),
        )
        val vm = newVm()
        openEdit(vm)
        val p = vm.state.value.permissions!!
        assertTrue(isShared(p))
    }

    // ================================================================ conflito (F5-13)

    @Test
    fun conflitoMantemFormularioERecarregarAbreVersaoAtual() = runTest {
        fake.writeResults.add(error(ErrorKind.CONFLICT))
        val vm = newVm()
        openEdit(vm)
        vm.onUsernameChange("digitado")
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue(vm.state.value.conflict)
        assertEquals("digitado", vm.state.value.username)
        val e = h.entries().single()
        assertEquals(ActivityOutcome.FAILED, e.outcome)
        assertEquals("CONFLICT", e.errorCode)
        assertEquals("conflito não recarrega sozinho", 0, h.refreshes)

        // "Cancelar": fica, sem salvar; salvar de novo dá conflito de novo.
        vm.dismissConflict()
        assertFalse(vm.state.value.conflict)
        assertEquals("digitado", vm.state.value.username)
        fake.writeResults.add(error(ErrorKind.CONFLICT))
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue(vm.state.value.conflict)
        assertEquals(existing.modified, fake.writes.last().args[1])

        // "Recarregar": descarta e abre a versão atual.
        var refreshed = 0
        vm.reload { refreshed++ }
        assertEquals(1, refreshed)
        assertEquals("", vm.password.text.toString())
        assertTrue(vm.state.value.reloadPending)
        val current = existing.copy(name = "PG teste 1b", modified = "2026-12-27T12:00:00+00:00")
        vm.bindEdit(fake, editMode, current, listLoading = true) {}
        assertFalse("espera a lista", vm.state.value.ready)
        vm.bindEdit(fake, editMode, current, listLoading = false) {}
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.ready)
        assertFalse(s.reloadPending)
        assertEquals("PG teste 1b", s.name)
        assertEquals("noc", s.username)
        assertEquals(current.modified, s.original!!.modified)
        assertEquals(2, fake.secretReads.size)
    }

    @Test
    fun itemExcluidoEnquantoEditava() = runTest {
        fake.writeResults.add(error(ErrorKind.RESOURCE_GONE))
        val vm = newVm()
        openEdit(vm)
        vm.onNameChange("x")
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertTrue(vm.state.value.gone)
        assertEquals(PasswordWriteContext.EDIT, vm.state.value.errorContext)
        assertEquals(1, h.refreshes)
    }

    @Test
    fun permissaoNegadaNaEdicao() = runTest {
        fake.writeResults.add(error(ErrorKind.PERMISSION_DENIED))
        val vm = newVm()
        openEdit(vm)
        vm.onNameChange("x")
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertEquals(ErrorKind.PERMISSION_DENIED, vm.state.value.error?.kind)
        assertEquals(PasswordWriteContext.EDIT, vm.state.value.errorContext)
        assertEquals(1, h.refreshes)
    }

    // ================================================================ F5-14

    @Test
    fun expiradaTrocarSenhaMandaSenha() = runTest {
        val expired = existing.copy(expired = "2026-12-01T00:00:00+00:00")
        fake.writtenResource = expired
        val vm = newVm()
        openEdit(vm, expired)
        assertTrue(isExpired(vm.state.value.original!!, h.now))
        vm.openGenerator(GeneratorOptions())
        vm.useGenerated()
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertNotNull("troca de senha: o núcleo limpa a expiração", fake.resourceInputs.single().password)
    }

    @Test
    fun expiradaSemTrocarSenhaNaoMandaSenha() = runTest {
        val expired = existing.copy(expired = "2026-12-01T00:00:00+00:00")
        fake.writtenResource = expired
        val vm = newVm()
        openEdit(vm, expired)
        vm.onNameChange("PG teste novo")
        vm.save(h.env()) { null }
        advanceUntilIdle()
        assertNull(fake.resourceInputs.single().password)
    }
}

/** Cancela o escopo do ViewModel (como o bloqueio, que limpa o store do MainShell). */
private fun PasswordFormViewModel.viewModelScopeCancel(scope: CoroutineScope) {
    scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
}
