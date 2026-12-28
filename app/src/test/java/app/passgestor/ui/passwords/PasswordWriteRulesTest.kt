package app.passgestor.ui.passwords

import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.fakes.TestStrings
import app.passgestor.security.ActivityOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.passgestor.data.ResourceKind as FormKind

/** Regras puras da Fase 5 (F5-01 a F5-07, F5-12, C23, C28). Dados fictícios. */
class PasswordWriteRulesTest {

    private fun item(level: PermissionLevel, type: String = "v5-default", unreadable: Boolean = false, owned: Boolean = false) =
        res("r1", if (unreadable) "" else "PG teste 1", type = type, unreadable = unreadable, owned = owned).copy(permission = level)

    // ------------------------------------------------------------ F5-12

    @Test
    fun modoDesligadoNaoMostraNada() {
        for (l in PermissionLevel.entries) {
            assertEquals(DetailWriteActions.NONE, detailWriteActions(item(l), writesOn = false))
            assertFalse(detailWriteActions(item(l), writesOn = false).any)
        }
    }

    @Test
    fun donoTemTudo() {
        val a = detailWriteActions(item(PermissionLevel.OWNER), true)
        assertEquals(EditAvailability.ENABLED, a.edit)
        assertTrue(a.share && a.move && a.favorite && a.delete && a.manageAccess)
    }

    @Test
    fun podeEditarSemCompartilhar() {
        val a = detailWriteActions(item(PermissionLevel.UPDATE), true)
        assertEquals(EditAvailability.ENABLED, a.edit)
        assertTrue(a.move && a.favorite && a.delete)
        assertFalse(a.share)
        assertFalse(a.manageAccess)
    }

    @Test
    fun leitorSoFavorita() {
        val a = detailWriteActions(item(PermissionLevel.READ), true)
        assertEquals(DetailWriteActions(favorite = true), a)
    }

    @Test
    fun nivelDesconhecidoSemDonoSoFavorita() {
        assertEquals(DetailWriteActions(favorite = true), detailWriteActions(item(PermissionLevel.UNKNOWN), true))
        // Núcleo antigo sem "permission": "Minhas" conta como dono.
        assertTrue(detailWriteActions(item(PermissionLevel.UNKNOWN, owned = true), true).share)
    }

    @Test
    fun tipoNaoEditavelMostraAvisoNoLugarDeEditar() {
        for (type in listOf("v5-password-string", "password-string", "v5-note", "v5-custom-fields", "v5-pin-code", "x")) {
            val a = detailWriteActions(item(PermissionLevel.OWNER, type), true)
            assertEquals(type, EditAvailability.UNSUPPORTED_TYPE, a.edit)
            assertTrue(a.share && a.move && a.favorite && a.delete)
        }
        for (type in EDITABLE_TYPES) {
            assertEquals(type, EditAvailability.ENABLED, detailWriteActions(item(PermissionLevel.UPDATE, type), true).edit)
        }
    }

    @Test
    fun ilegivelFavoritarEExcluir() {
        assertEquals(DetailWriteActions(favorite = true, delete = true), detailWriteActions(item(PermissionLevel.OWNER, unreadable = true), true))
        assertEquals(DetailWriteActions(favorite = true, delete = true), detailWriteActions(item(PermissionLevel.UPDATE, unreadable = true), true))
        assertEquals(DetailWriteActions(favorite = true), detailWriteActions(item(PermissionLevel.READ, unreadable = true), true))
    }

    @Test
    fun tipoDoFormulario() {
        assertEquals(FormKind.PASSWORD, formKindOf(res("a", "x", type = "v5-default")))
        assertEquals(FormKind.PASSWORD, formKindOf(res("a", "x", type = "password-and-description")))
        assertEquals(FormKind.PASSWORD_TOTP, formKindOf(res("a", "x", type = "v5-default-with-totp")))
        assertEquals(FormKind.PASSWORD_TOTP, formKindOf(res("a", "x", type = "password-description-totp")))
        assertEquals(FormKind.TOTP, formKindOf(res("a", "x", type = "v5-totp-standalone")))
        assertEquals(FormKind.TOTP, formKindOf(res("a", "x", type = "totp")))
        assertNull(formKindOf(res("a", "x", type = "v5-password-string")))
        assertNull(formKindOf(res("a", "", type = "v5-default", unreadable = true)))
    }

    // ------------------------------------------------------------ pastas (F5-06)

    private val tree = FolderTree(
        listOf(
            folder("f1", "Infra").copy(permission = PermissionLevel.OWNER),
            folder("f2", "Redes", parent = "f1").copy(permission = PermissionLevel.UPDATE),
            folder("f3", "Só leitura").copy(permission = PermissionLevel.READ),
        ),
        listOf(res("r1", "PG teste 1", folder = "f1"), res("r2", "PG teste 2", folder = "f3")),
    )

    @Test
    fun seletorPastaAtualESemPermissaoDesabilitadas() {
        val c = folderChoices(tree, current = "f1", query = "")
        assertEquals(listOf("", "f1", "f2", "f3"), c.map { it.id })
        assertNull(c[0].block)
        assertEquals(FolderBlock.CURRENT, c[1].block)
        assertNull(c[2].block)
        assertEquals(1, c[2].depth)
        assertEquals(FolderBlock.NO_PERMISSION, c[3].block)
    }

    @Test
    fun seletorRaizAtual() {
        val c = folderChoices(tree, current = "", query = "")
        assertEquals(FolderBlock.CURRENT, c.first().block)
        // Criar: nenhuma marcada como atual.
        assertTrue(folderChoices(tree, current = null, query = "").filter { it.id != "f3" }.all { it.block == null })
    }

    @Test
    fun seletorBuscaSemAcentoSemRaiz() {
        val c = folderChoices(tree, current = null, query = "so LEI")
        assertEquals(listOf("f3"), c.map { it.id })
        assertEquals(0, folderChoices(tree, null, "redes").single().depth)
    }

    @Test
    fun pastaPadraoDaNovaSenha() {
        assertEquals("f2", defaultFolderFor(tree, "f2"))
        assertEquals("", defaultFolderFor(tree, "f3")) // só leitura
        assertEquals("", defaultFolderFor(tree, "sumiu"))
        assertEquals("", defaultFolderFor(tree, ""))
    }

    @Test
    fun origemSoLeituraBloqueiaMover() {
        assertFalse(moveBlockedAtOrigin(tree, res("r1", "PG teste 1", folder = "f1")))
        assertTrue(moveBlockedAtOrigin(tree, res("r2", "PG teste 2", folder = "f3")))
        assertFalse(moveBlockedAtOrigin(tree, res("r3", "raiz")))
    }

    // ------------------------------------------------------------ excluir (decisões 1 e 2)

    @Test
    fun alcanceDaExclusao() {
        val soMeu = deleteScope(listOf(perm("Ana", PermissionLevel.OWNER)))
        assertFalse(soMeu.shared)
        assertEquals(1, soMeu.people)
        val comp = deleteScope(listOf(perm("Ana", PermissionLevel.OWNER), perm("NOC", PermissionLevel.READ, PermissionKind.GROUP)))
        assertTrue(comp.shared)
        assertEquals(1, comp.groups)
        assertTrue("não carregado: compartilhado", deleteScope(null).shared)
        assertTrue("vazio: compartilhado", deleteScope(emptyList()).shared)
    }

    @Test
    fun digitarONome() {
        val r = res("r1", "PG teste 1")
        assertTrue(deleteConfirmMatches("  pg TESTE 1 ", r))
        assertFalse(deleteConfirmMatches("PG teste", r))
        val ilegivel = res("r2", "", unreadable = true)
        assertTrue(deleteConfirmMatches("excluir", ilegivel))
        assertFalse(deleteConfirmMatches("", ilegivel))
    }

    // ------------------------------------------------------------ formulário (F5-01 item 2)

    @Test
    fun validacaoLocal() {
        val ok = validateForm(FormKind.PASSWORD, " PG ", "", listOf(""), 3, 0, passwordRequired = true)
        assertTrue(ok.ok)
        assertEquals(FieldIssue.Required, validateForm(FormKind.PASSWORD, "   ", "", emptyList(), 3, 0, true).name)
        assertEquals(FieldIssue.Required, validateForm(FormKind.PASSWORD, "x", "", emptyList(), 0, 0, true).password)
        assertNull("Só TOTP não tem senha", validateForm(FormKind.TOTP, "x", "", emptyList(), 0, 0, true).password)
        assertNull("Editar sem trocar a senha", validateForm(FormKind.PASSWORD, "x", "", emptyList(), 0, 0, false).password)
        assertEquals(FieldIssue.TooLong(255), validateForm(FormKind.PASSWORD, "a".repeat(256), "", emptyList(), 1, 0, true).name)
        assertEquals(FieldIssue.TooLong(255), validateForm(FormKind.PASSWORD, "x", "u".repeat(256), emptyList(), 1, 0, true).username)
        assertEquals(FieldIssue.TooLong(1024), validateForm(FormKind.PASSWORD, "x", "", listOf("h".repeat(1025)), 1, 0, true).uris.single())
        assertEquals(FieldIssue.TooLong(4096), validateForm(FormKind.PASSWORD, "x", "", emptyList(), 4097, 0, true).password)
        assertEquals(FieldIssue.TooLong(50000), validateForm(FormKind.PASSWORD, "x", "", emptyList(), 1, 50001, true).note)
        assertTrue(validateForm(FormKind.PASSWORD, "x", "", List(33) { "https://h$it.example.test" }, 1, 0, true).tooManyUris)
        assertFalse(validateForm(FormKind.PASSWORD, "x", "", List(33) { if (it == 0) "https://a.example.test" else " " }, 1, 0, true).tooManyUris)
        // Emoji conta como um caractere (como o núcleo).
        assertTrue(validateForm(FormKind.PASSWORD, "😀".repeat(255), "", emptyList(), 1, 0, true).ok)
    }

    @Test
    fun urlsAparadasSemVazias() {
        assertEquals(listOf("https://a.example.test", "ssh://b"), cleanUris(listOf(" https://a.example.test ", "", "  ", "ssh://b")))
    }

    @Test
    fun quemRecebeASenhaNova() {
        val perms = listOf(
            perm("Ana", PermissionLevel.OWNER, id = "u1"),
            perm("NOC", PermissionLevel.READ, PermissionKind.GROUP, id = "g1"),
        )
        val groups = listOf(Group("g1", "NOC", listOf(GroupMember("u1", true), GroupMember("u2", false), GroupMember("u3", false))))
        assertEquals(3, recipientsCount(perms, groups))
        assertNull("grupos não carregados", recipientsCount(perms, null))
        assertTrue(isShared(perms))
        assertFalse(isShared(perms.take(1)))
    }

    // ------------------------------------------------------------ atividade e textos

    @Test
    fun resultadoNaAtividade() {
        assertEquals(ActivityOutcome.SUCCESS, resourceOutcomeOf(null))
        assertEquals(ActivityOutcome.NO_RESPONSE, resourceOutcomeOf(ErrorKind.UNREACHABLE))
        assertEquals(ActivityOutcome.BLOCKED, resourceOutcomeOf(ErrorKind.NO_OWNER))
        assertEquals("pasta não vazia (12.6)", ActivityOutcome.BLOCKED, resourceOutcomeOf(ErrorKind.NOT_EMPTY))
        for (k in listOf(ErrorKind.CONFLICT, ErrorKind.PERMISSION_DENIED, ErrorKind.READ_ONLY, ErrorKind.RESOURCE_GONE,
            ErrorKind.METADATA_KEY_UNTRUSTED, ErrorKind.METADATA_KEY_UNAVAILABLE)) {
            assertEquals(k.name, ActivityOutcome.FAILED, resourceOutcomeOf(k))
        }
    }

    @Test
    fun textosDosErros() {
        fun t(k: ErrorKind, c: PasswordWriteContext?) = passwordWriteErrorRes(k, c)?.let { TestStrings.get(it) }
        assertEquals("Você não pode criar itens nesta pasta.", t(ErrorKind.PERMISSION_DENIED, PasswordWriteContext.CREATE_IN_FOLDER))
        assertEquals("Você não pode mover para esta pasta.", t(ErrorKind.PERMISSION_DENIED, PasswordWriteContext.MOVE))
        assertEquals("Você não tem permissão para esta ação neste item.", t(ErrorKind.PERMISSION_DENIED, PasswordWriteContext.EDIT))
        assertEquals("Este item foi excluído enquanto você editava.", t(ErrorKind.RESOURCE_GONE, PasswordWriteContext.EDIT))
        assertEquals("Este item já tinha sido excluído.", t(ErrorKind.RESOURCE_GONE, PasswordWriteContext.DELETE))
        assertEquals(
            "Sem resposta do servidor. A alteração pode ou não ter sido feita. Confira na lista.",
            t(ErrorKind.UNREACHABLE, PasswordWriteContext.FAVORITE),
        )
        assertNull(t(ErrorKind.CONFLICT, PasswordWriteContext.EDIT))
        assertEquals("Este item foi alterado por outra pessoa. Recarregue e tente de novo.", TestStrings.get(R.string.error_conflict))
    }

    @Test
    fun impressaoEmBlocos() {
        assertEquals("ABCD EF01 2345", fingerprintBlocks("abcd ef012345"))
    }

    @Test
    fun pastaDaNovaSenha() {
        assertEquals("f1", newPasswordFolder(PasswordsUiState(folderId = "f1")))
        assertEquals("f2", newPasswordFolder(PasswordsUiState(folderId = "f1", filter = PasswordFilter.ByFolder("f2"))))
        assertEquals("", newPasswordFolder(PasswordsUiState()))
    }
}
