package app.passgestor.ui.share

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.passgestor.ui.passwords.PasswordsDeps

// Fase 5 (F5-05, decisão 7, contrato 11.5). Interface pública de ui/share; o corpo fica em
// ShareScreen.kt (tela), ShareViewModel.kt (estado e gravação) e ShareRules.kt (regras puras).

/**
 * Tela "Compartilhar" de um item (só dono, só com `deps.writes`): lista atual (resourcePermissions),
 * adicionar pessoa ou grupo (repo.users/groups), mudar nível, remover; a própria linha da conta
 * não pode ser rebaixada nem removida; "Revisar" chama simulateShare e mostra quem ganha e quem
 * perde acesso; "Confirmar" chama shareResource e grava atividade. [onDone] depois do sucesso
 * (com "Compartilhamento salvo." já mostrado por `writes.onMessage`) e depois de "Descartar" no
 * C27: quem chama só volta. Sem mudança, o "Voltar" fica com o MainShell.
 */
@Composable
fun SharePasswordContent(
    deps: PasswordsDeps,
    resourceId: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
): Unit = ShareRoot(deps, resourceId, onDone, modifier)
