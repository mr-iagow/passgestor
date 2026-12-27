package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.Permission
import app.passgestor.data.SecretData
import app.passgestor.data.TotpCode
import app.passgestor.data.classify
import app.passgestor.security.RevealedSecretHolder
import app.passgestor.security.RevealedSecrets
import app.passgestor.security.SecureClipboard
import app.passgestor.ui.UiError
import app.passgestor.ui.main.Loadable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Parte do segredo que a tela mostra ou copia. */
enum class SecretPart { PASSWORD, NOTES, FIELDS }

/** O que foi copiado: decide a mensagem (F4-04 itens 4 e 5). */
enum class CopyKind { PASSWORD, CODE, NOTES, FIELD, USERNAME, URL, EMPTY }

/** Botão que está decifrando (C1: só ele fica carregando; os outros de segredo, desabilitados). */
@Immutable
data class SecretBusy(val part: SecretPart, val copy: Boolean, val fieldIndex: Int = -1)

/**
 * Estado do Detalhe que não é segredo. O segredo decifrado fica só no [RevealedSecretHolder]
 * (F4-04 item 6); aqui ficam apenas as marcas do que está visível. `toString` não tem segredo
 * nem código (o [TotpCode] já é mascarado).
 */
@Immutable
data class PasswordDetailState(
    val permissions: Loadable<List<Permission>> = Loadable(),
    val totp: Loadable<TotpCode> = Loadable(),
    /** Partes reveladas na tela; o texto vem de [PasswordDetailViewModel.secret]. */
    val revealed: Set<SecretPart> = emptySet(),
    /** Campos extras com o valor visível (índices). */
    val revealedFields: Set<Int> = emptySet(),
    val busy: SecretBusy? = null,
    /** Erro de "Mostrar"/"Copiar", mostrado só na seção do segredo. */
    val secretError: UiError? = null,
    /** Seção em que o [secretError] aparece (a do botão tocado). */
    val secretErrorPart: SecretPart? = null,
    /** O item sumiu (C21) em alguma chamada desta tela. */
    val gone: Boolean = false,
    /** Mensagem de cópia a mostrar uma vez ([PasswordDetailViewModel.consumeMessage]). */
    val message: CopyKind? = null,
)

/**
 * Detalhe de um item (F4-08 a F4-10, F4-13). Um por item, no store do MainShell.
 *
 * - "Quem tem acesso" e o código TOTP carregam em [start] (ao abrir); o segredo nunca (C18).
 * - "Mostrar"/"Copiar": uma chamada a `getSecret` enquanto o Detalhe está aberto (F4-09 item 3),
 *   guardada em [holder]; [leave] e [onCleared] descartam (sair, bloqueio, sessão expirada).
 * - `RESOURCE_GONE`: mensagem C21 e `repo.onResourceGone()` (recarrega a lista);
 *   `SESSION_EXPIRED`: descarta e `repo.reportSessionExpired()` (C20).
 *
 * @param onResourceGone e [onSessionExpired]: em produção, `repo.onResourceGone` e
 *   `repo.reportSessionExpired`.
 */
class PasswordDetailViewModel(
    private val resourceId: String,
    private val gateway: PassboltGateway,
    private val clipboard: SecureClipboard,
    private val onResourceGone: () -> Unit,
    private val onSessionExpired: () -> Unit,
    private val holder: RevealedSecretHolder = RevealedSecrets.newHolder(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(PasswordDetailState())
    val state: StateFlow<PasswordDetailState> = _state.asStateFlow()

    private var secretJob: Job? = null
    private var totpJob: Job? = null
    private var permissionsJob: Job? = null
    private var expired = false

    /** Segredo revelado deste item (só memória), ou null se não foi decifrado ou foi descartado. */
    fun secret(): SecretData? = holder.get(resourceId)

    /** `modified` do item da última abertura (Fase 5: muda depois de uma escrita). */
    private var version: String? = null

    /**
     * Ao abrir o Detalhe: "Quem tem acesso" (se ainda não veio) e o código TOTP do item
     * ([hasTotp], C18: calculado ao abrir).
     *
     * Fase 5 (C26): [reloadPermissions] recarrega "Quem tem acesso" mesmo se já veio (ao voltar
     * de Compartilhar ou Editar, com alterações ligadas). [version] (`Resource.modified`): se
     * mudou desde a última abertura, o segredo revelado e o código antigos saem e são buscados
     * de novo só por toque (segredo) ou já (código).
     */
    fun start(hasTotp: Boolean, reloadPermissions: Boolean = false, version: String = "") {
        if (expired) return
        val changed = version.isNotEmpty() && this.version != null && this.version != version
        if (version.isNotEmpty()) this.version = version
        if (changed) {
            secretJob?.cancel()
            totpJob?.cancel()
            secretJob = null
            totpJob = null
            holder.clear()
            _state.update {
                it.copy(totp = Loadable(), revealed = emptySet(), revealedFields = emptySet(), busy = null, secretError = null, secretErrorPart = null)
            }
        }
        val p = _state.value.permissions
        if (!p.loading && (p.data == null || reloadPermissions || changed)) loadPermissions()
        if (hasTotp && _state.value.totp.data == null && totpJob?.isActive != true) loadTotp()
    }

    fun retryPermissions() {
        if (expired || _state.value.permissions.loading) return
        loadPermissions()
    }

    private fun loadPermissions() {
        _state.update { it.copy(permissions = it.permissions.copy(loading = true, error = null)) }
        permissionsJob = viewModelScope.launch {
            try {
                val list = sortPermissions(gateway.resourcePermissions(resourceId))
                _state.update { it.copy(permissions = Loadable(list)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = UiError.from(classify(e))
                if (handleFatal(err)) return@launch
                _state.update { it.copy(permissions = it.permissions.copy(loading = false, error = err)) }
            }
        }
    }

    /** Código TOTP: ao abrir, ao zerar a contagem ([TotpCodeView] chama) e em "Tentar novamente". */
    fun loadTotp() {
        if (expired || totpJob?.isActive == true) return
        _state.update { it.copy(totp = it.totp.copy(loading = true, error = null)) }
        totpJob = viewModelScope.launch {
            try {
                val code = gateway.totpCode(resourceId)
                _state.update { it.copy(totp = Loadable(code)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = UiError.from(classify(e))
                if (handleFatal(err)) return@launch
                // Código antigo não fica na tela como se valesse (C4).
                _state.update { it.copy(totp = Loadable(error = err)) }
            }
        }
    }

    /** "Mostrar"/"Ocultar" de senha ou notas (F4-09 item 1). */
    fun toggle(part: SecretPart) {
        val s = _state.value
        if (part in s.revealed) {
            _state.update { it.copy(revealed = it.revealed - part, revealedFields = if (part == SecretPart.FIELDS) emptySet() else it.revealedFields) }
            return
        }
        withSecret(SecretBusy(part, copy = false)) {
            _state.update { it.copy(revealed = it.revealed + part) }
        }
    }

    /** "Mostrar"/"Ocultar" do valor de um campo extra (o segredo já foi decifrado com a seção). */
    fun toggleField(index: Int) {
        _state.update {
            val now = if (index in it.revealedFields) it.revealedFields - index else it.revealedFields + index
            it.copy(revealedFields = now)
        }
    }

    /** "Copiar" (F4-09 item 2): decifra se ainda não foi e copia como sensível, sem mostrar. */
    fun copy(part: SecretPart, fieldIndex: Int = -1) {
        withSecret(SecretBusy(part, copy = true, fieldIndex)) { secret ->
            val (text, kind) = when (part) {
                SecretPart.PASSWORD -> secret.password to CopyKind.PASSWORD
                SecretPart.NOTES -> secret.description to CopyKind.NOTES
                SecretPart.FIELDS -> secret.customFields.getOrNull(fieldIndex)?.value.orEmpty() to CopyKind.FIELD
            }
            copySensitive(text, kind)
        }
    }

    /** Copiar o código TOTP (F4-10 item 3). */
    fun copyCode() {
        val code = _state.value.totp.data ?: return
        if (!code.showable) return
        copySensitive(code.code, CopyKind.CODE)
    }

    /** Usuário e URL: cópia normal, sem limpeza (decisão 5 do usuário). */
    fun copyPlain(text: String, kind: CopyKind) {
        if (text.isBlank()) {
            _state.update { it.copy(message = CopyKind.EMPTY) }
            return
        }
        clipboard.copyPlain(CLIP_LABEL, text)
        if (!clipboard.systemShowsCopyConfirmation) _state.update { it.copy(message = kind) }
    }

    private fun copySensitive(text: String, kind: CopyKind) {
        if (text.isEmpty()) {
            _state.update { it.copy(message = CopyKind.EMPTY) }
            return
        }
        clipboard.copySensitive(CLIP_LABEL, text)
        // Android 13 ou mais novo já confirma a cópia: o app não repete (F4-04 item 4).
        if (!clipboard.systemShowsCopyConfirmation) _state.update { it.copy(message = kind) }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    /**
     * Usa o segredo já decifrado ou faz **uma** chamada a `getSecret`. Toque durante a chamada
     * é ignorado (C1); depois do erro, o próximo toque tenta de novo.
     */
    private fun withSecret(busy: SecretBusy, action: (SecretData) -> Unit) {
        if (expired || secretJob?.isActive == true) return
        holder.get(resourceId)?.let {
            _state.update { s -> s.copy(secretError = null) }
            action(it)
            return
        }
        _state.update { it.copy(busy = busy, secretError = null) }
        secretJob = viewModelScope.launch {
            try {
                val secret = gateway.getSecret(resourceId)
                holder.put(resourceId, secret)
                _state.update { it.copy(busy = null) }
                action(secret)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = UiError.from(classify(e))
                if (handleFatal(err)) return@launch
                _state.update { it.copy(busy = null, secretError = err, secretErrorPart = busy.part) }
            }
        }
    }

    /**
     * Sessão expirada: descarta tudo e avisa o MainShell (C20). Item indisponível: marca
     * [PasswordDetailState.gone], descarta o segredo e recarrega a lista (C21). Devolve true
     * na sessão expirada (a tela não mostra o erro: vai ao Desbloqueio).
     */
    private fun handleFatal(err: UiError): Boolean {
        when (err.kind) {
            ErrorKind.SESSION_EXPIRED -> {
                expired = true
                discard()
                _state.value = PasswordDetailState()
                runCatching { onSessionExpired() }
                return true
            }
            ErrorKind.RESOURCE_GONE -> {
                holder.clear()
                val first = !_state.value.gone
                _state.update { it.copy(gone = true, revealed = emptySet(), revealedFields = emptySet()) }
                if (first) runCatching { onResourceGone() }
            }
            else -> Unit
        }
        return false
    }

    /**
     * Saiu do Detalhe (F4-09 item 3): descarta o segredo e o código; ao voltar, tudo oculto e
     * o próximo toque decifra de novo. "Quem tem acesso" fica (não é segredo).
     */
    fun leave() {
        discard()
        _state.update {
            it.copy(
                totp = Loadable(),
                revealed = emptySet(),
                revealedFields = emptySet(),
                busy = null,
                secretError = null,
                secretErrorPart = null,
                message = null,
            )
        }
    }

    private fun discard() {
        secretJob?.cancel()
        totpJob?.cancel()
        secretJob = null
        totpJob = null
        holder.clear()
    }

    override fun onCleared() {
        permissionsJob?.cancel()
        discard()
        _state.value = PasswordDetailState()
    }

    companion object {
        /** Rótulo do ClipData: genérico, sem nome do item (outros apps podem ler o rótulo). */
        const val CLIP_LABEL = "PassGestor"
    }
}
