package app.passgestor.data

/**
 * Contrato entre as telas e o núcleo Go (docs/CONTRATO.md).
 *
 * Todas as funções suspendem e rodam fora da thread principal. Em caso de erro
 * lançam [CoreException] já classificada.
 */
interface PassboltGateway {

    /**
     * Abre a chave localmente e busca a impressão digital da chave do servidor,
     * para o usuário conferir antes do login. A chave e a passphrase ficam só em
     * memória, até [login] concluir ou [clear] ser chamado.
     */
    suspend fun prepare(serverUrl: String, privateKey: String, passphrase: String): String

    /**
     * Autentica conferindo [fingerprint]. Use [totp] vazio na primeira tentativa;
     * se vier [ErrorKind.MFA_REQUIRED], chame de novo com o código.
     * Cada tentativa usa uma sessão nova do núcleo. Após o sucesso, a chave e a
     * passphrase são descartadas da memória.
     */
    suspend fun login(fingerprint: String, totp: String)

    /** Lista os usuários do servidor (somente leitura). */
    suspend fun listUsers(): List<User>

    /** Usuário logado (avatar, saudação, esconder ações na própria conta). */
    suspend fun me(): User

    /** Grupos com membros e gerentes (somente leitura). */
    suspend fun listGroups(): List<Group>

    /**
     * Saúde do servidor. Lança [ErrorKind.HEALTH_UNAVAILABLE] quando o servidor não
     * permite ou o formato não dá para avaliar: a tela mostra "indisponível".
     */
    suspend fun healthCheck(): Health

    // ---------------------------------------------------------------- Fase 3 (escrita)
    // Todas recusam com READ_ONLY enquanto [setReadOnly] não receber false nesta sessão.
    // Nenhuma é repetida automaticamente (BACKLOG C12). Contrato: docs/CONTRATO.md, seção 7.

    /**
     * Liga (true) ou desliga (false) o somente leitura da sessão atual. Toda sessão nova
     * (login, desbloqueio) começa em true. Sem sessão: lança SESSION_EXPIRED.
     */
    suspend fun setReadOnly(readOnly: Boolean)

    /** Nomes dos papéis do servidor (ex.: "admin", "user"; "guest" não vem). */
    suspend fun listRoles(): List<String>

    /** Convida e devolve o id do usuário criado (pendente). */
    suspend fun inviteUser(email: String, firstName: String, lastName: String, role: String): String

    /** Altera nome, sobrenome e papel. O e-mail nunca muda. */
    suspend fun updateUser(id: String, firstName: String, lastName: String, role: String)

    /** Suspende o acesso (trava SELF_ACTION e LAST_ADMIN no núcleo). */
    suspend fun suspendUser(id: String)

    /** Reativa um usuário suspenso. */
    suspend fun reactivateUser(id: String)

    /** Reenvia o e-mail de ativação. Só pendente; outro estado: NOT_PENDING. */
    suspend fun resendInvite(id: String)

    /** Redefine o MFA. Plugin de MFA desligado no servidor: ACTION_UNAVAILABLE. */
    suspend fun resetMfa(id: String)

    // ---------------------------------------------------------------- Fase 4 (senhas, só leitura)
    // Contrato: docs/CONTRATO.md, seções 8 e 9. Nenhuma chama rota de escrita; funcionam em somente leitura.

    /** Itens que a conta vê (metadados decifrados no núcleo, sem nenhum segredo). */
    suspend fun listResources(): List<Resource>

    suspend fun listFolders(): List<Folder>

    /** Quem tem acesso ao item. 403/404: RESOURCE_GONE. */
    suspend fun resourcePermissions(id: String): List<Permission>

    /** Busca e decifra o segredo a cada chamada (sem cache). Sem o TOTP. */
    suspend fun getSecret(id: String): SecretData

    /** Código TOTP do item; o segredo nunca sai do núcleo. */
    suspend fun totpCode(id: String): TotpCode

    /** Códigos de todos os itens com TOTP da última carga (erro por item em [TotpCode.error]). */
    suspend fun totpCodes(): List<TotpCode>

    /** Versão e edição do servidor (Ajustes > Sobre). */
    suspend fun serverInfo(): ServerInfo

    /**
     * Esvazia o registro de chamadas do núcleo (JSON `[CallEntry]`, docs/CONTRATO.md 5.5).
     * Chamar depois de cada operação, inclusive em erro, e gravar no `CallLog`.
     */
    fun drainCalls(): String

    /** Encerra a sessão no servidor, se houver, e descarta tudo da memória. */
    suspend fun logout()

    /** Descarta chave, passphrase e sessão sem falar com o servidor. */
    fun clear()
}
