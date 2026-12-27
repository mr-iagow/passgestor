package app.passgestor.ui.main

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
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
import androidx.fragment.app.FragmentActivity
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityLog
import app.passgestor.security.VaultResult
import app.passgestor.security.CallLog
import app.passgestor.security.StoredAccount
import app.passgestor.ui.components.NavyTopBar
import app.passgestor.ui.components.PassIcons
import app.passgestor.ui.theme.AppearanceStore
import app.passgestor.ui.theme.PassGestorTheme
import app.passgestor.ui.users.EditUserContent
import app.passgestor.ui.users.InviteUserContent
import app.passgestor.ui.users.UserActionsDeps
import app.passgestor.ui.users.UserDetailContent
import app.passgestor.ui.users.UserFilter
import app.passgestor.ui.users.UsersContent
import app.passgestor.ui.users.UsersUiState
import app.passgestor.ui.users.UsersViewModel
import app.passgestor.ui.codes.CodesContent
import app.passgestor.ui.codes.CodesViewModel
import app.passgestor.ui.passwords.PasswordDetailContent
import app.passgestor.ui.passwords.PasswordFormContent
import app.passgestor.ui.passwords.PasswordFormMode
import app.passgestor.ui.passwords.PasswordWrites
import app.passgestor.ui.passwords.PasswordsContent
import app.passgestor.ui.passwords.PasswordsDeps
import app.passgestor.ui.share.SharePasswordContent
import app.passgestor.security.RevealedSecrets
import java.time.Instant
import java.time.LocalDate

/** Dependências da área logada (docs/CONTRATO.md 5.6). */
class MainDeps(
    val gateway: PassboltGateway,
    val callLog: CallLog,
    val activityLog: ActivityLog,  // Fase 3: A grava após cada escrita; B lista e exporta
    /** Fase 4 (contrato 9.3): cópia de senha e código (sensível) e de usuário e URL (normal). */
    val clipboard: app.passgestor.security.SecureClipboard,
    /** F3-08: false sem conta guardada ou sem biometria (interruptor desabilitado). */
    val canConfirmWrites: Boolean,
    /** F3-08: prompt biométrico de "Permitir alterações" (Vault.confirmWrites). */
    val confirmWrites: suspend (FragmentActivity) -> VaultResult<Unit>,
    val account: StoredAccount?,   // host, fingerprint (exibir), nome
    val appearance: AppearanceStore,
    val autoLockMinutes: Int = 2,
    val sessionId: Long,           // muda a cada login: recarregar dados
    /** Fase 5 (F5-17): impressão confiada da chave de metadados no cofre. */
    val metadataKeyVault: MetadataKeyVault,
)

/**
 * Área logada: barra superior azul-marinho, navegação inferior (Painel, Usuários, Senhas, Códigos,
 * Ações; F4-05) e as telas internas (Grupos e Atividade são internas desde a Fase 4). Somente leitura até "Permitir alterações" (F3-08), que vive
 * num ViewModel deste store: some no bloqueio e o app volta ao somente leitura.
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
    onExpectExternal: () -> Unit = {}, // antes do seletor do CSV (AutoLock.expectExternal; A liga)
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
            // Bloqueio, logoff, sessão expirada: nenhum segredo revelado sobrevive (contrato 9.5).
            if (activity?.isChangingConfigurations != true) {
                holder.clear()
                RevealedSecrets.clearAll()
            }
        }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        val repo = viewModel { MainRepository(deps.gateway) }
        val navigator = viewModel { MainNavigator() }
        val usersVm = viewModel { UsersViewModel() }
        val callLogVm = viewModel { CallLogViewModel(deps.callLog.asSource()) }
        val writesVm = viewModel { WritesViewModel(deps.gateway) }
        val activityVm = viewModel { ActivityViewModel(deps.activityLog.asSource()) }
        val codesVm = viewModel {
            CodesViewModel(deps.gateway, onSessionExpired = repo::reportSessionExpired, onResourceGone = repo::onResourceGone)
        }
        val metadataKey = viewModel {
            MetadataKeyController(deps.gateway, deps.metadataKeyVault, onSessionExpired = repo::reportSessionExpired)
        }
        // F5-08: "Abrir configurações do app" na seção TOTP usa a tolerância curta (como o CSV).
        CompositionLocalProvider(app.passgestor.ui.totp.LocalTotpExpectExternal provides onExpectExternal) {
            MainShellContent(
                deps = deps,
                repo = repo,
                navigator = navigator,
                usersVm = usersVm,
                callLogVm = callLogVm,
                writesVm = writesVm,
                activityVm = activityVm,
                codesVm = codesVm,
                metadataKey = metadataKey,
                onLockNow = onLockNow,
                onSessionExpired = onSessionExpired,
                onSignOut = onSignOut,
                onExpectExternal = onExpectExternal,
            )
        }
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
    writesVm: WritesViewModel,
    activityVm: ActivityViewModel,
    codesVm: CodesViewModel,
    metadataKey: MetadataKeyController,
    onLockNow: () -> Unit,
    onSessionExpired: () -> Unit,
    onSignOut: () -> Unit,
    onExpectExternal: () -> Unit,
) {
    val nav by navigator.state.collectAsState()
    val passwords by repo.passwords.collectAsState()
    val serverInfo by repo.serverInfo.collectAsState()
    val users by repo.users.collectAsState()
    val groups by repo.groups.collectAsState()
    val me by repo.me.collectAsState()
    val health by repo.health.collectAsState()
    val expired by repo.sessionExpired.collectAsState()
    val usersUi by usersVm.state.collectAsState()
    val appearance by deps.appearance.mode.collectAsState()
    val currentOnExpired by rememberUpdatedState(onSessionExpired)
    val currentOnSignOut by rememberUpdatedState(onSignOut)
    val writes by writesVm.state.collectAsState()
    val writesEnabled by writesVm.enabled.collectAsState()
    val activity by activityVm.state.collectAsState()
    val metadataKeyDialog by metadataKey.dialog.collectAsState()
    val metadataKeySettings by metadataKey.settings.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    val fragmentActivity = LocalActivity.current as? FragmentActivity

    LaunchedEffect(repo) { repo.start() }
    // F5-17 item 4: no início de cada sessão o núcleo recebe a impressão confiada guardada.
    LaunchedEffect(metadataKey) { metadataKey.deliverSaved() }
    LaunchedEffect(expired) { if (expired) currentOnExpired() }
    LaunchedEffect(writes.sessionExpired) { if (writes.sessionExpired) currentOnExpired() }
    // Modo desligado (botão, bloqueio, sessão nova): nenhuma tela de escrita fica aberta (C11).
    LaunchedEffect(writesEnabled) {
        if (!writesEnabled) {
            navigator.dropWriteScreens()
            metadataKey.onCancel() // diálogo de F5-17 aberto: nada gravado
        }
    }
    // Mensagens de uma vez: consome e mostra no escopo da tela (consumir muda a chave do efeito).
    val showMessage: (String) -> Unit = { text -> scope.launch { snackbar.showSnackbar(text) } }
    LaunchedEffect(writes.notice) {
        val notice = writes.notice ?: return@LaunchedEffect
        writesVm.consumeNotice()
        showMessage(resources.getString(notice.textRes()))
    }
    LaunchedEffect(metadataKeySettings.notice) {
        val notice = metadataKeySettings.notice ?: return@LaunchedEffect
        metadataKey.consumeNotice()
        showMessage(
            resources.getString(
                when (notice) {
                    MetadataKeyNotice.REPLACED -> R.string.main_metadata_key_replaced
                    MetadataKeyNotice.TOO_MANY_ATTEMPTS -> R.string.main_metadata_key_too_many
                    MetadataKeyNotice.FAILED -> R.string.main_metadata_key_replace_failed
                },
            ),
        )
    }
    LaunchedEffect(activity.exportResult) {
        val result = activity.exportResult ?: return@LaunchedEffect
        activityVm.consumeExportResult()
        showMessage(
            when (result) {
                is ExportResult.Saved ->
                    resources.getQuantityString(R.plurals.main_activity_exported, result.lines, result.lines)
                ExportResult.Failed -> resources.getString(R.string.main_activity_export_failed)
            },
        )
    }

    // F3-08 item 2: só com Ok o núcleo sai do somente leitura (WritesViewModel).
    val enableWrites: () -> Unit = {
        if (deps.canConfirmWrites) {
            writesVm.enable {
                if (fragmentActivity != null) deps.confirmWrites(fragmentActivity) else VaultResult.Error
            }
        }
    }
    val setWrites: (Boolean) -> Unit = { on -> if (on) enableWrites() else writesVm.disable() }

    if (writes.invalidated) {
        // Biometria trocada: o cofre já foi apagado (F2-05 item 6). Sem opção de ignorar.
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.main_writes_invalidated_title)) },
            text = { Text(stringResource(R.string.main_writes_invalidated_text)) },
            confirmButton = {
                TextButton(onClick = { currentOnSignOut() }) {
                    Text(stringResource(R.string.main_writes_invalidated_ok))
                }
            },
        )
    }

    // F5-17: "Confirmar a chave de metadados" na primeira escrita (só com o modo ligado).
    val pendingKey = metadataKeyDialog
    if (pendingKey != null && writesEnabled) {
        MetadataKeyTrustDialog(pendingKey, onTrust = metadataKey::onTrust, onCancel = metadataKey::onCancel)
    }

    // Rolagem das listas mantida ao trocar de aba (F2-07 item 7).
    val usersList = rememberLazyListState()
    val groupsList = rememberLazyListState()
    val codesList = rememberLazyListState()

    BackHandler(enabled = nav.canGoBack) { navigator.back() }

    val account = deps.account
    val meUser = me.data

    // Fase 5 (contrato 11.3): escritas de senha só com o modo ligado (null = desligado, C11).
    // [enabled] é conferido pelo ViewModel de A logo antes de chamar o gateway (C28).
    val passwordWrites = remember(writesEnabled, meUser, deps.activityLog, metadataKey) {
        if (!writesEnabled) null
        else PasswordWrites(
            enabled = { writesVm.enabled.value },
            activityLog = deps.activityLog,
            actor = meUser,
            metadataKey = metadataKey,
            onMessage = showMessage,
        )
    }
    // Fase 4 (contrato 9.4/9.5): o que as telas de senha de A recebem.
    val passwordsDeps = remember(deps.gateway, deps.clipboard, repo, passwordWrites) {
        PasswordsDeps(deps.gateway, deps.clipboard, repo, writes = passwordWrites)
    }
    val openNewPassword: (String) -> Unit = { folderId -> navigator.push(MainScreen.NewPassword(folderId)) }
    val openUsers: (UserFilter) -> Unit = { filter ->
        usersVm.openWith(filter)
        navigator.openRoot(MainTab.USERS)
    }
    val openUser: (User) -> Unit = { navigator.push(MainScreen.UserDetail(it.id)) }
    val top = nav.top

    // O que as telas de escrita de A recebem (contrato 7.4).
    val actionsDeps = remember(deps, meUser, repo) {
        UserActionsDeps(
            gateway = deps.gateway,
            activityLog = deps.activityLog,
            actor = meUser,
            reloadUsers = repo::refreshUsers,
            onSessionExpired = { currentOnExpired() },
            onMessage = showMessage,
        )
    }
    // Sucesso de convidar, suspender ou reativar: volta a Usuários, filtro Todos (F3-01, F3-03, F3-04).
    val doneToUsers: () -> Unit = {
        usersVm.openWith(UserFilter.ALL)
        navigator.finishTo(MainTab.USERS)
    }
    val openInvite: () -> Unit = { navigator.push(MainScreen.InviteUser) }
    // A seta da barra passa pelo dispatcher: a tela de escrita de A bloqueia o "Voltar" durante
    // a chamada (C12) com o próprio BackHandler, e isso vale para a seta também.
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val onBarBack: () -> Unit = {
        if (backDispatcher != null) backDispatcher.onBackPressed() else navigator.back()
    }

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
                title = screenTitle(nav, groups.data, passwords.data),
                subtitle = if (host != null) stringResource(R.string.main_subtitle, host)
                else stringResource(R.string.main_subtitle_no_host),
                onBack = if (top != null) onBarBack else null,
            ) {
                AvatarButton(accountInitials(meUser, account)) { navigator.push(MainScreen.Settings) }
            }
        },
        bottomBar = { BottomBar(nav.tab, navigator::select) },
        snackbarHost = { SnackbarHost(snackbar) },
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
                    meUser = meUser,
                    openUsers = openUsers,
                    openUser = openUser,
                    navigator = navigator,
                    onLockNow = onLockNow,
                    users = users,
                    groups = groups,
                    health = health,
                    usersUi = usersUi,
                    writesEnabled = writesEnabled,
                    writesBusy = writes.busy,
                    onEnableWrites = enableWrites,
                    onDisableWrites = writesVm::disable,
                    onInvite = openInvite,
                    activityVm = activityVm,
                    recentActivity = activity.recent,
                    actionsDeps = actionsDeps,
                    passwordsDeps = passwordsDeps,
                    codesVm = codesVm,
                    codesList = codesList,
                    onMessage = showMessage,
                    onNewPassword = openNewPassword,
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
                        writesEnabled = writesEnabled && meUser != null, // B1: sem me() não dá para esconder a própria conta
                        actions = actionsDeps,
                        onEdit = { navigator.push(MainScreen.EditUser(top.userId)) },
                        onDoneToUsers = doneToUsers,
                    )
                }
                MainScreen.InviteUser -> if (writesEnabled) {
                    InviteUserContent(
                        deps = actionsDeps,
                        users = users.data,
                        onDone = doneToUsers,
                        onOpenUser = { id -> navigator.push(MainScreen.UserDetail(id)) },
                    )
                }
                is MainScreen.EditUser -> if (writesEnabled) {
                    LaunchedEffect(Unit) { repo.ensureUsers() }
                    EditUserContent(
                        deps = actionsDeps,
                        user = users.data?.firstOrNull { it.id == top.userId },
                        onDone = { navigator.back() },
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
                MainScreen.Groups -> {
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
                MainScreen.Activity -> ActivityTab(activityVm, onExpectExternal)
                is MainScreen.PasswordDetail -> PasswordDetailContent(
                    deps = passwordsDeps,
                    resourceId = top.resourceId,
                    onOpenUser = { id -> navigator.push(MainScreen.UserDetail(id)) },
                    onOpenGroup = { id -> navigator.push(MainScreen.GroupDetail(id)) },
                    onEdit = { id -> if (writesEnabled) navigator.push(MainScreen.EditPassword(id)) },
                    onShare = { id -> if (writesEnabled) navigator.push(MainScreen.SharePassword(id)) },
                    onDeleted = { navigator.back() },
                )
                // Fase 5: telas de escrita de senha, só compostas com o modo ligado (C11).
                is MainScreen.NewPassword -> if (passwordsDeps.writes != null) {
                    PasswordFormContent(
                        deps = passwordsDeps,
                        mode = PasswordFormMode.New(top.folderId),
                        // F5-01 item 6: abre o Detalhe do item novo no lugar do formulário.
                        onDone = { id -> navigator.replaceTop(MainScreen.PasswordDetail(id)) },
                        onCancel = { navigator.back() },
                    )
                }
                is MainScreen.EditPassword -> if (passwordsDeps.writes != null) {
                    PasswordFormContent(
                        deps = passwordsDeps,
                        mode = PasswordFormMode.Edit(top.resourceId),
                        onDone = { navigator.back() },
                        onCancel = { navigator.back() },
                    )
                }
                is MainScreen.SharePassword -> if (passwordsDeps.writes != null) {
                    SharePasswordContent(
                        deps = passwordsDeps,
                        resourceId = top.resourceId,
                        onDone = { navigator.back() },
                    )
                }
                MainScreen.MetadataKey -> {
                    LaunchedEffect(Unit) { metadataKey.openSettings(withServer = true) }
                    MetadataKeyContent(
                        state = metadataKeySettings,
                        onRetry = metadataKey::refreshCurrent,
                        onReplace = {
                            metadataKey.replace { fp ->
                                if (fragmentActivity != null) deps.metadataKeyVault.replace(fragmentActivity, fp)
                                else VaultResult.Error
                            }
                        },
                    )
                }
                MainScreen.Health -> {
                    LaunchedEffect(Unit) { repo.ensureHealth() }
                    HealthContent(health, onCheckAgain = repo::refreshHealth)
                }
                MainScreen.Settings -> {
                    LaunchedEffect(Unit) { metadataKey.openSettings(withServer = false) }
                    SettingsContent(
                        me = meUser,
                        account = account,
                        autoLockMinutes = deps.autoLockMinutes,
                        appearance = appearance,
                        onAppearanceChange = deps.appearance::set,
                        onLockNow = onLockNow,
                        onOpenCallLog = { navigator.push(MainScreen.CallLog) },
                        onOpenAbout = { navigator.push(MainScreen.About) },
                        onSignOut = { navigator.push(MainScreen.SignOut) },
                        writesEnabled = writesEnabled,
                        canConfirmWrites = deps.canConfirmWrites,
                        writesBusy = writes.busy,
                        onWritesChange = setWrites,
                        metadataKeySubtitle = metadataKeySubtitle(metadataKeySettings.saved),
                        onOpenMetadataKey = { navigator.push(MainScreen.MetadataKey) },
                    )
                }
                MainScreen.About -> {
                    LaunchedEffect(Unit) { repo.ensureServerInfo() }
                    AboutContent(serverInfo = serverInfo)
                }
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
    meUser: User?,
    openUsers: (UserFilter) -> Unit,
    openUser: (User) -> Unit,
    navigator: MainNavigator,
    onLockNow: () -> Unit,
    users: Loadable<List<User>>,
    groups: Loadable<List<Group>>,
    health: Loadable<Health>,
    usersUi: UsersUiState,
    writesEnabled: Boolean,
    writesBusy: Boolean,
    onEnableWrites: () -> Unit,
    onDisableWrites: () -> Unit,
    onInvite: () -> Unit,
    activityVm: ActivityViewModel,
    recentActivity: List<ActivityEntry>,
    actionsDeps: UserActionsDeps,
    passwordsDeps: PasswordsDeps,
    codesVm: CodesViewModel,
    codesList: LazyListState,
    onMessage: (String) -> Unit,
    onNewPassword: (folderId: String) -> Unit,
) {
    when (tab) {
        MainTab.DASHBOARD -> {
            LaunchedEffect(Unit) { activityVm.open() }
            DashboardContent(
                today = LocalDate.now(),
                name = greetingName(meUser, deps.account),
                users = users,
                health = health,
                onRefresh = repo::refreshDashboard,
                onRetryUsers = repo::refreshUsers,
                onOpenUsers = openUsers,
                onOpenGroups = { navigator.push(MainScreen.Groups) },
                onOpenActions = { navigator.openRoot(MainTab.ACTIONS) },
                onOpenHealth = { navigator.push(MainScreen.Health) },
                recent = recentActivity,
                now = Instant.now(),
                onOpenActivity = { navigator.push(MainScreen.Activity) },
                onOpenPasswords = { navigator.openRoot(MainTab.PASSWORDS) },
            )
        }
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
                writesEnabled = writesEnabled && meUser != null, // B1: sem me() não dá para esconder a própria conta
                onInvite = onInvite,
                groups = groups,
                onNeedGroups = repo::ensureGroups,
                onRetryGroups = repo::refreshGroups,
                filterActions = usersVm,
                actions = actionsDeps,
                onEditUser = { navigator.push(MainScreen.EditUser(it.id)) },
            )
        }
        MainTab.ACTIONS -> ActionsContent(
            onOpenUsers = openUsers,
            onOpenGroups = { navigator.push(MainScreen.Groups) },
            onOpenHealth = { navigator.push(MainScreen.Health) },
            onOpenActivity = { navigator.push(MainScreen.Activity) },
            onOpenCallLog = { navigator.push(MainScreen.CallLog) },
            onLockNow = onLockNow,
            writesEnabled = writesEnabled,
            canConfirmWrites = deps.canConfirmWrites,
            writesBusy = writesBusy,
            onInvite = onInvite,
            onEnableWrites = onEnableWrites,
            onDisableWrites = onDisableWrites,
            // F5-01: pela Central, a Nova senha abre na aba Senhas, com destino na raiz.
            onNewPassword = {
                navigator.openRoot(MainTab.PASSWORDS)
                onNewPassword("")
            },
        )
        MainTab.PASSWORDS -> PasswordsContent(
            deps = passwordsDeps,
            onOpenItem = { id -> navigator.push(MainScreen.PasswordDetail(id)) },
            onNewPassword = { folderId -> if (writesEnabled) onNewPassword(folderId) },
        )
        MainTab.CODES -> CodesContent(
            deps = passwordsDeps,
            vm = codesVm,
            onOpenItem = { id -> navigator.push(MainScreen.PasswordDetail(id)) },
            onMessage = onMessage,
            listState = codesList,
        )
    }
}

@Composable
private fun screenTitle(nav: NavState, groups: List<Group>?, passwords: PasswordData?): String =
    when (val top = nav.top) {
        null -> stringResource(
            when (nav.tab) {
                MainTab.DASHBOARD -> R.string.main_tab_dashboard
                MainTab.USERS -> R.string.main_tab_users
                MainTab.PASSWORDS -> R.string.main_tab_passwords
                MainTab.CODES -> R.string.main_tab_codes
                MainTab.ACTIONS -> R.string.main_title_actions
            },
        )
        MainScreen.Groups -> stringResource(R.string.main_tab_groups)
        MainScreen.Activity -> stringResource(R.string.main_tab_activity)
        is MainScreen.PasswordDetail -> passwordTitle(passwords, top.resourceId)
            ?: stringResource(R.string.main_item_unnamed)
        is MainScreen.UserDetail -> stringResource(R.string.main_title_user)
        is MainScreen.GroupDetail -> groups?.firstOrNull { it.id == top.groupId }
            ?.let { stringResource(R.string.main_title_group, it.name) }
            ?: stringResource(R.string.main_tab_groups)
        MainScreen.Health -> stringResource(R.string.main_title_health)
        MainScreen.Settings -> stringResource(R.string.main_title_settings)
        MainScreen.About -> stringResource(R.string.main_title_about)
        MainScreen.CallLog -> stringResource(R.string.main_title_call_log)
        MainScreen.InviteUser -> stringResource(R.string.main_title_invite)
        is MainScreen.EditUser -> stringResource(R.string.main_title_edit_user)
        is MainScreen.NewPassword -> stringResource(R.string.main_title_new_password)
        // O nome do item no título: conferir antes de gravar (aceite da Fase 5, P10).
        is MainScreen.EditPassword -> passwordTitle(passwords, top.resourceId)
            ?.let { stringResource(R.string.main_title_edit_password, it) }
            ?: stringResource(R.string.main_title_edit_password_unnamed)
        is MainScreen.SharePassword -> passwordTitle(passwords, top.resourceId)
            ?.let { stringResource(R.string.main_title_share_password, it) }
            ?: stringResource(R.string.main_title_share_password_unnamed)
        MainScreen.MetadataKey -> stringResource(R.string.main_title_metadata_key)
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

private fun WritesNotice.textRes(): Int = when (this) {
    WritesNotice.TOO_MANY_ATTEMPTS -> R.string.main_writes_too_many
    WritesNotice.BIOMETRIC_ERROR -> R.string.main_writes_biometric_error
    WritesNotice.NO_BIOMETRIC -> R.string.main_settings_writes_unavailable
    WritesNotice.ENABLE_FAILED -> R.string.main_writes_enable_failed
    WritesNotice.DISABLE_FAILED -> R.string.main_writes_disable_failed
}

private data class TabItem(val tab: MainTab, val icon: ImageVector, val label: Int)

@Composable
private fun BottomBar(current: MainTab, onSelect: (MainTab) -> Unit) {
    val items = listOf(
        TabItem(MainTab.DASHBOARD, Icons.Outlined.Home, R.string.main_tab_dashboard),
        TabItem(MainTab.USERS, Icons.Outlined.Person, R.string.main_tab_users),
        TabItem(MainTab.PASSWORDS, MainIcons.Key, R.string.main_tab_passwords),
        TabItem(MainTab.CODES, MainIcons.Timer, R.string.main_tab_codes),
        TabItem(MainTab.ACTIONS, PassIcons.Grid, R.string.main_tab_actions),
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
