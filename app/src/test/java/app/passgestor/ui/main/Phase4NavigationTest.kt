package app.passgestor.ui.main

import app.passgestor.data.Folder
import app.passgestor.data.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F4-05 · Navegação com Senhas e Códigos; Grupos e Atividade como telas internas (lógica pura). */
class Phase4NavigationTest {

    @Test
    fun barraTemCincoAbasSemGruposNemAtividade() {
        assertEquals(5, MainTab.entries.size)
        val names = MainTab.entries.map { it.name }
        assertFalse("GROUPS" in names)
        assertFalse("ACTIVITY" in names)
        assertEquals(listOf("DASHBOARD", "USERS", "PASSWORDS", "CODES", "ACTIONS"), names)
    }

    @Test
    fun gruposPeloPainelEInternoEVoltaAoPainel() {
        val s = NavState().push(MainScreen.Groups)
        assertEquals(MainTab.DASHBOARD, s.tab)
        assertEquals(MainScreen.Groups, s.top)
        assertTrue("seta de voltar", s.canGoBack)
        assertTrue("mantém a barra inferior", s.showsBottomBar)
        val g = s.push(MainScreen.GroupDetail("g1"))
        assertEquals(MainScreen.Groups, g.back()!!.top)
        val root = g.back()!!.back()!!
        assertEquals(MainTab.DASHBOARD, root.tab)
        assertNull(root.top)
        assertNull("Painel na raiz: sai do app", root.back())
    }

    @Test
    fun atividadePelaCentralEInternaDaAbaAcoes() {
        val s = NavState().openRoot(MainTab.ACTIONS).push(MainScreen.Activity)
        assertEquals(MainTab.ACTIONS, s.tab)
        assertEquals(MainScreen.Activity, s.top)
        assertTrue(s.showsBottomBar)
        val b = s.back()!!
        assertEquals(MainTab.ACTIONS, b.tab)
        assertNull(b.top)
        assertEquals("raiz de Ações → Painel", MainTab.DASHBOARD, b.back()!!.tab)
    }

    @Test
    fun tocarDeNovoNaAbaFechaGruposEAtividade() {
        val s = NavState().openRoot(MainTab.ACTIONS).push(MainScreen.Groups).push(MainScreen.GroupDetail("g1"))
        val r = s.select(MainTab.ACTIONS)
        assertEquals(MainTab.ACTIONS, r.tab)
        assertNull(r.top)
        val p = NavState().push(MainScreen.Activity).select(MainTab.DASHBOARD)
        assertNull(p.top)
    }

    @Test
    fun detalheDaSenhaPelaAbaSenhasEPelaAbaCodigos() {
        val s = NavState().select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1"))
        assertEquals(MainScreen.PasswordDetail("r1"), s.top)
        val c = s.select(MainTab.CODES).push(MainScreen.PasswordDetail("r2"))
        assertEquals(MainScreen.PasswordDetail("r2"), c.top)
        assertEquals("cada aba mantém a sua pilha", MainScreen.PasswordDetail("r1"), c.select(MainTab.PASSWORDS).top)
        val back = c.back()!!
        assertEquals(MainTab.CODES, back.tab)
        assertNull(back.top)
        assertEquals(MainTab.DASHBOARD, back.back()!!.tab)
    }

    @Test
    fun detalheDaSenhaAbreUsuarioEGrupoNaMesmaPilha() {
        val s = NavState().select(MainTab.PASSWORDS)
            .push(MainScreen.PasswordDetail("r1"))
            .push(MainScreen.UserDetail("u1"))
            .push(MainScreen.GroupDetail("g1"))
        assertEquals(
            listOf(MainScreen.PasswordDetail("r1"), MainScreen.UserDetail("u1"), MainScreen.GroupDetail("g1")),
            s.stack,
        )
        assertEquals(MainScreen.UserDetail("u1"), s.back()!!.top)
    }

    @Test
    fun abaRepetidaVoltaARaizDeSenhasECodigos() {
        val s = NavState().select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1"))
        assertNull(s.select(MainTab.PASSWORDS).top)
        val c = NavState().select(MainTab.CODES).push(MainScreen.PasswordDetail("r1"))
        assertNull(c.select(MainTab.CODES).top)
    }

    @Test
    fun atalhoSenhasDoPainelAbreARaizDaAba() {
        val s = NavState().select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1")).select(MainTab.DASHBOARD)
        val r = s.openRoot(MainTab.PASSWORDS)
        assertEquals(MainTab.PASSWORDS, r.tab)
        assertNull(r.top)
    }

    @Test
    fun dropWriteScreensMantemTelasDeLeitura() {
        val s = NavState().select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1"))
        assertEquals(s, s.dropWriteScreens())
    }

    @Test
    fun tituloDoDetalheUsaONomeDoItem() {
        val data = PasswordData(
            resources = listOf(
                resource("r1", "Wi-Fi escritório"),
                resource("r2", "", unreadable = true),
                resource("r3", "  "),
            ),
            folders = emptyList<Folder>(),
        )
        assertEquals("Wi-Fi escritório", passwordTitle(data, "r1"))
        assertNull("ilegível", passwordTitle(data, "r2"))
        assertNull("vazio", passwordTitle(data, "r3"))
        assertNull("fora da carga", passwordTitle(data, "r9"))
        assertNull("sem carga", passwordTitle(null, "r1"))
    }

    private fun resource(id: String, name: String, unreadable: Boolean = false) = Resource(
        id = id, name = name, username = "", uris = emptyList(), description = "", folderParentId = "",
        type = "v5-default", hasPassword = true, hasTotp = false, favorite = false, owned = true,
        groupIds = emptyList(), modified = "", expired = "", unreadable = unreadable,
    )
}
