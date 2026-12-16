# Terminal Debian/PRoot: npm, Node.js e o defeito de rename/link

Documento de operacao do terminal Debian embarcado (PRoot) do X File Manager.
Ele explica a causa raiz do `ENOENT` do `npm install`, o que o aplicativo
agora faz em volta do problema e como diagnosticar e corrigir no aparelho.

## 1. Sintoma

Dentro do Debian/PRoot o `npm install` falhava com `ENOENT`:

1. `stat` de um blob em `_cacache/content-v2/sha512/...`
   ("Invalid response body while trying to fetch https://registry.npmjs.org/@napi-rs%2fcanvas");
2. `rename` de `_cacache/tmp/xxxx` para `_cacache/content-v2/...`.

Os dois caches estavam dentro do rootfs (app-private), logo o armazenamento
Android (`/storage/emulated/0`) nao era a causa.

## 2. Causa raiz

O PRoot empacotado e o fork Termux/green-green-avk **v0.15**
(`third_party/proot-android/sources/proot-v0.15_release.tar.gz`), compilado
com a extensao `--link2symlink`. Em `src/extension/link2symlink/link2symlink.c`:

- `move_and_symlink_path()` emula `link()` movendo o conteudo para um arquivo
  intermediario `.proot.l2s.<nome>.<NNNN>` e criando symlinks no lugar;
- `decrement_link_count()` e chamado em `SYSCALL_ENTER_END` para
  `rename`, `unlink` e `unlinkat` e refaz, **no namespace do host**,
  `rename`/`unlink`/`symlink` dos arquivos intermediarios;
- `src/syscall/syscall.c` cancela a syscall do guest e devolve o errno da
  propria contabilidade do PRoot:

      status = translate_syscall_enter(tracee);   // inclui as extensoes
      if (status < 0) {
          set_sysnum(tracee, PR_void);
          poke_reg(tracee, SYSARG_RESULT, (word_t) status);
      }

Consequencias observadas:

- **ENOENT no `rename`**: dois threads (npm usa o threadpool do libuv) mexem
  no mesmo arquivo intermediario; o `rename(final, new_final)` interno falha
  com ENOENT e **a syscall `rename()` do guest e cancelada**, embora o
  arquivo de origem existisse.
- **stat com tamanho errado / "Invalid response body"**: o `stat` de um blob
  que passou por `link()` e corrigido pela extensao; quando a correcao falha,
  o guest recebe o stat do symlink (tamanho do caminho) em vez do blob, e o
  cacache acusa integridade invalida.
- O cache esta no rootfs, mas o rootfs tambem e reescrito pela extensao: o
  defeito e do PRoot, nao do armazenamento Android.

Por isso `UV_THREADPOOL_SIZE=1` "resolve": apenas serializa o lado Node e
esconde a corrida.

## 3. O que o aplicativo faz agora

| Arquivo | Mudanca |
| --- | --- |
| `ProotRuntime.java` | `--link2symlink` virou condicional (`ProotConfig`); `PROOT_TMP_DIR` saiu do `cacheDir` (o Android pode apagar) para o `filesDir`; `PROOT_L2S_DIR` e `PROOT_NO_SECCOMP` opcionais. |
| `ProotConfig.java` (novo) | Le/grava `/etc/xfm-proot.conf` dentro do rootfs: `link2symlink=auto|on|off` e `no-seccomp=off|on`. |
| `TerminalNodeBootstrap.java` | Shim e diagnostico passam a ser arquivos reais instalados no guest; `node`, `nodejs` e `npm run` usam o runner reforcado; novos comandos `xfm-npm-doctor` e `xfm-proot-config`. |
| `assets/terminal/xfm_npm_fs_shim.cjs` (novo) | Shim de fs: `rename`, `link`, `unlink`, `rm` e `stat` com retentativa e fallback `copy+unlink`. |
| `assets/terminal/xfm_npm_doctor.cjs` (novo) | Diagnostico de `rename/link/stat/unlink` sob concorrencia. |
| `TerminalActionLockService.java` | Instala os dois arquivos acima em `/usr/local/lib/xfm/` do rootfs. |
| `third_party/proot-android/patches/0001-*.patch` (novo) | Correcao nativa da extensao `link2symlink`. |

### 3.1 Decisao sobre `--link2symlink`

Mesmo com o rootfs no `filesDir` privado (ext4/f2fs), o filtro de syscalls do
sandbox Android pode negar `linkat()` dos processos convidados com `EPERM`.
Isso impede o `dpkg` de criar os backups do `libc6` (`status-old` e bibliotecas)
e também afeta ferramentas como `npm`. Por isso, **`auto` agora ativa
`--link2symlink` por padrão**. A implementação incluída serializa as mutações
internas e foi corrigida para que corridas do cache `cacache` não falhem com
`ENOENT`.

É possível desativar a emulação para diagnóstico com
`xfm-proot-config link2symlink off`; `on` também continua disponível como
override explícito. A alteração passa a valer na próxima sessão do terminal.

### 3.2 `PROOT_NO_SECCOMP`

O caminho rapido do PRoot (seccomp + loader, o que o app ja usa via
`PROOT_LOADER`) e o mais testado. `PROOT_NO_SECCOMP=1` forca o caminho
antigo por ptrace: mais lento e com um tradutor diferente. Ele **nao** e ligado
por padrao e existe apenas como alternativa de diagnostico
(`xfm-proot-config no-seccomp on`).

## 4. Diagnostico no aparelho

Dentro do terminal Debian:

    xfm-npm-doctor

O script mede, no diretorio do cache do npm:

- `rename` sequencial e paralelo (o cenario do cacache);
- `link`: detecta se o PRoot esta devolvendo symlink (link2symlink ativo);
- `mkdir -p`, `stat` logo apos `write`, `unlink`;
- symlinks pendentes remanescentes.

Veredito: `OK`, `DEGRADED` ou `BROKEN`. O relatorio tambem mostra o ponto
de montagem do cache, a versao do kernel e se `PROOT_LOADER` esta presente.

Para alternar o comportamento do PRoot:

    xfm-proot-config show
    xfm-proot-config link2symlink off
    xfm-proot-config no-seccomp off

A mudanca vale a partir da proxima sessao do terminal (o arquivo e lido quando
o processo do PRoot e criado).

## 5. Correcao nativa do PRoot

`third_party/proot-android/patches/0001-link2symlink-serialize-and-never-fail-guest-syscalls.patch`:

1. serializa com mutex toda mutacao feita pela extensao no namespace do host;
2. nunca cancela a syscall do guest por falha da propria contabilidade
   (o `rename`/`unlink` que o guest pediu ja foi concluido);
3. restaura o conteudo original se a criacao do symlink intermediario falhar.

O patch e aplicado por `third_party/proot-android/build-scripts/get-proot.sh`
logo apos extrair o tarball do upstream. Para reconstruir os binarios:

    cd third_party/proot-android/build-scripts
    ./get-proot.sh
    ./make-proot-for-apk.sh
    ./pack.sh

E preciso o NDK do Android (`ANDROID_NDK_HOME`) e, depois, copiar os
artefatos para `app/src/main/assets/proot-android/` recalculando o
`SHA256SUMS`.

## 6. Limite do que foi verificado

- Os smoke tests (`tools/run-terminal-smoke-tests.sh`) rodam no host: validam
  o shell gerado, o shim de fs (com falha simulada de `rename`), o
  diagnostico e a configuracao do PRoot.
- O patch do PRoot aplica sem conflito e o arquivo resultante passa em
  `gcc -fsyntax-only`.
- **Nao** foi executado em Android/PRoot real: o build do APK e o teste em
  aparelho continuam pendentes.
