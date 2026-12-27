package app.passgestor.ui.passwords

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.PassboltGateway
import app.passgestor.data.Permission
import app.passgestor.data.Resource
import app.passgestor.data.ResourceInput
import app.passgestor.data.SecretData
import app.passgestor.data.TotpChange
import app.passgestor.data.TotpInfo
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.GeneratorOptions
import app.passgestor.security.PasswordGenerator
import app.passgestor.security.PasswordStrength
import app.passgestor.security.ResourceActivity
import app.passgestor.security.ResourceField
import app.passgestor.security.RevealedSecrets
import app.passgestor.security.setSecret
import app.passgestor.security.wipe
import app.passgestor.ui.UiError
import app.passgestor.ui.main.MetadataKeyCheck
import app.passgestor.ui.totp.TotpEditorState
import java.time.Instant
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
import app.passgestor.data.ResourceKind as FormKind

// Formulário "Nova senha" e "Editar" (F5-01, F5-02, F5-04, F5-08 via TotpEditor de B, F5-13,
// F5-14, C24, C27). Vive no store do MainShell: some no bloqueio, na sessão expirada e no logoff.
// Senha e notas ficam só nos TextFieldState deste ViewModel (C24): nunca no estado observável,
// em rememberSaveable, log, toString, erro ou atividade.

/**
 * Seção TOTP do formulário, vista pelo ViewModel. Em produção embrulha o [TotpEditorState] de
 * dev-android B ([EditorTotpPort]); testes passam um falso.
 */
interface TotpPort {
    val change: TotpChange
    val valid: Boolean
    val dirty: Boolean
    fun clear()

    /** Estado entregue ao `TotpEditor` (null nos testes). */
    val editorState: TotpEditorState?
}

class EditorTotpPort(private val state: TotpEditorState) : TotpPort {
    override val change: TotpChange get() = state.change
    override val valid: Boolean get() = state.valid
    override val dirty: Boolean get() = state.dirty
    override fun clear() = state.clear()
    override val editorState: TotpEditorState get() = state
}

/**
 * Cria a seção TOTP: [current] = TOTP já configurado (edição), [canRemove], [required],
 * [itemName] = nome do item para "Remover o TOTP de <nome>?" ("" = item novo).
 */
typealias TotpPortFactory = (current: TotpInfo?, canRemove: Boolean, required: Boolean, itemName: String) -> TotpPort

val DefaultTotpPortFactory: TotpPortFactory = { c, r, q, n -> EditorTotpPort(TotpEditorState(c, r, q, n)) }

/** Folha "Gerar senha" aberta (F5-04). A senha gerada fica fora daqui ([PasswordFormViewModel.generatedText]). */
@Immutable
data class GeneratorUi(
    val options: GeneratorOptions,
    val strength: PasswordStrength,
    /** Muda a cada senha gerada (recompõe a folha). */
    val version: Int,
)

/** Mensagem de sucesso: "Senha criada." ou "Alterações salvas.". */
enum class FormDone { CREATED, SAVED }

/**
 * Estado observável do formulário. Nenhum segredo: senha e notas estão nos [TextFieldState] do
 * ViewModel. `toString` sem valores (nome e URLs também ficam de fora).
 */
@Immutable
data class PasswordFormState(
    val mode: PasswordFormMode? = null,
    /** Editar: buscando segredo e parâmetros do TOTP (F5-02 item 1). */
    val opening: Boolean = false,
    /** Editar: falha ao abrir (o formulário não abre). */
    val openError: UiError? = null,
    /** Campos preenchidos e prontos para editar. */
    val ready: Boolean = false,
    /** Editar: item como estava ao abrir (base do "mudou?" e do CONFLICT). */
    val original: Resource? = null,
    /** Editar: tipo do item não editável pelo app (decisão 9). */
    val unsupported: Boolean = false,
    val kind: FormKind = FormKind.PASSWORD,
    val name: String = "",
    val username: String = "",
    val uris: List<String> = listOf(""),
    /** Pasta de destino ("" = raiz); só em Nova senha. */
    val folderId: String = "",
    val folderPicker: Boolean = false,
    val passwordRevealed: Boolean = false,
    /** Mexeu no campo: só então "Informe o nome."/"Informe a senha." aparecem. */
    val nameTouched: Boolean = false,
    val passwordTouched: Boolean = false,
    /** Editar: "Quem tem acesso" (aviso da recifragem); null = não veio. */
    val permissions: List<Permission>? = null,
    val generator: GeneratorUi? = null,
    /** Muda quando a seção TOTP é recriada (abrir, recarregar). */
    val totpVersion: Int = 0,
    val submitting: Boolean = false,
    val error: UiError? = null,
    val errorContext: PasswordWriteContext? = null,
    /** CONFLICT (F5-13): diálogo "Recarregar"/"Cancelar". */
    val conflict: Boolean = false,
    /** Chave de metadados diferente da confiada (F5-17 item 4). */
    val metadataChanged: MetadataKeyCheck.Changed? = null,
    /** "Recarregar" tocado: espera a lista nova para abrir de novo. */
    val reloadPending: Boolean = false,
    /** Editar: o item sumiu (excluído enquanto editava ou antes de abrir). */
    val gone: Boolean = false,
    /** Sucesso: id gravado, até a tela consumir. */
    val doneId: String? = null,
    val doneKind: FormDone? = null,
    /** Pediu "Voltar" com algo mudado (C27). */
    val confirmDiscard: Boolean = false,
) {
    override fun toString() =
        "PasswordFormState(mode=${mode?.javaClass?.simpleName}, ready=$ready, kind=$kind, submitting=$submitting, " +
            "error=${error?.kind}, conflict=$conflict, gone=$gone, done=${doneKind})"
}

class PasswordFormViewModel(
    private val clock: () -> Instant = { Instant.now() },
    private val totpFactory: TotpPortFactory = DefaultTotpPortFactory,
    private val generator: PasswordGenerator = PasswordGenerator(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(PasswordFormState())
    val state: StateFlow<PasswordFormState> = _state.asStateFlow()

    /** Campo "Senha" (C24). */
    val password = TextFieldState()

    /** Campo "Notas" (C24; dentro do segredo, decisão 5). */
    val notes = TextFieldState()

    /** Seção TOTP atual; recriada ao abrir. */
    var totp: TotpPort = totpFactory(null, false, true, "")
        private set

    /** Segredo como veio ao abrir Editar (só para saber se mudou); descartado com o formulário. */
    private var originalSecret: SecretData? = null

    /** Senha da folha "Gerar senha"; zerada ao usar, gerar outra ou fechar. */
    private var generated: CharArray? = null

    private var openJob: Job? = null

    // ------------------------------------------------------------ abrir

    /** Nova senha: preenche os padrões uma vez ([folderId] já conferido com [defaultFolderFor]). */
    fun startNew(mode: PasswordFormMode.New, folderId: String) {
        val s = _state.value
        if (s.mode == mode && s.ready) return
        wipeSecrets()
        totp = totpFactory(null, false, true, "")
        _state.value = PasswordFormState(mode = mode, ready = true, folderId = folderId, totpVersion = s.totpVersion + 1)
    }

    /**
     * Editar: chamado pela tela com o item da carga atual. Abre (busca o segredo uma vez) na
     * primeira vez e depois de "Recarregar"; outras recargas da lista não mexem no que foi digitado.
     * [listLoading]: a lista está recarregando (espera terminar).
     */
    fun bindEdit(gateway: PassboltGateway, mode: PasswordFormMode.Edit, resource: Resource?, listLoading: Boolean, onSessionExpired: () -> Unit) {
        val s = _state.value
        if (s.mode != mode) {
            wipeSecrets()
            _state.value = PasswordFormState(mode = mode, totpVersion = s.totpVersion)
        }
        val cur = _state.value
        if ((cur.ready && !cur.reloadPending) || cur.opening || cur.gone || cur.unsupported) return
        if (cur.openError != null && !cur.reloadPending) return
        if (listLoading) return
        if (resource == null || resource.id != mode.resourceId) {
            _state.update { it.copy(gone = true, reloadPending = false) }
            return
        }
        val kind = formKindOf(resource)
        if (kind == null) {
            _state.update { it.copy(unsupported = true, original = resource, reloadPending = false) }
            return
        }
        open(gateway, resource, kind, onSessionExpired)
    }

    /** "Tentar novamente" depois de falhar ao abrir. */
    fun retryOpen(gateway: PassboltGateway, resource: Resource?, onSessionExpired: () -> Unit) {
        val s = _state.value
        val mode = s.mode as? PasswordFormMode.Edit ?: return
        if (s.opening) return
        if (resource == null) {
            _state.update { it.copy(gone = true, openError = null) }
            return
        }
        val kind = formKindOf(resource) ?: return
        _state.update { it.copy(openError = null) }
        if (resource.id == mode.resourceId) open(gateway, resource, kind, onSessionExpired)
    }

    private fun open(gateway: PassboltGateway, resource: Resource, kind: FormKind, onSessionExpired: () -> Unit) {
        _state.update { it.copy(opening = true, openError = null, ready = false) }
        openJob = viewModelScope.launch {
            try {
                // Toque explícito em "Editar" (C18): uma decifragem por abertura.
                val secret = if (kind.hasPassword()) gateway.getSecret(resource.id) else null
                val info = if (kind.hasTotp()) gateway.totpInfo(resource.id) else null
                val permissions = try {
                    gateway.resourcePermissions(resource.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // Só para o aviso de recifragem; sem ela o aviso usa o texto sem número.
                }
                fill(resource, kind, secret, info, permissions)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = UiError.from(classify(e))
                when (err.kind) {
                    ErrorKind.SESSION_EXPIRED -> {
                        discardAll()
                        runCatching { onSessionExpired() }
                    }
                    ErrorKind.RESOURCE_GONE -> _state.update {
                        it.copy(opening = false, gone = true, reloadPending = false)
                    }
                    else -> _state.update { it.copy(opening = false, openError = err, reloadPending = false) }
                }
            }
        }
    }

    private fun fill(resource: Resource, kind: FormKind, secret: SecretData?, info: TotpInfo?, permissions: List<Permission>?) {
        wipeSecrets()
        originalSecret = secret
        if (secret != null) {
            putSecret(password, secret.password)
            if (kind.hasNotes()) putSecret(notes, secret.description)
        }
        val itemName = if (resource.unreadable) "" else resource.name.trim()
        totp = when (kind) {
            FormKind.PASSWORD -> totpFactory(null, false, false, itemName) // "Adicionar TOTP"
            FormKind.PASSWORD_TOTP -> totpFactory(info, true, false, itemName)
            FormKind.TOTP -> totpFactory(info, false, false, itemName)
        }
        _state.update {
            it.copy(
                opening = false,
                ready = true,
                reloadPending = false,
                original = resource,
                kind = kind,
                name = resource.name,
                username = resource.username,
                uris = resource.uris.ifEmpty { listOf("") },
                folderId = resource.folderParentId,
                permissions = permissions,
                passwordRevealed = false,
                conflict = false,
                error = null,
                errorContext = null,
                totpVersion = it.totpVersion + 1,
            )
        }
    }

    private fun putSecret(field: TextFieldState, value: String) {
        val chars = value.toCharArray()
        field.setSecret(chars)
        chars.fill('\u0000')
    }

    // ------------------------------------------------------------ edição dos campos

    private fun edit(f: (PasswordFormState) -> PasswordFormState) {
        _state.update { if (it.submitting || !it.ready) it else f(it).copy(error = null, errorContext = null, metadataChanged = null) }
    }

    /** Nova senha: Senha · Senha + TOTP · Só TOTP. Editar não troca o tipo (só pela seção TOTP). */
    fun onKindChange(kind: FormKind) = edit { if (it.mode is PasswordFormMode.New) it.copy(kind = kind) else it }

    fun onNameChange(v: String) = edit { it.copy(name = v, nameTouched = true) }

    fun markPasswordTouched() {
        _state.update { if (it.passwordTouched || !it.ready) it else it.copy(passwordTouched = true) }
    }
    fun onUsernameChange(v: String) = edit { it.copy(username = v) }

    fun onUriChange(index: Int, v: String) = edit { s ->
        if (index !in s.uris.indices) s else s.copy(uris = s.uris.toMutableList().also { it[index] = v })
    }

    fun addUri() = edit { s -> if (s.uris.size >= FormLimits.URIS) s else s.copy(uris = s.uris + "") }

    fun removeUri(index: Int) = edit { s ->
        if (index !in s.uris.indices) s
        else s.copy(uris = s.uris.toMutableList().also { it.removeAt(index) }.ifEmpty { listOf("") })
    }

    fun setPasswordRevealed(v: Boolean) {
        _state.update { it.copy(passwordRevealed = v) }
    }

    /** Sugestão do link/QR (F5-08 item 2): só com o campo vazio. */
    fun suggestName(v: String) = edit { if (it.name.isBlank() && v.isNotBlank()) it.copy(name = v.trim()) else it }

    fun suggestUsername(v: String) = edit {
        if (it.kind.hasUsername() && it.username.isBlank() && v.isNotBlank()) it.copy(username = v.trim()) else it
    }

    fun openFolderPicker() = edit { if (it.mode is PasswordFormMode.New) it.copy(folderPicker = true) else it }
    fun dismissFolderPicker() {
        _state.update { it.copy(folderPicker = false) }
    }

    /** Escolha no seletor (pastas sem permissão já vêm desabilitadas). */
    fun onFolderPicked(folderId: String) = edit { it.copy(folderId = folderId, folderPicker = false) }

    // ------------------------------------------------------------ gerador (F5-04)

    fun openGenerator(options: GeneratorOptions) {
        if (_state.value.submitting) return
        regenerate(options.normalized())
    }

    fun setGeneratorOptions(options: GeneratorOptions) {
        if (_state.value.generator == null) return
        regenerate(options.normalized())
    }

    fun regenerate() {
        val g = _state.value.generator ?: return
        regenerate(g.options)
    }

    private fun regenerate(options: GeneratorOptions) {
        generated?.fill('\u0000')
        generated = generator.generate(options)
        _state.update {
            it.copy(generator = GeneratorUi(options, PasswordGenerator.strength(options), (it.generator?.version ?: 0) + 1))
        }
    }

    /** Texto da senha gerada, só para desenhar a folha (monoespaçada, sem "Copiar"). */
    fun generatedText(): String? = generated?.let { String(it) }

    /** "Usar": preenche o campo, que volta mascarado; a senha da folha é zerada. */
    fun useGenerated() {
        val g = generated ?: return
        if (_state.value.submitting) return
        password.setSecret(g)
        g.fill('\u0000')
        generated = null
        _state.update { it.copy(generator = null, passwordRevealed = false, error = null, errorContext = null) }
    }

    /** Fechar a folha descarta a senha gerada. */
    fun closeGenerator() {
        generated?.fill('\u0000')
        generated = null
        _state.update { it.copy(generator = null) }
    }

    // ------------------------------------------------------------ regras

    private fun passwordChanged(): Boolean {
        val s = _state.value
        if (!s.kind.hasPassword()) return false
        return if (s.mode is PasswordFormMode.Edit) {
            !password.text.contentEquals(originalSecret?.password.orEmpty())
        } else {
            password.text.isNotEmpty()
        }
    }

    private fun notesChanged(): Boolean {
        val s = _state.value
        if (!s.kind.hasNotes()) return false
        return if (s.mode is PasswordFormMode.Edit) {
            !notes.text.contentEquals(originalSecret?.description.orEmpty())
        } else {
            notes.text.isNotEmpty()
        }
    }

    /** Campos mudados (Editar), só nomes para a atividade (F5-02 item 9). */
    fun changedFields(): Set<ResourceField> {
        val s = _state.value
        val o = s.original ?: return emptySet()
        return buildSet {
            if (s.name.trim() != o.name.trim()) add(ResourceField.NAME)
            if (s.kind.hasUsername() && s.username.trim() != o.username.trim()) add(ResourceField.USERNAME)
            if (cleanUris(s.uris) != cleanUris(o.uris)) add(ResourceField.URIS)
            if (passwordChanged()) add(ResourceField.PASSWORD)
            if (notesChanged()) add(ResourceField.NOTE)
            if (totp.change != TotpChange.Keep) add(ResourceField.TOTP)
        }
    }

    /** Validação atual (lê os campos secretos: recompõe quando mudam). */
    val validation: FormValidation
        get() {
            val s = _state.value
            val required = s.mode is PasswordFormMode.New || passwordChanged()
            return validateForm(
                kind = s.kind,
                name = s.name,
                username = s.username,
                uris = s.uris,
                passwordLength = charCount(password.text),
                noteLength = charCount(notes.text),
                passwordRequired = required,
            )
        }

    private val totpOk: Boolean
        get() = if (_state.value.kind.hasTotp() || _state.value.mode is PasswordFormMode.Edit) totp.valid else true

    /** Algo mudado (C27 e "Salvar alterações" só com mudança). */
    val dirty: Boolean
        get() {
            val s = _state.value
            if (!s.ready) return false
            return when (s.mode) {
                is PasswordFormMode.Edit -> changedFields().isNotEmpty()
                is PasswordFormMode.New ->
                    s.name.isNotBlank() || s.username.isNotBlank() || s.uris.any { it.isNotBlank() } ||
                        password.text.isNotEmpty() || notes.text.isNotEmpty() || (s.kind.hasTotp() && totp.dirty)
                null -> false
            }
        }

    /** "Salvar" habilitado: pronto, válido, com mudança (Editar) e nada em andamento. */
    fun canSave(lockBusy: Boolean = false): Boolean {
        val s = _state.value
        if (!s.ready || s.submitting || s.doneId != null || lockBusy) return false
        if (!validation.ok || !totpOk) return false
        return s.mode !is PasswordFormMode.Edit || dirty
    }

    // ------------------------------------------------------------ salvar

    /**
     * "Salvar" (C12): trava de escrita → chave de metadados (F5-17) → modo de alterações (C28) →
     * `createResource`/`updateResource`, uma vez. [folderName] = nome da pasta para a atividade.
     */
    fun save(env: PasswordWriteEnv, folderName: (String) -> String?) {
        if (!canSave()) return
        if (!env.lock.tryAcquire()) return
        val s = _state.value
        _state.update { it.copy(submitting = true, error = null, errorContext = null, metadataChanged = null, conflict = false) }
        viewModelScope.launch {
            try {
                if (!metadataKeyReady(env)) return@launch
                send(env, s, folderName)
            } finally {
                env.lock.release()
                // B6 (REVISAO-FASE5): a tela saiu durante o envio; qualquer resultado apaga tudo.
                if (discardWhenDone) discardAll()
            }
        }
    }

    private suspend fun metadataKeyReady(env: PasswordWriteEnv): Boolean {
        val check = try {
            env.metadataKey.ensureTrusted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MetadataKeyCheck.Failed(UiError.from(classify(e)))
        }
        when (check) {
            MetadataKeyCheck.Ready -> return true
            // F5-17 item 2: nada gravado, formulário continua, sem atividade.
            MetadataKeyCheck.Cancelled -> _state.update { it.copy(submitting = false) }
            is MetadataKeyCheck.Changed -> _state.update { it.copy(submitting = false, metadataChanged = check) }
            MetadataKeyCheck.Unavailable -> _state.update {
                it.copy(submitting = false, error = UiError(ErrorKind.METADATA_KEY_UNAVAILABLE))
            }
            is MetadataKeyCheck.Failed -> {
                if (check.error.kind == ErrorKind.SESSION_EXPIRED) {
                    // O MainShell já foi avisado (contrato do MetadataKeyGate): o formulário some.
                    discardAll()
                } else {
                    _state.update { it.copy(submitting = false, error = check.error) }
                }
            }
        }
        return false
    }

    private suspend fun send(env: PasswordWriteEnv, s: PasswordFormState, folderName: (String) -> String?) {
        val mode = s.mode ?: return
        val result: WriteResult<Resource>
        val context: PasswordWriteContext
        when (mode) {
            is PasswordFormMode.New -> {
                val kind = s.kind
                val name = s.name.trim()
                context = if (s.folderId.isEmpty()) PasswordWriteContext.CREATE else PasswordWriteContext.CREATE_IN_FOLDER
                val detail = ResourceActivity.createDetail(kind.label(), folderName(s.folderId))
                result = runPasswordWrite(
                    env, ActivityAction.RESOURCE_CREATE,
                    target = { r -> ResourceTarget(r?.id.orEmpty(), name) },
                    detail = detail,
                    clock = clock,
                ) {
                    val input = ResourceInput(
                        kind = kind,
                        name = name,
                        username = if (kind.hasUsername()) s.username.trim() else null,
                        uris = cleanUris(s.uris),
                        folderParentId = s.folderId,
                        password = if (kind.hasPassword()) password.text.toString() else null,
                        note = if (kind.hasNotes()) notes.text.toString() else null,
                        totp = if (kind.hasTotp()) totp.change else TotpChange.Keep,
                    )
                    env.gateway.createResource(input)
                }
            }
            is PasswordFormMode.Edit -> {
                val original = s.original ?: return
                context = PasswordWriteContext.EDIT
                val fields = changedFields()
                val totpChange = totp.change
                val kind = when {
                    s.kind == FormKind.PASSWORD && totpChange is TotpChange.Replace -> FormKind.PASSWORD_TOTP
                    s.kind == FormKind.PASSWORD_TOTP && totpChange == TotpChange.Remove -> FormKind.PASSWORD
                    else -> s.kind
                }
                val name = s.name.trim()
                result = runPasswordWrite(
                    env, ActivityAction.RESOURCE_UPDATE,
                    target = { ResourceTarget(original.id, name.ifEmpty { original.name }) },
                    detail = ResourceActivity.updateDetail(fields),
                    clock = clock,
                ) {
                    val input = ResourceInput(
                        kind = kind,
                        name = if (ResourceField.NAME in fields) name else null,
                        username = if (ResourceField.USERNAME in fields) s.username.trim() else null,
                        uris = if (ResourceField.URIS in fields) cleanUris(s.uris) else null,
                        password = if (ResourceField.PASSWORD in fields) password.text.toString() else null,
                        note = if (ResourceField.NOTE in fields) notes.text.toString() else null,
                        totp = totpChange,
                    )
                    env.gateway.updateResource(original.id, original.modified, input)
                }
            }
        }
        when (result) {
            is WriteResult.Ok -> {
                wipeSecrets()
                // C26: o segredo revelado antes da edição some.
                RevealedSecrets.clearAll()
                _state.value = PasswordFormState(
                    mode = s.mode,
                    doneId = result.value.id.ifEmpty { (mode as? PasswordFormMode.Edit)?.resourceId.orEmpty() },
                    doneKind = if (mode is PasswordFormMode.New) FormDone.CREATED else FormDone.SAVED,
                    totpVersion = _state.value.totpVersion,
                )
            }
            WriteResult.Refused -> _state.update {
                it.copy(submitting = false, error = UiError(ErrorKind.READ_ONLY), errorContext = context)
            }
            is WriteResult.Failed -> when (result.error.kind) {
                ErrorKind.CONFLICT -> _state.update { it.copy(submitting = false, conflict = true) }
                ErrorKind.SESSION_EXPIRED -> discardAll()
                ErrorKind.RESOURCE_GONE -> if (mode is PasswordFormMode.Edit) {
                    _state.update { it.copy(submitting = false, gone = true, error = result.error, errorContext = context) }
                } else {
                    _state.update { it.copy(submitting = false, error = result.error, errorContext = context) }
                }
                else -> _state.update { it.copy(submitting = false, error = result.error, errorContext = context) }
            }
        }
    }

    /** A tela mostrou a mensagem e saiu. */
    fun consumeDone() {
        if (_state.value.doneId != null) _state.value = PasswordFormState(totpVersion = _state.value.totpVersion)
    }

    // ------------------------------------------------------------ conflito (F5-13)

    /** "Recarregar": descarta o que foi digitado e abre a versão atual. */
    fun reload(refreshPasswords: () -> Unit) {
        val s = _state.value
        if (!s.conflict || s.submitting) return
        wipeSecrets()
        _state.update {
            it.copy(conflict = false, ready = false, reloadPending = true, error = null, errorContext = null, generator = null)
        }
        runCatching { refreshPasswords() }
    }

    /** "Cancelar": fica no formulário, sem salvar (o próximo "Salvar" volta a dar conflito). */
    fun dismissConflict() {
        _state.update { it.copy(conflict = false) }
    }

    fun dismissMetadataChanged() {
        _state.update { it.copy(metadataChanged = null) }
    }

    // ------------------------------------------------------------ descartar (C27, C24)

    /** "Voltar": com algo mudado pergunta; sem mudança, sai direto (true). Durante o envio, ignora. */
    fun requestBack(): Boolean {
        val s = _state.value
        if (s.submitting) return false
        if (dirty) {
            _state.update { it.copy(confirmDiscard = true) }
            return false
        }
        return true
    }

    fun dismissDiscard() {
        _state.update { it.copy(confirmDiscard = false) }
    }

    /**
     * "Descartar" ou saída da tela: apaga tudo. Durante o envio, marca para apagar quando ele
     * terminar, com qualquer resultado (C24; B6 da REVISAO-FASE5).
     */
    fun discard() {
        val s = _state.value
        if (s.submitting) {
            discardWhenDone = true
            return
        }
        if (s.doneId != null) return
        discardAll()
    }

    /** A tela saiu durante o envio: [discardAll] ao terminar. */
    private var discardWhenDone = false

    private fun discardAll() {
        discardWhenDone = false
        openJob?.cancel()
        openJob = null
        wipeSecrets()
        _state.value = PasswordFormState(totpVersion = _state.value.totpVersion + 1)
    }

    private fun wipeSecrets() {
        password.wipe()
        notes.wipe()
        runCatching { totp.clear() }
        originalSecret = null
        generated?.fill('\u0000')
        generated = null
    }

    override fun onCleared() {
        discardAll()
    }
}
