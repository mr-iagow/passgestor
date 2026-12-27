package app.passgestor.ui.passwords

import app.passgestor.data.PermissionLevel
import app.passgestor.data.SecretData
import app.passgestor.data.TotpCode
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.ui.main.MainRepository
import app.passgestor.ui.main.MetadataKeyCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C26 no Detalhe e montagem do ambiente de escrita (C11). Segredos fictícios. */
@OptIn(ExperimentalCoroutinesApi::class)
class PasswordDetailAfterWriteTest {

    private val id = "res-1"
    private val fake = FakePassboltGateway().apply {
        strict = false
        secrets = mapOf(id to SecretData("s3nha-ficticia", "", emptyList()))
        permissions = mapOf(id to listOf(perm("Ana", PermissionLevel.OWNER)))
        totp = mapOf(id to TotpCode(id, "123456", 6, 30, 17, null))
    }
    private val holder = FakeHolder()

    private fun TestScope.newVm() = PasswordDetailViewModel(
        resourceId = id,
        gateway = fake,
        clipboard = FakeClipboard(),
        onResourceGone = {},
        onSessionExpired = {},
        holder = holder,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    )

    private fun count(op: String) = fake.calls.count { it == op }

    @Test
    fun voltarComAlteracoesLigadasRecarregaQuemTemAcesso() = runTest {
        val vm = newVm()
        vm.start(hasTotp = false, reloadPermissions = true, version = "v1")
        advanceUntilIdle()
        assertEquals(1, count("resourcePermissions"))
        vm.start(hasTotp = false, reloadPermissions = false, version = "v1")
        advanceUntilIdle()
        assertEquals("sem alterações: não recarrega", 1, count("resourcePermissions"))
        vm.start(hasTotp = false, reloadPermissions = true, version = "v1")
        advanceUntilIdle()
        assertEquals(2, count("resourcePermissions"))
    }

    @Test
    fun itemAlteradoDescartaSegredoECodigo() = runTest {
        val vm = newVm()
        vm.start(hasTotp = true, version = "v1")
        advanceUntilIdle()
        vm.toggle(SecretPart.PASSWORD)
        advanceUntilIdle()
        assertNotNull(vm.secret())
        assertEquals(1, count("totpCode"))
        vm.start(hasTotp = true, version = "v2")
        assertNull("C26: segredo revelado antes some", vm.secret())
        assertTrue(vm.state.value.revealed.isEmpty())
        advanceUntilIdle()
        assertEquals("código recalculado", 2, count("totpCode"))
        assertEquals("quem tem acesso recarregado", 2, count("resourcePermissions"))
    }

    @Test
    fun ambienteDeEscritaSoComAlteracoesLigadas() = runTest {
        val repo = MainRepository(fake, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        assertNull(PasswordsDeps(fake, FakeClipboard(), repo).writeEnv())
        val h = WriteHarness()
        try {
            val writes = PasswordWrites(
                enabled = { true },
                activityLog = h.activity.log,
                actor = h.actor,
                metadataKey = { MetadataKeyCheck.Ready },
                onMessage = {},
            )
            val env = PasswordsDeps(fake, FakeClipboard(), repo, writes = writes).writeEnv()
            assertNotNull(env)
            assertTrue(env!!.enabled())
            assertEquals(PasswordWriteLock.Global, env.lock)
        } finally {
            h.activity.delete()
        }
    }
}
