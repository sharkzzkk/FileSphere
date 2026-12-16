# Refatoração do terminal e plugins — X FILE MANAGER

## Escopo e diagnóstico

A base original é um aplicativo Android Java/Kotlin/Gradle, com PRoot, rootfs Debian Trixie, um serviço de terminal, packs de ferramentas carregados no processo do host e plugins externos em APKs separados. A refatoração reutiliza essas estruturas em vez de introduzir um segundo shell ou um segundo registro de plugins.

Problemas encontrados na leitura do código:

* O serviço enviava o comando e o marcador de status em linhas independentes ao stdin do mesmo Bash. Um programa leitor de stdin podia consumir a linha do marcador; aspas abertas deixavam o Bash esperando mais texto. O terminal podia permanecer ocupado indefinidamente. A disponibilidade era anunciada antes do handshake de inicialização.
* O parser retinha um sufixo de saída de tamanho fixo, mesmo sem um marcador parcial. Isso atrasava a saída curta. O diretório salvo passava por trim e substituição de barras invertidas, corrompendo certos nomes válidos.
* O TAB inseria um caractere de tabulação, não consultava o ambiente. O histórico estava apenas na Activity. `clear` não limpava corretamente o log visual.
* Os packs eram carregados a partir da classe do catálogo atual em vez da classe instalada; faltava estado de ativação independente da instalação. Colisões de IDs podiam substituir ferramentas/extensões alheias. A descoberta de plugins externos era localizada na tela ToolsHub.
* Debian slim pode não incluir `less` ou `ps` por padrão; presença do marcador da rootfs não prova que todos os binários estão disponíveis.

Essas são causas demonstráveis no código, não um diagnóstico de logs do aparelho. Não foi possível reproduzir o PRoot Android no ambiente de trabalho.

## Implementação

* `ShellProtocol`: encapsula o texto em `eval` com aspas seguras, redireciona stdin de comandos não interativos para `/dev/null`, preserva o Bash atual e envia o marcador na mesma unidade de entrada. O serviço só libera a sessão após o handshake e mantém o diretório em preferências. Um timeout de inicialização permite reiniciar se não houver resposta.
* `TerminalCompletion`: utiliza candidatos reais do Bash/PRoot com `compgen`; completa comandos simples e caminhos relativos/absolutos, expõe candidatos ambíguos e escapa espaços. A consulta usa um processo separado com o diretório corrente; não reproduz aliases, variáveis PATH personalizadas ou funções do Bash vivo. Não oferece completion completa de comandos compostos/aspas.
* `TerminalPackActivity`: histórico dos últimos 100 comandos, setas no teclado físico e faixa de teclas, rascunho recuperável, TAB e `clear`. Histórico é local; evite digitar senhas ou tokens em comandos que ficam armazenados.
* `PluginManager`: ponto comum de descoberta/consulta de packs e APKs, estados/versões, logs persistentes, dependências declaradas e consentimento de terminal vinculado à assinatura do plugin. ToolsHub reaproveita a descoberta.
* `PackManager`: ativação persistente, carregamento da classe instalada, validação de versão, reversão/limpeza de registros em falhas, propriedade de IDs e preservação do estado desativado ao atualizar. Continua usando catálogo assinado, SHA-256 e políticas de assinatura preexistentes. O classloader não é uma sandbox: packs internos são confiáveis e herdam permissões do app. Desativar remove o registro; não garante descarregamento físico de classes, JNI ou tarefas que já estavam em execução.
* `PluginContracts`: novo IPC explícito para comandos externos, que são executados como Activity no UID separado do APK. Não envia acesso ao shell, diretório atual ou arquivos. O usuário deve habilitar o plugin e permitir a integração com terminal. O Android mantém a confirmação de instalação/remoção e permissões do APK. As operações existentes de editor, arquivos, eventos, hooks e temas continuam no SDK original.
* `ToolsHub`: estado e ação de ativação dos packs; pressione o card para abrir, mantenha pressionado para ativar/desativar ou instalar APK local. Gerenciamento de externos permanece no diálogo existente.

## Como usar o terminal

Na primeira abertura, o download da rootfs Debian requer internet. O terminal informa comandos ausentes; se necessário, execute `xfm-setup` (usa `apt-get update` e `apt-get install` reais, sem simular pacotes).

```sh
pwd
ls -la
mkdir -p teste
cd teste
touch arquivo.txt
echo 'teste real' > arquivo.txt
cat arquivo.txt
cd ..
```

O prompt é baseado em Bash persistente com PRoot e não em um emulador visual. A shell não oferece PTY nesta versão: programas interativos, como `vim`, `top` e o modo interativo de `less`, não são suportados plenamente; `less` instalado pode operar no modo de saída não interativa. Não use os programas que exigem leitura interativa do teclado. `ps`, `kill` e `uname` operam sob os limites do Android/PRoot, sem root real. O diretório e os arquivos persistem; variáveis e funções de uma sessão não sobrevivem ao encerramento do processo. A configuração do Android e a assinatura do aplicativo não foram alteradas.

## CLI de plugins

| Comando | Função |
| --- | --- |
| `plugin help` | Ajuda |
| `plugin list` | Instalados |
| `plugin list --all` | Inclui packs disponíveis no catálogo |
| `plugin info ID` | Versão, estado, ferramentas ou comandos e permissões |
| `plugin install math` | Instala pack do catálogo após confirmação |
| `plugin update math` | Atualiza para a versão do catálogo |
| `plugin disable math` / `plugin enable math` | Desregistra/carrega pack mantendo APK |
| `plugin remove math` | Remove pack após confirmação |
| `plugin run math calc` | Abre ferramenta real do pack |
| `plugin install-apk` | Abre seletor e instalador Android para APK externo ou atualização |
| `plugin enable PACKAGE` / `plugin disable PACKAGE` | Aprova/revoga integração do APK externo |
| `plugin permission PACKAGE allow` / `deny` | Concede/revoga acesso à API de comandos |
| `plugin run PACKAGE COMMAND 'argumento'` | Despacha comando declarado e imprime resultado retornado |
| `plugin remove PACKAGE` | Solicita remoção ao Android |
| `plugin logs` | Logs persistentes de gerenciamento/execução |
| `plugin ui` | Abre ToolsHub |

Os comandos `plugin` são do host, não executáveis da distribuição; não participam de pipelines ou substituições Bash. A remoção/instalação de APK é confirmada pelo Android e o estado pode ser conferido com `plugin list`. Packs não expõem automaticamente comandos CLI; `run` abre a ferramenta registrada. Logs não são uma captura do logcat do processo externo.

## API para desenvolvedores externos

Declare uma Activity exportada com ação `PluginContracts.ACTION_TERMINAL_COMMAND` e categoria DEFAULT. Meta-dados: `PLUGIN_ID`, `TERMINAL_COMMANDS` (lista CSV dos comandos), `CONTRACT_VERSION` (=1). Os nomes completos estão em `modules/plugin-sdk/.../PluginContracts.java`.

Dependências opcionais em `TERMINAL_DEPENDENCIES`: CSV `com.exemplo.dependencia@12` (versionCode mínimo). A execução recusa dependências ausentes/incompatíveis; não instala automaticamente dependências externas. A dependência deve estar visível para o PackageManager. Android gerencia dependências de sistema e os packs continuam usando o contrato de versão original. Não foi implementado um resolvedor transitivo universal nem um repositório novo.

A Activity recebe `EXTRA_TERMINAL_COMMAND` e `EXTRA_TERMINAL_ARGS` (array de strings); retorna `RESULT_OK` ou `RESULT_CANCELED` e `EXTRA_MESSAGE` (texto limitado no host). Nunca execute código arbitrário recebido via Intent. O sample `TerminalActivity` demonstra `uppercase`, transformando os argumentos no próprio processo do APK.

## Validação efetivamente executada

* `tools/test-terminal-host.sh`: 30 verificações aprovadas contra Bash real em Debian 13. O teste de `less` foi ignorado pois não está instalado neste host. Teste de `apt` verifica execução e versão, não instalação de pacotes.
* Análise sintática de 20 arquivos Java modificados/adicionados via compilador JDK 21: aprovada (não é compilação Android ou validação de símbolos Android).
* Tentativa de inicializar Gradle: bloqueada por `UnknownHostException: services.gradle.org`; o SDK/NDK Android não está disponível. Não houve APK compilado, testes em dispositivo ou verificação de instalação real de plugins neste ambiente.

Resultados brutos em `docs/test-results/`. O requisito de aceitação final em Android permanece aberto; não considerar a aplicação validada para produção antes dos testes abaixo.

## Validação Android pendente (aparelho/emulador de teste)

Use JDK, SDK e NDK conforme `BUILD-ANDRUID.md`, um dispositivo de teste, internet para rootfs e catálogo e a variante isolada `com.shark.xfilemanager.editorregression`. Não remova o app de produção.

```sh
./gradlew :app:assembleFullDebug :app:assembleFullDebugAndroidTest :samples:plugin-sample:assembleDebug :packs:pack-math:assembleDebug -PeditorRegressionBuild
adb install -r app/build/outputs/apk/full/debug/app-full-debug.apk
adb install -r app/build/outputs/apk/androidTest/full/debug/app-full-debug-androidTest.apk
adb install -r modules/samples/plugin-sample/build/outputs/apk/debug/plugin-sample-debug.apk
adb shell run-as com.shark.xfilemanager.editorregression mkdir -p files
adb shell -T 'run-as com.shark.xfilemanager.editorregression sh -c "cat > files/pack-math-fixture.apk"' < modules/packs/pack-math/build/outputs/apk/debug/pack-math-debug.apk
adb shell am instrument -w -e class io.github.abdurazaaqmohammed.plugins.packs.PackLifecycleInstrumentedTest com.shark.xfilemanager.editorregression.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class io.github.abdurazaaqmohammed.plugins.ipc.TerminalPluginInstrumentedTest com.shark.xfilemanager.editorregression.test/androidx.test.runner.AndroidJUnitRunner
```

Confira os nomes dos APKs e do runner com `adb shell pm list instrumentation` caso a toolchain altere os nomes. O primeiro teste instala um APK local do Math Pack no carregador real, desativa, verifica persistência, reativa e remove; o segundo descobre o sample instalado, concede consentimento, executa `uppercase` via Activity real e verifica o retorno, desativa e revoga. Ambos foram adicionados, mas NÃO executados nesta entrega.

Depois, abra o terminal e teste os comandos básicos, `xfm-setup`, TAB, setas, `clear`, fechar/reabrir e reiniciar a sessão. Teste `plugin list`, `plugin info com.example.mpextsample`, `plugin enable com.example.mpextsample`, `plugin permission com.example.mpextsample allow`, `plugin run com.example.mpextsample uppercase 'hello world'` (resultado `HELLO WORLD`), `plugin disable`, `plugin remove` e confira o estado após confirmar no Android. A execução desses testes completos é necessária para confirmar compatibilidade no dispositivo.
