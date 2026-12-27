package app.passgestor.ui.passwords

import app.passgestor.data.ErrorKind
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.ui.main.MainRepository
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A aba Senhas usa a carga do repositório (C17) e nunca decifra segredo (C18), nem escreve
 * (C22). Dados fictícios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordsListLoadTest {

    private val fake = FakePassboltGateway().apply {
        strict = false
        resources = listOf(
            res("1", "Wi-Fi", hasTotp = true, type = "v5-default-with-totp"),
            res("2", "Roteador", folder = "f1"),
        )
        folders = listOf(folder("f1", "Infra"))
    }

    private fun TestScope.newRepo() =
        MainRepository(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))

    @Test
    fun abrirAListaNaoChamaGetSecretNemEscrita() = runTest {
        val repo = newRepo()
        repo.ensurePasswords()
        repo.ensurePasswords()
        advanceUntilIdle()
        val data = repo.passwords.value.data!!
        val tree = FolderTree(data.folders, data.resources)
        // Montar todas as visões (raiz, pasta, busca, filtros) também não decifra nada.
        buildListView(data.resources, tree, "", PasswordFilter.All, "", Instant.EPOCH)
        buildListView(data.resources, tree, "", PasswordFilter.All, "f1", Instant.EPOCH)
        buildListView(data.resources, tree, "wi", PasswordFilter.Mine, "", Instant.EPOCH)
        countPasswords(data.resources, Instant.EPOCH)
        assertEquals(listOf("listResources", "listFolders"), fake.calls)
        assertTrue(fake.secretReads.isEmpty())
        assertFalse("totpCode" in fake.calls)
        assertTrue(fake.writeAttempts.isEmpty())
    }

    @Test
    fun sessaoExpiradaNaListaApagaTudo() = runTest {
        fake.readErrors["listResources"] = error(ErrorKind.SESSION_EXPIRED)
        val repo = newRepo()
        repo.ensurePasswords()
        advanceUntilIdle()
        assertTrue(repo.sessionExpired.value)
        assertEquals(null, repo.passwords.value.data)
    }

    @Test
    fun itemIndisponivelRecarregaALista() = runTest {
        val repo = newRepo()
        repo.ensurePasswords()
        advanceUntilIdle()
        fake.resources = fake.resources.drop(1)
        repo.onResourceGone()
        advanceUntilIdle()
        assertEquals(listOf("2"), repo.passwords.value.data!!.resources.map { it.id })
    }
}
