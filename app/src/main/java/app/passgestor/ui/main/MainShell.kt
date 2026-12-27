package app.passgestor.ui.main

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.Group
import app.passgestor.data.Health
import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.security.CallLog
import app.passgestor.security.StoredAccount
import app.passgestor.ui.components.NavyTopBar
import app.passgestor.ui.components.PassIcons
import app.passgestor.ui.theme.AppearanceStore
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.UserDetailContent
import app.passgestor.ui.users.UserFilter
import app.passgestor.ui.users.UsersContent
import app.passgestor.ui.users.UsersUiState
import app.passgestor.ui.users.UsersViewModel
import java.time.LocalDate

/** Dependências da área logada (docs/CONTRATO.md 5.6). */
class MainDeps(
    val gateway: PassboltGateway,
    val callLog: CallLog,
    val account: StoredAccount?,   // host, fingerprint (exibir), nome
    val appearance: AppearanceStore,
    val autoLockMinutes: Int = 2,
    val sessionId: Long,           // muda a cada login: recarregar dados
)

/**
 * Área logada: barra superior azul-marinho, navegação inferior (Painel, Usuários, Ações, Grupos,
 * Atividade) e as telas internas, todas somente leitura (Fase 2).
 *
 * Os ViewModels (repositório em memória, navegação, busca, registro) ficam num ViewModelStore
 * próprio deste composable: sobrevivem a girar a tela e são descartados quando ele sai de
 * composição (bloqueio, logoff, sessão expirada) ou quando [MainDeps.sessionId] muda.
 */
@Composable
fun MainShell(
    deps: MainDeps,
    onLockNow: () -> Unit,          // "Bloquear agora"
    onSessionExpired: () -> Unit,   // SESSION_EXPIRED em qualquer aba → A vai ao Desbloqueio
    onSignOut: () -> Unit,          // depois da confirmação (com aviso do registro) em Ajustes
) {
    val holder: ShellStoreHolder = viewModel(key = SHELL_KEY) { ShellStoreHolder() }
    val store = holder.storeFor(deps.sessionId)
    val owner = remember(store) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = store
        }
    }
    val activity = LocalActivity.current
    DisposableEffect(holder) {
        onDispose {
            // Girar a tela recria a Activity sem sair da área logada: os dados ficam.
            if (activity?.isChangingConfigurations != true) holder.clear()
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        val repo = viewModel { MainRepository(deps.gateway) }
        val navigator = viewModel { MainNavigator() }
        val usersVm = viewModel { UsersViewModel() }
        val callLogVm = viewModel { CallLogViewModel(deps.callLog.asSource()) }
        MainShellContent(deps, repo, navigator, usersVm, callLogVm, onLockNow, onSessionExpired, onSignOut)
    }
}

/** Chave do [ShellStoreHolder] no store da Activity (a raiz limpa a área logada ao bloquear). */
internal const val SHELL_KEY = "app.passgestor.ui.main.MainShell"

/** Guarda o ViewModelStore da área logada no store da Activity (sobrevive a girar a tela). */
internal class ShellStoreHolder : ViewModel() {
    private var sessionId: Long? = null
    private var store = ViewModelStore()

    /** Store do login [id]; login novo descarta o anterior e tudo o que ele tinha. */
    fun storeFor(id: Long): ViewModelStore {
        if (sessionId != id) {
            store.clear()
            store = ViewModelStore()
            sessionId = id
        }
        return store
    }

    fun clear() {
        store.clear()
        store = ViewModelStore()
        sessionId = null
    }

    override fun onCleared() {
        store.clear()
    }
}

@Composable
private fun MainShellContent(
    deps: MainDeps,
    repo: MainRepository,
    navigator: MainNavigator,
    usersVm: UsersViewModel,
    callLogVm: CallLogViewModel,
    onLockNow: () -> Unit,
    onSessionExpired: () -> Unit,
    onSignOut: () -> Unit,
) {
    val nav by navigator.state.collectAsState()
    val users by repo.users.collectAsState()
    val groups by repo.groups.collectAsState()
    val me by repo.me.collectAsState()
    val health by repo.health.collectAsState()
    val expired by repo.sessionExpired.collectAsState()
    val usersUi by usersVm.state.collectAsState()
    val appearance by deps.appearance.mode.collectAsState()
    val currentOnExpired by rememberUpdatedState(onSessionExpired)

    LaunchedEffect(repo) { repo.start() }
    LaunchedEffect(expired) { if (expired) currentOnExpired() }

    // Rolagem das listas mantida ao trocar de aba (F2-07 item 7).
    val usersList = rememberLazyListState()
    val groupsList = rememberLazyListState()

    BackHandler(enabled = nav.canGoBack) { navigator.back() }

    val account = deps.account
    val meUser = me.data
    val openUsers: (UserFilter) -> Unit = { filter ->
        usersVm.openWith(filter)
        navigator.openRoot(MainTab.USERS)
    }
    val openUser: (User) -> Unit = { navigator.push(MainScreen.UserDetail(it.id)) }
    val top = nav.top

    if (top == MainScreen.SignOut) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            SignOutContent(onConfirm = onSignOut, onCancel = { navigator.back() })
        }
        return
    }

    val host = hostOf(account?.serverUrl)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            NavyTopBar(
                title = screenTitle(nav, groups.data),
                subtitle = if (host != null) stringResource(R.string.main_subtitle, host)
                else stringResource(R.string.main_subtitle_no_host),
                onBack = if (top != null) ({ navigator.back() }) else null,
            ) {
                AvatarButton(accountInitials(meUser, account)) { navigator.push(MainScreen.Settings) }
            }
        },
        bottomBar = { BottomBar(nav.tab, navigator::select) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            when (top) {
                null -> TabRoot(
                    tab = nav.tab,
                    deps = deps,
                    repo = repo,
                    usersVm = usersVm,
                    usersList = usersList,
                    groupsList = groupsList,
                    meUser = meUser,
                    openUsers = openUsers,
                    openUser = openUser,
                    navigator = navigator,
                    onLockNow = onLockNow,
                    users = users,
                    groups = groups,
                    health = health,
                    usersUi = usersUi,
                )
                is MainScreen.UserDetail -> {
                    LaunchedEffect(Unit) { repo.ensureGroups() }
                    UserDetailContent(
                        user = users.data?.firstOrNull { it.id == top.userId },
                        usersLoading = users.loading,
                        self = top.userId == meUser?.id,
                        groups = groups,
                        onRetryGroups = repo::refreshGroups,
                        onOpenGroup = { navigator.push(MainScreen.GroupDetail(it.id)) },
                    )
                }
                is MainScreen.GroupDetail -> {
                    LaunchedEffect(Unit) {
                        repo.ensureGroups()
                        repo.ensureUsers()
                    }
                    GroupDetailContent(
                        group = groups.data?.firstOrNull { it.id == top.groupId },
                        groups = groups,
                        users = users.data.orEmpty(),
                        refreshing = groups.refreshing || users.refreshing,
                        onRefresh = repo::refreshGroupsAndUsers,
                        onOpenUser = openUser,
                    )
                }
                MainScreen.Health -> {
                    LaunchedEffect(Unit) { repo.ensureHealth() }
                    HealthContent(health, onCheckAgain = repo::refreshHealth)
                }
                MainScreen.Settings -> SettingsContent(
                    me = meUser,
                    account = account,
                    autoLockMinutes = deps.autoLockMinutes,
                    appearance = appearance,
                    onAppearanceChange = deps.appearance::set,
                    onLockNow = onLockNow,
                    onOpenCallLog = { navigator.push(MainScreen.CallLog) },
                    onOpenAbout = { navigator.push(MainScreen.About) },
                    onSignOut = { navigator.push(MainScreen.SignOut) },
                )
                MainScreen.About -> AboutContent()
                MainScreen.CallLog -> {
                    LaunchedEffect(Unit) { callLogVm.open() }
                    val calls by callLogVm.state.collectAsState()
                    CallLogContent(
                        state = calls,
                        onRefresh = callLogVm::refresh,
                        onOnlyErrors = callLogVm::setOnlyErrors,
                        onAskClear = callLogVm::askClear,
                        onConfirmClear = callLogVm::confirmClear,
                        onDismissClear = callLogVm::dismissClear,
                    )
                }
                MainScreen.SignOut -> Unit // tratado acima, sem barras
            }
        }
    }
}

@Composable
private fun TabRoot(
    tab: MainTab,
    deps: MainDeps,
    repo: MainRepository,
    usersVm: UsersViewModel,
    usersList: LazyListState,
    groupsList: LazyListState,
    meUser: User?,
    openUsers: (UserFilter) -> Unit,
    openUser: (User) -> Unit,
    navigator: MainNavigator,
    onLockNow: () -> Unit,
    users: Loadable<List<User>>,
    groups: Loadable<List<Group>>,
    health: Loadable<Health>,
    usersUi: UsersUiState,
) {
    when (tab) {
        MainTab.DASHBOARD -> DashboardContent(
            today = LocalDate.now(),
            name = greetingName(meUser, deps.account),
            users = users,
            health = health,
            onRefresh = repo::refreshDashboard,
            onRetryUsers = repo::refreshUsers,
            onOpenUsers = openUsers,
            onOpenGroups = { navigator.openRoot(MainTab.GROUPS) },
            onOpenActions = { navigator.openRoot(MainTab.ACTIONS) },
            onOpenHealth = { navigator.push(MainScreen.Health) },
        )
        MainTab.USERS -> {
            LaunchedEffect(Unit) { repo.ensureUsers() }
            UsersContent(
                users = users,
                state = usersUi,
                meId = meUser?.id,
                onQueryChange = usersVm::onQueryChange,
                onFilterChange = usersVm::onFilterChange,
                onRefresh = repo::refreshUsers,
                onOpenUser = openUser,
                listState = usersList,
            )
        }
        MainTab.ACTIONS -> ActionsContent(
            onOpenUsers = openUsers,
            onOpenGroups = { navigator.openRoot(MainTab.GROUPS) },
            onOpenHealth = { navigator.push(MainScreen.Health) },
            onOpenActivity = { navigator.openRoot(MainTab.ACTIVITY) },
            onOpenCallLog = { navigator.push(MainScreen.CallLog) },
            onLockNow = onLockNow,
        )
        MainTab.GROUPS -> {
            LaunchedEffect(Unit) {
                repo.ensureGroups()
                repo.ensureUsers()
            }
            GroupsContent(
                groups = groups,
                onRefresh = repo::refreshGroups,
                onOpenGroup = { navigator.push(MainScreen.GroupDetail(it.id)) },
                listState = groupsList,
            )
        }
        MainTab.ACTIVITY -> ActivityContent()
    }
}

@Composable
private fun screenTitle(nav: NavState, groups: List<Group>?): String =
    when (val top = nav.top) {
        null -> stringResource(
            when (nav.tab) {
                MainTab.DASHBOARD -> R.string.main_tab_dashboard
                MainTab.USERS -> R.string.main_tab_users
                MainTab.ACTIONS -> R.string.main_title_actions
                MainTab.GROUPS -> R.string.main_tab_groups
                MainTab.ACTIVITY -> R.string.main_tab_activity
            },
        )
        is MainScreen.UserDetail -> stringResource(R.string.main_title_user)
        is MainScreen.GroupDetail -> groups?.firstOrNull { it.id == top.groupId }
            ?.let { stringResource(R.string.main_title_group, it.name) }
            ?: stringResource(R.string.main_tab_groups)
        MainScreen.Health -> stringResource(R.string.main_title_health)
        MainScreen.Settings -> stringResource(R.string.main_title_settings)
        MainScreen.About -> stringResource(R.string.main_title_about)
        MainScreen.CallLog -> stringResource(R.string.main_title_call_log)
        MainScreen.SignOut -> stringResource(R.string.main_settings_sign_out)
    }

/** Avatar com as iniciais da conta; abre Ajustes (F2-07 item 3). */
@Composable
private fun AvatarButton(initials: String, onClick: () -> Unit) {
    val label = stringResource(R.string.main_open_settings)
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = label },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .background(PassGestorTheme.colors.avatarContainer, CircleShape)
                .clearAndSetSemantics { },
        ) {
            if (initials.isNotEmpty()) {
                Text(
                    initials,
                    style = MaterialTheme.typography.labelLarge,
                    color = PassGestorTheme.colors.onAvatarContainer,
                )
            } else {
                Icon(Icons.Outlined.Person, contentDescription = null, tint = PassGestorTheme.colors.onAvatarContainer)
            }
        }
    }
}

private data class TabItem(val tab: MainTab, val icon: ImageVector, val label: Int)

@Composable
private fun BottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    val items = listOf(
        TabItem(MainTab.DASHBOARD, Icons.Outlined.Home, R.string.main_tab_dashboard),
        TabItem(MainTab.USERS, Icons.Outlined.Person, R.string.main_tab_users),
        TabItem(MainTab.ACTIONS, PassIcons.Grid, R.string.main_tab_actions),
        TabItem(MainTab.GROUPS, PassIcons.Group, R.string.main_tab_groups),
        TabItem(MainTab.ACTIVITY, PassIcons.Clock, R.string.main_tab_activity),
    )
    Column {
        HorizontalDivider(color = PassGestorTheme.colors.line)
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
            items.forEach { item ->
                NavigationBarItem(
                    selected = item.tab == current,
                    onClick = { onSelect(item.tab) },
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(stringResource(item.label), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.tertiary,
                        selectedTextColor = MaterialTheme.colorScheme.tertiary,
                        indicatorColor = Color.Transparent,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
