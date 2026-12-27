package app.passgestor.ui.totp

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.passgestor.data.PassboltGateway
import app.passgestor.data.TotpChange
import app.passgestor.data.TotpCode
import app.passgestor.data.TotpInfo
import app.passgestor.data.TotpInput
import app.passgestor.data.classify
import app.passgestor.security.Base32Secret
import app.passgestor.security.OtpAuthError
import app.passgestor.security.OtpAuthLink
import app.passgestor.security.OtpAuthParser
import app.passgestor.security.OtpAuthResult
import app.passgestor.security.SecretCheck
import app.passgestor.security.TotpAlgorithm
import app.passgestor.security.setSecret
import app.passgestor.security.wipe
import app.passgestor.ui.UiError
import kotlin.coroutines.cancellation.CancellationException

// Fase 5 (F5-08, contrato 11.4): seção TOTP do formulário (Ler QR com câmera pedida só ao tocar,
// Colar link, Segredo, Avançado, prévia). O formulário (A) cria o estado no próprio ViewModel e o
// passa para o composable. Nada daqui vai para estado salvo, log, atividade ou registro.

/** Em que pé está a seção. */
enum class TotpEditorMode {
    /** Item novo (ou item Senha ganhando TOTP): campos visíveis. */
    NEW,

    /** Edição com TOTP configurado: "TOTP configurado · SHA1 · 6 dígitos · 30 s" (F5-08 item 6). */
    CURRENT,

    /** "Substituir": campos vazios, mesmos três caminhos. */
    REPLACING,

    /** "Remover TOTP" confirmado: o item vira Senha ao salvar. */
    REMOVED,
}

/** Aviso da seção (nunca repete o link nem o segredo). */
enum class TotpMessage {
    /** `otpauth://hotp`: "Códigos por contador (HOTP) não são suportados." */
    HOTP,

    /** "Link TOTP inválido." */
    LINK_INVALID,

    /** QR com outro conteúdo: "Este QR não é de um código TOTP." */
    QR_NOT_TOTP,

    /** "Sem acesso à câmera. Cole o link ou digite o segredo." */
    CAMERA_DENIED,

    /** A câmera não abriu. */
    CAMERA_ERROR,

    /** "Colar link" sem texto na área de transferência. */
    CLIPBOARD_EMPTY,
}

/** Resultado de ler um link (colado, digitado no campo Segredo ou do QR). */
sealed interface TotpLinkResult {
    /** Campos preenchidos; o formulário aplica as sugestões só nos campos vazios (F5-08 item 2). */
    class Applied(val suggestedName: String?, val suggestedUsername: String?) : TotpLinkResult {
        override fun toString() = "Applied(***)"
    }

    data object Hotp : TotpLinkResult
    data object Invalid : TotpLinkResult
}

/** Próximo passo depois de tocar "Ler QR" (F5-08 item 5: a permissão só é pedida aqui). */
enum class TotpScanStep { REQUEST_PERMISSION, OPEN_CAMERA }

/**
 * Estado da seção TOTP (só memória; nunca rememberSaveable). [current] = TOTP já configurado no
 * item (edição; null em item novo ou sem TOTP). [canRemove] = tipo Senha + TOTP em edição.
 * [change] diz ao formulário o que gravar; [valid] false bloqueia "Salvar"; [dirty] alimenta C27.
 */
@Stable
class TotpEditorState(
    val current: TotpInfo?,
    val canRemove: Boolean,
    /** true no tipo "Só TOTP" novo e em "Senha + TOTP" novo: segredo exigido para salvar. */
    val required: Boolean,
    /** Nome do item para "Remover o TOTP de <nome>?" ("" = "deste item"). */
    val itemName: String = "",
) {
    private val initialMode = if (current != null) TotpEditorMode.CURRENT else TotpEditorMode.NEW

    var mode: TotpEditorMode by mutableStateOf(initialMode)
        private set

    /** Segredo base32 (C24: campo secreto; o valor vive só aqui). Aceita também o link colado. */
    val secret: TextFieldState = TextFieldState()

    var algorithm: TotpAlgorithm by mutableStateOf(TotpAlgorithm.SHA1)
        private set
    var digits: Int by mutableIntStateOf(OtpAuthLink.DEFAULT_DIGITS)
        private set
    var periodText: String by mutableStateOf(OtpAuthLink.DEFAULT_PERIOD.toString())
        private set
    var advancedOpen: Boolean by mutableStateOf(false)

    var message: TotpMessage? by mutableStateOf(null)
        private set

    /** Câmera aberta (some no bloqueio e em segundo plano: a tela fecha). */
    var cameraOpen: Boolean by mutableStateOf(false)
        private set

    /** Permissão negada de vez: "Abrir configurações do app". */
    var cameraBlocked: Boolean by mutableStateOf(false)
        private set

    /** Prévia do código (F5-08 item 4); não copiável. */
    var preview: TotpCode? by mutableStateOf(null)
        private set
    var previewError: UiError? by mutableStateOf(null)
        private set

    /** Janela TOTP da prévia mostrada (para buscar de novo quando ela vira). */
    var previewWindow: Long = -1L
        private set

    /** Muda a cada alteração dos dados (a tela refaz a prévia). */
    var inputVersion: Int by mutableIntStateOf(0)
        private set

    val editing: Boolean get() = mode == TotpEditorMode.NEW || mode == TotpEditorMode.REPLACING

    val secretCheck: SecretCheck get() = Base32Secret.check(secret.text)

    /** Período digitado, se válido (limites iguais aos do núcleo). */
    val period: Int?
        get() = periodText.trim().toIntOrNull()?.takeIf { it in OtpAuthLink.MIN_PERIOD..OtpAuthLink.MAX_PERIOD }

    private val secretRequired: Boolean get() = required || mode == TotpEditorMode.REPLACING

    val change: TotpChange
        get() = when (mode) {
            TotpEditorMode.CURRENT -> TotpChange.Keep
            TotpEditorMode.REMOVED -> TotpChange.Remove
            TotpEditorMode.NEW, TotpEditorMode.REPLACING -> buildInput()?.let { TotpChange.Replace(it) } ?: TotpChange.Keep
        }

    val valid: Boolean
        get() {
            if (!editing) return true
            return when (secretCheck) {
                SecretCheck.EMPTY -> !secretRequired
                SecretCheck.INVALID -> false
                SecretCheck.SHORT, SecretCheck.OK -> period != null
            }
        }

    val dirty: Boolean
        get() = when (mode) {
            TotpEditorMode.CURRENT -> false
            TotpEditorMode.REMOVED, TotpEditorMode.REPLACING -> true
            TotpEditorMode.NEW -> secret.text.isNotEmpty() || algorithm != TotpAlgorithm.SHA1 ||
                digits != OtpAuthLink.DEFAULT_DIGITS || periodText.trim() != OtpAuthLink.DEFAULT_PERIOD.toString()
        }

    /** Apaga o que foi digitado/lido (bloqueio, descartar, depois de salvar). */
    fun clear() {
        wipeInputs()
        mode = initialMode
        message = null
        cameraOpen = false
        cameraBlocked = false
        advancedOpen = false
        inputVersion++
    }

    private fun wipeInputs() {
        secret.wipe()
        algorithm = TotpAlgorithm.SHA1
        digits = OtpAuthLink.DEFAULT_DIGITS
        periodText = OtpAuthLink.DEFAULT_PERIOD.toString()
        preview = null
        previewError = null
        previewWindow = -1L
    }

    /** TOTP a gravar; null se o segredo ou o período não servem. */
    fun buildInput(): TotpInput? {
        if (!editing) return null
        val p = period ?: return null
        val normalized = Base32Secret.normalize(secret.text) ?: return null
        return TotpInput(normalized, algorithm.wire, digits, p)
    }

    // ------------------------------------------------------------ edição (F5-08 item 6)

    fun startReplace() {
        if (mode != TotpEditorMode.CURRENT) return
        wipeInputs()
        message = null
        mode = TotpEditorMode.REPLACING
        inputVersion++
    }

    /** "Manter o TOTP atual": sai da substituição sem gravar nada novo. */
    fun cancelReplace() {
        if (mode != TotpEditorMode.REPLACING) return
        wipeInputs()
        message = null
        cameraOpen = false
        mode = TotpEditorMode.CURRENT
        inputVersion++
    }

    /** Depois da confirmação "Remover o TOTP de <nome>?". Só em Senha + TOTP ([canRemove]). */
    fun remove() {
        if (!canRemove || current == null || mode == TotpEditorMode.REMOVED) return
        wipeInputs()
        message = null
        cameraOpen = false
        mode = TotpEditorMode.REMOVED
        inputVersion++
    }

    fun undoRemove() {
        if (mode != TotpEditorMode.REMOVED) return
        mode = TotpEditorMode.CURRENT
    }

    // ------------------------------------------------------------ campos

    fun chooseAlgorithm(value: TotpAlgorithm) {
        if (!editing || value == algorithm) return
        algorithm = value
        inputVersion++
    }

    fun chooseDigits(value: Int) {
        if (!editing || value !in OtpAuthLink.MIN_DIGITS..OtpAuthLink.MAX_DIGITS || value == digits) return
        digits = value
        inputVersion++
    }

    fun changePeriod(value: String) {
        if (!editing) return
        val clean = value.filter { it.isDigit() }.take(5)
        if (clean == periodText) return
        periodText = clean
        inputVersion++
    }

    /**
     * O campo Segredo mudou (digitado ou colado). Um link `otpauth://` colado nele é lido e o
     * texto do link sai do campo (F5-08 item 2). Devolve o resultado do link, se era um.
     */
    fun onSecretEdited(): TotpLinkResult? {
        inputVersion++
        val text = secret.text
        // Campo vazio (inclusive logo depois de ler um link ruim): o aviso fica.
        if (text.isEmpty()) return null
        if (message == TotpMessage.LINK_INVALID || message == TotpMessage.HOTP || message == TotpMessage.CLIPBOARD_EMPTY) {
            message = null
        }
        if (!OtpAuthParser.looksLikeOtpAuth(text)) return null
        val parsed = OtpAuthParser.parse(text)
        secret.wipe()
        return apply(parsed, fromQr = false)
    }

    /** "Colar link": [text] vem da área de transferência (null ou vazio: aviso). */
    fun applyLink(text: CharSequence?): TotpLinkResult? {
        if (!editing) return null
        if (text.isNullOrBlank()) {
            message = TotpMessage.CLIPBOARD_EMPTY
            return null
        }
        return apply(OtpAuthParser.parse(text), fromQr = false)
    }

    private fun apply(parsed: OtpAuthResult, fromQr: Boolean): TotpLinkResult = when (parsed) {
        is OtpAuthResult.Ok -> {
            val link = parsed.link
            val chars = link.secret.toCharArray()
            secret.setSecret(chars)
            chars.fill('\u0000')
            algorithm = link.algorithm
            digits = link.digits
            periodText = link.period.toString()
            message = null
            preview = null
            previewError = null
            cameraOpen = false
            inputVersion++
            TotpLinkResult.Applied(link.suggestedName, link.suggestedUsername)
        }
        OtpAuthResult.Hotp -> {
            message = TotpMessage.HOTP
            TotpLinkResult.Hotp
        }
        is OtpAuthResult.Invalid -> {
            message = if (fromQr && parsed.reason == OtpAuthError.NOT_OTPAUTH) TotpMessage.QR_NOT_TOTP
            else TotpMessage.LINK_INVALID
            TotpLinkResult.Invalid
        }
    }

    // ------------------------------------------------------------ câmera (F5-08 item 5)

    /** Toque em "Ler QR": com a permissão, abre a câmera; sem ela, a tela pede agora (e só agora). */
    fun onScanTapped(hasPermission: Boolean): TotpScanStep {
        message = null
        return if (hasPermission) {
            cameraOpen = editing
            TotpScanStep.OPEN_CAMERA
        } else {
            TotpScanStep.REQUEST_PERMISSION
        }
    }

    /** Resposta do diálogo de permissão do sistema. */
    fun onPermissionResult(granted: Boolean, permanentlyDenied: Boolean) {
        if (granted) {
            cameraBlocked = false
            message = null
            cameraOpen = editing
        } else {
            cameraOpen = false
            cameraBlocked = permanentlyDenied
            message = TotpMessage.CAMERA_DENIED
        }
    }

    /** QR lido pela câmera: só `otpauth://totp` é aceito (e fecha a câmera). */
    fun onQrDecoded(text: CharSequence): TotpLinkResult? {
        if (!cameraOpen || !editing) return null
        return apply(OtpAuthParser.parse(text), fromQr = true)
    }

    fun onCameraError() {
        cameraOpen = false
        message = TotpMessage.CAMERA_ERROR
    }

    /** Fechar, bloqueio, segundo plano. */
    fun closeCamera() {
        cameraOpen = false
    }

    // ------------------------------------------------------------ prévia (F5-08 item 4)

    /** Calcula o código no núcleo (sem rede, sem guardar). Sem dados válidos: some. */
    suspend fun refreshPreview(gateway: PassboltGateway, nowMillis: Long) {
        val input = buildInput()
        if (input == null) {
            preview = null
            previewError = null
            previewWindow = -1L
            return
        }
        val version = inputVersion
        try {
            val code = gateway.totpPreview(input)
            if (version != inputVersion) return // os dados mudaram enquanto calculava
            preview = code
            previewError = null
            previewWindow = windowOf(nowMillis, input.period)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (version != inputVersion) return
            preview = null
            previewError = UiError.from(classify(e))
            previewWindow = -1L
        }
    }

    /** A janela de 30 s (ou do período) virou desde a última prévia. */
    fun previewExpired(nowMillis: Long): Boolean {
        val p = preview ?: return false
        if (p.period <= 0) return false
        return windowOf(nowMillis, p.period) != previewWindow
    }

    override fun toString() = "TotpEditorState(mode=$mode, ***)"

    private companion object {
        fun windowOf(nowMillis: Long, period: Int): Long =
            if (period <= 0) -1L else Math.floorDiv(Math.floorDiv(nowMillis, 1000L), period.toLong())
    }
}

/**
 * Seção TOTP. [onSuggestName]/[onSuggestUsername]: issuer e conta do link/QR; o formulário só
 * aplica se o campo estiver vazio (F5-08 item 2). [onExpectExternal]: antes de abrir as
 * configurações do app (permissão negada de vez).
 */
@Composable
fun TotpEditor(
    state: TotpEditorState,
    gateway: PassboltGateway,
    clock: () -> Long,
    onSuggestName: (String) -> Unit,
    onSuggestUsername: (String) -> Unit,
    modifier: Modifier = Modifier,
    onExpectExternal: () -> Unit = {},
): Unit = TotpEditorSection(state, gateway, clock, onSuggestName, onSuggestUsername, modifier, onExpectExternal)
