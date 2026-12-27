package app.passgestor.ui.passwords

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.passgestor.R
import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import app.passgestor.data.SecretData
import app.passgestor.data.TotpCode
import app.passgestor.ui.UiError
import app.passgestor.ui.components.CenteredProgress
import app.passgestor.ui.components.EmptyText
import app.passgestor.ui.components.InlineError
import app.passgestor.ui.components.ListRow
import app.passgestor.ui.components.LoadErrorContent
import app.passgestor.ui.components.MessageCard
import app.passgestor.ui.components.MessageTone
import app.passgestor.ui.components.Pill
import app.passgestor.ui.components.PillTone
import app.passgestor.ui.components.SectionHeader
import app.passgestor.ui.main.Loadable
import app.passgestor.ui.theme.PassGestorTheme
import java.time.Instant
import kotlinx.coroutines.launch

/** Prefixo da chave do ViewModel do Detalhe (um por item, no store do MainShell). */
private const val DETAIL_KEY = "app.passgestor.ui.passwords.Detail"

/**
 * Detalhe do item (ver [PasswordDetailContent]). Sem `deps.writes`, nenhum botão de escrita (C11);
 * com o modo ligado, as ações por nível de F5-12 (Editar, Compartilhar, Mover, Favoritar, Excluir).
 */
@Composable
internal fun PasswordDetailRoot(
    deps: PasswordsDeps,
    resourceId: String,
    onOpenUser: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    modifier: Modifier,
    onEdit: (String) -> Unit = {},
    onShare: (String) -> Unit = {},
    onDeleted: () -> Unit = {},
) {
    val repo = deps.repo
    val passwords by repo.passwords.collectAsState()
    val vm: PasswordDetailViewModel = viewModel(key = "$DETAIL_KEY:$resourceId") {
        PasswordDetailViewModel(
            resourceId = resourceId,
            gateway = deps.gateway,
            clipboard = deps.clipboard,
            onResourceGone = repo::onResourceGone,
            onSessionExpired = repo::reportSessionExpired,
        )
    }
    val state by vm.state.collectAsState()
    val res = LocalResources.current
    LaunchedEffect(Unit) { repo.ensurePasswords() }
    val data = passwords.data
    val resource = data?.resources?.firstOrNull { it.id == resourceId }
    val present = resource != null
    val hasTotp = resource?.hasTotp == true && kindOf(resource) != ResourceKind.UNSUPPORTED
    val writesOn = deps.writes != null
    // Ao abrir (e ao voltar): "Quem tem acesso" e o código TOTP. O segredo, só por toque (C18).
    // Com alterações ligadas, "Quem tem acesso" é recarregado ao voltar (C26: depois de
    // Compartilhar ou Editar) e quando o item muda na lista.
    LaunchedEffect(present, hasTotp, resource?.modified) {
        resource?.let { vm.start(hasTotp, reloadPermissions = writesOn, version = it.modified) }
    }
    LeaveEffect(vm::leave)

    // Fase 5: ações de escrita (F5-03, F5-06, F5-07, F5-12).
    val actionsVm: PasswordActionsViewModel = viewModel(key = "$DETAIL_KEY:actions:$resourceId") {
        PasswordActionsViewModel(clock = { Instant.ofEpochMilli(deps.clock()) })
    }
    val writeState by actionsVm.state.collectAsState()
    val lockBusy by PasswordWriteLock.Global.busy.collectAsState()
    val currentDeps by rememberUpdatedState(deps)
    val currentOnDeleted by rememberUpdatedState(onDeleted)
    LeaveEffect(actionsVm::discard)
    LaunchedEffect(writeState.done) {
        val done = writeState.done ?: return@LaunchedEffect
        val text = when (done.action) {
            DetailWrite.FAVORITE ->
                res.getString(if (done.on) R.string.passwords_favorite_done_on else R.string.passwords_favorite_done_off)
            DetailWrite.MOVE -> res.getString(R.string.passwords_move_done, done.folderName.ifBlank { res.getString(R.string.passwords_root) })
            DetailWrite.DELETE ->
                if (done.alreadyGone) res.getString(R.string.passwords_delete_already_gone)
                else res.getString(R.string.passwords_delete_done, done.name.ifBlank { res.getString(R.string.passwords_unreadable_name) })
        }
        currentDeps.writes?.onMessage?.invoke(text)
        actionsVm.consumeDone()
        if (done.action == DetailWrite.DELETE) currentOnDeleted()
    }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.message) {
        val kind = state.message ?: return@LaunchedEffect
        vm.consumeMessage()
        snackbar.showSnackbar(res.getString(copyMessageRes(kind)))
    }
    val context = LocalContext.current
    val openUrl: (String) -> Unit = { url ->
        if (isOpenableUrl(url)) {
            try {
                // Navegador do sistema; o app bloqueia ao sair, como sempre (sem expectExternal).
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())).addCategory(Intent.CATEGORY_BROWSABLE),
                )
            } catch (_: ActivityNotFoundException) {
                scope.launch { snackbar.showSnackbar(res.getString(R.string.passwords_no_browser)) }
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        when {
            data == null && passwords.error != null -> LoadErrorContent(
                passwords.error!!,
                onRetry = repo::refreshPasswords,
                loading = passwords.loading,
            )
            data == null -> CenteredProgress()
            // Item recém-criado (F5-01 item 6) ainda não está na lista que recarrega.
            resource == null && passwords.loading -> CenteredProgress()
            resource == null -> Column(Modifier.fillMaxSize().padding(16.dp)) {
                MessageCard(text = stringResource(R.string.passwords_detail_gone), tone = MessageTone.INFO)
            }
            else -> {
                val tree = remember(data) { FolderTree(data.folders, data.resources) }
                PasswordDetailBody(
                    resource = resource,
                    path = tree.pathTo(tree.folderOf(resource)),
                    state = state,
                    // O texto vem do guardador (só memória), e só quando algo está revelado.
                    secret = if (state.revealed.isNotEmpty()) vm.secret() else null,
                    now = Instant.ofEpochMilli(deps.clock()),
                    clock = deps.clock,
                    actions = DetailActions(
                        toggle = vm::toggle,
                        toggleField = vm::toggleField,
                        copy = vm::copy,
                        copyCode = vm::copyCode,
                        copyPlain = vm::copyPlain,
                        rolloverTotp = vm::loadTotp,
                        retryTotp = vm::loadTotp,
                        retryPermissions = vm::retryPermissions,
                        openUrl = openUrl,
                        openUser = onOpenUser,
                        openGroup = onOpenGroup,
                    ),
                    writeUi = if (writesOn) {
                        val env = { currentDeps.writeEnv() }
                        DetailWriteUi(
                            actions = detailWriteActions(resource, writesOn),
                            state = writeState,
                            lockBusy = lockBusy,
                            onFavorite = { env()?.let { actionsVm.toggleFavorite(it, resource) } },
                            onEdit = { onEdit(resource.id) },
                            onShare = { onShare(resource.id) },
                            onMove = { actionsVm.openMove(moveBlockedAtOrigin(tree, resource)) },
                            onDelete = actionsVm::openDelete,
                            onDismissError = actionsVm::dismissError,
                        )
                    } else {
                        null
                    },
                )
                if (writesOn) {
                    DetailWriteDialogs(
                        resource = resource,
                        tree = tree,
                        state = writeState,
                        permissions = state.permissions,
                        vm = actionsVm,
                        env = { currentDeps.writeEnv() },
                    )
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
}

/** Ações da tela (agrupadas para o corpo ficar sem ViewModel, como nos previews). */
internal class DetailActions(
    val toggle: (SecretPart) -> Unit = {},
    val toggleField: (Int) -> Unit = {},
    val copy: (SecretPart, Int) -> Unit = { _, _ -> },
    val copyCode: () -> Unit = {},
    val copyPlain: (String, CopyKind) -> Unit = { _, _ -> },
    val rolloverTotp: () -> Unit = {},
    val retryTotp: () -> Unit = {},
    val retryPermissions: () -> Unit = {},
    val openUrl: (String) -> Unit = {},
    val openUser: (String) -> Unit = {},
    val openGroup: (String) -> Unit = {},
)

/**
 * Saiu do Detalhe (voltar, trocar de aba, bloqueio): descarta o segredo e o código
 * (F4-09 item 3). Girar a tela não conta como sair.
 */
@Composable
private fun LeaveEffect(leave: () -> Unit) {
    val activity = LocalActivity.current
    val current by rememberUpdatedState(leave)
    DisposableEffect(Unit) {
        onDispose { if (activity?.isChangingConfigurations != true) current() }
    }
}

@Composable
internal fun PasswordDetailBody(
    resource: Resource,
    path: List<app.passgestor.data.Folder>,
    state: PasswordDetailState,
    secret: SecretData?,
    now: Instant,
    clock: () -> Long,
    actions: DetailActions,
    writeUi: DetailWriteUi? = null,
) {
    val kind = kindOf(resource)
    val unsupported = kind == ResourceKind.UNSUPPORTED
    val gone = state.gone
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Header(resource, kind, path, now, writeUi)
        val cardModifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
        if (gone) {
            MessageCard(text = stringResource(R.string.passwords_detail_gone), modifier = cardModifier)
        }
        expiryOf(resource)?.takeIf { isExpired(resource, now) }?.let {
            val date = formatDate(resource.expired).orEmpty()
            MessageCard(
                text = stringResource(R.string.passwords_expired_on, date),
                tone = MessageTone.INFO,
                modifier = cardModifier,
            )
        }
        if (resource.unreadable) {
            MessageCard(stringResource(R.string.passwords_detail_unreadable), cardModifier, tone = MessageTone.INFO)
        }
        if (unsupported) {
            MessageCard(stringResource(R.string.passwords_detail_unsupported), cardModifier, tone = MessageTone.INFO)
        }
        // Fase 5: ações por nível (F5-12), só com "Permitir alterações".
        if (writeUi != null && !gone) DetailWriteSection(writeUi, cardModifier)

        // Usuário (cópia normal, F4-04 item 5).
        if (resource.username.isNotBlank()) {
            SectionHeader(stringResource(R.string.passwords_section_username))
            ValueRow(resource.username) {
                ActionButton(stringResource(R.string.passwords_action_copy)) {
                    actions.copyPlain(resource.username, CopyKind.USERNAME)
                }
            }
        }

        // URLs: "Abrir" só com http/https (F4-08 item 3).
        val uris = resource.uris.filter { it.isNotBlank() }
        if (uris.isNotEmpty()) {
            SectionHeader(stringResource(R.string.passwords_section_urls))
            uris.forEach { url ->
                ValueRow(url) {
                    if (isOpenableUrl(url)) {
                        ActionButton(stringResource(R.string.passwords_action_open)) { actions.openUrl(url) }
                    }
                    ActionButton(stringResource(R.string.passwords_action_copy)) { actions.copyPlain(url, CopyKind.URL) }
                }
            }
        }

        val secretsEnabled = !gone && !unsupported
        // Senha (F4-09). "Só TOTP" não tem esta seção.
        if (resource.hasPassword && !unsupported) {
            SectionHeader(stringResource(R.string.passwords_section_password))
            val shown = SecretPart.PASSWORD in state.revealed && secret != null
            SecretRow(
                part = SecretPart.PASSWORD,
                text = if (shown) secret!!.password.ifEmpty { stringResource(R.string.passwords_no_password) } else null,
                monospace = shown && secret!!.password.isNotEmpty(),
                state = state,
                enabled = secretsEnabled,
                actions = actions,
            )
            SecretError(state, SecretPart.PASSWORD)
        }

        // Código TOTP (F4-10).
        if (resource.hasTotp && !unsupported) {
            SectionHeader(stringResource(R.string.passwords_section_code))
            TotpSection(state.totp, clock, actions, enabled = !gone)
        }

        // Descrição dos metadados: direto.
        if (resource.description.isNotBlank()) {
            SectionHeader(stringResource(R.string.passwords_section_description))
            Text(
                resource.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(16.dp),
            )
        }

        // Notas protegidas: dentro do segredo, mesma decifragem da senha.
        if (!unsupported && (hasProtectedNotes(resource) || !secret?.description.isNullOrEmpty())) {
            SectionHeader(stringResource(R.string.passwords_section_notes))
            val shown = SecretPart.NOTES in state.revealed && secret != null
            SecretRow(
                part = SecretPart.NOTES,
                text = if (shown) secret!!.description.ifEmpty { stringResource(R.string.passwords_no_notes) } else null,
                monospace = false,
                state = state,
                enabled = secretsEnabled,
                actions = actions,
            )
            SecretError(state, SecretPart.NOTES)
        }

        // Campos extras (F4-08 item 7): valores tratados como secretos.
        if (!unsupported && (hasProtectedFields(resource) || !secret?.customFields.isNullOrEmpty())) {
            SectionHeader(stringResource(R.string.passwords_section_fields))
            CustomFieldsSection(secret, state, secretsEnabled, actions)
            SecretError(state, SecretPart.FIELDS)
        }

        AccessHeader(onManage = writeUi?.takeIf { it.actions.manageAccess && !gone }?.let { w -> { w.onShare() } }, enabled = writeUi?.let { !it.disabled } ?: true)
        AccessSection(state.permissions, actions)
        if (writeUi != null && writeUi.actions.delete && !gone) DangerZone(writeUi)
        Spacer(Modifier.padding(bottom = 24.dp))
    }
}

@Composable
private fun Header(
    resource: Resource,
    kind: ResourceKind,
    path: List<app.passgestor.data.Folder>,
    now: Instant,
    writeUi: DetailWriteUi? = null,
) {
    val modified = formatDate(resource.modified)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindIcon(kind, resource.unreadable, size = 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        resourceName(resource),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (writeUi != null && writeUi.actions.favorite) {
                        // F5-07: a estrela vira botão com o modo ligado.
                        Spacer(Modifier.width(2.dp))
                        FavoriteToggle(resource.favorite, writeUi)
                    } else if (resource.favorite) {
                        Spacer(Modifier.width(6.dp))
                        FavoriteStar(size = 18)
                    }
                }
                Text(
                    pathText(path, stringResource(R.string.passwords_root), stringResource(R.string.passwords_path_separator)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (modified != null) {
                    Text(
                        stringResource(R.string.passwords_modified, modified),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (isExpired(resource, now)) {
                Spacer(Modifier.width(8.dp))
                Pill(stringResource(R.string.passwords_expired_badge), PillTone.NEGATIVE)
            }
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

/** Linha de valor com ações à direita (lista densa, superfície lisa). */
@Composable
private fun ValueRow(
    value: String,
    monospace: Boolean = false,
    label: String? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .heightIn(min = 52.dp)
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                if (label != null) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    value,
                    style = MaterialTheme.typography.bodyLarge,
                    fontFamily = if (monospace) FontFamily.Monospace else null,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.width(4.dp))
            actions()
        }
        HorizontalDivider(color = PassGestorTheme.colors.line)
    }
}

/** Botão de texto; [loading] troca o texto pelo indicador (C1). */
@Composable
private fun ActionButton(
    label: String,
    enabled: Boolean = true,
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    val busyLabel = stringResource(R.string.passwords_action_busy)
    TextButton(onClick = onClick, enabled = enabled && !loading) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(16.dp)
                    .semantics { contentDescription = busyLabel },
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(label)
    }
}

/** Senha ou notas: mascarada com "Mostrar"/"Ocultar" e "Copiar" (F4-09). [text] null = oculta. */
@Composable
private fun SecretRow(
    part: SecretPart,
    text: String?,
    monospace: Boolean,
    state: PasswordDetailState,
    enabled: Boolean,
    actions: DetailActions,
) {
    val busy = state.busy
    ValueRow(text ?: stringResource(R.string.passwords_masked), monospace = monospace) {
        ActionButton(
            stringResource(if (text != null) R.string.passwords_action_hide else R.string.passwords_action_show),
            enabled = enabled && busy == null,
            loading = busy == SecretBusy(part, copy = false),
        ) { actions.toggle(part) }
        ActionButton(
            stringResource(R.string.passwords_action_copy),
            enabled = enabled && busy == null,
            loading = busy == SecretBusy(part, copy = true),
        ) { actions.copy(part, -1) }
    }
}

/** Erro de "Mostrar"/"Copiar" só na seção do botão tocado (C2, C3, C21, falha ao decifrar). */
@Composable
private fun SecretError(state: PasswordDetailState, part: SecretPart) {
    val error = state.secretError ?: return
    if (state.secretErrorPart != part || state.gone) return
    MessageCard(
        text = passwordErrorMessage(error),
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

@Composable
private fun CustomFieldsSection(
    secret: SecretData?,
    state: PasswordDetailState,
    enabled: Boolean,
    actions: DetailActions,
) {
    val shown = SecretPart.FIELDS in state.revealed && secret != null
    val busy = state.busy
    if (!shown) {
        ValueRow(stringResource(R.string.passwords_fields_hint)) {
            ActionButton(
                stringResource(R.string.passwords_action_show),
                enabled = enabled && busy == null,
                loading = busy == SecretBusy(SecretPart.FIELDS, copy = false),
            ) { actions.toggle(SecretPart.FIELDS) }
        }
        return
    }
    val fields = secret!!.customFields
    if (fields.isEmpty()) {
        ValueRow(stringResource(R.string.passwords_no_fields)) {
            ActionButton(stringResource(R.string.passwords_action_hide)) { actions.toggle(SecretPart.FIELDS) }
        }
        return
    }
    fields.forEachIndexed { i, field ->
        val visible = i in state.revealedFields
        ValueRow(
            value = if (visible) field.value else stringResource(R.string.passwords_masked),
            monospace = visible,
            label = field.name.ifBlank { stringResource(R.string.passwords_field_unnamed) },
        ) {
            ActionButton(
                stringResource(if (visible) R.string.passwords_action_hide else R.string.passwords_action_show),
                enabled = enabled,
            ) { actions.toggleField(i) }
            ActionButton(stringResource(R.string.passwords_action_copy), enabled = enabled && busy == null) {
                actions.copy(SecretPart.FIELDS, i)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
        ActionButton(stringResource(R.string.passwords_action_hide)) { actions.toggle(SecretPart.FIELDS) }
    }
}

@Composable
private fun TotpSection(totp: Loadable<TotpCode>, clock: () -> Long, actions: DetailActions, enabled: Boolean) {
    val code = totp.data
    val error = totp.error
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        when {
            code != null && enabled -> TotpCodeView(
                code = code,
                clock = clock,
                onCopy = actions.copyCode,
                onRollover = actions.rolloverTotp,
            )
            error != null -> {
                Text(
                    passwordErrorMessage(error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = 12.dp),
                )
                if (enabled) {
                    TextButton(onClick = actions.retryTotp, enabled = !totp.loading) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
            totp.loading -> {
                val label = stringResource(R.string.passwords_totp_loading)
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .size(24.dp)
                        .semantics { contentDescription = label },
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            stringResource(R.string.passwords_totp_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, end = 12.dp),
        )
    }
    HorizontalDivider(color = PassGestorTheme.colors.line)
}

/** "Quem tem acesso" (F4-08 item 8): erro só nesta seção, com "Tentar novamente". */
@Composable
private fun AccessSection(permissions: Loadable<List<Permission>>, actions: DetailActions) {
    val list = permissions.data
    val error = permissions.error
    when {
        list == null && error != null -> AccessError(error, permissions.loading, actions)
        list == null -> Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        else -> {
            if (error != null) AccessError(error, permissions.loading, actions)
            if (list.isEmpty()) {
                EmptyText(stringResource(R.string.passwords_access_empty))
            } else {
                list.forEach { p -> PermissionRow(p, actions) }
            }
        }
    }
}

@Composable
private fun AccessError(error: UiError, loading: Boolean, actions: DetailActions) {
    if (error.kind == app.passgestor.data.ErrorKind.RESOURCE_GONE) {
        MessageCard(
            text = passwordErrorMessage(error),
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        return
    }
    InlineError(
        prefix = stringResource(R.string.passwords_access_error),
        error = error,
        onRetry = actions.retryPermissions,
        enabled = !loading,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun PermissionRow(p: Permission, actions: DetailActions) {
    val isUser = p.kind == PermissionKind.USER
    val title = p.name.ifBlank { p.email }
    val subtitle = if (isUser) p.email.takeIf { it.isNotBlank() && it != title } else stringResource(R.string.passwords_access_group)
    ListRow(
        title = title,
        subtitle = subtitle,
        onClick = if (p.id.isNotBlank()) {
            { if (isUser) actions.openUser(p.id) else actions.openGroup(p.id) }
        } else {
            null
        },
        trailing = {
            Pill(
                stringResource(levelRes(p.level)),
                if (p.level == PermissionLevel.OWNER) PillTone.POSITIVE else PillTone.NEUTRAL,
            )
        },
    )
}

// ---- Previews (dados fictícios) ----

@app.passgestor.ui.components.ThemePreviews
@Composable
private fun PasswordDetailPreview() {
    PassGestorTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            PasswordDetailBody(
                resource = previewResource(
                    "3", "Painel de DNS", "noc", listOf("https://dns.example.test", "ssh://dns.example.test"),
                    folder = "f1", type = "v5-default-with-totp", hasTotp = true, favorite = true,
                ),
                path = previewData.folders.take(1),
                state = PasswordDetailState(
                    permissions = Loadable(
                        listOf(
                            Permission(PermissionKind.USER, "u1", "Ana Souza", "ana@example.com", PermissionLevel.OWNER),
                            Permission(PermissionKind.GROUP, "g1", "NOC", "", PermissionLevel.READ),
                        ),
                    ),
                    totp = Loadable(TotpCode("3", "123456", 6, 30, 17, null)),
                ),
                secret = null,
                now = Instant.parse("2026-12-27T12:00:00Z"),
                clock = { 13_000L },
                actions = DetailActions(),
            )
        }
    }
}
