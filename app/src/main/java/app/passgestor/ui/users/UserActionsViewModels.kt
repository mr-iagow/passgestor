package app.passgestor.ui.users

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.ui.UiError
import app.passgestor.ui.main.Loadable
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// ViewModels das telas de escrita (F3-01 a F3-07). Vivem no store do MainShell (somem no
// bloqueio: C13 e F3-01 item 8). As dependências que mudam com a tela (UserActionsDeps) entram
// em cada chamada, nunca ficam guardadas. Uma ação por vez; nenhuma é repetida sozinha (C12).

/** Papéis para Convidar e Editar (F3-01 item 2). Sessão expirada vai ao Desbloqueio (C5). */
private suspend fun loadRolesInto(
    deps: UserActionsDeps,
    current: () -> Loadable<List<String>>,
    set: (Loadable<List<String>>) -> Unit,
) {
    val before = current()
    if (before.loading) return
    set(before.copy(loading = true, error = null))
    try {
        val roles = deps.gateway.listRoles()
        set(Loadable(roles))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val err = classify(e)
        set(Loadable(error = UiError.from(err)))
        if (err.kind == ErrorKind.SESSION_EXPIRED) runCatching { deps.onSessionExpired() }
    }
}

// ================================================================ Convidar (F3-01)

@Immutable
data class InviteFormState(
    val email: String = "",
    val firstName: String = "",
    val lastName: String = "",
    /** null: nenhum papel escolhido (o servidor não oferece "user"). */
    val role: String? = null,
    val roles: Loadable<List<String>> = Loadable(),
    /** Campos já tocados: a mensagem sob o campo só aparece depois de mexer nele. */
    val touchedFirstName: Boolean = false,
    val touchedLastName: Boolean = false,
    val submitting: Boolean = false,
    /** Erro do envio (C2, C12), mostrado na tela com o que foi digitado. */
    val error: UiError? = null,
    /** Sucesso: e-mail convidado, até a tela consumir ([InviteUserViewModel.consumeDone]). */
    val doneEmail: String? = null,
) {
    val emailValid: Boolean get() = isValidEmail(email)
    val firstNameValid: Boolean get() = firstName.isNotBlank()
    val lastNameValid: Boolean get() = lastName.isNotBlank()
}

/** Pode enviar: tudo válido, papel escolhido, papéis carregados, e-mail novo e nada em andamento. */
fun InviteFormState.canSubmit(existing: User?): Boolean =
    emailValid && firstNameValid && lastNameValid && role != null && roles.data != null &&
        existing == null && !submitting && doneEmail == null

class InviteUserViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(InviteFormState())
    val state: StateFlow<InviteFormState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = InviteFormState()
    }

    fun onEmailChange(v: String) = edit { it.copy(email = v) }
    fun onFirstNameChange(v: String) = edit { it.copy(firstName = v, touchedFirstName = true) }
    fun onLastNameChange(v: String) = edit { it.copy(lastName = v, touchedLastName = true) }
    fun onRoleChange(v: String) = edit { s -> if (s.roles.data?.contains(v) == true) s.copy(role = v) else s }

    private fun edit(f: (InviteFormState) -> InviteFormState) {
        _state.update { if (it.submitting) it else f(it).copy(error = null) }
    }

    /** Ao abrir a tela e em "Tentar novamente": carrega os papéis (sem repetir se já tem). */
    fun loadRoles(deps: UserActionsDeps, force: Boolean = false) {
        val s = _state.value
        if (s.roles.loading || (!force && s.roles.data != null)) return
        viewModelScope.launch {
            loadRolesInto(deps, { _state.value.roles }) { roles ->
                _state.update { st ->
                    val list = roles.data
                    val role = when {
                        list == null -> st.role
                        st.role != null && st.role in list -> st.role
                        else -> defaultInviteRole(list)
                    }
                    st.copy(roles = roles, role = role)
                }
            }
        }
    }

    /** "Enviar convite" (C12): uma chamada, sem repetição; [users] é a lista já carregada. */
    fun submit(deps: UserActionsDeps, users: List<User>?, texts: ActivityTexts) {
        val s = _state.value
        if (!s.canSubmit(findByEmail(users, s.email))) return
        val email = s.email.trim()
        val first = s.firstName.trim()
        val last = s.lastName.trim()
        val role = s.role ?: return
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            var createdId = ""
            val target = { WriteTarget(id = createdId, name = "$first $last".trim(), email = email) }
            val error = runWrite(deps, ActivityAction.INVITE, target, texts.inviteRole(role), clock) {
                createdId = deps.gateway.inviteUser(email, first, last, role)
            }
            _state.update {
                if (error == null) it.copy(submitting = false, doneEmail = email)
                else it.copy(submitting = false, error = error)
            }
        }
    }

    /** A tela mostrou a mensagem e voltou: o formulário recomeça vazio. */
    fun consumeDone() {
        if (_state.value.doneEmail != null) _state.value = InviteFormState()
    }

    /** Saiu da tela sem enviar: o que foi digitado não fica (nada em andamento). */
    fun discard() {
        val s = _state.value
        if (!s.submitting && s.doneEmail == null) _state.value = InviteFormState()
    }
}

// ================================================================ Editar (F3-02)

@Immutable
data class EditFormState(
    /** Usuário como estava ao abrir (base do "mudou?" e do detalhe da atividade). */
    val original: User? = null,
    val firstName: String = "",
    val lastName: String = "",
    val role: String = "",
    val roles: Loadable<List<String>> = Loadable(),
    val touchedFirstName: Boolean = false,
    val touchedLastName: Boolean = false,
    val submitting: Boolean = false,
    val error: UiError? = null,
    /** Confirmação de papel envolvendo admin aberta (F3-02 item 4). */
    val confirm: AdminChange? = null,
    val done: Boolean = false,
) {
    val firstNameValid: Boolean get() = firstName.isNotBlank()
    val lastNameValid: Boolean get() = lastName.isNotBlank()

    /** Algo mudou (pontas aparadas). */
    val changed: Boolean
        get() = original != null && (
            firstName.trim() != original.firstName.trim() ||
                lastName.trim() != original.lastName.trim() ||
                role != original.role
            )

    /** Opções do campo Papel: a lista do servidor e, se não estiver nela, o papel atual (item 2). */
    val roleOptions: List<String>
        get() {
            val list = roles.data ?: return emptyList()
            val current = original?.role.orEmpty()
            return if (current.isNotEmpty() && current !in list) list + current else list
        }

    val canSave: Boolean
        get() = changed && firstNameValid && lastNameValid && role.isNotEmpty() &&
            roles.data != null && !submitting && !done
}

class EditUserViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(EditFormState())
    val state: StateFlow<EditFormState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = EditFormState()
    }

    /** Preenche com [user] na primeira vez (ou se for outro usuário); não apaga o que foi digitado. */
    fun start(user: User) {
        val s = _state.value
        if (s.original?.id == user.id) return
        _state.value = EditFormState(
            original = user,
            firstName = user.firstName,
            lastName = user.lastName,
            role = user.role,
        )
    }

    fun onFirstNameChange(v: String) = edit { it.copy(firstName = v, touchedFirstName = true) }
    fun onLastNameChange(v: String) = edit { it.copy(lastName = v, touchedLastName = true) }
    fun onRoleChange(v: String) = edit { s -> if (v in s.roleOptions) s.copy(role = v) else s }

    private fun edit(f: (EditFormState) -> EditFormState) {
        _state.update { if (it.submitting || it.confirm != null) it else f(it).copy(error = null) }
    }

    fun loadRoles(deps: UserActionsDeps, force: Boolean = false) {
        val s = _state.value
        if (s.roles.loading || (!force && s.roles.data != null)) return
        viewModelScope.launch {
            loadRolesInto(deps, { _state.value.roles }) { roles -> _state.update { it.copy(roles = roles) } }
        }
    }

    /** "Salvar alterações": com admin envolvido abre a confirmação; senão envia. */
    fun save(deps: UserActionsDeps, texts: ActivityTexts) {
        val s = _state.value
        val original = s.original ?: return
        if (!s.canSave || s.confirm != null) return
        val change = adminChange(original.role, s.role)
        if (change != null) {
            _state.update { it.copy(confirm = change, error = null) }
        } else {
            send(deps, texts)
        }
    }

    /** "Tornar administrador" / "Remover" na confirmação. */
    fun confirm(deps: UserActionsDeps, texts: ActivityTexts) {
        if (_state.value.confirm == null) return
        _state.update { it.copy(confirm = null) }
        send(deps, texts)
    }

    /** "Cancelar" na confirmação: nada é chamado nem registrado. */
    fun dismissConfirm() {
        _state.update { if (it.submitting) it else it.copy(confirm = null) }
    }

    private fun send(deps: UserActionsDeps, texts: ActivityTexts) {
        val s = _state.value
        val original = s.original ?: return
        if (!s.canSave) return
        val first = s.firstName.trim()
        val last = s.lastName.trim()
        val role = s.role
        val detail = texts.updateDetail(original, first, last, role)
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            val error = runWrite(deps, ActivityAction.UPDATE, { WriteTarget.of(original) }, detail, clock) {
                deps.gateway.updateUser(original.id, first, last, role)
            }
            _state.update {
                if (error == null) it.copy(submitting = false, done = true)
                else it.copy(submitting = false, error = error)
            }
        }
    }

    fun consumeDone() {
        if (_state.value.done) _state.value = EditFormState()
    }

    fun discard() {
        val s = _state.value
        if (!s.submitting && !s.done) _state.value = EditFormState()
    }
}

// ================================================================ Detalhe (F3-03, F3-04, F3-06, F3-07)

/** Ações do Detalhe. Suspender e redefinir MFA pedem confirmação; as outras não. */
enum class DetailAction(val activity: ActivityAction, val needsConfirm: Boolean) {
    SUSPEND(ActivityAction.SUSPEND, true),
    REACTIVATE(ActivityAction.REACTIVATE, false),
    RESEND_INVITE(ActivityAction.RESEND_INVITE, false),
    RESET_MFA(ActivityAction.RESET_MFA, true),
    ;

    /** Sucesso volta a Usuários (suspender, reativar) ou fica no Detalhe (reenviar, MFA). */
    val backToUsers: Boolean get() = this == SUSPEND || this == REACTIVATE

    /** Em vermelho no menu "⋮" da lista (F3-13 item 3); no Detalhe só Suspender ("Zona de risco"). */
    val danger: Boolean get() = this == SUSPEND || this == RESET_MFA
}

/** Ações que aparecem por status (tabela "O que aparece na Fase 3"); própria conta: nenhuma. */
fun detailActions(status: UserStatus, self: Boolean): List<DetailAction> = when {
    self -> emptyList()
    status == UserStatus.PENDING -> listOf(DetailAction.RESEND_INVITE)
    status == UserStatus.ACTIVE -> listOf(DetailAction.RESET_MFA, DetailAction.SUSPEND)
    else -> listOf(DetailAction.REACTIVATE, DetailAction.RESET_MFA)
}

/** Item do menu "⋮" da lista (F3-13): "Editar" ou uma ação do Detalhe. */
sealed interface UserMenuItem {
    data object Edit : UserMenuItem
    data class Run(val action: DetailAction) : UserMenuItem

    /** Fase 6 (F6-04): abre "Desligar colaborador". */
    data object Offboard : UserMenuItem

    /** Fase 6 (F6-01): abre "Excluir usuário" (simulação antes). */
    data object Delete : UserMenuItem
}

/**
 * Itens do menu "⋮" (F3-13 item 3), na ordem da tabela "Ações no Detalhe por status":
 * Pendente: Editar, Reenviar; Ativo: Editar, Redefinir MFA, Suspender; Suspenso: Reativar,
 * Editar, Redefinir MFA. Própria conta: nenhum (C14). Mesma regra de [detailActions].
 */
fun userMenuItems(status: UserStatus, self: Boolean): List<UserMenuItem> {
    if (self) return emptyList()
    val actions = detailActions(status, self).map { UserMenuItem.Run(it) }
    val editAt = if (actions.firstOrNull()?.action == DetailAction.REACTIVATE) 1 else 0
    return actions.toMutableList<UserMenuItem>().apply {
        add(editAt, UserMenuItem.Edit)
        // Fase 6: as mesmas do fim do Detalhe ([phase6Actions]), na mesma ordem.
        phase6Actions(status, self).forEach {
            add(if (it == UserPhase6Action.OFFBOARD) UserMenuItem.Offboard else UserMenuItem.Delete)
        }
    }
}

@Immutable
data class DetailDone(val action: DetailAction, val target: WriteTarget)

@Immutable
data class DetailActionsState(
    /** Confirmação aberta (suspender ou MFA). */
    val confirm: DetailAction? = null,
    /** Ação em andamento (C12: botões desabilitados, "Voltar" ignorado). */
    val running: DetailAction? = null,
    /** Erro da última ação: na confirmação, se ela estiver aberta; senão na tela. */
    val error: UiError? = null,
    val errorAction: DetailAction? = null,
    val done: DetailDone? = null,
    /** Usuário da confirmação, da chamada ou do erro (o menu "⋮" da lista não tem tela própria). */
    val target: User? = null,
) {
    val busy: Boolean get() = running != null
}

class UserDetailActionsViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(DetailActionsState())
    val state: StateFlow<DetailActionsState> = _state.asStateFlow()

    override fun onCleared() {
        _state.value = DetailActionsState()
    }

    /** Toque numa ação: abre a confirmação ou executa (reativar, reenviar). */
    fun onAction(deps: UserActionsDeps, user: User, action: DetailAction) {
        val s = _state.value
        if (s.busy || s.confirm != null) return
        if (action.needsConfirm) {
            _state.update { it.copy(confirm = action, error = null, errorAction = null, target = user) }
        } else {
            run(deps, user, action)
        }
    }

    /** Botão vermelho da confirmação. */
    fun confirm(deps: UserActionsDeps, user: User) {
        val s = _state.value
        val action = s.confirm ?: return
        if (s.busy) return
        run(deps, user, action)
    }

    /** Botão vermelho da confirmação, com o usuário guardado em [onAction] (menu da lista). */
    fun confirm(deps: UserActionsDeps) {
        val user = _state.value.target ?: return
        confirm(deps, user)
    }

    /** "Cancelar": sem chamada nem atividade. Ignorado durante a chamada (C12). */
    fun dismiss() {
        _state.update { if (it.busy) it else it.copy(confirm = null, error = null, errorAction = null, target = null) }
    }

    private fun run(deps: UserActionsDeps, user: User, action: DetailAction) {
        val target = WriteTarget.of(user)
        _state.update { it.copy(running = action, error = null, errorAction = null, target = user) }
        viewModelScope.launch {
            val error = runWrite(deps, action.activity, { target }, detail = "", clock) {
                when (action) {
                    DetailAction.SUSPEND -> deps.gateway.suspendUser(user.id)
                    DetailAction.REACTIVATE -> deps.gateway.reactivateUser(user.id)
                    DetailAction.RESEND_INVITE -> deps.gateway.resendInvite(user.id)
                    DetailAction.RESET_MFA -> deps.gateway.resetMfa(user.id)
                }
            }
            _state.update {
                if (error == null) DetailActionsState(done = DetailDone(action, target))
                else it.copy(running = null, error = error, errorAction = action)
            }
        }
    }

    fun consumeDone() {
        _state.update { if (it.done != null) it.copy(done = null) else it }
    }

    /** Saiu do Detalhe: fecha confirmação e erro (nada em andamento). */
    fun discard() {
        _state.update { if (it.busy || it.done != null) it else DetailActionsState() }
    }
}
