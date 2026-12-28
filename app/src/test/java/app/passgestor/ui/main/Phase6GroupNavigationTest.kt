package app.passgestor.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Navegação da Fase 6 (contrato 12.5): Gerenciar membros é tela de escrita. */
class Phase6GroupNavigationTest {

    @Test
    fun gerenciarMembrosSomeAoDesligarOModo() {
        assertTrue(MainScreen.GroupMembers("g1").isWrite)
        assertFalse(MainScreen.GroupDetail("g1").isWrite)
        assertFalse(MainScreen.Groups.isWrite)
        val nav = NavState(tab = MainTab.ACTIONS)
            .push(MainScreen.Groups)
            .push(MainScreen.GroupDetail("g1"))
            .push(MainScreen.GroupMembers("g1"))
        assertEquals(
            listOf(MainScreen.Groups, MainScreen.GroupDetail("g1")),
            nav.dropWriteScreens().stack,
        )
    }

    @Test
    fun removerDeTodasAsPilhas() {
        val nav = NavState(tab = MainTab.ACTIONS)
            .push(MainScreen.Groups)
            .push(MainScreen.GroupDetail("g1"))
            .push(MainScreen.GroupMembers("g1"))
            .select(MainTab.USERS)
        assertTrue(nav.contains { it is MainScreen.GroupMembers })
        val cleaned = nav.remove { it is MainScreen.GroupMembers }
        assertFalse(cleaned.contains { it is MainScreen.GroupMembers })
        assertEquals("aba atual mantida", MainTab.USERS, cleaned.tab)
        assertEquals(listOf(MainScreen.Groups, MainScreen.GroupDetail("g1")), cleaned.stacks[MainTab.ACTIONS])
        assertSame("nada a tirar: mesmo estado", cleaned, cleaned.remove { it is MainScreen.GroupMembers })
    }

    @Test
    fun excluirGrupoVoltaALista() {
        // Detalhe aberto pela lista: volta à lista sem repetir.
        val fromList = NavState(tab = MainTab.ACTIONS).push(MainScreen.Groups).push(MainScreen.GroupDetail("g1"))
        assertEquals(listOf(MainScreen.Groups), fromList.replaceTop(MainScreen.Groups).stack)
        // Aberto por outro caminho (Detalhe do usuário): a lista entra no lugar do grupo.
        val fromUser = NavState(tab = MainTab.USERS).push(MainScreen.UserDetail("u1")).push(MainScreen.GroupDetail("g1"))
        assertEquals(listOf(MainScreen.UserDetail("u1"), MainScreen.Groups), fromUser.replaceTop(MainScreen.Groups).stack)
    }
}
