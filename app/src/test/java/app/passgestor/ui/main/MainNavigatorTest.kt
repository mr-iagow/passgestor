package app.passgestor.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F2-07 · Navegação: abas, pilha por aba, "Voltar" (lógica pura). */
class MainNavigatorTest {

    @Test
    fun comecaNoPainelNaRaiz() {
        val s = NavState()
        assertEquals(MainTab.DASHBOARD, s.tab)
        assertNull(s.top)
        assertTrue(s.stack.isEmpty())
        assertFalse("Voltar na raiz do Painel sai do app", s.canGoBack)
        assertNull(s.back())
        assertTrue(s.showsBottomBar)
    }

    @Test
    fun ordemDasAbas() {
        assertEquals(
            listOf(MainTab.DASHBOARD, MainTab.USERS, MainTab.ACTIONS, MainTab.GROUPS, MainTab.ACTIVITY),
            MainTab.entries.toList(),
        )
    }

    @Test
    fun pushEVoltarNaPilha() {
        val s = NavState().select(MainTab.USERS)
            .push(MainScreen.UserDetail("u1"))
            .push(MainScreen.GroupDetail("g1"))
        assertEquals(MainScreen.GroupDetail("g1"), s.top)
        assertTrue(s.canGoBack)

        val b1 = s.back()!!
        assertEquals(MainScreen.UserDetail("u1"), b1.top)
        val b2 = b1.back()!!
        assertNull(b2.top)
        assertEquals(MainTab.USERS, b2.tab)
        val b3 = b2.back()!!
        assertEquals("raiz de outra aba → Painel", MainTab.DASHBOARD, b3.tab)
        assertNull(b3.back())
    }

    @Test
    fun pushDaMesmaTelaNaoDuplica() {
        val s = NavState().push(MainScreen.Settings).push(MainScreen.Settings)
        assertEquals(listOf<MainScreen>(MainScreen.Settings), s.stack)
        val t = s.push(MainScreen.About).push(MainScreen.Settings)
        assertEquals(3, t.stack.size)
    }

    @Test
    fun trocarDeAbaMantemPilhaDeCadaUma() {
        val s = NavState()
            .select(MainTab.USERS).push(MainScreen.UserDetail("u1"))
            .select(MainTab.GROUPS).push(MainScreen.GroupDetail("g1"))
            .select(MainTab.USERS)
        assertEquals(MainScreen.UserDetail("u1"), s.top)
        assertEquals(MainScreen.GroupDetail("g1"), s.select(MainTab.GROUPS).top)
    }

    @Test
    fun tocarNaAbaAtualVoltaARaiz() {
        val s = NavState().select(MainTab.USERS).push(MainScreen.UserDetail("u1"))
        val r = s.select(MainTab.USERS)
        assertEquals(MainTab.USERS, r.tab)
        assertNull(r.top)
        val p = NavState().push(MainScreen.Health).select(MainTab.DASHBOARD)
        assertNull(p.top)
    }

    @Test
    fun openRootAbreARaizLimpaDaAba() {
        val s = NavState()
            .select(MainTab.USERS).push(MainScreen.UserDetail("u1"))
            .select(MainTab.DASHBOARD).push(MainScreen.Health)
        val r = s.openRoot(MainTab.USERS)
        assertEquals(MainTab.USERS, r.tab)
        assertNull(r.top)
        assertEquals("outras abas mantêm a pilha", MainScreen.Health, r.select(MainTab.DASHBOARD).top)
    }

    @Test
    fun barraInferiorSomeSoNaConfirmacaoDeSaida() {
        for (screen in listOf(
            MainScreen.UserDetail("u"), MainScreen.GroupDetail("g"), MainScreen.Health,
            MainScreen.Settings, MainScreen.About, MainScreen.CallLog,
        )) {
            assertTrue("$screen", NavState().push(screen).showsBottomBar)
        }
        assertFalse(NavState().push(MainScreen.Settings).push(MainScreen.SignOut).showsBottomBar)
    }

    @Test
    fun telaInternaNoPainelVoltaAoPainel() {
        val s = NavState().push(MainScreen.Settings).push(MainScreen.CallLog)
        val b = s.back()!!.back()!!
        assertEquals(MainTab.DASHBOARD, b.tab)
        assertNull(b.top)
        assertNull(b.back())
    }

    @Test
    fun navigatorAplicaOsMesmosPassos() {
        val nav = MainNavigator()
        assertFalse("raiz do Painel: deixa o sistema fechar", nav.back())
        nav.select(MainTab.GROUPS)
        nav.push(MainScreen.GroupDetail("g1"))
        assertEquals(MainScreen.GroupDetail("g1"), nav.state.value.top)
        assertTrue(nav.back())
        assertNull(nav.state.value.top)
        assertTrue(nav.back())
        assertEquals(MainTab.DASHBOARD, nav.state.value.tab)
        assertFalse(nav.back())

        nav.openRoot(MainTab.USERS)
        assertEquals(MainTab.USERS, nav.state.value.tab)
    }
}
