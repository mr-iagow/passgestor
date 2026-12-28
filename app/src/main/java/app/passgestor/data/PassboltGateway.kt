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

    // ---------------------------------------------------------------- Fase 5 (escrita de senhas)
    // Contrato: docs/CONTRATO.md, seções 10 e 11. Todas exigem "Permitir alterações" (READ_ONLY).

    suspend fun createResource(input: ResourceInput): Resource

    /** [expectedModified]: `Resource.modified` de quando o formulário abriu (CONFLICT se mudou). */
    suspend fun updateResource(id: String, expectedModified: String, input: ResourceInput): Resource

    suspend fun deleteResource(id: String)

    /** [folderParentId] "" = raiz. Não muda permissões (decisão 8). */
    suspend fun moveResource(id: String, folderParentId: String)

    suspend fun setFavorite(id: String, on: Boolean): Resource

    suspend fun simulateShare(id: String, changes: List<ShareChange>): ShareSimulation

    suspend fun shareResource(id: String, changes: List<ShareChange>): List<Permission>

    /** Só leitura: impressão da chave de metadados atual e se é a confiada (F5-17). */
    suspend fun metadataKeyInfo(): MetadataKeyInfo

    /** Entrega ao núcleo a impressão confiada (do cofre, ou recém-confirmada). "" = nenhuma. */
    suspend fun trustMetadataKey(fingerprint: String)

    suspend fun totpInfo(id: String): TotpInfo

    /** Código de um TOTP digitado, sem rede e sem guardar (prévia do formulário). */
    suspend fun totpPreview(totp: TotpInput): TotpCode

    // Complemento da Fase 5 (contrato 10.9 e 11.8): pastas.

    /** Cria pasta em [folderParentId] ("" = raiz). Pasta nova fica só da conta. */
    suspend fun createFolder(name: String, folderParentId: String): Folder

    /** Renomeia a pasta (exige "pode editar" nela). */
    suspend fun renameFolder(id: String, name: String): Folder

    // ---------------------------------------------------------------- Fase 6 (contrato 12)
    // Escritas exigem "Permitir alterações" (READ_ONLY). Simulações não gravam.

    /** Simula a exclusão do usuário (dry-run do servidor). */
    suspend fun checkDelete(userId: String): DeleteCheck

    /** Exclui o usuário; [confirmEmail] tem de ser o e-mail dele (CONFIRMATION_MISMATCH). */
    suspend fun deleteUser(userId: String, confirmEmail: String)

    /** Cria grupo com a conta logada como único gerente. */
    suspend fun createGroup(name: String): Group

    suspend fun renameGroup(id: String, name: String): Group

    suspend fun simulateGroupDelete(id: String): GroupDeleteCheck

    suspend fun deleteGroup(id: String)

    /** Aplica todas as mudanças de uma vez; sempre um gerente (NO_MANAGER). */
    suspend fun updateGroupMembers(id: String, changes: List<GroupMemberChange>): Group

    /** Só pasta vazia (NOT_EMPTY). */
    suspend fun deleteFolder(id: String)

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
