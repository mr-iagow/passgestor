package app.passgestor.security

/**
 * Fase 4 (F4-04, contrato 9.3): área de transferência do app.
 *
 * - [copySensitive]: senha, código TOTP, campo extra secreto. `ClipDescription.EXTRA_IS_SENSITIVE`
 *   no ClipData; limpeza em [CLEAR_AFTER_MILLIS] **só se ainda for o que o app copiou**, mesmo
 *   com o app em segundo plano ou bloqueado. O bloqueio não limpa antes.
 * - [copyPlain]: usuário e URL, cópia normal, sem limpeza (decisão 5 do usuário).
 * - [clearIfOurs]: "Sair e apagar chave" limpa na hora, se ainda for o conteúdo do app.
 * - Nunca registra o texto em log, `toString` ou exceção.
 *
 * Implementação: [AndroidSecureClipboard] (dev-seguranca-app). Testes usam um falso.
 */
interface SecureClipboard {
    fun copySensitive(label: String, text: String)
    fun copyPlain(label: String, text: String)
    fun clearIfOurs()

    /**
     * true no Android 13 ou mais novo: o sistema já mostra a confirmação de cópia, e o app não
     * repete a mensagem (F4-04 item 4). As telas leem isto para decidir o snackbar.
     */
    val systemShowsCopyConfirmation: Boolean

    companion object {
        const val CLEAR_AFTER_MILLIS: Long = 30_000L
    }
}

/**
 * Fase 4 (F4-04 item 6, F4-09 item 3, contrato 9.3): guarda o segredo decifrado de **um** item
 * enquanto o Detalhe dele está aberto. Só memória: nunca vai para estado salvo, Bundle ou log.
 *
 * O Detalhe chama [put] depois de `getSecret` e [clear] ao sair; o app chama [clearAll] no
 * bloqueio, na sessão expirada e no logoff (todas as instâncias vivas são esvaziadas).
 * [get] devolve null se o id não bate (outro item) ou depois de [clear].
 */
interface RevealedSecretHolder {
    fun put(resourceId: String, secret: app.passgestor.data.SecretData)
    fun get(resourceId: String): app.passgestor.data.SecretData?
    fun clear()
}
