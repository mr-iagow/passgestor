package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Abas da navegação inferior (seção 14), na ordem da barra. Fase 4 (F4-05, decisão 1 do
 * usuário): Senhas e Códigos entram; Grupos e Atividade viram telas internas.
 */
enum class MainTab { DASHBOARD, USERS, PASSWORDS, CODES, ACTIONS }

/** Telas internas, empilhadas sobre a raiz de uma aba. */
@Immutable
sealed interface MainScreen {
    data class UserDetail(val userId: String) : MainScreen
    data class GroupDetail(val groupId: String) : MainScreen
    data object Health : MainScreen
    data object Settings : MainScreen
    data object About : MainScreen
    data object CallLog : MainScreen

    /** Lista de grupos (F4-05): tela interna aberta pelo Painel e pela Central de ações. */
    data object Groups : MainScreen

    /** Atividade neste aparelho (F4-05): tela interna aberta pelo Painel e pela Central. */
    data object Activity : MainScreen

    /** Detalhe de uma senha (F4-08), aberto pela aba Senhas e pela aba Códigos. */
    data class PasswordDetail(val resourceId: String) : MainScreen

    /** "Convidar usuário" (F3-01), só com alterações permitidas. */
    data object InviteUser : MainScreen

    /** "Editar usuário" (F3-02), aberto pelo Detalhe. */
    data class EditUser(val userId: String) : MainScreen

    /** Fase 5 (F5-01): "Nova senha"; [folderId] = pasta aberta na lista ("" = raiz). */
    data class NewPassword(val folderId: String) : MainScreen

    /** Fase 5 (F5-02): "Editar" do Detalhe da senha. */
    data class EditPassword(val resourceId: String) : MainScreen

    /** Fase 5 (F5-05): "Compartilhar" do Detalhe da senha (só dono). */
    data class SharePassword(val resourceId: String) : MainScreen

    /** Fase 5 (F5-17): Ajustes > Segurança > "Chave de metadados" (consulta também com o modo desligado). */
    data object MetadataKey : MainScreen

    /** Fase 6 (F6-01): "Excluir usuário" do Detalhe (simulação, motivos, digitar o e-mail). */
    data class DeleteUser(val userId: String) : MainScreen

    /** Fase 6 (F6-04): "Desligar colaborador" do Detalhe (etapas com resultado). */
    data class OffboardUser(val userId: String) : MainScreen

    /** Fase 6 (contrato 12.5 item 3): "Gerenciar membros" do Detalhe do grupo. */
    data class GroupMembers(val groupId: String) : MainScreen

    /** Só existe com "Permitir alterações" ligado (C11). */
    val isWrite: Boolean
        get() = this is InviteUser || this is EditUser ||
            this is NewPassword || this is EditPassword || this is SharePassword ||
            this is DeleteUser || this is OffboardUser || this is GroupMembers

    /** Confirmação "Sair deste aparelho?": sem barras (F2-07 item 4). */
    data object SignOut : MainScreen
}

/** Uma pilha de telas internas por aba (trocar de aba mantém onde cada uma estava). */
@Immutable
data class NavState(
    val tab: MainTab = MainTab.DASHBOARD,
    val stacks: Map<MainTab, List<MainScreen>> = emptyMap(),
) {
    /** Pilha da aba atual (vazia: raiz). */
    val stack: List<MainScreen> get() = stacks[tab].orEmpty()

    /** Tela interna no topo, ou null na raiz da aba. */
    val top: MainScreen? get() = stack.lastOrNull()

    /** false: "Voltar" fecha o app (raiz do Painel, F2-07 item 5). */
    val canGoBack: Boolean get() = top != null || tab != MainTab.DASHBOARD

    /** Barra inferior visível (some na confirmação de saída). */
    val showsBottomBar: Boolean get() = top != MainScreen.SignOut

    /** Toque numa aba: outra aba abre onde estava; a aba atual volta à raiz (F2-07 item 6). */
    fun select(target: MainTab): NavState =
        if (target == tab) copy(stacks = stacks - tab) else copy(tab = target)

    /** Abre a raiz de [target] (atalhos do Painel e da Central de ações). */
    fun openRoot(target: MainTab): NavState = NavState(tab = target, stacks = stacks - target)

    fun push(screen: MainScreen): NavState {
        if (top == screen) return this
        return copy(stacks = stacks + (tab to (stack + screen)))
    }

    /**
     * Fim de uma ação que "volta a Usuários" (convite, suspender, reativar): tira a tela atual
     * da pilha da aba onde ela estava e abre a raiz de [target].
     */
    fun finishTo(target: MainTab): NavState {
        val popped = if (stack.isEmpty()) this else copy(stacks = stacks + (tab to stack.dropLast(1)))
        return popped.openRoot(target)
    }

    /**
     * Troca a tela do topo por [screen] (Nova senha salva → Detalhe do item novo, F5-01 item 6).
     * Sem tela interna, só empilha.
     */
    fun replaceTop(screen: MainScreen): NavState {
        if (stack.isEmpty()) return push(screen)
        val base = stack.dropLast(1)
        val next = if (base.lastOrNull() == screen) base else base + screen
        return copy(stacks = stacks + (tab to next))
    }

    /** Telas de escrita (Convidar, Editar) fora de todas as pilhas: modo voltou a somente leitura. */
    fun dropWriteScreens(): NavState {
        val cleaned = stacks.mapValues { (_, list) -> list.filterNot(MainScreen::isWrite) }
        return if (cleaned == stacks) this else copy(stacks = cleaned)
    }

    /** Tira de todas as pilhas as telas que satisfazem [match] (fim de "Gerenciar membros" em qualquer aba). */
    fun remove(match: (MainScreen) -> Boolean): NavState {
        val cleaned = stacks.mapValues { (_, list) -> list.filterNot(match) }
        return if (cleaned == stacks) this else copy(stacks = cleaned)
    }

    /** Alguma pilha tem uma tela que satisfaz [match]. */
    fun contains(match: (MainScreen) -> Boolean): Boolean = stacks.values.any { list -> list.any(match) }

    /** "Voltar": tela interna → anterior; raiz de outra aba → Painel; Painel → null (sai do app). */
    fun back(): NavState? = when {
        stack.isNotEmpty() -> copy(stacks = stacks + (tab to stack.dropLast(1)))
        tab != MainTab.DASHBOARD -> copy(tab = MainTab.DASHBOARD)
        else -> null
    }
}

/** Navegação da área logada, sem biblioteca: estado próprio com uma pilha por aba. */
class MainNavigator : ViewModel() {

    private val _state = MutableStateFlow(NavState())
    val state: StateFlow<NavState> = _state.asStateFlow()

    fun select(tab: MainTab) {
        _state.value = _state.value.select(tab)
    }

    fun openRoot(tab: MainTab) {
        _state.value = _state.value.openRoot(tab)
    }

    fun push(screen: MainScreen) {
        _state.value = _state.value.push(screen)
    }

    fun dropWriteScreens() {
        _state.value = _state.value.dropWriteScreens()
    }

    fun replaceTop(screen: MainScreen) {
        _state.value = _state.value.replaceTop(screen)
    }

    fun remove(match: (MainScreen) -> Boolean) {
        _state.value = _state.value.remove(match)
    }

    fun finishTo(tab: MainTab) {
        _state.value = _state.value.finishTo(tab)
    }

    /** true se tratou o "Voltar"; false: deixar o sistema fechar o app. */
    fun back(): Boolean {
        val next = _state.value.back() ?: return false
        _state.value = next
        return true
    }
}
