package app.passgestor.ui.passwords

import androidx.compose.runtime.Immutable
import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind
import app.passgestor.data.Folder
import app.passgestor.data.Group
import app.passgestor.data.PassboltGateway
import app.passgestor.data.Permission
import app.passgestor.data.PermissionKind
import app.passgestor.data.PermissionLevel
import app.passgestor.data.Resource
import app.passgestor.data.User
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityLog
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.FolderActivity
import app.passgestor.security.ItemKindLabel
import app.passgestor.security.ResourceActivity
import app.passgestor.ui.UiError
import app.passgestor.ui.main.MetadataKeyGate
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import app.passgestor.data.ResourceKind as FormKind

// Regras das escritas de senha (Fase 5: C11, C12, C15, C21, C23, C26, C28; F5-01 a F5-07,
// F5-12). Sem Android: testáveis na JVM. Nenhuma função aqui recebe segredo.

// ================================================================ uma escrita por vez (C28)

/**
 * "Escrita de senha em andamento" em todo o app (C28, B9 da revisão da Fase 3): quem começa uma
 * escrita pega a trava; as outras telas desabilitam os botões de escrita enquanto [busy].
 * Só memória. [Global] é a do app; testes usam uma própria.
 * dev-android B (Compartilhar): usar a mesma ([PasswordWriteEnv.lock]).
 */
class PasswordWriteLock {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** true se pegou a trava (ninguém mais escrevendo). */
    fun tryAcquire(): Boolean = _busy.compareAndSet(expect = false, update = true)

    fun release() {
        _busy.value = false
    }

    companion object {
        val Global = PasswordWriteLock()
    }
}

/**
 * O que uma escrita de senha precisa, montado a cada chamada a partir de [PasswordsDeps] (nunca
 * guardado no ViewModel, como `UserActionsDeps`).
 */
class PasswordWriteEnv(
    val gateway: PassboltGateway,
    /** C28: conferido imediatamente antes de chamar o gateway. */
    val enabled: () -> Boolean,
    val activityLog: ActivityLog,
    val actor: User?,
    val metadataKey: MetadataKeyGate,
    /** C26: recarrega a lista de senhas (Detalhe, filtros e Códigos acompanham). */
    val refreshPasswords: () -> Unit,
    /** C13/C20: SESSION_EXPIRED leva ao Desbloqueio. */
    val onSessionExpired: () -> Unit,
    val lock: PasswordWriteLock = PasswordWriteLock.Global,
)

/** null com "Permitir alterações" desligado (C11). */
fun PasswordsDeps.writeEnv(): PasswordWriteEnv? {
    val w = writes ?: return null
    return PasswordWriteEnv(
        gateway = gateway,
        enabled = w.enabled,
        activityLog = w.activityLog,
        actor = w.actor,
        metadataKey = w.metadataKey,
        refreshPasswords = repo::refreshPasswords,
        onSessionExpired = repo::reportSessionExpired,
    )
}

// ================================================================ execução e atividade (F5-15)

/** Item alvo como fica na atividade: id e nome (metadado, nunca segredo). */
data class ResourceTarget(val id: String, val name: String) {
    companion object {
        fun of(r: Resource) = ResourceTarget(r.id, if (r.unreadable) "" else r.name)
    }
}

/** Resultado de [runPasswordWrite]. */
sealed interface WriteResult<out T> {
    data class Ok<T>(val value: T) : WriteResult<T>
    data class Failed(val error: UiError) : WriteResult<Nothing>

    /** C28: o modo estava desligado logo antes de chamar; nada foi chamado nem gravado. */
    data object Refused : WriteResult<Nothing>
}

/**
 * Resultado na atividade: travas (inclusive pasta não vazia, contrato 12.6) → BLOCKED; sem
 * resposta → NO_RESPONSE; outro erro → FAILED.
 */
fun resourceOutcomeOf(error: ErrorKind?): ActivityOutcome = when (error) {
    null -> ActivityOutcome.SUCCESS
    ErrorKind.SELF_ACTION, ErrorKind.NO_OWNER, ErrorKind.NOT_EMPTY -> ActivityOutcome.BLOCKED
    ErrorKind.UNREACHABLE -> ActivityOutcome.NO_RESPONSE
    else -> ActivityOutcome.FAILED
}

/** Entrada da atividade de um item. Só o nome do [ErrorKind], nunca texto do servidor. */
fun resourceActivityEntry(
    at: Instant,
    actor: User?,
    action: ActivityAction,
    target: ResourceTarget,
    detail: String,
    error: ErrorKind?,
): ActivityEntry = ResourceActivity.entry(
    at = at,
    actorName = actor?.fullName.orEmpty(),
    actorEmail = actor?.email.orEmpty(),
    action = action,
    resourceId = target.id,
    resourceName = target.name,
    detail = detail,
    outcome = resourceOutcomeOf(error),
    errorCode = error?.name.orEmpty(),
)

/**
 * Executa **uma** escrita de senha (nunca repete, C12) com C15, C21, C23, C26 e C28:
 * - confere `env.enabled()` imediatamente antes do gateway; desligado: [WriteResult.Refused],
 *   sem chamada nem atividade;
 * - grava uma entrada de atividade com o resultado que voltou do núcleo (sucesso ou erro);
 * - cancelada durante a chamada (bloqueio): grava "Sem resposta" (a chamada já tinha sido entregue
 *   ao gateway; a fila de escrita é só uma, por [PasswordWriteLock]). Cancelamento antes daqui
 *   (diálogo da chave de metadados, espera da trava) não grava nada;
 * - sucesso, sem resposta, PERMISSION_DENIED e RESOURCE_GONE recarregam a lista; sessão
 *   expirada chama `onSessionExpired`.
 *
 * @param target lido depois da chamada (criar só conhece o id no fim; recebe o valor ou null).
 */
suspend fun <T> runPasswordWrite(
    env: PasswordWriteEnv,
    action: ActivityAction,
    target: (T?) -> ResourceTarget,
    detail: String,
    clock: () -> Instant,
    block: suspend () -> T,
): WriteResult<T> = runLoggedWrite(
    env = env,
    entry = { value, error -> resourceActivityEntry(clock(), env.actor, action, target(value), detail, error) },
    block = block,
)

/**
 * Mesmas regras de [runPasswordWrite] para qualquer alvo da atividade: [entry] monta a entrada
 * com o valor devolvido (null em erro) e o [ErrorKind] (null = sucesso).
 */
internal suspend fun <T> runLoggedWrite(
    env: PasswordWriteEnv,
    entry: (T?, ErrorKind?) -> ActivityEntry,
    block: suspend () -> T,
): WriteResult<T> {
    if (!env.enabled()) return WriteResult.Refused
    // Logoff no meio apaga o registro; a entrada atrasada não volta (F3-05 item 12).
    val generation = env.activityLog.generation
    var value: T? = null
    val error: CoreException? = try {
        value = block()
        null
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            record(env, entry(null, ErrorKind.UNREACHABLE), generation)
        }
        throw e
    } catch (e: Exception) {
        classify(e)
    }
    record(env, entry(value, error?.kind), generation)
    when (error?.kind) {
        null, ErrorKind.UNREACHABLE, ErrorKind.PERMISSION_DENIED, ErrorKind.RESOURCE_GONE ->
            runCatching { env.refreshPasswords() }
        ErrorKind.SESSION_EXPIRED -> runCatching { env.onSessionExpired() }
        else -> Unit
    }
    @Suppress("UNCHECKED_CAST")
    return if (error == null) WriteResult.Ok(value as T) else WriteResult.Failed(UiError.from(error))
}

/** Grava sem nunca derrubar a ação (C15). */
private suspend fun record(env: PasswordWriteEnv, entry: ActivityEntry, generation: Long) {
    try {
        env.activityLog.append(entry, onlyIfGeneration = generation)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Só histórico local.
    }
}

// ================================================================ ações por nível (F5-12)

/** Tipos que o app cria e edita (decisão 9). */
internal val EDITABLE_TYPES = setOf(
    "v5-default", "v5-default-with-totp", "v5-totp-standalone",
    "password-and-description", "password-description-totp", "totp",
)

/** Tipo do formulário de um item existente; null = não editável pelo app (decisão 9). */
fun formKindOf(r: Resource): FormKind? = when {
    r.unreadable -> null
    r.type == "v5-default" || r.type == "password-and-description" -> FormKind.PASSWORD
    r.type == "v5-default-with-totp" || r.type == "password-description-totp" -> FormKind.PASSWORD_TOTP
    r.type == "v5-totp-standalone" || r.type == "totp" -> FormKind.TOTP
    else -> null
}

fun FormKind.hasPassword(): Boolean = this != FormKind.TOTP
fun FormKind.hasTotp(): Boolean = this != FormKind.PASSWORD

/** Só TOTP não tem usuário nem notas no esquema (núcleo, `checkInput`). */
fun FormKind.hasUsername(): Boolean = this != FormKind.TOTP
fun FormKind.hasNotes(): Boolean = this != FormKind.TOTP

fun FormKind.label(): ItemKindLabel = when (this) {
    FormKind.PASSWORD -> ItemKindLabel.PASSWORD
    FormKind.PASSWORD_TOTP -> ItemKindLabel.PASSWORD_TOTP
    FormKind.TOTP -> ItemKindLabel.TOTP
}

/** Nível da conta no item. Sem o campo (núcleo antigo), "Minhas" conta como dono. */
fun effectiveLevel(r: Resource): PermissionLevel =
    if (r.permission == PermissionLevel.UNKNOWN && r.owned) PermissionLevel.OWNER else r.permission

fun canWriteItem(r: Resource): Boolean = effectiveLevel(r).let { it == PermissionLevel.OWNER || it == PermissionLevel.UPDATE }

enum class EditAvailability { HIDDEN, ENABLED, UNSUPPORTED_TYPE }

/** O que o Detalhe mostra com "Permitir alterações" (tabela de F5-12). */
@Immutable
data class DetailWriteActions(
    val edit: EditAvailability = EditAvailability.HIDDEN,
    val share: Boolean = false,
    val move: Boolean = false,
    val favorite: Boolean = false,
    val delete: Boolean = false,
    /** "Gerenciar" em "Quem tem acesso" (só dono, F5-12 item 4). */
    val manageAccess: Boolean = false,
) {
    val any: Boolean get() = edit != EditAvailability.HIDDEN || share || move || favorite || delete

    companion object {
        val NONE = DetailWriteActions()
    }
}

/**
 * Tabela de F5-12: dono = tudo; pode editar = editar, mover, favoritar, excluir (decisão 1);
 * pode ler = favoritar; tipo não editável = as do nível, com aviso no lugar de "Editar";
 * ilegível = favoritar e excluir (dono ou pode editar). Desligado: nada (C11).
 */
fun detailWriteActions(r: Resource, writesOn: Boolean): DetailWriteActions {
    if (!writesOn) return DetailWriteActions.NONE
    val level = effectiveLevel(r)
    val canWrite = level == PermissionLevel.OWNER || level == PermissionLevel.UPDATE
    if (r.unreadable) return DetailWriteActions(favorite = true, delete = canWrite)
    val edit = when {
        !canWrite -> EditAvailability.HIDDEN
        formKindOf(r) != null -> EditAvailability.ENABLED
        else -> EditAvailability.UNSUPPORTED_TYPE
    }
    val owner = level == PermissionLevel.OWNER
    return DetailWriteActions(
        edit = edit,
        share = owner,
        move = canWrite,
        favorite = true,
        delete = canWrite,
        manageAccess = owner,
    )
}

// ================================================================ pastas (F5-01 item 3, F5-06)

/** A conta pode pôr itens na pasta (precisa "pode editar"; desconhecido: o servidor decide). */
fun canReceiveItems(f: Folder): Boolean = f.permission != PermissionLevel.READ

/** Por que uma pasta do seletor está desabilitada. */
enum class FolderBlock { CURRENT, NO_PERMISSION }

/** Linha do seletor: [folder] null = "Raiz (sem pasta)". */
@Immutable
data class FolderChoice(val folder: Folder?, val depth: Int, val block: FolderBlock?) {
    val id: String get() = folder?.id.orEmpty()
}

/**
 * Linhas do seletor de pasta: raiz primeiro (sem busca) e a árvore em profundidade.
 * [current] (Mover): a pasta atual fica marcada e desabilitada. Pastas sem "pode editar":
 * desabilitadas com "Sem permissão". [query]: só pastas cujo nome contém o texto (sem acento).
 */
fun folderChoices(tree: FolderTree, current: String?, query: String): List<FolderChoice> {
    val needle = normalizeForSearch(query.trim())
    val out = ArrayList<FolderChoice>()
    if (needle.isEmpty()) {
        out += FolderChoice(null, 0, if (current == "") FolderBlock.CURRENT else null)
    }
    for ((f, depth) in tree.flatten()) {
        if (needle.isNotEmpty() && needle !in normalizeForSearch(f.name)) continue
        val block = when {
            current != null && f.id == current -> FolderBlock.CURRENT
            !canReceiveItems(f) -> FolderBlock.NO_PERMISSION
            else -> null
        }
        out += FolderChoice(f, if (needle.isEmpty()) depth else 0, block)
    }
    return out
}

/** Pasta padrão de "Nova senha": a aberta na lista, se existe e aceita itens; senão a raiz. */
fun defaultFolderFor(tree: FolderTree, openFolderId: String): String {
    val f = tree.folder(openFolderId) ?: return ""
    return if (canReceiveItems(f)) f.id else ""
}

/**
 * Mover: a conta não pode tirar itens da pasta de origem (só lê nela; pasta só de leitura é
 * compartilhada por definição) → "Você não pode tirar itens desta pasta." (F5-06 item 1).
 */
fun moveBlockedAtOrigin(tree: FolderTree, r: Resource): Boolean {
    val origin = tree.folder(tree.folderOf(r)) ?: return false
    return origin.permission == PermissionLevel.READ
}

// ================================================================ criar e renomear pastas (contrato 11.8)

/** A conta pode criar dentro e renomear a pasta: "pode editar" ou "dono" (desconhecido não). */
fun canWriteFolder(f: Folder): Boolean = f.permission == PermissionLevel.OWNER || f.permission == PermissionLevel.UPDATE

/** O que a lista mostra para pastas (itens 1 e 2 de 11.8; excluir, contrato 12.6). */
@Immutable
data class FolderListActions(val create: Boolean = false, val rename: Boolean = false, val delete: Boolean = false) {
    companion object {
        val NONE = FolderListActions()
    }
}

/**
 * "Nova pasta", "Renomear pasta" e "Excluir pasta": só com o modo ligado e navegando por pastas
 * (sem busca nem filtro). Na raiz cria sempre; dentro de pasta, só com "pode editar" ou "dono".
 * Renomear e excluir: pasta aberta, legível, com "pode editar" ou "dono" (excluir aparece mesmo
 * com conteúdo; a tela explica que só pasta vazia sai). [folderId] = pasta aberta efetiva ("" = raiz).
 */
fun folderListActions(tree: FolderTree, folderId: String, browsing: Boolean, writesOn: Boolean): FolderListActions {
    if (!writesOn || !browsing) return FolderListActions.NONE
    if (folderId.isEmpty()) return FolderListActions(create = true)
    // Pasta aberta fora da árvore (sumiu na recarga): falha fechada, nada aparece.
    val f = tree.folder(folderId) ?: return FolderListActions.NONE
    val canWrite = canWriteFolder(f)
    val manage = canWrite && !f.unreadable
    return FolderListActions(create = canWrite, rename = manage, delete = manage)
}

/**
 * Pasta vazia na árvore carregada (contrato 12.6): sem subpastas e sem itens diretos. O núcleo
 * confere de novo (NOT_EMPTY), inclusive o que a conta não vê.
 */
fun folderIsEmpty(tree: FolderTree, folderId: String): Boolean =
    tree.childrenOf(folderId).isEmpty() && tree.itemsIn(folderId).isEmpty()

/** Nome da pasta-mãe para a atividade: null = raiz; ilegível = [unreadableLabel]. */
fun folderParentName(tree: FolderTree, parentId: String, unreadableLabel: String): String? =
    tree.folder(parentId)?.let { if (it.unreadable || it.name.isBlank()) unreadableLabel else it.name }

/** Limite do núcleo para nome de pasta (runas). */
const val FOLDER_NAME_MAX = 256

enum class FolderNameIssue { REQUIRED, TOO_LONG, CONTROL, DUPLICATE }

/**
 * Validação local igual à do núcleo (pontas aparadas; vazio, mais de [FOLDER_NAME_MAX] caracteres
 * ou caractere de controle) e nome igual ao de uma pasta irmã em [parentId] (sem diferenciar
 * maiúsculas, depois do trim). [selfId] = pasta renomeada (não conta como irmã).
 */
fun validateFolderName(name: String, tree: FolderTree, parentId: String, selfId: String? = null): FolderNameIssue? {
    val n = name.trim()
    if (n.isEmpty()) return FolderNameIssue.REQUIRED
    if (charCount(n) > FOLDER_NAME_MAX) return FolderNameIssue.TOO_LONG
    if (n.codePoints().anyMatch { Character.isISOControl(it) }) return FolderNameIssue.CONTROL
    val duplicate = tree.childrenOf(parentId).any { f ->
        f.id != selfId && !f.unreadable && f.name.trim().equals(n, ignoreCase = true)
    }
    return if (duplicate) FolderNameIssue.DUPLICATE else null
}

/** Pasta alvo como fica na atividade: id e nome (metadado em claro no 5.10, nunca segredo). */
data class FolderTarget(val id: String, val name: String)

/** Entrada da atividade de uma pasta (alvo FOLDER, sem e-mail). Só o nome do [ErrorKind]. */
fun folderActivityEntry(
    at: Instant,
    actor: User?,
    action: ActivityAction,
    target: FolderTarget,
    detail: String,
    error: ErrorKind?,
): ActivityEntry = FolderActivity.entry(
    at = at,
    actorName = actor?.fullName.orEmpty(),
    actorEmail = actor?.email.orEmpty(),
    action = action,
    folderId = target.id,
    folderName = target.name,
    detail = detail,
    outcome = resourceOutcomeOf(error),
    errorCode = error?.name.orEmpty(),
)

/** [runPasswordWrite] para pastas: mesma trava de modo (C28), atividade e recarga. */
suspend fun runFolderWrite(
    env: PasswordWriteEnv,
    action: ActivityAction,
    target: (Folder?) -> FolderTarget,
    detail: String,
    clock: () -> Instant,
    block: suspend () -> Folder,
): WriteResult<Folder> = runLoggedWrite(
    env = env,
    entry = { value, error -> folderActivityEntry(clock(), env.actor, action, target(value), detail, error) },
    block = block,
)

// ================================================================ excluir (decisões 1 e 2, F5-03)

/** Alcance da exclusão, de "Quem tem acesso" já carregado. [known] false = trata como compartilhado. */
@Immutable
data class DeleteScope(val people: Int, val groups: Int, val known: Boolean) {
    /** Compartilhado com mais alguém (pede digitar o nome). */
    val shared: Boolean get() = !known || people + groups > 1
}

fun deleteScope(permissions: List<Permission>?): DeleteScope {
    if (permissions == null) return DeleteScope(0, 0, known = false)
    val people = permissions.count { it.kind == PermissionKind.USER }
    val groups = permissions.count { it.kind == PermissionKind.GROUP }
    // Lista vazia (servidor não informou): não dá para saber; trata como compartilhado.
    return DeleteScope(people, groups, known = permissions.isNotEmpty())
}

/** Palavra digitada para item sem nome legível (F5-03 item 2). */
const val DELETE_WORD = "EXCLUIR"

/** O que foi digitado bate com o nome (sem maiúsculas nem espaços nas pontas). */
fun deleteConfirmMatches(typed: String, r: Resource): Boolean {
    val expected = if (r.unreadable || r.name.isBlank()) DELETE_WORD else r.name
    return typed.trim().equals(expected.trim(), ignoreCase = true)
}

// ================================================================ formulário (F5-01 item 2, F5-02 item 3)

/** Limites dos esquemas do 5.10 (núcleo, `core/phase5.go`), em caracteres. */
object FormLimits {
    const val NAME = 255
    const val USERNAME = 255
    const val URI = 1024
    const val URIS = 32
    const val PASSWORD = 4096
    const val NOTE = 50000
}

sealed interface FieldIssue {
    data object Required : FieldIssue
    data class TooLong(val max: Int) : FieldIssue
}

@Immutable
data class FormValidation(
    val name: FieldIssue? = null,
    val username: FieldIssue? = null,
    /** Um por URL digitada (mesma ordem). */
    val uris: List<FieldIssue?> = emptyList(),
    val tooManyUris: Boolean = false,
    val password: FieldIssue? = null,
    val note: FieldIssue? = null,
) {
    val ok: Boolean
        get() = name == null && username == null && uris.all { it == null } && !tooManyUris &&
            password == null && note == null
}

/** Caracteres como o núcleo conta (pontos de código). */
fun charCount(text: CharSequence): Int = Character.codePointCount(text, 0, text.length)

/**
 * Validação local (o núcleo valida de novo). Pontas aparadas em nome, usuário e URLs; URLs
 * vazias ignoradas. [passwordRequired]: Nova senha nos tipos com senha; Editar só se mudou.
 */
fun validateForm(
    kind: FormKind,
    name: String,
    username: String,
    uris: List<String>,
    passwordLength: Int,
    noteLength: Int,
    passwordRequired: Boolean,
): FormValidation {
    fun limit(text: String, max: Int): FieldIssue? = if (charCount(text) > max) FieldIssue.TooLong(max) else null
    val n = name.trim()
    return FormValidation(
        name = if (n.isEmpty()) FieldIssue.Required else limit(n, FormLimits.NAME),
        username = if (kind.hasUsername()) limit(username.trim(), FormLimits.USERNAME) else null,
        uris = uris.map { limit(it.trim(), FormLimits.URI) },
        tooManyUris = cleanUris(uris).size > FormLimits.URIS,
        password = when {
            !kind.hasPassword() -> null
            passwordRequired && passwordLength == 0 -> FieldIssue.Required
            passwordLength > FormLimits.PASSWORD -> FieldIssue.TooLong(FormLimits.PASSWORD)
            else -> null
        },
        note = if (kind.hasNotes() && noteLength > FormLimits.NOTE) FieldIssue.TooLong(FormLimits.NOTE) else null,
    )
}

/** URLs aparadas, sem as vazias. */
fun cleanUris(uris: List<String>): List<String> = uris.map { it.trim() }.filter { it.isNotEmpty() }

/**
 * Quantas pessoas recebem a senha nova (F5-02 item 3): usuários diretos e membros dos grupos,
 * sem repetir. null = não dá para contar (grupos ainda não carregados ou desconhecidos).
 */
fun recipientsCount(permissions: List<Permission>, groups: List<Group>?): Int? {
    val ids = HashSet<String>()
    for (p in permissions) {
        when (p.kind) {
            PermissionKind.USER -> ids += p.id
            PermissionKind.GROUP -> {
                val g = groups?.firstOrNull { it.id == p.id } ?: return null
                g.members.forEach { ids += it.userId }
            }
        }
    }
    return ids.size
}

/** Item compartilhado com mais alguém (mostra o aviso da recifragem). */
fun isShared(permissions: List<Permission>): Boolean =
    permissions.size > 1 || permissions.any { it.kind == PermissionKind.GROUP }

/** De onde veio o erro: muda o texto de PERMISSION_DENIED e RESOURCE_GONE. */
enum class PasswordWriteContext { CREATE, CREATE_IN_FOLDER, EDIT, MOVE, DELETE, FAVORITE, FOLDER_CREATE, FOLDER_RENAME, FOLDER_DELETE }
