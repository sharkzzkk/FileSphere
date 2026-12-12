# X FILE MANAGER

![X File Manager](site/assets/logo.png)

**Versão atual: 1.1.10** · [Preview da nova interface do Terminal](https://sharkzzkk.github.io/X-FILE-MANAGER/terminal-preview.html)


Gerenciador de arquivos Android de dois painéis, mantido por Shark. Reúne navegação e operações com arquivos, ferramentas para APKs, editores, recursos de rede, plugins e utilitários de sistema.

## Créditos e origem

O rebrand, as alterações desta distribuição e a manutenção atual são de **Shark**: [GitHub @sharkzzkk](https://github.com/sharkzzkk) · [WhatsApp +55 98 98156-4948](https://wa.me/5598981564948).

O X FILE MANAGER é baseado no [MP Manager](https://github.com/AbdurazaaqMohammed/MP-Manager), criado por **Abdurazaaq Mohammed e contribuidores**. O projeto não é uma publicação oficial do MP Manager. O código derivado está licenciado sob a **GNU GPL versão 3**; consulte [LICENSE](LICENSE) e os créditos de código aberto em **Sobre**.

## Recursos

- Navegação de arquivos em dois painéis, com operações, visualização e suporte a arquivos compactados.
- Ferramentas para APKs, edição de texto e binários e utilitários de sistema.
- Recursos de rede, plugins e pacotes de ferramentas.
- **Terminal Expansion Pack**: Debian Trixie dentro do app, executado com PRoot, uma sessão Bash persistente e notificação **Action lock**.
- **AI Code Assistant**: agente de programação no terminal com provedores OpenRouter, Groq, Cloudflare, Anthropic e endpoints OpenAI-compatible.

## Organização do código

O projeto segue a estrutura Android multi-módulo: cada módulo mantém seus próprios source sets em `src/main` e `src/test` (`app/src`, `modules/sdk/src`, `modules/plugin-sdk/src` etc.). O código do app fica separado por funcionalidade em `app/src/main/java/.../feature/`; bibliotecas, plugins e componentes vendorizados permanecem nos módulos/diretórios próprios para preservar o grafo Gradle e os avisos de licença. Consulte [AI Code Assistant](docs/AI_CODE_ASSISTANT.md) para detalhes da feature e arquitetura.

## Terminal Expansion Pack

Na primeira abertura, o app baixa a imagem Debian Trixie slim do Docker Hub. O download da camada-base ARM64 verificada durante a preparação deste projeto tinha cerca de 30 MB compactados; o tamanho real pode mudar. O ambiente instalado e os pacotes ocupam espaço adicional no armazenamento privado do app.

O app inclui um comando `pkg` compatível com os usos básicos do APT. `pkg update` chama `apt-get update`; `pkg install` e `pkg upgrade` aceitam automaticamente as alterações, pois esta interface não oferece entrada interativa. O `pkg` daqui é um shim para APT e **não** usa os repositórios do Termux.

```sh
pkg update
pkg install ffmpeg yt-dlp
node --version
npm --version
```

Node.js e npm são instalados automaticamente na primeira chamada a `node`, `npm` ou `npx`, caso ainda não estejam presentes. Os pacotes vêm dos repositórios Debian configurados na imagem Trixie. Consulte [Node.js](https://packages.debian.org/trixie/nodejs), [npm](https://packages.debian.org/trixie/npm), [FFmpeg](https://packages.debian.org/trixie/ffmpeg) e [yt-dlp](https://packages.debian.org/trixie/yt-dlp) para a disponibilidade e versões atuais.

A sessão mantém o diretório corrente entre comandos. Projetos podem ser acessados em `/storage/emulated/0/` se o Android permitir ao app acessar o armazenamento compartilhado. Para projetos npm que precisam de links simbólicos, permissões Unix ou módulos nativos, prefira trabalhar em `/root` dentro do Debian e copie os arquivos de entrada e saída para o armazenamento compartilhado.

PRoot não concede root ao Android. O terminal cria um pseudo-terminal (PTY); `npm start`, `npm run`, `node` e `npx` entram automaticamente no modo interativo, com suporte a entrada e CTRL+C. Outros programas que precisam de teclado podem ser iniciados com o prefixo `tty`. A interface ainda é um terminal móvel simplificado, não um emulador VT completo. A instalação do Debian exige internet na primeira execução; o Node.js/npm também exigem internet na primeira chamada caso ainda não estejam instalados. Apagar os dados do app ou desinstalá-lo remove a rootfs e os pacotes.

Veja o [guia do Terminal Expansion Pack](docs/TERMINAL_EXPANSION_PACK.md) para instalação, armazenamento, exemplos e solução de problemas.

No terminal, configure com `ai setup`, use `cd` até o projeto e execute `ai "sua tarefa"`. O agente herda o diretório atual e retorna a resposta ao terminal. Escritas e comandos shell pedem aprovação; consulte [uso e segurança](docs/AI_CODE_ASSISTANT.md).

## Compilar

Abra o projeto no Android Studio ou configure JDK 21, Android SDK Platform 36 e NDK 29.0.14206865. A versão mínima do app é Android 6.0 (API 23). A compilação ainda pode exigir SDKs e dependências listados pelo Gradle.

O `targetSdk` está definido em 28 porque o runtime PRoot precisa executar binários extraídos para o diretório privado gravável do app. O Android documenta a restrição de `execve()` para apps que miram API 29 ou superior em [Behavior changes: apps targeting API 29+](https://developer.android.com/about/versions/10/behavior-changes-10).

Na raiz do repositório, compile uma variante:

```sh
./gradlew :app:assembleFullDebug
./gradlew :app:assembleLiteDebug
```

A variante `full` inclui componentes adicionais de patch do LSPatch; `lite` omite esse conjunto. Os APKs gerados ficam em `app/build/outputs/apk/`.

## PRoot, fontes e licenças de terceiros

Os executáveis Android do PRoot são fornecidos por ABI em `app/src/main/assets/proot-android/`; os hashes dos arquivos estão em `SHA256SUMS`. Fontes arquivadas e scripts de build ficam em `third_party/proot-android/`. PRoot está sob GPL-2.0; Talloc, incluído estaticamente no runtime selecionado, está sob LGPL-3.0-or-later. Os avisos e textos completos estão disponíveis em **Sobre** e junto às fontes.

O instalador usa a imagem oficial [Debian Trixie slim no Docker Hub](https://hub.docker.com/_/debian). Ele seleciona uma arquitetura suportada e confere o SHA-256 de cada camada OCI antes de extrair a rootfs.

Preserve os avisos de autoria e as licenças ao modificar ou redistribuir o código e os binários incluídos.

## Terminal and plugin refactor

See [refactor notes, usage and validation status (PT-BR)](docs/REFATORACAO_TERMINAL_PLUGINS.md).
