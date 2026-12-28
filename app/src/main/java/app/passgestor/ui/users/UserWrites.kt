package app.passgestor.ui.users

import app.passgestor.data.CoreException
import app.passgestor.data.ErrorKind
import app.passgestor.data.User
import app.passgestor.data.classify
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.UiError
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// Regras comuns das ações de escrita (BACKLOG C12, C13, C15; contrato 7.2). Sem Android.

/** Usuário alvo como fica na atividade (nome e e-mail do momento da ação). */
data class WriteTarget(val id: String, val name: String, val email: String) {
    companion object {
        fun of(user: User) = WriteTarget(user.id, user.fullName, user.email)
    }
}

/**
 * Resultado gravado na atividade (F3-05 item 2): travas → BLOCKED; sem resposta (servidor
 * inacessível ou timeout) → NO_RESPONSE; outro erro → FAILED.
 */
fun outcomeOf(error: ErrorKind?): ActivityOutcome = when (error) {
    null -> ActivityOutcome.SUCCESS
    // Fase 6: as travas do núcleo antes do envio (exclusão bloqueada, grupo sem gerente) também.
    ErrorKind.SELF_ACTION, ErrorKind.LAST_ADMIN, ErrorKind.DELETE_BLOCKED, ErrorKind.NO_MANAGER ->
        ActivityOutcome.BLOCKED
    ErrorKind.UNREACHABLE -> ActivityOutcome.NO_RESPONSE
    else -> ActivityOutcome.FAILED
}

/** Monta a entrada da atividade. Nunca leva texto do servidor: só o nome do [ErrorKind]. */
fun activityEntry(
    at: Instant,
    actor: User?,
    action: ActivityAction,
    target: WriteTarget,
    detail: String,
    error: ErrorKind?,
): ActivityEntry = ActivityEntry(
    at = at,
    actorName = actor?.fullName.orEmpty(),
    actorEmail = actor?.email.orEmpty(),
    action = action,
    targetId = target.id,
    targetName = target.name,
    targetEmail = target.email,
    detail = if (action == ActivityAction.INVITE || action == ActivityAction.UPDATE) detail else "",
    outcome = outcomeOf(error),
    errorCode = error?.name.orEmpty(),
)

/**
 * Executa uma escrita que chega ao núcleo (uma vez; nunca repete) e aplica C12, C13, C15 e C28:
 * - C28: confere `deps.writesEnabled()` logo antes do gateway; desligado devolve READ_ONLY sem
 *   chamar nada nem gravar atividade;
 * - grava **uma** entrada de atividade com o resultado; falha ao gravar é ignorada;
 * - sucesso: recarrega a lista;
 * - sem resposta: recarrega a lista uma vez (C12; se falhar, a lista mostra o erro, C3);
 * - sessão expirada: `onSessionExpired` (C13).
 * Cancelada no meio (bloqueio): grava "Sem resposta", porque a ação pode ter chegado ao servidor.
 *
 * @param target lido depois da chamada (o convite só conhece o id criado no fim).
 * @return null no sucesso; senão o erro para a tela.
 */
suspend fun runWrite(
    deps: UserActionsDeps,
    action: ActivityAction,
    target: () -> WriteTarget,
    detail: String,
    clock: () -> Instant,
    block: suspend () -> Unit,
): UiError? = runLoggedWrite(
    deps = deps,
    entry = { error -> activityEntry(clock(), deps.actor, action, target(), detail, error) },
    reload = deps.reloadUsers,
    block = block,
)

/**
 * Mesmas regras de [runWrite] com qualquer entrada de atividade (Fase 6: grupo no "Desligar
 * colaborador"). [entry] recebe o [ErrorKind] (null = sucesso); [reload] (se houver) roda no
 * sucesso e no sem resposta.
 */
internal suspend fun runLoggedWrite(
    deps: UserActionsDeps,
    entry: (ErrorKind?) -> ActivityEntry,
    reload: (() -> Unit)?,
    block: suspend () -> Unit,
): UiError? {
    // C28: conferido aqui, imediatamente antes da chamada; nada chega ao núcleo nem à atividade.
    if (!deps.writesEnabled()) return UiError(ErrorKind.READ_ONLY)
    // Logoff no meio da chamada apaga o registro; a entrada atrasada não deve voltar (F3-05 item 12).
    val generation = deps.activityLog.generation
    val error: CoreException? = try {
        block()
        null
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            record(deps, entry(ErrorKind.UNREACHABLE), generation)
        }
        throw e
    } catch (e: Exception) {
        classify(e)
    }
    record(deps, entry(error?.kind), generation)
    when (error?.kind) {
        null, ErrorKind.UNREACHABLE -> if (reload != null) runCatching { reload() }
        ErrorKind.SESSION_EXPIRED -> runCatching { deps.onSessionExpired() }
        else -> Unit
    }
    return error?.let(UiError::from)
}

/** Grava a atividade sem nunca derrubar a ação (C15, F3-05 item 7). */
private suspend fun record(deps: UserActionsDeps, entry: ActivityEntry, generation: Long) {
    try {
        deps.activityLog.append(entry, onlyIfGeneration = generation)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // O registro é só histórico local.
    }
}

// ---------------------------------------------------------------- validação (F3-01 item 3)

/**
 * E-mail aceito pela validação local (o núcleo valida de novo): sem espaços, exatamente um
 * "@", partes antes e depois não vazias e domínio com ponto. [raw] é aparado antes.
 */
fun isValidEmail(raw: String): Boolean {
    val e = raw.trim()
    if (e.isEmpty() || e.any { it.isWhitespace() } || e.count { it == '@' } != 1) return false
    val local = e.substringBefore('@')
    val domain = e.substringAfter('@')
    return local.isNotEmpty() && domain.isNotEmpty() && '.' in domain
}

/** Usuário da lista com o mesmo e-mail (sem diferenciar maiúsculas; pontas aparadas). */
fun findByEmail(users: List<User>?, email: String): User? {
    val e = email.trim()
    if (e.isEmpty()) return null
    return users?.firstOrNull { it.email.trim().equals(e, ignoreCase = true) }
}

/** Papel padrão do convite: "user" se o servidor oferece; senão nenhum (é preciso escolher). */
fun defaultInviteRole(roles: List<String>): String? = DEFAULT_ROLE.takeIf { it in roles }

const val DEFAULT_ROLE = "user"

/** Mudança de papel que pede confirmação (F3-02 item 4). */
enum class AdminChange { PROMOTE, DEMOTE }

fun adminChange(oldRole: String, newRole: String): AdminChange? = when {
    oldRole != ADMIN_ROLE && newRole == ADMIN_ROLE -> AdminChange.PROMOTE
    oldRole == ADMIN_ROLE && newRole != ADMIN_ROLE -> AdminChange.DEMOTE
    else -> null
}

/**
 * Textos do detalhe da atividade, vindos de `strings_users.xml` (a UI monta; o ViewModel
 * não lê recursos). Ex.: "nome, papel user → admin".
 */
data class ActivityTexts(
    val inviteRole: (String) -> String,
    val firstName: String,
    val lastName: String,
    val roleChange: (String, String) -> String,
    val separator: String,
) {
    fun updateDetail(before: User, firstName: String, lastName: String, role: String): String =
        buildList {
            if (firstName != before.firstName.trim()) add(this@ActivityTexts.firstName)
            if (lastName != before.lastName.trim()) add(this@ActivityTexts.lastName)
            if (role != before.role) add(roleChange(before.role, role))
        }.joinToString(separator)
}
