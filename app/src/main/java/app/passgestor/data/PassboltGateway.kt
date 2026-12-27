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
