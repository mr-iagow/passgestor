package app.passgestor.security

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/*
 * Lógica pura do registro de atividade (F3-05): saneamento, serialização, retenção e CSV.
 * Sem Keystore nem Android (org.json vem do sistema no aparelho e de dependência de teste na JVM).
 * Nada aqui registra log nem põe conteúdo em mensagem de exceção.
 */

internal object ActivityRules {
    const val MAX_NAME_CHARS = 256
    const val MAX_EMAIL_CHARS = 320
    const val MAX_ID_CHARS = 128
    const val MAX_DETAIL_CHARS = 1024
    private const val MAX_ERROR_CODE_CHARS = 64
    private const val OTPAUTH = "otpauth:"

    /**
     * Corta cada campo no limite, troca caracteres de controle por espaço (o detalhe mantém
     * quebras de linha) e aceita no código de erro só `[A-Z0-9_]` (nome de `ErrorKind`); fora
     * disso vira "". Nunca lança.
     */
    fun sanitize(e: ActivityEntry): ActivityEntry {
        // Item e pasta não têm e-mail de alvo.
        val item = e.action.target != ActivityTarget.USER
        return e.copy(
            actorName = clean(e.actorName, MAX_NAME_CHARS),
            actorEmail = clean(e.actorEmail, MAX_EMAIL_CHARS),
            targetId = clean(e.targetId, MAX_ID_CHARS),
            targetName = clean(e.targetName, MAX_NAME_CHARS),
            // F5-15 item 2: alvo item tem e-mail vazio; excluir e (des)favoritar não têm detalhe.
            targetEmail = if (item) "" else clean(e.targetEmail, MAX_EMAIL_CHARS),
            detail = if (e.action in NO_DETAIL) "" else clean(e.detail, MAX_DETAIL_CHARS, keepNewlines = true),
            errorCode = sanitizeErrorCode(e.errorCode),
        )
    }

    /** Ações de item sem detalhe (F5-15 item 2: "demais: vazio"). */
    private val NO_DETAIL = setOf(
        ActivityAction.RESOURCE_DELETE,
        ActivityAction.RESOURCE_FAVORITE,
        ActivityAction.RESOURCE_UNFAVORITE,
    )

    fun sanitizeErrorCode(code: String): String =
        code.takeIf {
            it.length <= MAX_ERROR_CODE_CHARS && it.all { c -> c in 'A'..'Z' || c in '0'..'9' || c == '_' }
        } ?: ""

    private fun clean(text: String, max: Int, keepNewlines: Boolean = false): String {
        // Defesa extra (F5-15 item 4): um link otpauth:// colado por engano num nome ou detalhe
        // carregaria o segredo TOTP; o campo inteiro é descartado.
        if (text.contains(OTPAUTH, ignoreCase = true)) return ""
        var cut = if (text.length > max) text.substring(0, max) else text
        // Não deixar surrogate alto solto no fim do corte.
        if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
        if (cut.none { it.isISOControl() || it.isUnsafeSeparator() }) return cut
        val sb = StringBuilder(cut.length)
        for (c in cut) {
            val bad = (c.isISOControl() && !(keepNewlines && c == '\n')) || c.isUnsafeSeparator()
            sb.append(if (bad) ' ' else c)
        }
        return sb.toString()
    }

    fun isExpired(entry: ActivityEntry, now: Instant, retentionDays: Long = ActivityLog.RETENTION_DAYS): Boolean =
        entry.at.isBefore(now.minus(Duration.ofDays(retentionDays)))

    /** Remove vencidas (exatamente [retentionDays] fica), ordena da mais recente e corta em [max]. */
    fun prune(
        entries: List<ActivityEntry>,
        now: Instant,
        retentionDays: Long = ActivityLog.RETENTION_DAYS,
        max: Int = ActivityLog.MAX_ENTRIES,
    ): List<ActivityEntry> =
        entries.asSequence()
            .filterNot { isExpired(it, now, retentionDays) }
            .sortedByDescending { it.at }   // estável: em empate, a ordem de entrada vale
            .take(max)
            .toList()

    /** Nova entrada na frente (empate de horário: a nova aparece primeiro) e [prune]. */
    fun add(
        current: List<ActivityEntry>,
        entry: ActivityEntry,
        now: Instant,
        retentionDays: Long = ActivityLog.RETENTION_DAYS,
        max: Int = ActivityLog.MAX_ENTRIES,
    ): List<ActivityEntry> = prune(listOf(sanitize(entry)) + current, now, retentionDays, max)

    fun serialize(entries: List<ActivityEntry>): String {
        val array = JSONArray()
        for (e in entries) {
            array.put(
                JSONObject()
                    .put(K_AT, e.at.toString())
                    .put(K_ACTOR_NAME, e.actorName)
                    .put(K_ACTOR_EMAIL, e.actorEmail)
                    .put(K_ACTION, e.action.name)
                    .put(K_TARGET_ID, e.targetId)
                    .put(K_TARGET_NAME, e.targetName)
                    .put(K_TARGET_EMAIL, e.targetEmail)
                    .put(K_DETAIL, e.detail)
                    .put(K_OUTCOME, e.outcome.name)
                    .put(K_ERROR_CODE, e.errorCode),
            )
        }
        return array.toString()
    }

    /** Lê o que [serialize] gravou. Entradas inválidas (campo ausente, tipo ou enum errado) são ignoradas. */
    fun parse(json: String): List<ActivityEntry> {
        val array = try {
            JSONArray(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<ActivityEntry>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            entryOf(obj)?.let { out.add(sanitize(it)) }
        }
        return out
    }

    private fun entryOf(o: JSONObject): ActivityEntry? {
        val at = (o.opt(K_AT) as? String)?.let(CallLogRules::parseInstant) ?: return null
        val action = (o.opt(K_ACTION) as? String)?.let { s -> ActivityAction.entries.firstOrNull { it.name == s } }
            ?: return null
        val outcome = (o.opt(K_OUTCOME) as? String)?.let { s -> ActivityOutcome.entries.firstOrNull { it.name == s } }
            ?: return null
        return ActivityEntry(
            at = at,
            actorName = o.opt(K_ACTOR_NAME) as? String ?: return null,
            actorEmail = o.opt(K_ACTOR_EMAIL) as? String ?: return null,
            action = action,
            targetId = o.opt(K_TARGET_ID) as? String ?: return null,
            targetName = o.opt(K_TARGET_NAME) as? String ?: return null,
            targetEmail = o.opt(K_TARGET_EMAIL) as? String ?: return null,
            detail = o.opt(K_DETAIL) as? String ?: return null,
            outcome = outcome,
            errorCode = o.opt(K_ERROR_CODE) as? String ?: return null,
        )
    }

    private const val K_AT = "at"
    private const val K_ACTOR_NAME = "actorName"
    private const val K_ACTOR_EMAIL = "actorEmail"
    private const val K_ACTION = "action"
    private const val K_TARGET_ID = "targetId"
    private const val K_TARGET_NAME = "targetName"
    private const val K_TARGET_EMAIL = "targetEmail"
    private const val K_DETAIL = "detail"
    private const val K_OUTCOME = "outcome"
    private const val K_ERROR_CODE = "errorCode"
}

/**
 * CSV da atividade (BACKLOG F3-05 itens 16 e 17; F5-15 item 5, T3).
 *
 * Colunas (T3, Fase 5): `data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado`.
 * `usuario_nome`/`usuario_email` da Fase 3 viraram `alvo`/`alvo_email` (valem para usuário e item);
 * `tipo_alvo` é `usuario` ou `item` (fixo, sem acento, para filtrar na planilha). Entradas gravadas
 * na Fase 3 continuam exportando (o formato gravado não mudou; o tipo sai da ação).
 */
object ActivityCsv {
    const val HEADER = "data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado"

    /** Valor da coluna `tipo_alvo`. */
    fun targetType(action: ActivityAction): String = when (action.target) {
        ActivityTarget.USER -> "usuario"
        ActivityTarget.ITEM -> "item"
        ActivityTarget.FOLDER -> "pasta"
        ActivityTarget.GROUP -> "grupo"
    }

    private const val SEPARATOR = ';'
    private const val NEWLINE = "\r\n"
    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /*
     * `xxx` (e não `XXX`): o deslocamento sai sempre numérico, inclusive `+00:00` em UTC
     * (`XXX` escreveria `Z`). Em fuso com deslocamento (ex.: -03:00) os dois são iguais.
     */
    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT)

    /** Começo de célula que planilhas leem como fórmula (com as variantes de largura total). */
    private val FORMULA_START = charArrayOf('=', '+', '-', '@', '\t', '\r', '\uFF1D', '\uFF0B', '\uFF0D', '\uFF20')

    /**
     * UTF-8 com BOM, separador ";", cabeçalho
     * `data_hora;administrador;acao;tipo_alvo;alvo;alvo_email;detalhe;resultado`,
     * data e hora em [zone] com o fuso (`2026-12-27 10:00:00 -03:00`), escape de `;`/aspas/quebras
     * e `'` na frente de célula que começa com `=`, `+`, `-`, `@`, tab ou CR.
     * Os textos de ação e resultado vêm da UI (pt-BR, iguais aos da tela).
     * Linhas terminam em CRLF. Entradas na ordem recebida.
     */
    fun encode(
        entries: List<ActivityEntry>,
        zone: ZoneId,
        actionText: (ActivityEntry) -> String,
        outcomeText: (ActivityOutcome) -> String,
    ): ByteArray {
        val sb = StringBuilder(HEADER.length + entries.size * 160)
        sb.append(HEADER).append(NEWLINE)
        for (e in entries) {
            val cells = listOf(
                DATE_TIME.format(e.at.atZone(zone)),
                administrator(e.actorName, e.actorEmail),
                actionText(e),
                targetType(e.action),
                e.targetName,
                e.targetEmail,
                e.detail,
                outcomeText(e.outcome),
            )
            cells.forEachIndexed { i, cell ->
                if (i > 0) sb.append(SEPARATOR)
                sb.append(cell(cell))
            }
            sb.append(NEWLINE)
        }
        val body = sb.toString().toByteArray(Charsets.UTF_8)
        return BOM + body
    }

    /** `Nome <email>`; só um dos dois quando o outro está vazio. */
    internal fun administrator(name: String, email: String): String {
        val n = name.trim()
        val m = email.trim()
        return when {
            n.isNotEmpty() && m.isNotEmpty() -> "$n <$m>"
            n.isNotEmpty() -> n
            else -> m
        }
    }

    /** Proteção contra fórmula e, depois, aspas quando houver `;`, aspas ou quebra de linha. */
    internal fun cell(raw: String): String {
        val guarded = if (raw.isNotEmpty() && raw[0] in FORMULA_START) "'$raw" else raw
        val needsQuotes = guarded.any { it == SEPARATOR || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"" + guarded.replace("\"", "\"\"") + "\"" else guarded
    }
}

/**
 * U+2028/U+2029 não são "ISO control", mas o org.json os grava como `\u2028` (6 bytes) e eles
 * quebram linhas em CSV e telas. Trocados por espaço como os de controle.
 */
private fun Char.isUnsafeSeparator(): Boolean =
    this == '\u2028' || this == '\u2029' ||
        // B6 (revisão da Fase 3): bidi, largura zero e outros invisíveis de formatação
        // permitiriam um nome se disfarçar de outro na lista e no CSV.
        Character.getType(this) == Character.FORMAT.toInt()
