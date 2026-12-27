package app.passgestor.ui.main

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.passgestor.data.ErrorKind
import app.passgestor.data.MetadataKeyInfo
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.MetadataTrustWrite
import app.passgestor.security.VaultResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
 * F5-17 · chave de metadados com cofre e gateway falsos: diálogo só sem impressão guardada;
 * cancelar não grava; confiar grava no cofre e entrega ao núcleo; diferente → Changed sem
 * diálogo; indisponível; sessão expirada; troca só por Ajustes (com a digital). Impressões fictícias.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MetadataKeyGateTest {

    private val fpA = "AAAA1111AAAA1111AAAA1111AAAA1111AAAA1111"
    private val fpB = "BBBB2222BBBB2222BBBB2222BBBB2222BBBB2222"

    private val fake = FakePassboltGateway().apply {
        forceLoggedIn()
        metadataKey = MetadataKeyInfo(fpA, trusted = false)
    }

    /** Cofre falso (sem Keystore nem biometria). */
    private class FakeVault : MetadataKeyVault {
        var saved: String? = null
        var readResult: VaultResult<String?>? = null
        var firstUseResult: MetadataTrustWrite? = null
        val firstUse = mutableListOf<String>()
        var reads = 0
        override suspend fun trusted(): VaultResult<String?> {
            reads++
            return readResult ?: VaultResult.Ok(saved)
        }
        override suspend fun trustFirstUse(fingerprint: String): MetadataTrustWrite {
            firstUse += fingerprint
            firstUseResult?.let { return it }
            if (saved != null && saved != fingerprint) return MetadataTrustWrite.DIFFERENT_ALREADY_TRUSTED
            saved = fingerprint
            return MetadataTrustWrite.SAVED
        }
        override suspend fun replace(activity: FragmentActivity, fingerprint: String): VaultResult<Unit> =
            error("a tela passa a confirmação; o teste usa replace { }")
    }

    private val vault = FakeVault()
    private var expired = 0

    private fun TestScope.controller() = MetadataKeyController(
        fake, vault, onSessionExpired = { expired++ },
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
    )

    private fun writeCalls() = fake.calls.filter { it.endsWith("Resource") || it == "setFavorite" }

    // ------------------------------------------------------------ primeira escrita

    @Test
    fun semImpressaoGuardadaMostraODialogoEConfiarGravaEEntrega() = runTest {
        val c = controller()
        val check = async { c.ensureTrusted() }
        advanceUntilIdle()
        assertEquals("diálogo com a impressão atual", fpA, c.dialog.value)
        assertTrue("nada gravado antes de confiar", vault.firstUse.isEmpty())
        assertTrue(fake.trustedFingerprints.isEmpty())

        c.onTrust()
        advanceUntilIdle()
        assertEquals(MetadataKeyCheck.Ready, check.await())
        assertNull(c.dialog.value)
        assertEquals(listOf(fpA), vault.firstUse)
        assertEquals(listOf(fpA), fake.trustedFingerprints)
        assertEquals(SavedMetadataKey.Trusted(fpA), c.settings.value.saved)
        assertTrue("confiar não escreve no servidor", writeCalls().isEmpty())
    }

    @Test
    fun cancelarNaoGravaNadaENaoChamaEscrita() = runTest {
        val c = controller()
        val check = async { c.ensureTrusted() }
        advanceUntilIdle()
        c.onCancel()
        advanceUntilIdle()
        assertEquals(MetadataKeyCheck.Cancelled, check.await())
        assertNull(c.dialog.value)
        assertTrue(vault.firstUse.isEmpty())
        assertTrue(fake.trustedFingerprints.isEmpty())
        assertNull(vault.saved)
        assertTrue(writeCalls().isEmpty())
    }

    @Test
    fun dialogoPendenteECanceladoQuandoOStoreSome() = runTest {
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val c = ViewModelProvider.create(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                MetadataKeyController(fake, vault, { expired++ }, scope) as T
        })[MetadataKeyController::class.java]
        val check = async { c.ensureTrusted() }
        advanceUntilIdle()
        assertEquals(fpA, c.dialog.value)
        store.clear() // bloqueio, logoff
        advanceUntilIdle()
        assertEquals(MetadataKeyCheck.Cancelled, check.await())
        assertTrue(vault.firstUse.isEmpty())
    }

    // ------------------------------------------------------------ sessões seguintes

    @Test
    fun mesmaChaveGuardadaPassaSemDialogo() = runTest {
        vault.saved = fpA
        fake.metadataKey = MetadataKeyInfo(fpA, trusted = true)
        val c = controller()
        assertEquals(MetadataKeyCheck.Ready, c.ensureTrusted())
        assertNull(c.dialog.value)
        assertTrue("já confiada no núcleo: não entrega de novo", fake.trustedFingerprints.isEmpty())
    }

    @Test
    fun mesmaChaveMasNucleoSemElaEntregaDeNovo() = runTest {
        vault.saved = fpA.lowercase().chunked(4).joinToString(" ") // guardada em outro formato
        val c = controller()
        assertEquals(MetadataKeyCheck.Ready, c.ensureTrusted())
        assertEquals(listOf(fpA), fake.trustedFingerprints)
    }

    @Test
    fun chaveDiferenteDevolveChangedSemDialogoNemTroca() = runTest {
        vault.saved = fpB
        val c = controller()
        assertEquals(MetadataKeyCheck.Changed(current = fpA, trusted = fpB), c.ensureTrusted())
        assertNull(c.dialog.value)
        assertTrue(vault.firstUse.isEmpty())
        assertTrue(fake.trustedFingerprints.isEmpty())
        assertEquals(fpB, vault.saved)
    }

    @Test
    fun outraJaConfiadaAoConfiarViraChanged() = runTest {
        val c = controller()
        val check = async { c.ensureTrusted() }
        advanceUntilIdle()
        vault.saved = fpB // gravada por outro caminho enquanto o diálogo estava aberto
        c.onTrust()
        advanceUntilIdle()
        assertEquals(MetadataKeyCheck.Changed(fpA, fpB), check.await())
        assertTrue(fake.trustedFingerprints.isEmpty())
    }

    @Test
    fun chaveIndisponivel() = runTest {
        fake.readErrors["metadataKeyInfo"] = error(ErrorKind.METADATA_KEY_UNAVAILABLE)
        val c = controller()
        assertEquals(MetadataKeyCheck.Unavailable, c.ensureTrusted())
        assertNull(c.dialog.value)
    }

    @Test
    fun sessaoExpiradaAvisaEFalha() = runTest {
        fake.readErrors["metadataKeyInfo"] = error(ErrorKind.SESSION_EXPIRED)
        val c = controller()
        val r = c.ensureTrusted()
        assertTrue(r is MetadataKeyCheck.Failed)
        assertEquals(ErrorKind.SESSION_EXPIRED, (r as MetadataKeyCheck.Failed).error.kind)
        assertEquals(1, expired)
    }

    @Test
    fun servidorInacessivelFalhaSemDialogo() = runTest {
        fake.readErrors["metadataKeyInfo"] = error(ErrorKind.UNREACHABLE)
        val c = controller()
        val r = c.ensureTrusted() as MetadataKeyCheck.Failed
        assertEquals(ErrorKind.UNREACHABLE, r.error.kind)
        assertNull(c.dialog.value)
        assertEquals(0, expired)
    }

    @Test
    fun cofreComFalhaNaoEhNaoConfirmada() = runTest {
        vault.readResult = VaultResult.Error
        val c = controller()
        assertTrue(c.ensureTrusted() is MetadataKeyCheck.Failed)
        assertNull("não mostra o diálogo de primeiro uso", c.dialog.value)
        assertFalse(fake.calls.contains("metadataKeyInfo"))
    }

    @Test
    fun erroAoGravarNoCofreFalha() = runTest {
        vault.firstUseResult = MetadataTrustWrite.ERROR
        val c = controller()
        val check = async { c.ensureTrusted() }
        advanceUntilIdle()
        c.onTrust()
        advanceUntilIdle()
        assertTrue(check.await() is MetadataKeyCheck.Failed)
        assertTrue(fake.trustedFingerprints.isEmpty())
    }

    // ------------------------------------------------------------ início da sessão

    @Test
    fun inicioDaSessaoEntregaAImpressaoGuardada() = runTest {
        vault.saved = fpB
        val c = controller()
        c.deliverSaved()
        c.deliverSaved() // uma vez por sessão
        advanceUntilIdle()
        assertEquals(listOf(fpB), fake.trustedFingerprints)
        assertEquals(SavedMetadataKey.Trusted(fpB), c.settings.value.saved)
    }

    @Test
    fun inicioDaSessaoSemImpressaoEntregaVazio() = runTest {
        val c = controller()
        c.deliverSaved()
        advanceUntilIdle()
        assertEquals(listOf(""), fake.trustedFingerprints)
        assertEquals(SavedMetadataKey.None, c.settings.value.saved)
    }

    // ------------------------------------------------------------ Ajustes (itens 5 e 7)

    @Test
    fun ajustesMostraAInda_NaoConfirmadaComOModoDesligado() = runTest {
        // fake.readOnly continua true: consultar não depende do modo.
        val c = controller()
        c.openSettings(withServer = true)
        advanceUntilIdle()
        val s = c.settings.value
        assertEquals(SavedMetadataKey.None, s.saved)
        assertEquals(fpA, s.current.data)
        assertFalse("sem confiada não há troca", s.canReplace)
    }

    @Test
    fun trocaSoComADigitalEEntregaANova() = runTest {
        vault.saved = fpB
        val c = controller()
        c.openSettings(withServer = true)
        advanceUntilIdle()
        assertTrue(c.settings.value.changed)
        assertTrue(c.settings.value.canReplace)

        val asked = mutableListOf<String>()
        c.replace { fp ->
            asked += fp
            vault.saved = fp
            VaultResult.Ok(Unit)
        }
        advanceUntilIdle()
        assertEquals("a digital é pedida com a nova impressão", listOf(fpA), asked)
        assertEquals(listOf(fpA), fake.trustedFingerprints)
        assertEquals(SavedMetadataKey.Trusted(fpA), c.settings.value.saved)
        assertEquals(MetadataKeyNotice.REPLACED, c.settings.value.notice)
        assertFalse(c.settings.value.changed)
    }

    @Test
    fun trocaCanceladaNaDigitalNaoMudaNada() = runTest {
        vault.saved = fpB
        val c = controller()
        c.openSettings(withServer = true)
        advanceUntilIdle()
        c.replace { VaultResult.Cancelled }
        advanceUntilIdle()
        assertEquals(SavedMetadataKey.Trusted(fpB), c.settings.value.saved)
        assertTrue(fake.trustedFingerprints.isEmpty())
        assertNull(c.settings.value.notice)
        c.replace { VaultResult.TooManyFailures }
        advanceUntilIdle()
        assertEquals(MetadataKeyNotice.TOO_MANY_ATTEMPTS, c.settings.value.notice)
    }

    @Test
    fun semMudancaNaoOfereceTroca() = runTest {
        vault.saved = fpA
        val c = controller()
        c.openSettings(withServer = true)
        advanceUntilIdle()
        assertFalse(c.settings.value.canReplace)
        var asked = 0
        c.replace { asked++; VaultResult.Ok(Unit) }
        advanceUntilIdle()
        assertEquals(0, asked)
    }

    @Test
    fun chaveAtualIndisponivelNosAjustes() = runTest {
        fake.readErrors["metadataKeyInfo"] = error(ErrorKind.METADATA_KEY_UNAVAILABLE)
        val c = controller()
        c.openSettings(withServer = true)
        advanceUntilIdle()
        assertEquals(ErrorKind.METADATA_KEY_UNAVAILABLE, c.settings.value.current.error?.kind)
        assertEquals(0, expired)
    }
}
