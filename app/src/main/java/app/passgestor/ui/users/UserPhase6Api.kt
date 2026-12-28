package app.passgestor.ui.users

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.passgestor.data.Group
import app.passgestor.data.User

// Fase 6 (docs/CONTRATO.md 12.4): telas de escrita de A, chamadas por B nas rotas
// MainScreen.DeleteUser e MainScreen.OffboardUser. Assinaturas fixas; os corpos ficam em
// DeleteUserScreen.kt e OffboardUserScreen.kt.

/**
 * "Excluir usuário" (F6-01): simula a exclusão ao abrir; bloqueada → motivos e "Suspender" ou
 * "Voltar"; liberada → digitar o e-mail para habilitar "Excluir". [onDone] depois do sucesso
 * (B volta a Usuários). [onSuspendInstead]: "Suspender" na tela de bloqueio (B volta ao Detalhe).
 */
@Composable
fun DeleteUserContent(
    deps: UserActionsDeps,
    user: User?,
    self: Boolean,
    onDone: () -> Unit,
    onSuspendInstead: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DeleteUserScreenImpl(deps, user, self, onDone, onSuspendInstead, modifier)
}

/**
 * "Desligar colaborador" (F6-04): etapas escolhidas pelo usuário (suspender, tirar dos grupos,
 * redefinir MFA, simular exclusão), uma confirmação, execução em ordem e resultado por etapa.
 * [groups] = lista de grupos já carregada (de quais ele é membro). [onDone]: "Concluir" (B volta
 * ao Detalhe); [onDelete]: "Excluir agora" quando a simulação libera (B abre DeleteUser).
 */
@Composable
fun OffboardUserContent(
    deps: UserActionsDeps,
    user: User?,
    self: Boolean,
    groups: List<Group>?,
    onDone: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OffboardUserScreenImpl(deps, user, self, groups, onDone, onDelete, modifier)
}
