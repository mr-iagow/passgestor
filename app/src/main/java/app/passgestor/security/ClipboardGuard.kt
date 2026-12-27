package app.passgestor.security

/**
 * Regras da área de transferência sensível (F4-04), sem Android: testável na JVM com
 * [ClipboardPort] e [ClearScheduler] falsos.
 *
 * Marcador: cada cópia sensível leva um token aleatório (não derivado do texto) nos extras da
 * `ClipDescription`. "Ainda é o nosso clip" = a descrição atual traz o mesmo token. Nada do
 * texto fica guardado aqui: só o token da cópia pendente, em memória.
 *
 * Limpeza: no prazo ([SecureClipboard.CLEAR_AFTER_MILLIS]) a área é lida; token igual → limpa,
 * diferente → não mexe (o usuário copiou outra coisa). Se o Android não deixa ler (Android 10
 * ou mais novo com o app sem foco: segundo plano, bloqueado ou processo recriado pelo alarme),
 * [clearWhenUnverifiable] decide: true (padrão) limpa sem conferir, porque deixar a senha na
 * área é pior que apagar algo que o usuário copiou em outro app nesses 30 s. Mudanças que dá para
 * ver (cópia normal do próprio app, aviso de troca do clip ou foco de volta com outro conteúdo)
 * cancelam a limpeza antes do prazo.
 */
internal class ClipboardGuard(
    private val port: ClipboardPort,
    private val scheduler: ClearScheduler,
    private val newToken: () -> String,
    private val clearWhenUnverifiable: Boolean = true,
) {
    /** Token da cópia sensível ainda à espera da limpeza. */
    private var pending: String? = null

    /** Último token resolvido (limpo, descartado ou trocado): alarme atrasado dele é ignorado. */
    private var resolved: String? = null

    @Synchronized
    fun copySensitive(label: String, text: String) {
        val token = newToken()
        pending?.let { resolved = it }
        port.setClip(label, text, sensitive = true, token = token)
        pending = token
        scheduler.schedule(token, SecureClipboard.CLEAR_AFTER_MILLIS)
    }

    @Synchronized
    fun copyPlain(label: String, text: String) {
        port.setClip(label, text, sensitive = false, token = null)
        // A cópia normal substituiu o segredo: não há mais o que limpar (e limpar apagaria o usuário).
        drop()
    }

    /** Logoff: limpa na hora se a área ainda tem uma cópia sensível do app. */
    @Synchronized
    fun clearIfOurs() {
        when (val read = port.read()) {
            // Qualquer token nosso conta (inclusive de antes de o processo ser recriado).
            is ClipRead.Readable -> if (read.token != null) port.clear()
            ClipRead.Unreadable -> if (pending != null && clearWhenUnverifiable) port.clear()
        }
        drop()
    }

    /** Prazo de [token] venceu (agendador do processo ou alarme do sistema). */
    @Synchronized
    fun onDeadline(token: String) {
        if (token == resolved) return
        val current = pending
        if (current != null && current != token) return // cópia mais nova substituiu esta
        when (val read = port.read()) {
            is ClipRead.Readable -> if (read.token == token) port.clear()
            ClipRead.Unreadable -> if (clearWhenUnverifiable) port.clear()
        }
        drop(token)
    }

    /** O clip pode ter mudado (aviso do sistema ou foco de volta): se não é mais o nosso, desiste. */
    @Synchronized
    fun onClipMaybeChanged() {
        val token = pending ?: return
        val read = port.read()
        if (read is ClipRead.Readable && read.token != token) drop()
    }

    @Synchronized
    internal fun hasPending(): Boolean = pending != null

    private fun drop(token: String? = pending) {
        if (token != null) resolved = token
        pending = null
        scheduler.cancel()
    }

    override fun toString() = "ClipboardGuard"
}

/** Leitura da área de transferência sem o texto: só o token do app nos extras, se houver. */
internal sealed interface ClipRead {
    /** [token] null: o clip atual não é uma cópia sensível do app (ou a área está vazia). */
    data class Readable(val token: String?) : ClipRead

    /** O sistema não deixa ler agora (Android 10 ou mais novo sem foco). */
    data object Unreadable : ClipRead
}

/** O `ClipboardManager`, atrás de uma interface para os testes. Nunca registra o texto. */
internal interface ClipboardPort {
    fun setClip(label: String, text: String, sensitive: Boolean, token: String?)
    fun read(): ClipRead
    fun clear()
}

/** Agenda um único prazo por vez; [schedule] substitui o anterior. */
internal interface ClearScheduler {
    fun schedule(token: String, delayMillis: Long)
    fun cancel()
}

/** Chave do token do app nos extras da `ClipDescription` (valor aleatório, nunca o texto). */
internal const val CLIP_TOKEN_EXTRA = "app.passgestor.extra.CLIP_TOKEN"

/** Mesmo valor de `ClipDescription.EXTRA_IS_SENSITIVE` (API 33); versões antigas ignoram. */
internal const val IS_SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE"

/**
 * Extras da `ClipDescription` de uma cópia. [isSensitiveKey] é `ClipDescription.EXTRA_IS_SENSITIVE`
 * no Android 13 ou mais novo e a string literal antes (mesmo valor).
 */
internal fun clipExtras(sensitive: Boolean, token: String?, isSensitiveKey: String = IS_SENSITIVE_EXTRA): Map<String, Any> =
    buildMap {
        if (sensitive) put(isSensitiveKey, true)
        if (token != null) put(CLIP_TOKEN_EXTRA, token)
    }
