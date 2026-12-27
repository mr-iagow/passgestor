package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.classify
import app.passgestor.security.MetadataKeyFingerprint
import app.passgestor.security.MetadataTrustWrite
import app.passgestor.security.Vault
import app.passgestor.security.VaultResult
import app.passgestor.ui.UiError
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Fase 5 (F5-17, decisão 11, contrato 11.3): confirmar a chave de metadados no primeiro uso e
// recusar se mudar. O diálogo "Confirmar a chave de metadados" é renderizado pelo MainShell a
// partir de [MetadataKeyController.dialog]; Ajustes > Segurança > "Chave de metadados" usa
// [MetadataKeyController.settings]. Confiar não é escrita no servidor: não grava atividade.

/** Resultado da conferência da chave de metadados antes de criar ou editar. */
sealed interface MetadataKeyCheck {
    /** Confiada (agora ou antes): pode gravar. */
    data object Ready : MetadataKeyCheck
    /** O usuário tocou "Cancelar" no diálogo: nada gravado, formulário continua, sem atividade. */
    data object Cancelled : MetadataKeyCheck
    /** Chave do servidor diferente da confiada: nada gravado; trocar só por Ajustes. */
    data class Changed(val current: String, val trusted: String) : MetadataKeyCheck
    /** A conta não tem a chave (METADATA_KEY_UNAVAILABLE). */
    data object Unavailable : MetadataKeyCheck
    /** Outro erro ao consultar (rede, sessão): [error] para a tela; SESSION_EXPIRED já foi tratado. */
    data class Failed(val error: app.passgestor.ui.UiError) : MetadataKeyCheck
}

/**
 * Chamado pelo formulário (A) antes de criar ou editar. Sem impressão guardada no cofre:
 * mostra o diálogo e espera "Confiar"/"Cancelar"; ao confiar guarda no cofre (dev-seguranca-app)
 * e entrega ao núcleo (`gateway.trustMetadataKey`). Com impressão guardada e igual: Ready sem
 * diálogo. Diferente: Changed (sem diálogo de troca; isso é só em Ajustes, com a digital).
 */
fun interface MetadataKeyGate {
    suspend fun ensureTrusted(): MetadataKeyCheck
}

/** O que o gate usa do cofre (dev-seguranca-app). Falso nos testes. */
interface MetadataKeyVault {
    /** Ok(null) = ainda não confirmada; Error = falha momentânea (não é "não confirmada"). */
    suspend fun trusted(): VaultResult<String?>

    /** "Confiar" no diálogo da primeira escrita: sem a digital (o modo já foi ligado com ela). */
    suspend fun trustFirstUse(fingerprint: String): MetadataTrustWrite

    /** Ajustes > "Confiar na nova chave": pede a digital e troca. */
    suspend fun replace(activity: FragmentActivity, fingerprint: String): VaultResult<Unit>
}

/** [MetadataKeyVault] sobre o [Vault] real (montado em PassGestorContent). */
class VaultMetadataKeys(private val vault: Vault) : MetadataKeyVault {
    override suspend fun trusted(): VaultResult<String?> = vault.trustedMetadataKey()
    override suspend fun trustFirstUse(fingerprint: String): MetadataTrustWrite =
        vault.trustMetadataKeyFirstUse(fingerprint)
    override suspend fun replace(activity: FragmentActivity, fingerprint: String): VaultResult<Unit> =
        vault.replaceTrustedMetadataKey(activity, fingerprint)
}

/** Impressão confiada guardada no cofre, como Ajustes mostra (F5-17 item 7). */
@Immutable
sealed interface SavedMetadataKey {
    data object Loading : SavedMetadataKey
    /** "Ainda não confirmada". */
    data object None : SavedMetadataKey
    data class Trusted(val fingerprint: String) : SavedMetadataKey
    /** Cofre indisponível agora (não é "não confirmada"). */
    data object Failed : SavedMetadataKey
}

/** Aviso curto de Ajustes > "Chave de metadados", mostrado uma vez e consumido. */
enum class MetadataKeyNotice {
    /** "Confiar na nova chave" concluído. */
    REPLACED,

    /** Muitas tentativas de biometria. */
    TOO_MANY_ATTEMPTS,

    /** Biometria indisponível, cofre sem conta ou erro ao gravar. */
    FAILED,
}

@Immutable
data class MetadataKeySettingsState(
    val saved: SavedMetadataKey = SavedMetadataKey.Loading,
    /** Impressão da chave de metadados atual do servidor (`metadataKeyInfo`, só leitura). */
    val current: Loadable<String> = Loadable(),
    /** Prompt da digital aberto ou troca em andamento. */
    val replacing: Boolean = false,
    val notice: MetadataKeyNotice? = null,
) {
    /** A chave do servidor é outra que a confiada: "Confiar na nova chave" (F5-17 item 5). */
    val changed: Boolean
        get() {
            val s = saved as? SavedMetadataKey.Trusted ?: return false
            val c = current.data ?: return false
            return !MetadataKeyFingerprint.same(s.fingerprint, c)
        }

    val canReplace: Boolean get() = changed && !replacing
}

/**
 * Implementação do [MetadataKeyGate] e estado de Ajustes > "Chave de metadados". Vive no store
 * do MainShell: some no bloqueio, no logoff e na sessão expirada; um diálogo pendente é
 * cancelado (nada gravado).
 *
 * @param onSessionExpired SESSION_EXPIRED numa consulta: o MainShell vai ao Desbloqueio (C5).
 * @param scope teste: escopo com o dispatcher de teste. O gateway já roda fora da thread principal.
 */
class MetadataKeyController(
    private val gateway: PassboltGateway,
    private val vault: MetadataKeyVault,
    private val onSessionExpired: () -> Unit,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope), MetadataKeyGate {

    private val _dialog = MutableStateFlow<String?>(null)

    /** Impressão (normalizada) a confirmar no diálogo de F5-17; null = sem diálogo. */
    val dialog: StateFlow<String?> = _dialog.asStateFlow()

    private val _settings = MutableStateFlow(MetadataKeySettingsState())
    val settings: StateFlow<MetadataKeySettingsState> = _settings.asStateFlow()

    private var pending: CompletableDeferred<Boolean>? = null

    /** Uma conferência por vez (um único diálogo, C28: uma ação de senha por vez). */
    private val gateMutex = Mutex()

    private var delivered = false

    override fun onCleared() {
        pending?.complete(false)
        pending = null
        _dialog.value = null
    }

    // ------------------------------------------------------------ início da sessão (F5-17 item 4)

    /**
     * No início de cada sessão: entrega ao núcleo a impressão guardada no cofre
     * (`trustMetadataKey(saved ?: "")`). Uma vez por sessão (o controller é do store da sessão).
     */
    fun deliverSaved() {
        if (delivered) return
        delivered = true
        viewModelScope.launch {
            val saved = readSaved()
            val fp = (saved as? SavedMetadataKey.Trusted)?.fingerprint.orEmpty()
            deliver(fp)
        }
    }

    // ------------------------------------------------------------ gate (formulário de A)

    override suspend fun ensureTrusted(): MetadataKeyCheck = gateMutex.withLock { check() }

    private suspend fun check(): MetadataKeyCheck {
        val saved = when (val s = readSaved()) {
            is SavedMetadataKey.Trusted -> s.fingerprint
            SavedMetadataKey.None -> null
            else -> return MetadataKeyCheck.Failed(UiError(ErrorKind.UNKNOWN))
        }
        val info = try {
            gateway.metadataKeyInfo()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = classify(e)
            return when (err.kind) {
                ErrorKind.METADATA_KEY_UNAVAILABLE -> MetadataKeyCheck.Unavailable
                ErrorKind.SESSION_EXPIRED -> {
                    runCatching { onSessionExpired() }
                    MetadataKeyCheck.Failed(UiError.from(err))
                }
                else -> MetadataKeyCheck.Failed(UiError.from(err))
            }
        }
        val current = MetadataKeyFingerprint.normalize(info.fingerprint)
            ?: return MetadataKeyCheck.Failed(UiError(ErrorKind.UNKNOWN))
        _settings.update { it.copy(current = Loadable(current)) }

        if (saved != null) {
            if (!MetadataKeyFingerprint.same(saved, current)) return MetadataKeyCheck.Changed(current, saved)
            // Mesma chave: garante que o núcleo também a tem (a entrega do início pode ter falhado).
            if (!info.trusted) deliver(saved)?.let { return MetadataKeyCheck.Failed(it) }
            return MetadataKeyCheck.Ready
        }

        // Primeira escrita sem impressão guardada (F5-17 itens 1 a 3).
        if (!askUser(current)) return MetadataKeyCheck.Cancelled
        return when (vault.trustFirstUse(current)) {
            MetadataTrustWrite.SAVED -> {
                _settings.update { it.copy(saved = SavedMetadataKey.Trusted(current)) }
                deliver(current)?.let { MetadataKeyCheck.Failed(it) } ?: MetadataKeyCheck.Ready
            }
            MetadataTrustWrite.DIFFERENT_ALREADY_TRUSTED -> when (val again = readSaved()) {
                is SavedMetadataKey.Trusted -> MetadataKeyCheck.Changed(current, again.fingerprint)
                else -> MetadataKeyCheck.Failed(UiError(ErrorKind.UNKNOWN))
            }
            MetadataTrustWrite.INVALID,
            MetadataTrustWrite.NO_ACCOUNT,
            MetadataTrustWrite.ERROR,
            -> MetadataKeyCheck.Failed(UiError(ErrorKind.UNKNOWN))
        }
    }

    private suspend fun askUser(fingerprint: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        pending = answer
        _dialog.value = fingerprint
        return try {
            answer.await()
        } finally {
            if (pending === answer) pending = null
            _dialog.value = null
        }
    }

    /** "Confiar" no diálogo. */
    fun onTrust() {
        pending?.complete(true)
    }

    /** "Cancelar" no diálogo, toque fora, modo desligado: nada gravado, sem atividade. */
    fun onCancel() {
        pending?.complete(false)
    }

    // ------------------------------------------------------------ Ajustes (F5-17 itens 5 e 7)

    /** Ao abrir Ajustes ou a tela da chave: cofre e chave atual (consulta com o modo desligado). */
    fun openSettings(withServer: Boolean) {
        viewModelScope.launch { readSaved() }
        if (withServer) refreshCurrent()
    }

    /** "Tentar novamente" da chave atual do servidor. */
    fun refreshCurrent() {
        if (_settings.value.current.loading) return
        _settings.update { it.copy(current = it.current.copy(loading = true, error = null)) }
        viewModelScope.launch {
            try {
                val info = gateway.metadataKeyInfo()
                val fp = MetadataKeyFingerprint.normalize(info.fingerprint)
                _settings.update {
                    it.copy(
                        current = if (fp != null) Loadable(fp) else Loadable(error = UiError(ErrorKind.UNKNOWN)),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = classify(e)
                if (err.kind == ErrorKind.SESSION_EXPIRED) runCatching { onSessionExpired() }
                _settings.update { it.copy(current = Loadable(error = UiError.from(err))) }
            }
        }
    }

    /**
     * "Confiar na nova chave" (F5-17 item 5): [confirm] pede a digital e grava no cofre
     * (`Vault.replaceTrustedMetadataKey`). Só com Ok a nova impressão vai ao núcleo.
     */
    fun replace(confirm: suspend (fingerprint: String) -> VaultResult<Unit>) {
        val s = _settings.value
        if (!s.canReplace) return
        val current = s.current.data ?: return
        _settings.update { it.copy(replacing = true, notice = null) }
        viewModelScope.launch {
            val result = try {
                confirm(current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                VaultResult.Error
            }
            when (result) {
                is VaultResult.Ok -> {
                    _settings.update { it.copy(saved = SavedMetadataKey.Trusted(current)) }
                    deliver(current)
                    notice(MetadataKeyNotice.REPLACED)
                }
                VaultResult.Cancelled -> Unit
                VaultResult.TooManyFailures, VaultResult.LockedOut -> notice(MetadataKeyNotice.TOO_MANY_ATTEMPTS)
                VaultResult.Invalidated, VaultResult.NoAccount, VaultResult.Error -> notice(MetadataKeyNotice.FAILED)
            }
            _settings.update { it.copy(replacing = false) }
        }
    }

    fun consumeNotice() {
        _settings.update { it.copy(notice = null) }
    }

    // ------------------------------------------------------------ apoio

    private suspend fun readSaved(): SavedMetadataKey {
        val saved = try {
            when (val r = vault.trusted()) {
                is VaultResult.Ok -> r.value?.let(MetadataKeyFingerprint::normalize)
                    ?.let { SavedMetadataKey.Trusted(it) } ?: SavedMetadataKey.None
                else -> SavedMetadataKey.Failed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SavedMetadataKey.Failed
        }
        _settings.update { it.copy(saved = saved) }
        return saved
    }

    /** Entrega [fingerprint] ao núcleo; devolve o erro (SESSION_EXPIRED já tratado) ou null. */
    private suspend fun deliver(fingerprint: String): UiError? = try {
        gateway.trustMetadataKey(fingerprint)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val err = classify(e)
        if (err.kind == ErrorKind.SESSION_EXPIRED) runCatching { onSessionExpired() }
        UiError.from(err)
    }

    private fun notice(n: MetadataKeyNotice) {
        _settings.update { it.copy(notice = n) }
    }
}
