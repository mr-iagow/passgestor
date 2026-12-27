package app.passgestor

import android.app.Application
import app.passgestor.data.GoPassboltGateway
import app.passgestor.data.PassboltGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Guarda o gateway único do app (sessão em memória, nada gravado no aparelho na Fase 1). */
class PassGestorApp : Application() {

    val gateway: PassboltGateway by lazy { GoPassboltGateway() }

    /** Escopo para tarefas que sobrevivem à tela, como o logout ao fechar o app. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
