# Terminal Expansion Pack

O Terminal Expansion Pack executa Debian Trixie dentro do X FILE MANAGER. PRoot inicia um Bash persistente com diretório de trabalho Linux. A tela também mantém a notificação **Action lock**. Esta função não depende do aplicativo Termux.

## Primeira inicialização

Na primeira abertura, o app solicita uma rootfs `debian:trixie-slim` do Docker Hub e baixa a camada correspondente à ABI do aparelho. A camada ARM64 verificada durante a preparação tinha aproximadamente 30 MB compactados; o tamanho pode mudar conforme a imagem oficial. A extração e os pacotes precisam de espaço interno adicional. Uma conexão à internet é necessária até a instalação terminar.

O instalador autentica a solicitação no Registry OCI do Docker Hub, verifica o tamanho e o SHA-256 informado para cada camada e extrai os arquivos para o armazenamento privado do app. A instalação usa staging e só publica a rootfs depois de concluída. A rootfs e os pacotes ficam em dados privados do X FILE MANAGER. Limpar os dados do app ou desinstalá-lo apaga esse ambiente.

O runtime PRoot embutido oferece suporte a `arm64-v8a`, `armeabi-v7a`, `x86_64` e `x86`. O Debian é um processo em espaço de usuário, sem root real no Android. PRoot traduz operações do processo Linux, mas o UID, as permissões e o isolamento do host continuam sendo controlados pelo Android.

## `pkg` e pacotes Debian

O comando `/usr/local/bin/pkg` é um shim instalado pelo app dentro do Debian. Ele traduz `pkg` para APT:

- `pkg update` executa `apt-get update`.
- `pkg install` executa `apt-get install -y`.
- `pkg upgrade` executa `apt-get upgrade -y`.
- `pkg remove`, `pkg search` e `pkg show` chamam os comandos correspondentes do APT.

A opção automática `-y` evita prompts de confirmação de instalações automatizadas; para comandos interativos, use o prefixo `tty` descrito abaixo. O shim não configura nem consulta repositórios Termux. Os pacotes são os da distribuição Debian Trixie.

Node.js e npm são instalados automaticamente pelo Debian Trixie na primeira chamada a `node`, `npm` ou `npx`, caso ainda não estejam presentes. Não é necessário abrir um menu ou executar um instalador separado. Para instalar outras ferramentas:

```sh
pkg update
pkg install ffmpeg yt-dlp
node --version
npm --version
ffmpeg -version
yt-dlp --version
```

Debian publica os pacotes [nodejs](https://packages.debian.org/trixie/nodejs), [npm](https://packages.debian.org/trixie/npm), [ffmpeg](https://packages.debian.org/trixie/ffmpeg) e [yt-dlp](https://packages.debian.org/trixie/yt-dlp) para as arquiteturas correspondentes. Os números de versão mudam com as atualizações da suíte. Projetos Node com módulos nativos podem precisar de ferramentas de compilação, por exemplo `pkg install build-essential python3 make g++`.

## Usar projetos e arquivos do Android

A sessão começa em `/root` e preserva o diretório após `cd`. O app também disponibiliza os pontos de montagem `/storage` e `/sdcard` no ambiente PRoot quando existem no Android. O acesso real a esses caminhos depende das permissões de armazenamento que o sistema concedeu ao app.

Exemplo de abrir um projeto baixado:

```sh
cd /storage/emulated/0/Download/meu-projeto
npm install
npm start
```

`npm install` funciona como um comando normal. `npm start`, `npm run`, `node` e `npx` entram automaticamente no modo PTY: o processo pode continuar rodando, receber entrada e ser interrompido com **CTRL+C** (toque em CTRL e depois em C na barra de teclas). Não precisa escrever `tty npm start`.

O armazenamento compartilhado do Android não implementa todos os recursos de um filesystem Linux. Módulos npm podem precisar de links simbólicos, bits executáveis ou arquivos nativos. Se a instalação falhar nessa pasta, copie o projeto para `/root`, rode `npm install` lá e copie os arquivos de entrada e saída por `/storage/emulated/0/Download`.

```sh
mkdir -p /root/meu-projeto
cp -a /storage/emulated/0/Download/meu-projeto/. /root/meu-projeto/
cd /root/meu-projeto
npm install
npm start
```

Para colocar um resultado no armazenamento compartilhado, use `cp` para copiá-lo de `/root` para `/storage/emulated/0/Download`. A pasta privada do app não aparece como uma pasta comum no gerenciador Android.

## Sessão, Action lock e processos longos

A sessão Bash permanece viva ao fechar e reabrir a Activity, enquanto o serviço e o processo não forem encerrados pelo Android ou pelo usuário. A notificação **Action lock** permite bloquear ou liberar a entrada do terminal. **End session** encerra o serviço e cancela um download ou uma instalação Debian em andamento; os arquivos temporários incompletos são descartados. O sistema ainda pode parar o processo para liberar recursos; não use a sessão como serviço de produção em segundo plano.

O terminal tenta garantir `util-linux` (`/usr/bin/script`) na primeira inicialização e o usa para criar um pseudo-terminal (PTY). Comandos comuns continuam isolados do teclado da sessão. Comandos interativos conhecidos — incluindo `npm start`, `npm run`, `node`, `npx`, `pnpm` e `yarn` — entram automaticamente no PTY; para outros programas, use o prefixo `tty`, por exemplo `tty top`, `tty python3` ou `tty bash`. Enquanto o comando estiver ativo, o campo inferior envia linhas ao processo e **CTRL+C** interrompe o processo em primeiro plano. Os botões de setas, ESC e TAB também encaminham teclas. Sem `script(1)`, o terminal volta ao modo básico e esses recursos interativos não ficam disponíveis.

A interface é um terminal móvel simplificado: mostra saída em texto monoespaçado e interpreta cores ANSI básicas e limpeza da tela, mas ainda não interpreta todo o posicionamento de cursor nem a tela alternativa de um emulador VT completo. Aplicações com cursor complexo ou múltiplos painéis, como `vim` e `tmux`, podem não renderizar direito. Use `tty` para comandos interativos simples; a saída de interfaces atualizadas continuamente pode aparecer como um histórico de texto. Para servidores e bots, prefira iniciar em segundo plano com logs e comandos de status/parada, para não ocupar a sessão do terminal.


## Executar projetos Node.js

O terminal é genérico: use os scripts já definidos no `package.json` de cada projeto. Exemplo: baixar dependências com `npm install`, iniciar com `npm start` e rodar outros scripts com `npm run nome-do-script`. Bibliotecas como Baileys podem ser usadas instalando-as no projeto com `npm install @whiskeysockets/baileys`; não existe menu ou inicializador específico para um bot.

O processo iniciado por `npm start` permanece em primeiro plano até o próprio programa encerrar ou receber **CTRL+C**. Para mantê-lo rodando em segundo plano, com reinício automático e logs, use o comando `bot` descrito abaixo.

## Bots em segundo plano (`bot`)

O app instala o supervisor `/usr/local/bin/bot` dentro do Debian a cada abertura da sessão. Ele roda o bot fora da sessão interativa, então o terminal continua livre, e reinicia o processo se ele cair.

```sh
cd /root/meu-bot
npm start              # primeira vez em primeiro plano: escaneie o QR ou digite o código de pareamento
bot start meubot       # depois de pareado, roda em segundo plano (padrão: npm start)
bot list               # estado, tempo no ar e pid
bot logs meubot -f     # acompanha o log; CTRL+C sai sem parar o bot
bot restart meubot
bot stop meubot        # para e desliga o reinício automático
```

Os dados persistentes ficam na pasta pública `/storage/emulated/0/bot/database`. Na primeira execução, o supervisor copia automaticamente os dados antigos de `.shark`, `/root/.shark` e `/root/.xfm/bots` sem apagar a origem. Assim sessões, comandos e logs existentes continuam disponíveis.

Outro comando pode ser informado depois do nome: `bot start meubot node index.js` ou `bot start api "npm run prod"`. O bot roda com stdin vazio; por isso, faça o pareamento ou qualquer passo que peça digitação com `npm start` em primeiro plano antes de usar `bot start`.

Comportamento do supervisor:

- Reinicia o processo quando ele sai, com espera crescente de 2 s até 60 s. Se o bot cair 8 vezes seguidas em menos de 30 s cada, o reinício é pausado e `bot list` mostra **falhou**; corrija o erro e use `bot start` de novo.
- Grava estado, comandos, sessões e logs em `/storage/emulated/0/bot/database/<nome>/` (incluindo `log`, `cmd`, `dir`, `enabled` e estado do processo). Acima de 5 MB, guarda os últimos 512 KB em `log.1` e recomeça o log.
- Bots ativos voltam sozinhos (`bot resume`) quando a sessão é reaberta, inclusive se o Android encerrar o serviço por falta de memória. **End session** para os bots, mas eles continuam ativos e voltam na próxima sessão; use `bot stop` para desligar de vez.

Enquanto houver um bot ativo ou um comando em execução, o serviço mantém a CPU e o Wi‑Fi acordados (a notificação mostra **CPU ativa**). Com o terminal ocioso e sem bots, o aparelho volta a economizar energia normalmente. No primeiro `bot start`, o app pede para ignorar a otimização de bateria; sem essa permissão, alguns fabricantes ainda pausam o app com a tela desligada.

QR codes de login impressos no terminal (por exemplo, `qrcode-terminal` usado por bots de WhatsApp) são reduzidos para caber na largura da tela, sem espaço entre as linhas, para que possam ser escaneados. O terminal também passou a interpretar cores de fundo ANSI e agrupa a saída em quadros, para que logs muito rápidos não travem a tela; a rolagem automática só acompanha o fim quando você já está no fim.

## Segurança e targetSdk

O Android restringe `execve()` de arquivos dentro do diretório privado gravável para apps que miram API 29 ou superior. Por isso, o projeto mantém `targetSdk 28` para executar o PRoot extraído pelo app. Veja a documentação Android sobre [apps que miram API 29 ou superior](https://developer.android.com/about/versions/10/behavior-changes-10). `compileSdk` permanece separado dessa configuração.

O modo `-0` do PRoot apresenta identidade root dentro da rootfs para instalar pacotes no Debian. Isso não concede privilégios root ao Android nem permite contornar as permissões do app. Baixe e execute pacotes apenas de repositórios e fontes em que confia.

## Créditos e licenças do runtime

O PRoot Android é fornecido pelo projeto de build [green-green-avk/build-proot-android](https://github.com/green-green-avk/build-proot-android), com fontes de PRoot e Talloc arquivadas em `third_party/proot-android/`. O runtime PRoot está sob GPL-2.0; Talloc, ligado estaticamente, está sob LGPL-3.0-or-later. Os textos das licenças também estão em `app/src/main/assets/` e podem ser vistos no diálogo **Sobre**. Os scripts de build incluem a licença MIT original.

A rootfs vem da imagem [Debian oficial no Docker Hub](https://hub.docker.com/_/debian). O app baixa e verifica a camada no primeiro uso; a imagem completa não é incorporada ao APK.

## Solução de problemas

Se a instalação não começar, confirme que há conexão de internet e espaço livre no armazenamento interno. Se o terminal não abrir depois de uma falha, toque em **Restart** para repetir a tentativa. Uma falha de download deve limpar a área temporária e deixar a rootfs incompleta sem publicar o marcador de instalação.

Se `pkg update` falhar ao resolver nomes, confira a conexão e as configurações de DNS do Android e tente novamente. Se o sistema Debian já estiver instalado, execute `pkg update` dentro do terminal. Se `npm install` falhar apenas em uma pasta compartilhada, mova o projeto para `/root` e tente de novo.

Se um programa esperar uma resposta, use o prefixo `tty` quando ele não for detectado automaticamente; se a tela não renderizar corretamente, volte para um comando não interativo ou use logs redirecionados.
