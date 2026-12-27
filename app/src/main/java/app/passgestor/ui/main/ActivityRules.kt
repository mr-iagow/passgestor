package app.passgestor.ui.main

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import app.passgestor.R
import app.passgestor.data.ErrorKind
import app.passgestor.security.ActivityAction
import app.passgestor.security.ActivityEntry
import app.passgestor.security.ActivityOutcome
import app.passgestor.ui.components.PillTone
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Regras puras da aba Atividade e do CSV (BACKLOG F3-05 itens 8, 9, 14 e 16).
// Os textos ficam em strings_main.xml: a regra devolve o recurso e os argumentos ([ResText]),
// e a tela (stringResource) e o CSV (Resources.getString) resolvem o mesmo texto.

/** Texto de recurso com argumentos, ainda não resolvido. */
@Immutable
data class ResText(@param:StringRes val id: Int, val args: List<String> = emptyList())

fun Resources.text(t: ResText): String = getString(t.id, *t.args.toTypedArray())

@Composable
fun ResText.resolve(): String = stringResource(id, *args.toTypedArray())

/** Nome do alvo para os textos: nome; sem nome, e-mail; sem nada, início do id. */
fun activityTargetLabel(entry: ActivityEntry): String =
    entry.targetName.trim().ifEmpty { entry.targetEmail.trim() }.ifEmpty { entry.targetId.trim().take(8) }

/** Quem fez: nome; sem nome, e-mail; sem nada, null. */
fun activityActorLabel(entry: ActivityEntry): String? =
    entry.actorName.trim().ifEmpty { entry.actorEmail.trim() }.takeIf { it.isNotEmpty() }

/** Detalhe de UPDATE só com a troca de papel: "papel user → admin" (gravado por dev-android A). */
private val ROLE_ONLY = Regex("""^papel\s+(\S+)\s*→\s*(\S+)$""", RegexOption.IGNORE_CASE)

/**
 * Texto da ação (F3-05 item 8): "Convite enviado para Diego Rocha", "Acesso de Elisa Prado
 * suspenso", "Papel de Carla Mendes: admin" (UPDATE que só trocou o papel) etc.
 */
fun activityActionText(entry: ActivityEntry): ResText {
    val who = activityTargetLabel(entry)
    return when (entry.action) {
        ActivityAction.INVITE -> ResText(R.string.main_activity_action_invite, listOf(who))
        ActivityAction.SUSPEND -> ResText(R.string.main_activity_action_suspend, listOf(who))
        ActivityAction.REACTIVATE -> ResText(R.string.main_activity_action_reactivate, listOf(who))
        ActivityAction.RESET_MFA -> ResText(R.string.main_activity_action_reset_mfa, listOf(who))
        ActivityAction.RESEND_INVITE -> ResText(R.string.main_activity_action_resend, listOf(who))
        ActivityAction.UPDATE -> {
            val role = ROLE_ONLY.matchEntire(entry.detail.trim())
            if (role != null) ResText(R.string.main_activity_action_role, listOf(who, role.groupValues[2]))
            else ResText(R.string.main_activity_action_update, listOf(who))
        }
    }
}

/** Selo do resultado (F3-05 item 8), por texto: "Sucesso", "Falha", "Bloqueada", "Sem resposta". */
@StringRes
fun activityOutcomeText(outcome: ActivityOutcome): Int = when (outcome) {
    ActivityOutcome.SUCCESS -> R.string.main_activity_outcome_success
    ActivityOutcome.FAILED -> R.string.main_activity_outcome_failed
    ActivityOutcome.BLOCKED -> R.string.main_activity_outcome_blocked
    ActivityOutcome.NO_RESPONSE -> R.string.main_activity_outcome_no_response
}

fun ActivityOutcome.tone(): PillTone = when (this) {
    ActivityOutcome.SUCCESS -> PillTone.POSITIVE
    ActivityOutcome.FAILED -> PillTone.NEGATIVE
    ActivityOutcome.BLOCKED -> PillTone.WARNING
    ActivityOutcome.NO_RESPONSE -> PillTone.NEUTRAL
}

/**
 * Motivo curto de uma falha ou bloqueio, pelo código gravado ("sessão expirada", C13).
 * Sucesso, sem resposta ou código desconhecido: null. Nunca usa texto do servidor.
 */
@StringRes
fun activityReasonText(entry: ActivityEntry): Int? {
    if (entry.outcome != ActivityOutcome.FAILED && entry.outcome != ActivityOutcome.BLOCKED) return null
    val kind = ErrorKind.entries.firstOrNull { it.name == entry.errorCode.trim() } ?: return null
    return when (kind) {
        ErrorKind.SESSION_EXPIRED -> R.string.main_activity_reason_session
        ErrorKind.SELF_ACTION -> R.string.main_activity_reason_self
        ErrorKind.LAST_ADMIN -> R.string.main_activity_reason_last_admin
        ErrorKind.READ_ONLY -> R.string.main_activity_reason_read_only
        ErrorKind.UNKNOWN_ROLE -> R.string.main_activity_reason_role
        ErrorKind.INVALID_INPUT -> R.string.main_activity_reason_invalid
        ErrorKind.NOT_PENDING -> R.string.main_activity_reason_not_pending
        ErrorKind.ACTION_UNAVAILABLE -> R.string.main_activity_reason_unavailable
        else -> null
    }
}

/** Quando, na hora local (F3-05 item 8): hoje, ontem ou dd/MM, sempre com HH:mm. */
sealed interface ActivityWhen {
    val time: String

    data class Today(override val time: String) : ActivityWhen
    data class Yesterday(override val time: String) : ActivityWhen
    data class Day(val date: String, override val time: String) : ActivityWhen
}

fun activityWhen(at: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): ActivityWhen {
    val local = at.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val time = DateTimeFormatter.ofPattern("HH:mm").format(local)
    return when (local.toLocalDate()) {
        today -> ActivityWhen.Today(time)
        today.minusDays(1) -> ActivityWhen.Yesterday(time)
        else -> ActivityWhen.Day(DateTimeFormatter.ofPattern("dd/MM").format(local), time)
    }
}

fun activityWhenText(w: ActivityWhen): ResText = when (w) {
    is ActivityWhen.Today -> ResText(R.string.main_activity_when_today, listOf(w.time))
    is ActivityWhen.Yesterday -> ResText(R.string.main_activity_when_yesterday, listOf(w.time))
    is ActivityWhen.Day -> ResText(R.string.main_activity_when_day, listOf(w.date, w.time))
}

/** Nome sugerido no seletor (F3-05 item 14): `passgestor-atividade-AAAA-MM-DD.csv`. */
fun activityCsvFileName(today: LocalDate): String =
    "passgestor-atividade-" + DateTimeFormatter.ISO_LOCAL_DATE.format(today) + ".csv"

/** CSV com os mesmos textos de ação e resultado da tela (F3-05 item 16). */
fun encodeActivityCsv(
    entries: List<ActivityEntry>,
    resources: Resources,
    zone: ZoneId = ZoneId.systemDefault(),
): ByteArray = app.passgestor.security.ActivityCsv.encode(
    entries = entries,
    zone = zone,
    actionText = { resources.text(activityActionText(it)) },
    outcomeText = { resources.getString(activityOutcomeText(it)) },
)
