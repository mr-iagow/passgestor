package app.passgestor.ui.users

import app.passgestor.fakes.FakePassboltGateway.Companion.user
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.login.formatFingerprint
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Funções puras de formatação (lista de usuários e login). Fusos fixos: não dependem da máquina. */
class UserFormatTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val saoPaulo: ZoneId = ZoneId.of("America/Sao_Paulo") // UTC-3, sem horário de verão

    // ------------------------------------------------------------ formatLastLogin

    @Test
    fun ultimoAcessoVazioEhNull() {
        assertNull(formatLastLogin("", utc))
        assertNull(formatLastLogin("   ", utc))
    }

    @Test
    fun ultimoAcessoIsoComFusoEhConvertido() {
        // Formato do Passbolt (last_logged_in).
        assertEquals("26/12/2026 17:40", formatLastLogin("2026-12-26T17:40:00+00:00", utc))
        assertEquals("26/12/2026 14:40", formatLastLogin("2026-12-26T17:40:00+00:00", saoPaulo))
        assertEquals("26/12/2026 14:40", formatLastLogin("2026-12-26T17:40:00Z", saoPaulo))
        assertEquals("26/12/2026 14:40", formatLastLogin("2026-12-26T19:40:00+02:00", saoPaulo))
        assertEquals("26/12/2026 14:40", formatLastLogin("  2026-12-26T17:40:00.123+00:00  ", saoPaulo))
    }

    @Test
    fun ultimoAcessoQueViraODia() {
        assertEquals("31/12/2026 22:30", formatLastLogin("2027-01-01T01:30:00+00:00", saoPaulo))
    }

    @Test
    fun ultimoAcessoComZonaNomeada() {
        assertEquals(
            "26/12/2026 13:40",
            formatLastLogin("2026-12-26T17:40:00+01:00[Europe/Paris]", saoPaulo),
        )
    }

    @Test
    fun ultimoAcessoFormatoDesconhecidoDevolveTextoCru() {
        assertEquals("ontem", formatLastLogin("ontem", utc))
        assertEquals("2026-12-26 17:40:00", formatLastLogin("2026-12-26 17:40:00", utc))
        assertEquals("ISO sem fuso", "2026-12-26T17:40:00", formatLastLogin("2026-12-26T17:40:00", utc))
        assertEquals("cru sem espaços nas pontas", "ontem", formatLastLogin("  ontem ", utc))
    }

    // ------------------------------------------------------------ initialsOf

    @Test
    fun iniciais() {
        assertEquals("AS", initialsOf(user("ana@example.com", "Ana", "Souza")))
        assertEquals("AS", initialsOf(user("ana@example.com", "ana", "souza")))
        assertEquals("ÉC", initialsOf(user("elio@example.com", "élio", "Conceição")))
        assertEquals("só nome: duas letras", "AN", initialsOf(user("ana@example.com", "Ana", "")))
        assertEquals("nome com espaços", "AS", initialsOf(user("ana@example.com", "  Ana ", " Souza")))
        assertEquals("sem nome: e-mail", "SE", initialsOf(user("semnome@example.com", "", "")))
        assertEquals("nome em branco: e-mail", "SE", initialsOf(user("semnome@example.com", "  ", "  ")))
        assertEquals("só sobrenome cai no e-mail", "XY", initialsOf(user("xy@example.com", "", "Souza")))
    }

    // ------------------------------------------------------------ formatFingerprint

    @Test
    fun impressaoDigitalEmGruposDeQuatro() {
        assertEquals(
            "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567",
            formatFingerprint("0123456789abcdef0123456789abcdef01234567"),
        )
        assertEquals(
            "espaços de entrada ignorados",
            "0123 4567 89AB CDEF 0123 4567 89AB CDEF 0123 4567",
            formatFingerprint(" 0123 4567 89ab cdef\n0123456789ABCDEF01234567 "),
        )
        assertEquals("", formatFingerprint(""))
        assertEquals("ABCD EF", formatFingerprint("abcdef"))
    }

    // ------------------------------------------------------------ hostOf

    @Test
    fun hostDaUrl() {
        assertEquals("passbolt.example.com", LoginViewModel.hostOf("https://passbolt.example.com"))
        assertEquals("passbolt.example.com", LoginViewModel.hostOf("https://passbolt.example.com/"))
        assertEquals("passbolt.example.com", LoginViewModel.hostOf("  https://passbolt.example.com:8443/app  "))
        assertEquals("sem esquema: texto aparado", "passbolt.example.com", LoginViewModel.hostOf(" passbolt.example.com "))
        assertEquals("inválida: texto aparado", "https://pass bolt", LoginViewModel.hostOf(" https://pass bolt "))
        assertEquals("", LoginViewModel.hostOf(""))
    }
}
