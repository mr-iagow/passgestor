package app.passgestor.ui.totp

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import app.passgestor.data.ErrorKind
import app.passgestor.data.TotpChange
import app.passgestor.data.TotpCode
import app.passgestor.data.TotpInfo
import app.passgestor.fakes.FakePassboltGateway
import app.passgestor.fakes.FakePassboltGateway.Companion.error
import app.passgestor.security.SecretCheck
import app.passgestor.security.TotpAlgorithm
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F5-08 · seção TOTP (lógica do estado, sem câmera real): link com e sem parâmetros, hotp, link
 * inválido, sugestões, segredo inválido e curto, prévia com relógio falso, permissão só ao tocar
 * (simulada), QR que não é TOTP, substituir e remover. Segredos fictícios (exemplo público base32).
 */
class TotpEditorStateTest {

    private val secret = "JBSWY3DPEHPK3PXP" // exemplo público, 16 caracteres
    private val fake = FakePassboltGateway().apply { forceLoggedIn() }

    private fun newState(required: Boolean = true) = TotpEditorState(current = null, canRemove = false, required = required)
    private fun editState(canRemove: Boolean = true) =
        TotpEditorState(current = TotpInfo("SHA1", 6, 30), canRemove = canRemove, required = false, itemName = "PG teste 1")

    private fun TotpEditorState.type(text: String): TotpLinkResult? {
        secret.setTextAndPlaceCursorAtEnd(text)
        return onSecretEdited()
    }

    // ------------------------------------------------------------ item novo

    @Test
    fun novoVazioObrigatorioNaoEhValido() {
        val s = newState(required = true)
        assertEquals(TotpEditorMode.NEW, s.mode)
        assertEquals(SecretCheck.EMPTY, s.secretCheck)
        assertFalse(s.valid)
        assertEquals(TotpChange.Keep, s.change)
        assertFalse(s.dirty)
    }

    @Test
    fun novoVazioOpcionalEhValidoEMantem() {
        val s = newState(required = false)
        assertTrue(s.valid)
        assertEquals(TotpChange.Keep, s.change)
    }

    @Test
    fun segredoDigitadoComMinusculasEEspacosViraBase32Normalizado() {
        val s = newState()
        s.type("jbsw y3dp ehpk 3pxp")
        assertTrue(s.valid)
        assertTrue(s.dirty)
        val change = s.change as TotpChange.Replace
        assertEquals(secret, change.totp.secretKey)
        assertEquals("SHA1", change.totp.algorithm)
        assertEquals(6, change.totp.digits)
        assertEquals(30, change.totp.period)
    }

    @Test
    fun segredoInvalidoBloqueiaESegredoCurtoSoAvisa() {
        val s = newState()
        s.type("JBSW1Y3D") // '1' não é base32
        assertEquals(SecretCheck.INVALID, s.secretCheck)
        assertFalse(s.valid)
        assertEquals(TotpChange.Keep, s.change)
        s.type("JBSWY3DP")
        assertEquals(SecretCheck.SHORT, s.secretCheck)
        assertTrue("curto não impede salvar", s.valid)
    }

    @Test
    fun avancadoMudaParametrosEPeriodoInvalidoBloqueia() {
        val s = newState()
        s.type(secret)
        s.chooseAlgorithm(TotpAlgorithm.SHA512)
        s.chooseDigits(8)
        s.changePeriod("60")
        val t = (s.change as TotpChange.Replace).totp
        assertEquals("SHA512", t.algorithm)
        assertEquals(8, t.digits)
        assertEquals(60, t.period)
        s.changePeriod("0")
        assertFalse(s.valid)
        s.changePeriod("90000")
        assertFalse(s.valid)
        s.chooseDigits(9) // fora do limite: ignorado
        assertEquals(8, s.digits)
    }

    // ------------------------------------------------------------ link otpauth://

    @Test
    fun linkCompletoPreencheTudoESugereNomeEUsuario() {
        val s = newState()
        val r = s.applyLink("otpauth://totp/Acme:ana@example.com?secret=$secret&issuer=Acme&algorithm=SHA256&digits=8&period=60")
        r as TotpLinkResult.Applied
        assertEquals("Acme", r.suggestedName)
        assertEquals("ana@example.com", r.suggestedUsername)
        assertEquals(TotpAlgorithm.SHA256, s.algorithm)
        assertEquals(8, s.digits)
        assertEquals("60", s.periodText)
        assertEquals(secret, s.secret.text.toString())
        assertNull(s.message)
        assertFalse("toString sem segredo nem emissor", r.toString().contains("Acme"))
    }

    @Test
    fun linkSemParametrosUsaOsPadroes() {
        val s = newState()
        s.chooseDigits(8)
        val r = s.applyLink("otpauth://totp/Servico?secret=${secret.lowercase()}")
        assertTrue(r is TotpLinkResult.Applied)
        assertEquals(TotpAlgorithm.SHA1, s.algorithm)
        assertEquals(6, s.digits)
        assertEquals("30", s.periodText)
        assertEquals(secret, (s.change as TotpChange.Replace).totp.secretKey)
    }

    @Test
    fun hotpERecusadoSemMexerNoSegredo() {
        val s = newState()
        s.type(secret)
        val r = s.applyLink("otpauth://hotp/Acme?secret=$secret&counter=1")
        assertEquals(TotpLinkResult.Hotp, r)
        assertEquals(TotpMessage.HOTP, s.message)
        assertEquals(secret, s.secret.text.toString())
    }

    @Test
    fun linkInvalidoAvisaSemRepetirOLink() {
        val s = newState()
        val r = s.applyLink("otpauth://totp/Acme?issuer=Acme")
        assertEquals(TotpLinkResult.Invalid, r)
        assertEquals(TotpMessage.LINK_INVALID, s.message)
        assertEquals("", s.secret.text.toString())
        assertFalse(s.valid)
    }

    @Test
    fun areaDeTransferenciaVazia() {
        val s = newState()
        assertNull(s.applyLink(null))
        assertEquals(TotpMessage.CLIPBOARD_EMPTY, s.message)
        assertNull(s.applyLink("  "))
    }

    @Test
    fun linkColadoNoCampoSegredoELidoEOTextoDoLinkSai() {
        val s = newState()
        val r = s.type("otpauth://totp/Acme:bia@example.com?secret=$secret&issuer=Acme")
        r as TotpLinkResult.Applied
        assertEquals("Acme", r.suggestedName)
        assertEquals("bia@example.com", r.suggestedUsername)
        assertEquals("o campo fica só com o segredo", secret, s.secret.text.toString())
        assertFalse(s.secret.text.contains("otpauth"))
        // A tela chama de novo ao ver o campo mudar: não é mais link.
        assertNull(s.onSecretEdited())
    }

    @Test
    fun linkRuimColadoNoCampoMantemOAvisoDepoisDeLimpar() {
        val s = newState()
        assertEquals(TotpLinkResult.Invalid, s.type("otpauth://totp/X?issuer=Y"))
        assertEquals("", s.secret.text.toString())
        // A tela vê o campo esvaziar e chama de novo: o aviso continua.
        assertNull(s.onSecretEdited())
        assertEquals(TotpMessage.LINK_INVALID, s.message)
    }

    @Test
    fun hotpColadoNoCampoSegredoLimpaOCampo() {
        val s = newState()
        assertEquals(TotpLinkResult.Hotp, s.type("otpauth://hotp/X?secret=$secret"))
        assertEquals("", s.secret.text.toString())
        assertEquals(TotpMessage.HOTP, s.message)
        s.type("J") // digitar de novo some com o aviso
        assertNull(s.message)
    }

    // ------------------------------------------------------------ câmera (simulada)

    @Test
    fun permissaoSoEPedidaAoTocarEAbreAoPermitir() {
        val s = newState()
        assertFalse(s.cameraOpen)
        assertEquals(TotpScanStep.REQUEST_PERMISSION, s.onScanTapped(hasPermission = false))
        assertFalse("ainda não abre", s.cameraOpen)
        s.onPermissionResult(granted = true, permanentlyDenied = false)
        assertTrue(s.cameraOpen)
    }

    @Test
    fun permissaoNegadaAvisaENegadaDeVezOfereceConfiguracoes() {
        val s = newState()
        s.onScanTapped(hasPermission = false)
        s.onPermissionResult(granted = false, permanentlyDenied = false)
        assertEquals(TotpMessage.CAMERA_DENIED, s.message)
        assertFalse(s.cameraBlocked)
        assertFalse(s.cameraOpen)
        s.onScanTapped(hasPermission = false)
        s.onPermissionResult(granted = false, permanentlyDenied = true)
        assertTrue(s.cameraBlocked)
    }

    @Test
    fun comPermissaoAbreDireto() {
        val s = newState()
        assertEquals(TotpScanStep.OPEN_CAMERA, s.onScanTapped(hasPermission = true))
        assertTrue(s.cameraOpen)
        s.closeCamera()
        assertFalse(s.cameraOpen)
    }

    @Test
    fun qrQueNaoETotpAvisaEContinuaLendo() {
        val s = newState()
        s.onScanTapped(hasPermission = true)
        assertEquals(TotpLinkResult.Invalid, s.onQrDecoded("https://example.com/promo"))
        assertEquals(TotpMessage.QR_NOT_TOTP, s.message)
        assertTrue("câmera continua aberta", s.cameraOpen)
        assertEquals(TotpLinkResult.Hotp, s.onQrDecoded("otpauth://hotp/X?secret=$secret"))
        assertTrue(s.cameraOpen)
    }

    @Test
    fun qrTotpPreencheEFechaACamera() {
        val s = newState()
        s.onScanTapped(hasPermission = true)
        val r = s.onQrDecoded("otpauth://totp/Acme:ana@example.com?secret=$secret&issuer=Acme")
        assertTrue(r is TotpLinkResult.Applied)
        assertFalse(s.cameraOpen)
        assertEquals(secret, s.secret.text.toString())
        assertNull("câmera fechada ignora quadros atrasados", s.onQrDecoded("otpauth://totp/Y?secret=$secret"))
    }

    // ------------------------------------------------------------ editar (F5-08 item 6)

    @Test
    fun edicaoComTotpMantemSemMudar() {
        val s = editState()
        assertEquals(TotpEditorMode.CURRENT, s.mode)
        assertEquals(TotpChange.Keep, s.change)
        assertTrue(s.valid)
        assertFalse(s.dirty)
        assertFalse(s.editing)
    }

    @Test
    fun substituirExigeNovoSegredoECancelarVolta() {
        val s = editState()
        s.startReplace()
        assertEquals(TotpEditorMode.REPLACING, s.mode)
        assertEquals("", s.secret.text.toString())
        assertFalse("substituir sem segredo não salva", s.valid)
        assertTrue(s.dirty)
        s.type(secret)
        assertTrue(s.valid)
        assertEquals(secret, (s.change as TotpChange.Replace).totp.secretKey)
        s.cancelReplace()
        assertEquals(TotpEditorMode.CURRENT, s.mode)
        assertEquals(TotpChange.Keep, s.change)
        assertEquals("", s.secret.text.toString())
    }

    @Test
    fun removerViraRemoveEDesfazerVolta() {
        val s = editState(canRemove = true)
        s.remove()
        assertEquals(TotpEditorMode.REMOVED, s.mode)
        assertEquals(TotpChange.Remove, s.change)
        assertTrue(s.valid)
        assertTrue(s.dirty)
        s.undoRemove()
        assertEquals(TotpChange.Keep, s.change)
    }

    @Test
    fun soTotpNaoRemove() {
        val s = editState(canRemove = false)
        s.remove()
        assertEquals(TotpEditorMode.CURRENT, s.mode)
        assertEquals(TotpChange.Keep, s.change)
    }

    @Test
    fun clearApagaOQueFoiDigitadoEVoltaAoInicio() {
        val s = editState()
        s.startReplace()
        s.type(secret)
        s.chooseAlgorithm(TotpAlgorithm.SHA256)
        s.clear()
        assertEquals(TotpEditorMode.CURRENT, s.mode)
        assertEquals("", s.secret.text.toString())
        assertEquals(TotpAlgorithm.SHA1, s.algorithm)
        assertFalse(s.dirty)
        assertFalse(s.toString().contains(secret))
    }

    // ------------------------------------------------------------ prévia (F5-08 item 4)

    @Test
    fun previaComSegredoValidoEVirarDeJanela() = runTest {
        fake.preview = TotpCode("", "654321", 6, 30, 12, null)
        val s = newState()
        s.refreshPreview(fake, nowMillis = 0)
        assertNull("sem segredo, sem prévia", s.preview)
        assertFalse(fake.calls.contains("totpPreview"))

        s.type(secret)
        val t0 = 1_000_000_000L * 1000 // instante fixo (relógio falso)
        s.refreshPreview(fake, t0)
        assertEquals("654321", s.preview?.code)
        assertNull(s.previewError)
        assertFalse(s.previewExpired(t0 + 1_000))
        assertTrue("passou da janela de 30 s", s.previewExpired(t0 + 31_000))
    }

    @Test
    fun previaComErroMostraErroEDadosMudandoDescartam() = runTest {
        fake.readErrors["totpPreview"] = error(ErrorKind.TOTP_INVALID)
        val s = newState()
        s.type(secret)
        s.refreshPreview(fake, 0)
        assertNull(s.preview)
        assertEquals(ErrorKind.TOTP_INVALID, s.previewError?.kind)

        fake.readErrors.clear()
        s.type("JBSW1") // inválido: a prévia some
        s.refreshPreview(fake, 0)
        assertNull(s.preview)
        assertNull(s.previewError)
    }
}
