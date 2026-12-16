# Prompt para a proxima IA continuar o trabalho do terminal Debian/PRoot

Copie o texto abaixo (delimitado por ---) e envie para a IA escolhida.

---

Voce e um engenheiro Android/Linux senior. O projeto "x-file-manager" (app
Android em Java/Kotlin, Gradle) tem um terminal Debian rodando via PRoot
embutido no APK. Precisamos continuar o trabalho no sistema de npm/Node
dentro desse terminal.

## Contexto do que ja foi feito (NAO refaca)

Em `app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/`:

- **`ProotRuntime.java`**: `--link2symlink` virou condicional (via novo
  `ProotConfig.java`); `PROOT_TMP_DIR` saiu do `getCacheDir()` (que o
  Android pode apagar) para o `filesDir`; `PROOT_L2S_DIR` e
  `PROOT_NO_SECCOMP` opcionais.
- **`ProotConfig.java` (novo)**: le/grava `/etc/xfm-proot.conf` dentro do
  rootfs (`link2symlink=auto|on|off`, `no-seccomp=off|on`).
- **`TerminalNodeBootstrap.java`**: o shim e o diagnostico viraram arquivos
  reais instalados no guest (`/usr/local/lib/xfm/`); `node`, `nodejs`,
  `npm run/start` e `npx` passam pelo runner reforcado; novos comandos
  `xfm-npm-doctor` e `xfm-proot-config`.
- **`app/src/main/assets/terminal/xfm_npm_fs_shim.cjs` (novo)**: shim de fs
  (rename/link/unlink/rm/stat com retentativa, copia atomica no link).
- **`app/src/main/assets/terminal/xfm_npm_doctor.cjs` (novo)**: diagnostico
  de rename/link/stat/unlink sob concorrencia, com veredito OK/DEGRADED/BROKEN.
- **`TerminalActionLockService.java`**: instala os dois arquivos acima no
  rootfs (`installNpmHelpers`).
- **`third_party/proot-android/patches/0001-link2symlink-serialize-and-never-fail-guest-syscalls.patch` (novo)**:
  serializa com mutex as mutacoes da extensao `link2symlink` no namespace do
  host, impede que a contabilidade interna cancele syscalls do guest e
  restaura o conteudo se o symlink intermediario falhar. Aplicado por
  `third_party/proot-android/build-scripts/get-proot.sh`.
- Docs: `docs/PRoot_NPM.md` (guia de operacao) e secao nova em
  `docs/AUDITORIA_TECNICA.md`.

## Causa raiz ja apurada (com fonte)

O PRoot empacotado e o fork green-green-avk v0.15. Em
`src/extension/link2symlink/link2symlink.c`, `decrement_link_count()` e
chamado em `SYSCALL_ENTER_END` para `rename`/`unlink`/`unlinkat` e refaz
`rename`/`unlink`/`symlink` no namespace do host, sem serializar entre
threads. Em `src/syscall/syscall.c`, se `translate_syscall_enter()` retorna
negativo (incluindo extensoes), a syscall do guest e CANCELADA e recebe o
errno da contabilidade interna do PRoot. Daí o `ENOENT` em `rename` e o
"Invalid response body" (stat devolvendo o symlink em vez do blob).
`UV_THREADPOOL_SIZE=1` apenas serializa o lado Node e esconde a corrida.

## O que falta (faca nesta ordem)

1. **Testar em Android/PRoot real** (nada foi validado em aparelho):
   - compilar o APK (`./gradlew :app:assembleFullDebug`), instalar num
     dispositivo com rootfs Debian instalado;
   - rodar `xfm-npm-doctor` no terminal e anexar a saida;
   - rodar `npm install` de um projeto real (por exemplo o bot de IA em Node
     em `/storage/emulated/0`) e anexar o log;
   - comparar com `xfm-proot-config link2symlink on` (forca o caminho ruim)
     para provar que a desativacao resolve.
2. **Compilar o PRoot com o patch**: `third_party/proot-android/build-scripts/get-proot.sh`
   + `make-proot-for-apk.sh` + `pack.sh` exigem o NDK do Android
   (`ANDROID_NDK_HOME`). Depois, copie os binarios para
   `app/src/main/assets/proot-android/` e regenere `SHA256SUMS`. Confirme
   que o patch compila para arm64-v8a, armeabi-v7a, x86_64 e x86.
3. **Revisar o resto do terminal** (`DebianRootfsManager`,
   `TerminalActionLockService`, `CommandShellActivity`,
   `TerminalPluginCommands`) buscando: outras traduções de syscall
   sensiveis (fsync, fallocate, flock, renameat2 com RENAME_NOREPLACE),
   limpeza do cache do Android durante a sessao, e o `TMPDIR`/`/tmp` do
   guest.
4. **Endurecer o npm**: considerar `--install-strategy=shallow`,
   `--no-package-lock` em installs parciais, espaco em disco antes do
   `npm install`, e uma verificacao de integridade do cache antes de usar
   (`npm cache verify`).
5. Se mexer no shim, mantenha `tools/run-terminal-smoke-tests.sh` verde:
   ele exige Java (JDK 17) e `node` no host.

## Regras

- A raiz do projeto deve ficar limpa: o unico `.md` na raiz e o `README.md`
  (outros docs em `docs/`). Nada de logs, arquivos de teste ou lockfiles
  soltos na raiz.
- Mudancas minimas e focadas; nunca apagar `node_modules` nem
  `package-lock.json` do projeto do usuario.
- Responder em portugues do Brasil.
- Entregar: lista objetiva do que mudou (arquivo por arquivo), o que foi
  testado e como, e o que continua nao verificado. Nao declarar "corrigido"
  sem evidencia de teste.
- Devolver os arquivos alterados em um zip, sem incluir o APK antigo.

---
