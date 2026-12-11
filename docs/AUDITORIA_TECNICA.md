# Auditoria técnica — X File Manager / Terminal Node.js

Data: 2026-12-09

## Escopo

Foi feita uma varredura estática do ZIP completo recebido (4.516 arquivos), com foco adicional no terminal Debian/PRoot, execução de processos interativos, inicialização Node.js/npm, scripts de build e automação de CI.

## Correções aplicadas

1. `ShellProtocol.requiresInteractive()` reconhece `npm init`, `npm create`, `npm --prefix ... start` e `npm --workspace ... run ...`, para que os fluxos interativos recebam PTY, entrada e Ctrl+C.
2. `build.sh` agora nomeia o APK de acordo com o tipo de build (`MP-Manager-debug.apk` ou `MP-Manager-release.apk`), evitando identificar incorretamente um APK Debug como Release.
3. Adicionado `tools/run-terminal-smoke-tests.sh`, que compila e executa os testes de host do protocolo de terminal e do bootstrap Node.js.
4. O workflow `.github/workflows/ci.yml` agora executa os smoke tests do terminal antes dos testes Gradle.

## Verificações executadas

- 767 arquivos XML: todos analisados sem erro de sintaxe.
- 29 arquivos JSON: todos analisados sem erro de sintaxe.
- Scripts `.sh`/`.bash` fora do pacote third-party: `bash -n` sem erros.
- 4 arquivos PRoot (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`): SHA-256 confere com `SHA256SUMS`.
- Arquivos TAR PRoot: nenhum caminho absoluto, `..`, link simbólico ou hard link detectado.
- `TerminalHostSmoke`: 44 verificações passaram; 1 verificação opcional de `less` foi ignorada porque `less` não está instalado no host.
- `TerminalNodeBootstrapSmoke`: sintaxe Bash e instalação lazy simulada de Node.js/npm/npx passaram.

## Limitações que impedem declarar “zero erros”

- O build Android completo não pôde ser executado neste ambiente: o Gradle Wrapper tenta baixar Gradle 9.4.1 de `services.gradle.org`, mas a resolução DNS/rede está indisponível (`UnknownHostException`).
- Sem Android SDK/Gradle instalado neste ambiente, não foi possível executar AAPT, Android Lint, compilação completa de todos os módulos nem testes instrumentados em aparelho/emulador.
- Os smoke tests do terminal executam no host e simulam a instalação Node/npm; não substituem um teste real do PRoot/PTTY em Android físico.
- A varredura estática cobre o repositório inteiro em formatos XML/JSON/shell e inventário, mas não equivale a revisão manual linha a linha de todos os 3.221 arquivos Java e 146 Kotlin.

## Resultado

Nenhum erro foi encontrado nas verificações executáveis listadas acima. O projeto foi atualizado e os testes do terminal passaram. Ainda não é correto afirmar que não existe nenhum erro no aplicativo até que o CI/build Android e os testes em dispositivo sejam executados.


## Revisão complementar — 2026-12-10

### Alterações

1. **Assistente de IA:** a antiga tela de transcript monoespaçado foi substituída por uma interface de conversa com cabeçalho, modelo/provedor, workspace visível, boas-vindas com sugestões, cartões de mensagem e campo de composição. Foram preservados a configuração de provedor, o armazenamento cifrado da chave, o agente de código, as confirmações para comandos e o contrato `EXTRA_RESULT` usado pelo terminal.
2. **Renderização de arte:** a normalização de saída agora remove apenas controles ANSI e normaliza quebras de linha/espaços não separáveis. Braille, box-drawing, blocos Unicode e espaços do texto do modelo não são mais convertidos em `#`, `+` ou `|`. Blocos de código/arte são apresentados em fonte monoespaçada.
3. **Banner do terminal:** o `showBanner()` agora é chamado na criação da tela; o `TextView` está visível, dimensionado e posicionado atrás da saída. O asset foi refeito com ASCII imprimível (sem Braille/Unicode de bloco).
4. **Coluna ASCII do editor hexadecimal:** um helper dedicado renderiza bytes imprimíveis, pontos para bytes não imprimíveis e espaços para posições após EOF. A coluna foi ampliada para oito caracteres com alinhamento monoespaçado.
5. **npm/PRoot:** o cache deixou de ser bind-mount do armazenamento Android e passou para `$HOME/.cache/xfm-npm` dentro do Debian. `xfm-npm-repair` não apaga mais o `package-lock.json` nem `node_modules` por padrão; uma limpeza de módulos exige `--clean`. A segunda tentativa usa cache temporário separado e informa explicitamente quando o erro de rename permanece.

### Testes adicionais

- `tools/test-terminal-host.sh`: 44 verificações passaram; `less` foi ignorado por não estar instalado no host.
- `TerminalNodeBootstrapSmoke`: sintaxe Bash, instalação lazy simulada e retry npm com falha simulada passaram; foi verificado que `package-lock.json` e `node_modules` existentes são preservados.
- `tools/test-rendering-helpers.sh`: preservação de arte Unicode/ASCII, remoção ANSI, formatação da coluna ASCII, XML dos layouts alterados e asset ASCII passaram.

### Limitação importante do npm

A mudança do cache remove a camada adicional de filesystem Android e torna o reparo não destrutivo, mas **não é possível declarar corrigido o defeito nativo de `rename` do PRoot** apenas com esses testes. O mesmo `ENOENT` foi reportado em instalações PRoot com cache dentro de `/root/.npm`; isso aponta para a camada PRoot/kernel em algumas versões de Android. O binário PRoot empacotado não foi recompilado nem substituído nesta revisão. Se o erro persistir, a correção definitiva requer atualizar/portar e validar o PRoot para os ABIs suportados em um ambiente Android/NDK.

### Build Android

O build completo continua não verificado neste ambiente: não há Android SDK configurado e o Gradle Wrapper não conseguiu baixar Gradle por indisponibilidade de rede/DNS (`UnknownHostException` em `services.gradle.org`). Os testes de host não substituem o build, lint e teste em aparelho físico.


## Correção npm/PRoot — 2026-12-10 (2)

### Sintoma
`npm install` dentro do Debian/PRoot falhava com `ENOENT` em `stat` de um blob do `_cacache/content-v2` e, na segunda tentativa, em `rename` de `_cacache/tmp/*` para `content-v2/*`, tanto com o cache em `/root/.cache` quanto em `/tmp`. Como os dois caminhos ficam no rootfs, o problema não era o armazenamento Android (`/storage/emulated/0`), e sim a tradução de syscalls do PRoot (`rename`/`link` com `--link2symlink`) sob a escrita concorrente do cacache.

### Alterações em `TerminalNodeBootstrap.java`
1. **Shim de fs** (`~/.cache/xfm-npm-fs-shim.cjs`, carregado via `NODE_OPTIONS=--require`): `rename` com `ENOENT/EACCES/EPERM/EBUSY` quando a origem existe é repetido (criando o diretório de destino) e, por último, vira `copy + unlink`; `link` de arquivo regular vira cópia (evita symlink pendente do `--link2symlink`). `ENOENT` genuíno (origem inexistente) continua sendo propagado.
2. **`UV_THREADPOOL_SIZE=1`** nas execuções de npm/npx (`XFM_NPM_THREADS` para alterar) para serializar o I/O do libuv.
3. **Retentativas que avançam**: 3 tentativas com o cache padrão (`XFM_NPM_ATTEMPTS`), reparando só o que o PRoot corrompe (`_cacache/tmp`, `index-v5`, links pendentes e blobs vazios) em vez de apagar o cache inteiro; só então o fallback com cache temporário + registry. `package.json`, `package-lock.json` e `node_modules` continuam preservados.
4. `npm add/update/up` passam pelo mesmo caminho de `install`; `npx` também usa o runner reforçado.
5. Guarda de `npm start/run` corrigida (precedência `||`/`&&`) e sem a chamada `npm ls`, que bloqueava projetos funcionais por avisos inofensivos.

### Testes
`TerminalNodeBootstrapSmoke` atualizado (3 tentativas + 1 fallback, shim gerado e validado com `node --check`) — 3/3 PASS. Shim validado com `fs.rename` forçado a falhar (sync, callback e promise), `link` e `EEXIST`/`ENOENT` legítimos. `npm install` real (npm 10, pacote local) via wrappers: OK.

### Limitação
Não foi possível testar em Android/PRoot real nem recompilar o APK (sem Android SDK/rede neste ambiente). O defeito nativo do PRoot continua existindo; o shim o contorna na camada do Node.

## Correção npm/PRoot — 2026-12-10 (3)

### Revisão da correção anterior

A revisão anterior (shim em `TerminalNodeBootstrap.java`) funcionava como contorno, mas tinha lacunas:

1. **Cobertura incompleta do npm**: o shim cobria apenas `fs.renameSync`, `fs.rename`, `fs.promises.rename` e `link`. O cacache também usa `unlink`/`rm` e `stat`, e é justamente o `stat` quebrado que produz o "Invalid response body". `fs/promises` (usado pelo cacache moderno) é o mesmo objeto de `fs.promises` no Node ≥ 12, mas isso não era garantido pelo código.
2. **`link` vira cópia não-atômica**: `copyFileSync` direto no destino expõe arquivo parcial para leitores concorrentes.
3. **`node`, `nodejs` e `npm run` não usavam o shim** (usavam `command node`/`command npm`), então scripts do projeto do usuário rodavam sem o contorno.
4. **`PROOT_TMP_DIR` apontava para `getCacheDir()`**: o Android pode apagar o cache do app a qualquer momento, e o PRoot usa esse diretório como área de trabalho da tradução de caminhos — sumir com ele no meio da sessão produz ENOENT em caminhos válidos.
5. **`--link2symlink` era sempre ligado**, mesmo com o rootfs em `filesDir` (ext4/f2fs), onde hard link nativo funciona.

### Causa raiz confirmada no código do PRoot

O PRoot empacotado é o fork green-green-avk **v0.15** (`third_party/proot-android/sources/proot-v0.15_release.tar.gz`). A extensão `--link2symlink` (`src/extension/link2symlink/link2symlink.c`) refaz, no namespace do host e **sem serializar entre threads**, as operações `rename`/`unlink`/`symlink` dos arquivos intermediários `.proot.l2s.*`. Em `src/syscall/syscall.c`, `translate_syscall_enter()` (que inclui as extensões) cancela a syscall do guest e devolve o errno da própria contabilidade do PRoot:

```
if (status < 0) {
    set_sysnum(tracee, PR_void);
    poke_reg(tracee, SYSARG_RESULT, (word_t) status);
}
```

Ou seja: um `rename()` que o kernel já executou com sucesso é reportado como ENOENT ao guest quando a contabilidade interna da extensão falha. É exatamente o sintoma relatado, e o `UV_THREADPOOL_SIZE=1` apenas serializa o lado Node e esconde a corrida.

### Alterações

1. **`--link2symlink` condicional** (`ProotRuntime.java` + novo `ProotConfig.java`): desligado por padrão quando o rootfs está em armazenamento privado do app (onde hard link nativo existe) e ligado apenas em `/storage`/`/sdcard`. Configurável em `/etc/xfm-proot.conf` dentro do rootfs (`link2symlink=auto|on|off`, `no-seccomp=off|on`).
2. **`PROOT_TMP_DIR` movido para `filesDir`** (o `cacheDir` pode ser apagado pelo Android) e `PROOT_L2S_DIR` explícito quando a extensão é usada.
3. **Shim de fs reescrito** (`app/src/main/assets/terminal/xfm_npm_fs_shim.cjs`): cobre `rename`, `link`, `unlink`, `rm` e `stat`/`lstat` (com retentativa restrita ao cache do npm), copia atômica na publicação do `link` e preserva o ENOENT legítimo. Instalado em `/usr/local/lib/xfm/` do rootfs.
4. **`node`, `nodejs`, `npm run/start` e `npx` passam pelo runner reforçado** (shim + `UV_THREADPOOL_SIZE`).
5. **`xfm-npm-doctor`**: diagnóstico que mede `rename/link/stat/unlink` sob concorrência no cache e emite veredito (OK/DEGRADED/BROKEN), detectando se o `--link2symlink` está ativo.
6. **`xfm-proot-config`**: mostra/altera a configuração do PRoot sem recompilar o app.
7. **Patch nativo do PRoot** (`third_party/proot-android/patches/0001-link2symlink-serialize-and-never-fail-guest-syscalls.patch`): serializa as mutações da extensão com mutex, impede que a contabilidade interna cancele syscalls do guest e restaura o conteúdo se a criação do symlink intermediário falhar. Aplicado automaticamente por `get-proot.sh`.

Detalhes de operação em `docs/PRoot_NPM.md`.

### Testes executados

- `tools/run-terminal-smoke-tests.sh`: **44 verificações** do host (`TerminalHostSmoke`) + **6 verificações** do bootstrap Node/npm (`TerminalNodeBootstrapSmoke`) + testes de renderização — todos PASS.
- `TerminalNodeBootstrapSmoke` novos casos: shim e doctor validados com `node --check`; shim recupera `rename` que falha de forma transitória (sync, callback e promise) e mantém ENOENT legítimo; `link` vira cópia válida; doctor reporta "VEREDITO: OK" em filesystem saudável; `ProotConfig` persiste `link2symlink` on/off.
- O teste do shim encontrou uma recursão infinita real na primeira versão (`origRenameSync" chamando `fs.renameSync` já substituído) — corrigida antes da entrega.
- Patch do PRoot: aplica sem conflito (`patch -p1 --dry-run` OK) e o arquivo resultante passa em `gcc -fsyntax-only`.

### Não verificado

- **Build do APK não executado**: o ambiente não tem Android SDK nem Gradle (`compileSdk 37`, AGP 9.2.1, Gradle 9.4.1) e o build exige download de SDK/NDK. A sintaxe dos arquivos Java alterados foi verificada com `javac` (apenas erros de "cannot find symbol"/"package does not exist" pela ausência do SDK, nenhum erro de sintaxe).
- **Nada foi testado em Android/PRoot real**: o defeito nativo do PRoot continua existindo no binário empacotado; o shim e a desativação do `--link2symlink` o contornam na camada do app, e o patch nativo ainda precisa ser compilado com o NDK e validado em aparelho.


## Correção npm/PRoot — 2026-12-10 (3)

### Revisão da correção anterior

A revisão anterior (shim em `TerminalNodeBootstrap.java`) funcionava como contorno, mas tinha lacunas:

1. **Cobertura incompleta do npm**: o shim cobria apenas `fs.renameSync`, `fs.rename`, `fs.promises.rename` e `link`. O cacache também usa `unlink`/`rm` e `stat`, e é justamente o `stat` quebrado que produz o "Invalid response body". O módulo `fs/promises` (usado pelo cacache moderno) é o mesmo objeto de `fs.promises` no Node >= 12, mas isso não era garantido pelo código.
2. **`link` virava cópia não-atômica**: `copyFileSync` direto no destino expõe arquivo parcial para leitores concorrentes.
3. **`node`, `nodejs` e `npm run` não usavam o shim** (usavam `command node`/`command npm`), então scripts do projeto do usuário rodavam sem o contorno.
4. **`PROOT_TMP_DIR` apontava para `getCacheDir()`**: o Android pode apagar o cache do app a qualquer momento, e o PRoot usa esse diretório como área de trabalho da tradução de caminhos — sumir com ele no meio da sessão produz ENOENT em caminhos válidos.
5. **`--link2symlink` era sempre ligado**, mesmo com o rootfs em `filesDir` (ext4/f2fs), onde hard link nativo funciona.

### Causa raiz confirmada no código do PRoot

O PRoot empacotado é o fork green-green-avk **v0.15** (`third_party/proot-android/sources/proot-v0.15_release.tar.gz`). A extensão `--link2symlink` (`src/extension/link2symlink/link2symlink.c`) refaz, no namespace do host e **sem serializar entre threads**, as operações `rename`/`unlink`/`symlink` dos arquivos intermediários `.proot.l2s.*`. Em `src/syscall/syscall.c`, `translate_syscall_enter()` (que inclui as extensões) cancela a syscall do guest e devolve o errno da própria contabilidade do PRoot:

``
if (status < 0) {
    set_sysnum(tracee, PR_void);
    poke_reg(tracee, SYSARG_RESULT, (word_t) status);
}
``

Ou seja: um `rename()` que o kernel já executou com sucesso é reportado como ENOENT ao guest quando a contabilidade interna da extensão falha. É exatamente o sintoma relatado, e o `UV_THREADPOOL_SIZE=1` apenas serializa o lado Node e esconde a corrida.

### Alterações

1. **`--link2symlink` condicional** (`ProotRuntime.java` + novo `ProotConfig.java`): desligado por padrão quando o rootfs está em armazenamento privado do app (onde hard link nativo existe) e ligado apenas em `/storage`/`/sdcard`. Configurável em `/etc/xfm-proot.conf` dentro do rootfs (`link2symlink=auto|on|off`, `no-seccomp=off|on`).
2. **`PROOT_TMP_DIR` movido para `filesDir`** (o `cacheDir` pode ser apagado pelo Android) e `PROOT_L2S_DIR` explícito quando a extensão é usada.
3. **Shim de fs reescrito** (`app/src/main/assets/terminal/xfm_npm_fs_shim.cjs`): cobre `rename`, `link`, `unlink`, `rm` e `stat`/`lstat` (com retentativa restrita ao cache do npm), cópia atômica na publicação do `link` e preserva o ENOENT legítimo. Instalado em `/usr/local/lib/xfm/` do rootfs.
4. **`node`, `nodejs`, `npm run/start` e `npx` passam pelo runner reforçado** (shim + `UV_THREADPOOL_SIZE`).
5. **`xfm-npm-doctor`**: diagnóstico que mede `rename/link/stat/unlink` sob concorrência no cache e emite veredito (OK/DEGRADED/BROKEN), detectando se o `--link2symlink` está ativo.
6. **`xfm-proot-config`**: mostra/altera a configuração do PRoot sem recompilar o app.
7. **Patch nativo do PRoot** (`third_party/proot-android/patches/0001-link2symlink-serialize-and-never-fail-guest-syscalls.patch`): serializa as mutações da extensão com mutex, impede que a contabilidade interna cancele syscalls do guest e restaura o conteúdo se a criação do symlink intermediário falhar. Aplicado automaticamente por `get-proot.sh`.

Detalhes de operação em `docs/PRoot_NPM.md`.

### Testes executados

- `tools/run-terminal-smoke-tests.sh`: **44 verificações** do host (`TerminalHostSmoke`) + **6 verificações** do bootstrap Node/npm (`TerminalNodeBootstrapSmoke`) + testes de renderização — todos PASS.
- `TerminalNodeBootstrapSmoke` novos casos: shim e doctor validados com `node --check`; shim recupera `rename` que falha de forma transitória (sync, callback e promise) e mantém ENOENT legítimo; `link` vira cópia válida; doctor reporta "VEREDITO: OK" em filesystem saudável; `ProotConfig` persiste `link2symlink` on/off.
- O teste do shim encontrou uma recursão infinita real na primeira versão (`origRenameSync` chamando `fs.renameSync` já substituído) — corrigida antes da entrega.
- Patch do PRoot: aplica sem conflito (`patch -p1 --dry-run` OK) e o arquivo resultante passa em `gcc -fsyntax-only`.

### Não verificado

- **Build do APK não executado**: o ambiente não tem Android SDK nem Gradle (`compileSdk 37`, AGP 9.2.1, Gradle 9.4.1) e o build exige download de SDK/NDK. A sintaxe dos arquivos Java alterados foi verificada com `javac` (apenas erros de "cannot find symbol"/"package does not exist" pela ausência do SDK, nenhum erro de sintaxe).
- **Nada foi testado em Android/PRoot real**: o defeito nativo do PRoot continua existindo no binário empacotado; o shim e a desativação do `--link2symlink` o contornam na camada do app, e o patch nativo ainda precisa ser compilado com o NDK e validado em aparelho.

