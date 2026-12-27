package app.passgestor.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.passgestor.ui.login.LoginFlow
import app.passgestor.ui.login.LoginStep
import app.passgestor.ui.login.LoginViewModel
import app.passgestor.ui.users.UsersExit
import app.passgestor.ui.users.UsersScreen
import app.passgestor.ui.users.UsersUiState
import app.passgestor.ui.users.UsersViewModel

/** Raiz da interface: entrada até o login, depois a lista de usuários (Fase 1, sem navegação inferior). */
@Composable
fun PassGestorContent(loginViewModel: LoginViewModel, usersViewModel: UsersViewModel) {
    val login by loginViewModel.state.collectAsStateWithLifecycle()
    val step = login.step
    if (step !is LoginStep.LoggedIn) {
        LoginFlow(loginViewModel)
        return
    }

    LaunchedEffect(step.sessionId) { usersViewModel.start(step.sessionId) }
    val users by usersViewModel.state.collectAsStateWithLifecycle()
    val current = users.sessionId == step.sessionId

    LaunchedEffect(users.exit, current) {
        val exit = users.exit
        if (current && exit != null) {
            loginViewModel.onSessionEnded(expired = exit == UsersExit.SESSION_EXPIRED)
            usersViewModel.reset()
        }
    }

    UsersScreen(
        host = step.host,
        // Antes do start() da sessão nova, mostra carregando em vez da lista anterior.
        state = if (current) users else UsersUiState(sessionId = step.sessionId, loading = true),
        onQueryChange = usersViewModel::onQueryChange,
        onFilterChange = usersViewModel::onFilterChange,
        onRefresh = usersViewModel::refresh,
        onRetry = usersViewModel::retry,
        onLogout = usersViewModel::logout,
    )
}
