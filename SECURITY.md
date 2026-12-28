# Segurança / Security

🇧🇷 [Português](#português) · 🇺🇸 [English](#english)

---

## Português

### Como relatar uma vulnerabilidade

**Não abra uma issue pública.** Use o relato privado do GitHub:

1. Abra a aba **Security** deste repositório.
2. Clique em **Report a vulnerability**.

Inclua:
- a versão do app;
- a versão do Android e do servidor Passbolt;
- os passos para reproduzir;
- o impacto que você observou.

**Nunca envie** chaves privadas, passphrases, senhas, segredos TOTP ou dados reais do seu servidor. Use dados fictícios.

Você receberá uma resposta assim que possível. A correção é combinada com você antes de qualquer divulgação.

### Versões suportadas

O projeto está na série 0.x: só a versão mais recente da branch `main` recebe correções.

### Escopo

Entram no escopo:
- o app Android, em `app/`;
- o núcleo Go, em `core/`.

Vulnerabilidades do servidor Passbolt ou da biblioteca `go-passbolt` devem ser relatadas aos respectivos projetos.

### O que o app garante

Veja a seção [Segurança do README](README.md#segurança). As revisões de cada fase estão em [`docs/security/`](docs/security/).

---

## English

### Reporting a vulnerability

**Do not open a public issue.** Use GitHub's private reporting:

1. Open this repository's **Security** tab.
2. Click **Report a vulnerability**.

Please include:
- the app version;
- the Android and Passbolt server versions;
- steps to reproduce;
- the impact you observed.

**Never send** private keys, passphrases, passwords, TOTP secrets or real data from your server. Use fictitious data.

You will get a reply as soon as possible. The fix is coordinated with you before any disclosure.

### Supported versions

The project is in the 0.x series: only the latest version on the `main` branch receives fixes.

### Scope

In scope:
- the Android app, in `app/`;
- the Go core, in `core/`.

Vulnerabilities in the Passbolt server or in the `go-passbolt` library should be reported to those projects.

### What the app guarantees

See the [Security section of the README](README.en.md#security). Each phase's review is in [`docs/security/`](docs/security/) (in Portuguese).
