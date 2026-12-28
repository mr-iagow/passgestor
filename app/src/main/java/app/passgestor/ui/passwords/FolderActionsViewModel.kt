package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.passgestor.data.ErrorKind
import app.passgestor.data.Folder
import app.passgestor.security.ActivityAction
import app.passgestor.security.FolderActivity
import app.passgestor.ui.UiError
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Criar, renomear (contrato 11.8) e excluir pastas (12.6, só pasta vazia) na aba Senhas. Um
// ViewModel no store do MainShell, ao lado do da lista. O nome digitado fica só aqui (memória,
// C19). Uma escrita de senha ou pasta por vez no app ([PasswordWriteLock], C28); nada é repetido
// sozinho (C12).

enum class FolderWrite { CREATE, RENAME, DELETE }

/** Diálogo "Nova pasta" / "Renomear pasta" aberto. */
@Immutable
data class FolderDialog(
    val kind: FolderWrite,
    /** Onde a pasta fica: pasta-mãe da nova ou pai da renomeada ("" = raiz). */
    val parentId: String,
    /** Renomear: pasta renomeada. */
    val folderId: String = "",
    /** Renomear: nome atual. */
    val originalName: String = "",
    /** Texto digitado (nome de pasta: não é segredo, mas não vai para log). */
    val name: String = "",
    /** Validação local do último "Criar"/"Salvar"; some ao digitar. */
    val issue: FolderNameIssue? = null,
) {
    override fun toString() = "FolderDialog(kind=$kind, name=${name.length} chars, issue=$issue)"
}

/**
 * "Excluir pasta" aberto (contrato 12.6). [notEmpty]: diálogo só informativo, sem botão de
 * excluir (na árvore carregada ou pelo NOT_EMPTY do núcleo).
 */
@Immutable
data class FolderDeleteDialog(
    val folderId: String,
    /** Nome mostrado e gravado na atividade (pasta legível: renomear/excluir exigem). */
    val name: String,
    /** Pai efetivo na árvore ("" = raiz): a lista sobe para ele depois. */
    val parentId: String,
    val notEmpty: Boolean,
) {
    override fun toString() = "FolderDeleteDialog(notEmpty=$notEmpty)"
}

/** Sucesso, até a tela mostrar a mensagem (e abrir a pasta nova). */
@Immutable
data class FolderWriteDone(val kind: FolderWrite, val folderId: String)

@Immutable
data class FolderWriteState(
    val dialog: FolderDialog? = null,
    val running: Boolean = false,
    /** Erro da gravação, mostrado no diálogo (C2, C23). */
    val error: UiError? = null,
    val done: FolderWriteDone? = null,
    /** RESOURCE_GONE: o diálogo fecha e a tela avisa (a lista já foi recarregada, C21). */
    val gone: FolderWrite? = null,
    /**
     * UNREACHABLE: o diálogo fecha (sem "Criar" à mão para repetir e duplicar a pasta, P2 da
     * revisão) e a tela avisa "pode ou não ter sido feita"; a lista já foi recarregada.
     */
    val uncertain: FolderWrite? = null,
    /** "Excluir pasta" aberto (confirmação ou aviso de pasta não vazia). */
    val delete: FolderDeleteDialog? = null,
    /**
     * Depois de excluir (sucesso, RESOURCE_GONE ou UNREACHABLE): pasta que a lista abre (a
     * pasta-mãe da excluída). Some junto com [done], [gone] ou [uncertain].
     */
    val leaveTo: String? = null,
) {
    override fun toString() =
        "FolderWriteState(dialog=$dialog, delete=$delete, running=$running, error=${error?.kind}, done=$done, " +
            "gone=$gone, uncertain=$uncertain, leaveTo=${leaveTo != null})"
}

class FolderActionsViewModel(
    private val clock: () -> Instant = { Instant.now() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {

    private val _state = MutableStateFlow(FolderWriteState())
    val state: StateFlow<FolderWriteState> = _state.asStateFlow()

    /** "Nova pasta" em [parentId] ("" = raiz). */
    fun openCreate(parentId: String) {
        if (_state.value.running) return
        _state.value = FolderWriteState(dialog = FolderDialog(FolderWrite.CREATE, parentId))
    }

    /** "Renomear pasta": campo começa com o nome atual. [parentId] = pai efetivo na árvore. */
    fun openRename(folder: Folder, parentId: String) {
        if (_state.value.running || folder.unreadable) return
        _state.value = FolderWriteState(
            dialog = FolderDialog(FolderWrite.RENAME, parentId, folder.id, folder.name, folder.name),
        )
    }

    /**
     * "Excluir pasta" (12.6): pasta aberta, legível. Com subpastas ou itens na [tree] carregada,
     * abre só o aviso (nenhuma chamada nem atividade); vazia, a confirmação simples.
     */
    fun openDelete(folder: Folder, tree: FolderTree) {
        if (_state.value.running || folder.unreadable) return
        _state.value = FolderWriteState(
            delete = FolderDeleteDialog(
                folderId = folder.id,
                name = folder.name,
                parentId = tree.parentOf(folder),
                notEmpty = !folderIsEmpty(tree, folder.id),
            ),
        )
    }

    /**
     * "Excluir" da confirmação. Confere de novo na [tree] atual (a lista pode ter recarregado com
     * conteúdo novo): não vazia vira o aviso, sem chamar. [parentName] = pasta-mãe para a
     * atividade (null = raiz). NOT_EMPTY do núcleo: mesmo aviso e recarrega a lista.
     */
    fun confirmDelete(env: PasswordWriteEnv, tree: FolderTree, parentName: String?) {
        val s = _state.value
        val d = s.delete ?: return
        if (s.running || d.notEmpty) return
        if (!folderIsEmpty(tree, d.folderId)) {
            _state.update { it.copy(delete = d.copy(notEmpty = true), error = null) }
            return
        }
        if (!env.lock.tryAcquire()) return
        _state.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            try {
                val result = runLoggedWrite(
                    env = env,
                    entry = { _: Unit?, error ->
                        folderActivityEntry(
                            at = clock(),
                            actor = env.actor,
                            action = ActivityAction.FOLDER_DELETE,
                            target = FolderTarget(d.folderId, d.name),
                            detail = FolderActivity.createDetail(parentName),
                            error = error,
                        )
                    },
                ) { env.gateway.deleteFolder(d.folderId) }
                if (result is WriteResult.Failed && result.error.kind == ErrorKind.NOT_EMPTY) {
                    // Há conteúdo que a lista não mostrava: recarrega (runLoggedWrite não recarrega).
                    runCatching { env.refreshPasswords() }
                }
                _state.update { cur ->
                    when (result) {
                        is WriteResult.Ok -> FolderWriteState(
                            done = FolderWriteDone(FolderWrite.DELETE, d.folderId),
                            leaveTo = d.parentId,
                        )
                        WriteResult.Refused -> cur.copy(running = false, error = UiError(ErrorKind.READ_ONLY))
                        is WriteResult.Failed -> when (result.error.kind) {
                            ErrorKind.SESSION_EXPIRED -> FolderWriteState()
                            ErrorKind.RESOURCE_GONE -> FolderWriteState(gone = FolderWrite.DELETE, leaveTo = d.parentId)
                            ErrorKind.UNREACHABLE -> FolderWriteState(uncertain = FolderWrite.DELETE, leaveTo = d.parentId)
                            ErrorKind.NOT_EMPTY -> FolderWriteState(delete = d.copy(notEmpty = true))
                            else -> cur.copy(running = false, error = result.error)
                        }
                    }
                }
            } finally {
                env.lock.release()
            }
        }
    }

    fun onNameChange(value: String) {
        _state.update { s ->
            val d = s.dialog
            if (d == null || s.running) s else s.copy(dialog = d.copy(name = value, issue = null), error = null)
        }
    }

    /** "Cancelar": nenhuma chamada nem atividade. Ignorado durante o envio (C12). */
    fun dismiss() {
        _state.update { if (it.running) it else FolderWriteState() }
    }

    /**
     * "Criar"/"Salvar". Validação local antes (vazio, longo, controle, irmã com o mesmo nome);
     * renomear sem mudar o nome fecha sem gravar. [parentName]: nome da pasta-mãe para a atividade
     * (null = raiz).
     */
    fun confirm(env: PasswordWriteEnv, tree: FolderTree, parentName: String?) {
        val s = _state.value
        val d = s.dialog ?: return
        // Excluir não tem campo de nome: usa [confirmDelete].
        if (s.running || d.kind == FolderWrite.DELETE) return
        val name = d.name.trim()
        if (d.kind == FolderWrite.RENAME && name == d.originalName.trim()) {
            _state.value = FolderWriteState()
            return
        }
        val selfId = d.folderId.takeIf { d.kind == FolderWrite.RENAME }
        val issue = validateFolderName(name, tree, d.parentId, selfId)
        if (issue != null) {
            _state.update { it.copy(dialog = d.copy(issue = issue), error = null) }
            return
        }
        if (!env.lock.tryAcquire()) return
        _state.update { it.copy(running = true, error = null) }
        viewModelScope.launch {
            try {
                val result = when (d.kind) {
                    FolderWrite.CREATE -> runFolderWrite(
                        env = env,
                        action = ActivityAction.FOLDER_CREATE,
                        target = { f -> FolderTarget(f?.id.orEmpty(), f?.name ?: name) },
                        detail = FolderActivity.createDetail(parentName),
                        clock = clock,
                    ) { env.gateway.createFolder(name, d.parentId) }
                    FolderWrite.RENAME -> runFolderWrite(
                        env = env,
                        action = ActivityAction.FOLDER_RENAME,
                        target = { f -> FolderTarget(d.folderId, f?.name ?: d.originalName) },
                        detail = FolderActivity.renameDetail(d.originalName, name),
                        clock = clock,
                    ) { env.gateway.renameFolder(d.folderId, name) }
                    FolderWrite.DELETE -> return@launch // recusado acima
                }
                _state.update { cur ->
                    when (result) {
                        is WriteResult.Ok -> FolderWriteState(done = FolderWriteDone(d.kind, result.value.id))
                        WriteResult.Refused -> cur.copy(running = false, error = UiError(ErrorKind.READ_ONLY))
                        is WriteResult.Failed -> when (result.error.kind) {
                            ErrorKind.SESSION_EXPIRED -> FolderWriteState()
                            ErrorKind.RESOURCE_GONE -> FolderWriteState(gone = d.kind)
                            ErrorKind.UNREACHABLE -> FolderWriteState(uncertain = d.kind)
                            else -> cur.copy(running = false, error = result.error)
                        }
                    }
                }
            } finally {
                env.lock.release()
            }
        }
    }

    fun consumeDone() {
        _state.update { if (it.done != null) it.copy(done = null, leaveTo = null) else it }
    }

    fun consumeGone() {
        _state.update { if (it.gone != null) it.copy(gone = null, leaveTo = null) else it }
    }

    fun consumeUncertain() {
        _state.update { if (it.uncertain != null) it.copy(uncertain = null, leaveTo = null) else it }
    }

    /** Modo desligado: fecha os diálogos e solta o nome digitado (nada em andamento). */
    fun discard() {
        _state.update { if (it.running || it.done != null) it else FolderWriteState() }
    }

    override fun onCleared() {
        _state.value = FolderWriteState()
    }
}
