package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Abas da navegação inferior (seção 14), na ordem da barra. */
enum class MainTab { DASHBOARD, USERS, ACTIONS, GROUPS, ACTIVITY }

/** Telas internas, empilhadas sobre a raiz de uma aba. */
@Immutable
sealed interface MainScreen {
    data class UserDetail(val userId: String) : MainScreen
    data class GroupDetail(val groupId: String) : MainScreen
    data object Health : MainScreen
    data object Settings : MainScreen
    data object About : MainScreen
    data object CallLog : MainScreen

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

    /** true se tratou o "Voltar"; false: deixar o sistema fechar o app. */
    fun back(): Boolean {
        val next = _state.value.back() ?: return false
        _state.value = next
        return true
    }
}
