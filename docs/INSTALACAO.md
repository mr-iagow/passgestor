# PassGestor: instalação e uso

Guia para administradores do Passbolt instalarem e configurarem o PassGestor no próprio celular. Leva uns 10 minutos.

## 1. Antes de começar

Você precisa de:

1. Celular com **Android 8 ou mais novo**, com processador de 64 bits (se o Android disser que o app não é compatível, é isso).
2. **Bloqueio de tela** (PIN, padrão ou senha) e pelo menos **uma digital cadastrada** no Android.
3. **Sua própria conta de administrador** no Passbolt. Conta de usuário comum não entra.
4. **Acesso de rede ao servidor** do Passbolt pelo celular (VPN da empresa ligada, se a equipe usa VPN).
5. **O arquivo da sua chave privada** do Passbolt (`.asc`) e **a sua passphrase**.
   - No computador, no Passbolt: Perfil > Inspetor de chaves > Privada baixa o arquivo.
   - Passe o arquivo para o celular **por cabo USB**. Evite e-mail, WhatsApp e nuvem.
   - Depois de configurar o app, **apague o arquivo do celular e do computador** (esvazie também a lixeira). Se precisar dele de novo (trocar a digital ou o celular), baixe outra vez pelo Passbolt no computador.

## 2. Instalar

1. Receba o APK **só pelo canal interno** da equipe. Não instale PassGestor vindo de outro lugar.
2. **Confira a assinatura** no computador, antes de passar para o celular. Não pule: é o que garante que o APK não foi trocado no caminho.
   ```
   apksigner verify --print-certs PassGestor.apk
   ```
   A linha `Signer #1 certificate SHA-256 digest` deve ser igual a:
   ```
   21cbdca91fb904edc79cb1b110159a645dad8a7b1e1792486aae10da1f602cf6
   ```
   Esse valor é fixo em todas as versões e também está publicado neste guia no repositório do projeto no GitHub. Diferente: **não instale** e avise quem distribuiu.
   O `apksigner` vem nas build-tools do Android SDK. Sem ele, confira o hash do próprio arquivo: no PowerShell, `Get-FileHash PassGestor.apk` deve mostrar o SHA-256 informado por quem distribuiu, **recebido por um canal diferente do que trouxe o APK** (por exemplo, APK pelo canal da equipe e hash confirmado por mensagem direta ou pessoalmente).
3. No celular, toque no APK pelo app de arquivos (ou pelo app em que você o recebeu).
4. O Android pede para permitir **Instalar apps desconhecidos**: permita **só para esse app**.
5. Toque em **Instalar**. Se o Play Protect avisar que o app é desconhecido, é porque ele não vem da Play Store; siga só se a assinatura conferiu.
6. Depois de instalar, **desligue a permissão**: Configurações > Apps > (o app usado no passo 3) > Instalar apps desconhecidos > desligado. O caminho muda um pouco conforme o fabricante.
7. Apague o APK dos Downloads.

## 3. Primeiro acesso

Abra o PassGestor. Aparece a tela **Configurar este aparelho**.

1. **Servidor:** digite o endereço do Passbolt com `https://` (exemplo: `https://pass.empresa.com`).
2. Toque em **Escolher arquivo da chave** e selecione o seu `.asc`. Aparece "Arquivo: ..." com o nome.
3. **Passphrase:** digite a sua. O ícone de olho mostra ou oculta o texto.
4. Toque em **Verificar e continuar**.
5. Tela **Conferir o servidor**: compare a impressão digital mostrada com a da chave do servidor. O melhor é conferir com um administrador que veja o valor no Passbolt pelo computador; se não der, use o valor que o responsável pelo Passbolt passar por um canal diferente do que trouxe o APK. Igual: toque em **Confere, entrar**. Diferente: toque em **Cancelar** e avise o responsável pelo Passbolt.
6. Se o servidor pedir, tela **Verificação em duas etapas**: digite o código de 6 dígitos do seu autenticador e toque em **Confirmar**.
7. Tela **Ativar biometria**: toque em **Ativar biometria** e confirme com a digital.
   Não pule esta etapa. Com **Agora não**, o app não guarda a chave (pede o arquivo de novo toda vez) e não libera alterações.
8. Tela **Chave guardada**: apague o arquivo `.asc` dos Downloads do celular e também do computador de onde ele veio, e toque em **Entendi**.
9. O app abre no **Painel**. Pronto.

## 4. Uso diário

1. **Desbloquear:** toque em **Entrar com biometria**. Sem a digital à mão, toque em **Usar passphrase**, digite e toque em **Entrar**. Se o servidor pedir, digite o código de verificação.
2. **Bloqueio automático:** o app bloqueia e encerra a sessão quando você sai dele (outro app ou tela apagada) e depois de 2 minutos sem uso. Para bloquear na hora: **Bloquear agora**, em Ações ou em Ajustes.
3. **Somente leitura:** o app sempre começa só consultando. Para convidar, editar, suspender, reativar, excluir ou alterar senhas, ligue **Permitir alterações** (em Ajustes > Segurança, ou no rodapé da aba Ações) e confirme com a digital. Vale até o próximo bloqueio; **Voltar ao somente leitura** desliga antes.
4. **Confirmações:** suspender pede confirmação; excluir usuário pede digitar o e-mail dele. O app não deixa agir sobre a própria conta nem sobre o último administrador.
5. **Atividade:** aba Ações > **Atividade neste aparelho** (ou Painel > Atividade recente > **Ver tudo**). Mostra só o que foi feito neste celular; o histórico oficial continua no Passbolt.
6. **Ajustes:** toque no círculo com as suas iniciais, no alto da tela. Lá ficam servidor, impressão digital, bloqueio, **Sobre o aplicativo** (versão) e **Sair e apagar chave**.

## 5. Atualizar

1. Instale a versão nova **por cima**, sem desinstalar. Servidor, chave guardada e atividade continuam.
2. Só instale APK vindo do **mesmo canal interno**.
3. Se o Android recusar a instalação (por exemplo, "App não instalado" ou conflito com o app já instalado), **não desinstale**: fale com quem distribuiu. Desinstalar apaga a chave guardada, e um APK com outra assinatura pode não ser o oficial.
4. Para ver a versão instalada: Ajustes > **Sobre o aplicativo**.

## 6. Situações comuns

| Situação | O que aparece | O que fazer |
|---|---|---|
| Cadastrou uma digital nova (ou removeu todas) | "A biometria do aparelho mudou. Por segurança, a chave guardada foi apagada. Importe a chave de novo." ou o aviso **Biometria alterada** com o botão **Configurar este aparelho** | Baixe o arquivo da chave de novo pelo Passbolt no computador (seção 1, item 5) e refaça o primeiro acesso (seção 3). |
| Passphrase errada | "Chave ou passphrase incorreta." (primeiro acesso) ou "Passphrase incorreta." (desbloqueio) | Confira e tente de novo. Se você mudou a passphrase no Passbolt, baixe o arquivo da chave de novo e refaça o primeiro acesso. |
| Digital falhou várias vezes | "Muitas tentativas de biometria. Digite a passphrase." | Use a passphrase. |
| Sem conexão ou VPN desligada | **Servidor inacessível** "Verifique a VPN da empresa e tente de novo." | Ligue a VPN ou a rede e toque em **Tentar novamente**. |
| Certificado do servidor inválido | "O certificado do servidor é inválido. Por segurança, o app não continua..." | Não insista. Avise o responsável pelo servidor. |
| Chave do servidor mudou | **A chave do servidor mudou** | Não continue. Confirme com o responsável pelo Passbolt. |
| Conta recusada | "O servidor recusou a conta (suspensa, removida ou chave trocada)." ou "Esta conta não é mais administradora do Passbolt." | Fale com outro administrador do Passbolt. |
| Sessão expirada | "Sessão expirada. Desbloqueie de novo." | Desbloqueie de novo. |

**Celular perdido ou roubado**

1. Pelo computador, no Passbolt, suspenda a sua conta (peça a outro administrador). Com a conta suspensa, o servidor recusa a entrada pelo app.
2. Combine com o responsável pelo Passbolt a troca da sua chave antes de voltar a usar a conta.
3. Avise a equipe. O app no celular perdido ainda exige a sua digital ou a passphrase, mas não conte só com isso.

**Trocar de celular**

1. No celular antigo: Ajustes > **Sair e apagar chave** > **Sair e apagar**.
2. No novo: instale (seção 2) e faça o primeiro acesso (seção 3). A atividade do celular antigo não passa para o novo.

Para deixar de usar o app, faça o passo 1 e depois desinstale.

## 7. Privacidade e segurança

- Sem telemetria, anúncios ou serviços de terceiros: o app só conversa com o servidor do Passbolt.
- Chave e passphrase ficam só neste celular, cifradas pelo Android Keystore e liberadas pela sua digital. Sem backup em nuvem.
- Capturas e gravação de tela ficam bloqueadas dentro do app.
- Nenhuma senha é gravada: o que você consulta fica só na memória até o bloqueio, e o que você copia sai da área de transferência em 30 segundos.
- Atividade e registro de chamadas ficam cifrados só neste celular e são apagados em **Sair e apagar chave**. A câmera só é pedida para ler QR de TOTP.
