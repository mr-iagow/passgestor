package app.passgestor.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
            listOf(MainTab.DASHBOARD, MainTab.USERS, MainTab.PASSWORDS, MainTab.CODES, MainTab.ACTIONS),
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
            .select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1"))
            .select(MainTab.USERS)
        assertEquals(MainScreen.UserDetail("u1"), s.top)
        assertEquals(MainScreen.PasswordDetail("r1"), s.select(MainTab.PASSWORDS).top)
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
            MainScreen.Groups, MainScreen.Activity, MainScreen.PasswordDetail("r1"),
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
        nav.select(MainTab.ACTIONS)
        nav.push(MainScreen.Groups)
        nav.push(MainScreen.GroupDetail("g1"))
        assertEquals(MainScreen.GroupDetail("g1"), nav.state.value.top)
        assertTrue(nav.back())
        assertEquals(MainScreen.Groups, nav.state.value.top)
        assertTrue(nav.back())
        assertNull(nav.state.value.top)
        assertTrue(nav.back())
        assertEquals(MainTab.DASHBOARD, nav.state.value.tab)
        assertFalse(nav.back())

        nav.openRoot(MainTab.USERS)
        assertEquals(MainTab.USERS, nav.state.value.tab)
    }

    // ------------------------------------------------------------ Fase 3: telas de escrita

    @Test
    fun isWriteSoConvidarEEditar() {
        assertTrue(MainScreen.InviteUser.isWrite)
        assertTrue(MainScreen.EditUser("u1").isWrite)
        for (screen in listOf(
            MainScreen.UserDetail("u"), MainScreen.GroupDetail("g"), MainScreen.Health,
            MainScreen.Settings, MainScreen.About, MainScreen.CallLog, MainScreen.SignOut,
            MainScreen.Groups, MainScreen.Activity, MainScreen.PasswordDetail("r1"),
        )) {
            assertFalse("$screen", screen.isWrite)
        }
    }

    @Test
    fun finishToTiraATelaAtualEAbreARaizDeUsuarios() {
        // Suspender no Detalhe (aba Usuários): volta à raiz de Usuários.
        val s = NavState().select(MainTab.USERS).push(MainScreen.UserDetail("u1"))
        val r = s.finishTo(MainTab.USERS)
        assertEquals(MainTab.USERS, r.tab)
        assertNull(r.top)
        assertTrue(r.stack.isEmpty())
    }

    @Test
    fun finishToDeOutraAbaTiraSoATelaDeLa() {
        // Convidar aberto pela Central (aba Ações), com Detalhe de grupo aberto em Grupos.
        val s = NavState()
            .select(MainTab.PASSWORDS).push(MainScreen.PasswordDetail("r1"))
            .select(MainTab.USERS).push(MainScreen.UserDetail("u9"))
            .select(MainTab.ACTIONS).push(MainScreen.Health).push(MainScreen.InviteUser)
        val r = s.finishTo(MainTab.USERS)
        assertEquals(MainTab.USERS, r.tab)
        assertNull("Usuários abre na raiz", r.top)
        assertEquals("Ações perde só o Convidar", listOf<MainScreen>(MainScreen.Health), r.select(MainTab.ACTIONS).stack)
        assertEquals("outras abas intactas", MainScreen.PasswordDetail("r1"), r.select(MainTab.PASSWORDS).top)
        assertEquals("Voltar da raiz de Usuários vai ao Painel", MainTab.DASHBOARD, r.back()!!.tab)
    }

    @Test
    fun finishToNaRaizSoAbreARaiz() {
        val s = NavState().select(MainTab.ACTIONS)
        val r = s.finishTo(MainTab.USERS)
        assertEquals(MainTab.USERS, r.tab)
        assertNull(r.top)
        assertEquals(NavState().openRoot(MainTab.USERS).tab, r.tab)
    }

    @Test
    fun dropWriteScreensTiraConvidarEEditarDeTodasAsPilhas() {
        val s = NavState()
            .select(MainTab.ACTIONS).push(MainScreen.InviteUser)
            .select(MainTab.USERS).push(MainScreen.UserDetail("u1")).push(MainScreen.EditUser("u1"))
            .select(MainTab.CODES).push(MainScreen.PasswordDetail("r1")).push(MainScreen.GroupDetail("g1"))
        val r = s.dropWriteScreens()
        assertEquals("aba atual mantida", MainTab.CODES, r.tab)
        assertEquals(MainScreen.GroupDetail("g1"), r.top)
        assertEquals(listOf<MainScreen>(MainScreen.UserDetail("u1")), r.select(MainTab.USERS).stack)
        assertTrue(r.select(MainTab.ACTIONS).stack.isEmpty())
        assertFalse(r.stacks.values.flatten().any { it.isWrite })
    }

    @Test
    fun dropWriteScreensNaTelaAtualVoltaAAnterior() {
        val s = NavState().select(MainTab.USERS).push(MainScreen.UserDetail("u1")).push(MainScreen.EditUser("u1"))
        val r = s.dropWriteScreens()
        assertEquals(MainTab.USERS, r.tab)
        assertEquals(MainScreen.UserDetail("u1"), r.top)
    }

    @Test
    fun dropWriteScreensSemTelaDeEscritaDevolveOMesmoEstado() {
        val s = NavState().select(MainTab.USERS).push(MainScreen.UserDetail("u1"))
        assertSame(s, s.dropWriteScreens())
        val empty = NavState()
        assertSame(empty, empty.dropWriteScreens())
    }

    @Test
    fun navigatorFinishToEDropWriteScreens() {
        val nav = MainNavigator()
        nav.select(MainTab.USERS)
        nav.push(MainScreen.UserDetail("u1"))
        nav.push(MainScreen.EditUser("u1"))
        nav.dropWriteScreens()
        assertEquals(MainScreen.UserDetail("u1"), nav.state.value.top)
        nav.finishTo(MainTab.USERS)
        assertEquals(MainTab.USERS, nav.state.value.tab)
        assertNull(nav.state.value.top)
    }
}
