package app.passgestor.ui.main

import androidx.compose.runtime.Immutable
import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind
import app.passgestor.data.Group
import app.passgestor.data.GroupMember
import app.passgestor.data.GroupMemberChange
import app.passgestor.data.PassboltGateway
import app.passgestor.data.User
import app.passgestor.data.UserStatus
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityLog
import app.passgestor.security.ActivityOutcome
import app.passgestor.security.GroupActivity
import app.passgestor.ui.UiError
import app.passgestor.ui.passwords.PasswordWriteLock
import app.passgestor.ui.users.normalizeForSearch
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// Regras das escritas de grupo (Fase 6, contrato 12.5; C12, C15, C21, C28). Sem Android:
// testáveis na JVM. Nenhuma função aqui recebe segredo; o detalhe da atividade só leva nomes.

/**
 * O que uma escrita de grupo precisa. Montado pelo MainShell só com "Permitir alterações" ligado
 * (null = desligado, C11); nunca guardado no ViewModel (passado a cada chamada).
 */
class GroupWriteEnv(
    val gateway: PassboltGateway,
    /** C28: conferido imediatamente antes de chamar o gateway. */
    val enabled: () -> Boolean,
    val activityLog: ActivityLog,
    val actor: User?,
    /** Depois de cada escrita: `repo.refreshGroupsAndUsers()`. */
    val refresh: () -> Unit,
    /** SESSION_EXPIRED leva ao Desbloqueio (`repo.reportSessionExpired()`). */
    val onSessionExpired: () -> Unit,
    /** Uma escrita por vez no app: a mesma trava das senhas e pastas. */
    val lock: PasswordWriteLock = PasswordWriteLock.Global,
)

/** Grupo alvo como fica na atividade (nome do momento da ação). */
data class GroupTarget(val id: String, val name: String)

/** Resultado de [runGroupWrite]. */
sealed interface GroupWriteResult<out T> {
    data class Ok<T>(val value: T) : GroupWriteResult<T>
    data class Failed(val error: UiError) : GroupWriteResult<Nothing>

    /** C28: o modo estava desligado logo antes de chamar; nada foi chamado nem gravado. */
    data object Refused : GroupWriteResult<Nothing>
}

/** Travas do servidor/núcleo → BLOCKED; sem resposta → NO_RESPONSE; outro erro → FAILED. */
fun groupOutcomeOf(error: ErrorKind?): ActivityOutcome = when (error) {
    null -> ActivityOutcome.SUCCESS
    ErrorKind.DELETE_BLOCKED, ErrorKind.NO_MANAGER, ErrorKind.SELF_ACTION -> ActivityOutcome.BLOCKED
    ErrorKind.UNREACHABLE -> ActivityOutcome.NO_RESPONSE
    else -> ActivityOutcome.FAILED
}

/** Entrada da atividade de um grupo (alvo GROUP, sem e-mail). Só o nome do [ErrorKind]. */
fun groupActivityEntry(
    at: Instant,
    actor: User?,
    action: ActivityAction,
    target: GroupTarget,
    detail: String,
    error: ErrorKind?,
): ActivityEntry = GroupActivity.entry(
    at = at,
    actorName = actor?.fullName.orEmpty(),
    actorEmail = actor?.email.orEmpty(),
    action = action,
    groupId = target.id,
    groupName = target.name,
    detail = detail,
    outcome = groupOutcomeOf(error),
    errorCode = error?.name.orEmpty(),
)

/**
 * Executa **uma** escrita de grupo (nunca repete, C12):
 * - confere `env.enabled()` imediatamente antes; desligado → [GroupWriteResult.Refused] sem
 *   chamada nem atividade (C28);
 * - grava uma entrada de atividade com o resultado (falha ao gravar é ignorada, C15);
 * - cancelada durante a chamada (bloqueio): grava "Sem resposta";
 * - sucesso, sem resposta, PERMISSION_DENIED, RESOURCE_GONE e DELETE_BLOCKED recarregam grupos e
 *   usuários; SESSION_EXPIRED chama `onSessionExpired`.
 *
 * @param target lido depois da chamada (criar só conhece o id no fim; recebe o valor ou null).
 */
suspend fun <T> runGroupWrite(
    env: GroupWriteEnv,
    action: ActivityAction,
    target: (T?) -> GroupTarget,
    detail: String,
    clock: () -> Instant,
    block: suspend () -> T,
): GroupWriteResult<T> {
    if (!env.enabled()) return GroupWriteResult.Refused
    // Logoff no meio apaga o registro; a entrada atrasada não volta (F3-05 item 12).
    val generation = env.activityLog.generation
    var value: T? = null
    val error: CoreException? = try {
        value = block()
        null
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            record(env, groupActivityEntry(clock(), env.actor, action, target(null), detail, ErrorKind.UNREACHABLE), generation)
        }
        throw e
    } catch (e: Exception) {
        classify(e)
    }
    record(env, groupActivityEntry(clock(), env.actor, action, target(value), detail, error?.kind), generation)
    when (error?.kind) {
        null, ErrorKind.UNREACHABLE, ErrorKind.PERMISSION_DENIED, ErrorKind.RESOURCE_GONE, ErrorKind.DELETE_BLOCKED ->
            runCatching { env.refresh() }
        ErrorKind.SESSION_EXPIRED -> runCatching { env.onSessionExpired() }
        else -> Unit
    }
    @Suppress("UNCHECKED_CAST")
    return if (error == null) GroupWriteResult.Ok(value as T) else GroupWriteResult.Failed(UiError.from(error))
}

private suspend fun record(env: GroupWriteEnv, entry: ActivityEntry, generation: Long) {
    try {
        env.activityLog.append(entry, onlyIfGeneration = generation)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // Só histórico local.
    }
}

// ================================================================ nome do grupo (12.5 item 1)

/** Limite do núcleo para nome de grupo (runas). */
const val GROUP_NAME_MAX = 255

enum class GroupNameIssue { REQUIRED, TOO_LONG, CONTROL, DUPLICATE }

/**
 * Validação local igual à do núcleo (pontas aparadas; vazio, mais de [GROUP_NAME_MAX] caracteres
 * ou caractere de controle) e nome igual ao de outro grupo da lista (sem diferenciar maiúsculas,
 * depois do trim). [selfId] = grupo renomeado (não conta). [groups] null (lista ainda não veio):
 * sem conferir repetido (o núcleo recusa com INVALID_INPUT).
 */
fun validateGroupName(name: String, groups: List<Group>?, selfId: String? = null): GroupNameIssue? {
    val n = name.trim()
    if (n.isEmpty()) return GroupNameIssue.REQUIRED
    if (Character.codePointCount(n, 0, n.length) > GROUP_NAME_MAX) return GroupNameIssue.TOO_LONG
    if (n.codePoints().anyMatch { Character.isISOControl(it) }) return GroupNameIssue.CONTROL
    val duplicate = groups.orEmpty().any { g -> g.id != selfId && g.name.trim().equals(n, ignoreCase = true) }
    return if (duplicate) GroupNameIssue.DUPLICATE else null
}

/** "Excluir grupo": o nome digitado bate com o do grupo (sem maiúsculas nem espaços nas pontas). */
fun groupDeleteConfirmMatches(typed: String, groupName: String): Boolean {
    val t = typed.trim()
    return t.isNotEmpty() && t.equals(groupName.trim(), ignoreCase = true)
}

// ================================================================ membros (12.5 item 3)

/**
 * Uma linha de "Gerenciar membros". [original] = papel no servidor (null = entra agora);
 * [current] = papel pendente (true gerente, false membro, null = sai).
 */
@Immutable
data class MemberEdit(val userId: String, val original: Boolean?, val current: Boolean?) {
    val added: Boolean get() = original == null && current != null
    val removed: Boolean get() = original != null && current == null
    val roleChanged: Boolean get() = original != null && current != null && original != current
    val changed: Boolean get() = original != current
}

/** Linhas iniciais (sem mudança) a partir dos membros do grupo. */
fun memberEdits(members: List<GroupMember>): List<MemberEdit> =
    members.distinctBy { it.userId }.map { MemberEdit(it.userId, it.manager, it.manager) }

/** O que vai para `updateGroupMembers`: só as linhas mudadas (sair = `manager` null). */
fun memberChanges(rows: List<MemberEdit>): List<GroupMemberChange> =
    rows.filter { it.changed }.map { GroupMemberChange(it.userId, it.current) }

/** O resultado tem pelo menos um gerente (o núcleo recusa sem: NO_MANAGER). */
fun hasManager(rows: List<MemberEdit>): Boolean = rows.any { it.current == true }

/**
 * "Adicionar membro": usuários **ativos** que ainda não estão nas linhas (nem os que saem, que
 * voltam por "Desfazer"), filtrados por nome ou e-mail sem acento, em ordem alfabética.
 */
fun memberCandidates(users: List<User>, rows: List<MemberEdit>, query: String): List<User> {
    val taken = rows.mapTo(HashSet()) { it.userId }
    val needle = normalizeForSearch(query.trim())
    return users
        .filter { it.status == UserStatus.ACTIVE && it.id !in taken }
        .filter { u -> needle.isEmpty() || needle in normalizeForSearch(u.fullName) || needle in normalizeForSearch(u.email) }
        .sortedWith(compareBy<User> { normalizeForSearch(it.fullName) }.thenBy { it.email })
}

/** Resumo de "Revisar": quem entra, sai e muda de papel (linhas na ordem da tela). */
@Immutable
data class MembersSummary(
    val added: List<MemberEdit>,
    val removed: List<MemberEdit>,
    val roleChanged: List<MemberEdit>,
) {
    val isEmpty: Boolean get() = added.isEmpty() && removed.isEmpty() && roleChanged.isEmpty()
}

fun membersSummary(rows: List<MemberEdit>): MembersSummary = MembersSummary(
    added = rows.filter { it.added },
    removed = rows.filter { it.removed },
    roleChanged = rows.filter { it.roleChanged },
)

/** Nome de uma pessoa na tela e na atividade: nome completo ou o começo do id (nunca e-mail). */
fun memberName(userId: String, users: Map<String, User>): String =
    users[userId]?.let { "${it.firstName} ${it.lastName}".trim() }?.takeIf { it.isNotEmpty() } ?: userId.take(8)

/** Detalhe da atividade `GROUP_MEMBERS`: "+Ana (membro); −Bruno; Carla → gerente". */
fun membersActivityDetail(rows: List<MemberEdit>, users: Map<String, User>): String {
    val s = membersSummary(rows)
    val changes = buildList {
        s.added.forEach { add(GroupActivity.MemberChange.Added(memberName(it.userId, users), it.current == true)) }
        s.removed.forEach { add(GroupActivity.MemberChange.Removed(memberName(it.userId, users))) }
        s.roleChanged.forEach { add(GroupActivity.MemberChange.Role(memberName(it.userId, users), it.current == true)) }
    }
    return GroupActivity.membersDetail(changes)
}

/** Linhas na ordem da tela: gerentes primeiro (pelo papel pendente), novos no fim, depois por nome. */
fun sortedMemberEdits(rows: List<MemberEdit>, users: Map<String, User>): List<MemberEdit> =
    rows.sortedWith(
        compareBy<MemberEdit> { it.added }
            .thenByDescending { (it.current ?: it.original) == true }
            .thenBy { users[it.userId] == null }
            .thenBy { normalizeForSearch(users[it.userId]?.fullName ?: it.userId) },
    )
