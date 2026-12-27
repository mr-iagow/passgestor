package app.passgestor.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * F5-08 itens 2, 3 e 9 · Leitor do link `otpauth://` e validação do segredo. Segredos de exemplo
 * públicos (RFC 4226/6238 e documentação do formato); nenhum segredo real.
 */
class OtpAuthParserTest {

    private val secret = "JBSWY3DPEHPK3PXP"   // exemplo público ("Hello!" + 0xDEADBEEF)

    private fun ok(link: String): OtpAuthLink = when (val r = OtpAuthParser.parse(link)) {
        is OtpAuthResult.Ok -> r.link
        else -> {
            fail("esperava Ok, veio $r")
            throw AssertionError()
        }
    }

    private fun invalid(link: String): OtpAuthError = when (val r = OtpAuthParser.parse(link)) {
        is OtpAuthResult.Invalid -> r.reason
        else -> {
            fail("esperava Invalid, veio $r")
            throw AssertionError()
        }
    }

    @Test
    fun linkCompleto() {
        val l = ok("otpauth://totp/ACME%20Co:john.doe@example.com?secret=$secret&issuer=ACME%20Co&algorithm=SHA256&digits=8&period=60")
        assertEquals(secret, l.secret)
        assertEquals("ACME Co", l.issuer)
        assertEquals("john.doe@example.com", l.account)
        assertEquals("ACME Co:john.doe@example.com", l.label)
        assertEquals(TotpAlgorithm.SHA256, l.algorithm)
        assertEquals(8, l.digits)
        assertEquals(60, l.period)
        assertFalse(l.shortSecret)
        assertEquals("ACME Co", l.suggestedName)
        assertEquals("john.doe@example.com", l.suggestedUsername)
    }

    @Test
    fun semParametrosUsaPadroes30_6_SHA1() {
        val l = ok("otpauth://totp/conta@example.com?secret=$secret")
        assertEquals(TotpAlgorithm.SHA1, l.algorithm)
        assertEquals(6, l.digits)
        assertEquals(30, l.period)
        assertNull(l.issuer)
        assertEquals("conta@example.com", l.account)
        assertEquals("conta@example.com", l.suggestedName)   // sem issuer: o rótulo
        // Sem rótulo nenhum.
        val bare = ok("otpauth://totp?secret=$secret")
        assertNull(bare.label)
        assertNull(bare.account)
        assertNull(bare.suggestedName)
        assertNull(bare.suggestedUsername)
    }

    @Test
    fun maiusculasEspacosEIgual() {
        val l = ok("  OTPAUTH://TOTP/Ex:a@example.com?SECRET=jbsw%20y3dp%20ehpk%203pxp%3D%3D&ALGORITHM=sha512&Digits=7  ")
        assertEquals(secret, l.secret)
        assertEquals(TotpAlgorithm.SHA512, l.algorithm)
        assertEquals(7, l.digits)
        assertEquals("Ex", l.issuer)   // do rótulo
        // Espaço literal e '+' no segredo.
        assertEquals(secret, ok("otpauth://totp/x?secret=JBSW Y3DP EHPK 3PXP").secret)
        assertEquals(secret, ok("otpauth://totp/x?secret=JBSW+Y3DP+EHPK+3PXP").secret)
        assertEquals(TotpAlgorithm.SHA256, ok("otpauth://totp/x?secret=$secret&algorithm=SHA-256").algorithm)
    }

    @Test
    fun issuerDoParametroVenceORotulo() {
        val l = ok("otpauth://totp/Velho:%20ana@example.com?secret=$secret&issuer=Novo")
        assertEquals("Novo", l.issuer)
        assertEquals("ana@example.com", l.account)
        assertEquals("Ana Beta", ok("otpauth://totp/x?secret=$secret&issuer=Ana+Beta").issuer)
        assertEquals("Ação", ok("otpauth://totp/x?secret=$secret&issuer=A%C3%A7%C3%A3o").issuer)
    }

    @Test
    fun hotpTemMotivoProprio() {
        assertEquals(OtpAuthResult.Hotp, OtpAuthParser.parse("otpauth://hotp/x?secret=$secret&counter=0"))
        assertEquals(OtpAuthResult.Hotp, OtpAuthParser.parse("OTPAUTH://HOTP/x?secret=$secret"))
    }

    @Test
    fun linksInvalidos() {
        assertEquals(OtpAuthError.NOT_OTPAUTH, invalid("https://example.com/?secret=$secret"))
        assertEquals(OtpAuthError.NOT_OTPAUTH, invalid(secret))
        assertEquals(OtpAuthError.NOT_OTPAUTH, invalid(""))
        assertEquals(OtpAuthError.UNSUPPORTED_TYPE, invalid("otpauth://steam/x?secret=$secret"))
        assertEquals(OtpAuthError.MALFORMED, invalid("otpauth://?secret=$secret"))
        assertEquals(OtpAuthError.MISSING_SECRET, invalid("otpauth://totp/x"))
        assertEquals(OtpAuthError.MISSING_SECRET, invalid("otpauth://totp/x?issuer=A"))
        assertEquals(OtpAuthError.MISSING_SECRET, invalid("otpauth://totp/x?secret="))
        assertEquals(OtpAuthError.INVALID_SECRET, invalid("otpauth://totp/x?secret=JBSW0Y3DP"))   // '0' não é base32
        assertEquals(OtpAuthError.INVALID_SECRET, invalid("otpauth://totp/x?secret=ABC"))          // tamanho que o base32 recusa
        assertEquals(OtpAuthError.UNSUPPORTED_ALGORITHM, invalid("otpauth://totp/x?secret=$secret&algorithm=MD5"))
        assertEquals(OtpAuthError.INVALID_DIGITS, invalid("otpauth://totp/x?secret=$secret&digits=5"))
        assertEquals(OtpAuthError.INVALID_DIGITS, invalid("otpauth://totp/x?secret=$secret&digits=9"))
        assertEquals(OtpAuthError.INVALID_DIGITS, invalid("otpauth://totp/x?secret=$secret&digits=seis"))
        assertEquals(OtpAuthError.INVALID_PERIOD, invalid("otpauth://totp/x?secret=$secret&period=0"))
        assertEquals(OtpAuthError.INVALID_PERIOD, invalid("otpauth://totp/x?secret=$secret&period=86401"))
        assertEquals(OtpAuthError.INVALID_PERIOD, invalid("otpauth://totp/x?secret=$secret&period=-30"))
        assertEquals(OtpAuthError.MALFORMED, invalid("otpauth://totp/x%ZZ?secret=$secret"))
        assertEquals(OtpAuthError.MALFORMED, invalid("otpauth://totp/x?secret=$secret&issuer=%C3"))
        assertEquals(OtpAuthError.MALFORMED, invalid("otpauth://totp/x?secret=$secret&secret=GEZDGNBVGY3TQOJQ"))
        assertEquals(OtpAuthError.TOO_LONG, invalid("otpauth://totp/x?secret=$secret&issuer=" + "a".repeat(5000)))
    }

    @Test
    fun parametrosDesconhecidosEFragmentoIgnorados() {
        val l = ok("otpauth://totp/x?secret=$secret&image=https%3A%2F%2Fexample.com%2Fi.png&foo#frag")
        assertEquals(secret, l.secret)
        assertEquals(30, l.period)
    }

    @Test
    fun segredoCurtoAvisa() {
        val l = ok("otpauth://totp/x?secret=JBSWY3DP")   // 8 caracteres
        assertTrue(l.shortSecret)
        assertEquals(SecretCheck.SHORT, Base32Secret.check("JBSWY3DP"))
    }

    @Test
    fun validacaoDoSegredoDigitado() {
        assertEquals(SecretCheck.EMPTY, Base32Secret.check(""))
        assertEquals(SecretCheck.EMPTY, Base32Secret.check("  == "))
        assertEquals(SecretCheck.OK, Base32Secret.check(secret))
        assertEquals(SecretCheck.OK, Base32Secret.check("jbsw y3dp ehpk 3pxp"))
        assertEquals(SecretCheck.OK, Base32Secret.check("JBSWY3DPEHPK3PXP===="))
        assertEquals(SecretCheck.INVALID, Base32Secret.check("JBSWY3DPEHPK3PX1"))   // '1'
        assertEquals(SecretCheck.INVALID, Base32Secret.check("JBSWY3DPEHPK3PX8"))   // '8'
        assertEquals(SecretCheck.INVALID, Base32Secret.check("JBSWY3DP-EHPK3PXP"))
        assertEquals(SecretCheck.INVALID, Base32Secret.check("JBSWY3DPÉ"))
        assertEquals(SecretCheck.INVALID, Base32Secret.check("A"))                 // resto 1
        assertEquals(SecretCheck.SHORT, Base32Secret.check("AB"))                  // resto 2: aceito, curto
        assertEquals(secret, Base32Secret.normalize(" jbsw y3dp ehpk 3pxp == "))
        assertNull(Base32Secret.normalize("JBSW0"))
        assertNull(Base32Secret.normalize(""))
    }

    @Test
    fun nadaDoSegredoNoToStringNemNoResultado() {
        val r = OtpAuthParser.parse("otpauth://totp/Banco%20X:maria@example.com?secret=$secret&issuer=Banco%20X")
        val l = (r as OtpAuthResult.Ok).link
        for (text in listOf(r.toString(), l.toString())) {
            assertFalse(text, text.contains(secret))
            assertFalse(text, text.contains("maria"))
            assertFalse(text, text.contains("Banco"))
        }
        assertEquals("OtpAuthLink(***, SHA1, 6, 30)", l.toString())
        // Erro não repete o link.
        val bad = OtpAuthParser.parse("otpauth://totp/x?secret=$secret&digits=99")
        assertFalse(bad.toString().contains(secret))
    }

    @Test
    fun pareceLink() {
        assertTrue(OtpAuthParser.looksLikeOtpAuth("  otpauth://totp/x?secret=$secret"))
        assertTrue(OtpAuthParser.looksLikeOtpAuth("OTPAUTH://hotp"))
        assertFalse(OtpAuthParser.looksLikeOtpAuth(secret))
    }

    @Test
    fun nuncaLanca() {
        val weird = listOf("otpauth://", "otpauth:///", "otpauth://totp/%", "otpauth://totp/?&&&=", "otpauth://totp/\uD800?secret=$secret")
        for (w in weird) OtpAuthParser.parse(w)   // não lança
    }
}
