package app.passgestor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** `classify` (docs/CONTRATO.md, seção 3). */
class CoreErrorTest {

    private fun kindOf(message: String?) = classify(Exception(message)).kind

    @Test
    fun cadaCodigoDoNucleo() {
        val expected = mapOf(
            "INSECURE_URL" to ErrorKind.INSECURE_URL,
            "BAD_KEY" to ErrorKind.BAD_KEY,
            "SERVER_MISMATCH" to ErrorKind.SERVER_MISMATCH,
            "AUTH_REFUSED" to ErrorKind.AUTH_REFUSED,
            "NOT_ADMIN" to ErrorKind.NOT_ADMIN,
            "MFA_REQUIRED" to ErrorKind.MFA_REQUIRED,
            "MFA_INVALID" to ErrorKind.MFA_INVALID,
            "READ_ONLY" to ErrorKind.READ_ONLY,
            "SELF_ACTION" to ErrorKind.SELF_ACTION,
            "LAST_ADMIN" to ErrorKind.LAST_ADMIN,
            "CONFIRMATION_MISMATCH" to ErrorKind.CONFIRMATION_MISMATCH,
            "UNKNOWN_ROLE" to ErrorKind.UNKNOWN_ROLE,
            "INVALID_INPUT" to ErrorKind.INVALID_INPUT,
            "NO_SESSION" to ErrorKind.SESSION_EXPIRED,
            "HEALTH_UNAVAILABLE" to ErrorKind.HEALTH_UNAVAILABLE,
        )
        for ((code, kind) in expected) {
            val original = Exception("$code: texto do núcleo")
            val e = classify(original)
            assertEquals(code, kind, e.kind)
            assertEquals(code, "texto do núcleo", e.detail)
            assertSame(code, original, e.cause)
        }
    }

    @Test
    fun mensagensReaisDoNucleo() {
        val badKey = classify(Exception("BAD_KEY: chave ou passphrase incorreta"))
        assertEquals(ErrorKind.BAD_KEY, badKey.kind)
        assertEquals("chave ou passphrase incorreta", badKey.detail)

        val noSession = classify(Exception("NO_SESSION: faça login"))
        assertEquals(ErrorKind.SESSION_EXPIRED, noSession.kind)
        assertEquals("faça login", noSession.detail)

        val refused = classify(Exception("AUTH_REFUSED: o servidor recusou a conta: confira se ela não foi suspensa ou removida"))
        assertEquals(ErrorKind.AUTH_REFUSED, refused.kind)
        // Só o primeiro ":" separa o código; o resto do texto fica inteiro.
        assertEquals("o servidor recusou a conta: confira se ela não foi suspensa ou removida", refused.detail)
    }

    @Test
    fun codigoSemEspacoDepoisDosDoisPontos() {
        val e = classify(Exception("MFA_INVALID:código recusado"))
        assertEquals(ErrorKind.MFA_INVALID, e.kind)
        assertEquals("código recusado", e.detail)
    }

    @Test
    fun redeInacessivel() {
        listOf(
            "dial tcp: lookup x: no such host",
            "context deadline exceeded (Client.Timeout exceeded while awaiting headers)",
            "connection refused",
            // Formatos reais do go-passbolt / net/http:
            "doing Request: request: Get \"https://passbolt.example.com/auth/verify.json\": dial tcp: lookup passbolt.example.com: no such host",
            "doing Request: request Context: context deadline exceeded",
            "doing Request: request: Get \"http://127.0.0.1:1/auth/verify.json\": dial tcp 127.0.0.1:1: connect: connection refused",
            "dial tcp 127.0.0.1:1: connectex: No connection could be made because the target machine actively refused it.",
            "dial tcp 10.0.0.5:443: connect: network is unreachable",
            "dial tcp 10.0.0.5:443: connect: no route to host",
            "read tcp 10.0.0.2:5555->10.0.0.5:443: read: connection reset by peer",
            "Get \"https://passbolt.example.com/users.json\": unexpected EOF",
            "write: broken pipe",
            "net/http: TLS handshake timeout", // VPN lenta, não é certificado
            "i/o timeout",
        ).forEach { assertEquals(it, ErrorKind.UNREACHABLE, kindOf(it)) }
    }

    @Test
    fun certificado() {
        listOf(
            "x509: certificate signed by unknown authority",
            "Get \"https://passbolt.example.com/auth/verify.json\": tls: failed to verify certificate: x509: certificate has expired or is not yet valid",
            "x509: certificate is valid for other.example.com, not passbolt.example.com",
            "remote error: tls: handshake failure",
        ).forEach { assertEquals(it, ErrorKind.CERTIFICATE, kindOf(it)) }
    }

    @Test
    fun sessaoExpirada() {
        listOf(
            "401",
            "doing Request: API error (code 401): Authentication is required to continue",
            "API error (code 403): Forbidden",
            "Unauthorized",
        ).forEach { assertEquals(it, ErrorKind.SESSION_EXPIRED, kindOf(it)) }
    }

    @Test
    fun outroErroViraDesconhecidoComTextoDoServidor() {
        val msg = "doing Request: API error (code 500): Internal Server Error"
        val e = classify(Exception(msg))
        assertEquals(ErrorKind.UNKNOWN, e.kind)
        assertEquals(msg, e.detail)
    }

    @Test
    fun codigoDesconhecidoNaoEhTratadoComoCodigo() {
        val e = classify(Exception("FOO_BAR: algo"))
        assertEquals(ErrorKind.UNKNOWN, e.kind)
        assertEquals("FOO_BAR: algo", e.detail)
    }

    @Test
    fun mensagemNulaOuVazia() {
        val nula = classify(RuntimeException())
        assertEquals(ErrorKind.UNKNOWN, nula.kind)
        assertEquals("", nula.detail)
        assertEquals(ErrorKind.UNKNOWN, kindOf("   "))
    }

    @Test
    fun coreExceptionPassaDireto() {
        val original = CoreException(ErrorKind.MFA_INVALID, "código recusado")
        assertSame(original, classify(original))
        val unreachable = CoreException(ErrorKind.UNREACHABLE, "x509 dial tcp 401")
        assertSame(unreachable, classify(unreachable))
    }

    @Test
    fun coreExceptionMensagemTemTipoEDetalhe() {
        val e = CoreException(ErrorKind.BAD_KEY, "chave ou passphrase incorreta")
        assertEquals("BAD_KEY: chave ou passphrase incorreta", e.message)
    }

    /**
     * Regressão: "401"/"403" só contam como número isolado. Um UUID ou número com
     * "401"/"403" no meio não pode virar sessão expirada.
     */
    @Test
    fun uuidComDigitos401NaoEhSessaoExpirada() {
        assertEquals(
            ErrorKind.UNKNOWN,
            kindOf("doing Request: API error (code 404): The user 9b401c2e-0000-4000-8000-000000000001 does not exist"),
        )
    }

    // ---------------------------------------------------------------- Fase 2 (F2-01 item 5, C5)

    @Test
    fun healthUnavailableTemCodigoProprio() {
        val e = classify(Exception("HEALTH_UNAVAILABLE: API error (code 403): Forbidden"))
        assertEquals(ErrorKind.HEALTH_UNAVAILABLE, e.kind)
        // O 403 dentro do detalhe não transforma em sessão expirada.
        assertEquals("API error (code 403): Forbidden", e.detail)

        assertEquals(ErrorKind.HEALTH_UNAVAILABLE, kindOf("HEALTH_UNAVAILABLE: API error (code 404): Not Found"))
        assertEquals(ErrorKind.HEALTH_UNAVAILABLE, kindOf("HEALTH_UNAVAILABLE:formato desconhecido"))
    }

    @Test
    fun forbidden403CruContinuaSessaoExpirada() {
        listOf(
            "doing Request: API error (code 403): Forbidden",
            "403",
            "forbidden",
        ).forEach { assertEquals(it, ErrorKind.SESSION_EXPIRED, kindOf(it)) }
    }

    @Test
    fun healthUnavailableMinusculoNaoEhCodigo() {
        // Códigos são sensíveis a maiúsculas; texto qualquer não vira HEALTH_UNAVAILABLE.
        assertEquals(ErrorKind.UNKNOWN, kindOf("health_unavailable: algo"))
    }
}
