# Assistente de código IA

## Organização do projeto

Este repositório é um projeto Android multi-módulo Gradle. O código-fonte fica em `src/` **dentro de cada módulo** (`app/src/main`, `modules/sdk/src/main`, `modules/plugin-sdk/src/main`). Mover tudo para um `src/` único na raiz quebraria os source sets, dependências, plugins e builds. Bibliotecas, amostras e código de terceiros permanecem nos próprios módulos, junto com seus avisos e licenças.

A implementação da feature está em `app/src/main/java/io/github/abdurazaaqmohammed/feature/ai/`:

- `AiProvider`: provedores OpenRouter, Groq, Cloudflare Workers AI, Anthropic e endpoint OpenAI-compatible personalizado.
- `AiChatClient`: chamadas HTTP e adaptação das APIs OpenAI Chat Completions e Anthropic Messages.
- `AiCodeAgent`: agente de código com ferramentas e limite de iterações.
- `AiCredentialStore`: criptografia AES-GCM com chave do Android Keystore.
- `AiAssistantActivity`: configuração, conversa e aprovações.
- `AiDebianCommandRunner`: execução de comandos aprovados no Debian/PRoot.

## Configuração e uso

No Terminal Debian, configure o provedor uma vez:

```sh
ai setup
```

Escolha provedor, chave API, modelo e salve. Depois, use `cd` até o projeto e envie a tarefa:

```sh
cd /root/meu-projeto
ai "analise o projeto e corrija os erros no módulo de login"
```

`ai` herda o diretório atual do terminal, abre o agente e envia o pedido automaticamente. Quando termina, mostra a resposta na saída do terminal. O comando é reconhecido pelo terminal do app; não é um executável instalado no `PATH` do Debian e não funciona dentro de scripts ou comandos encadeados como `cd pasta && ai ...`. Execute `cd` e `ai` em linhas separadas. `ai help` mostra a sintaxe.

Se ainda não houver configuração, `ai "pedido"` abre a tela para preencher provedor e credenciais; depois toque em **Salvar configuração** e **Enviar ao agente**. O botão **Assistente de código IA** também abre o agente no diretório atual.

Para Cloudflare Workers AI, substitua `{account_id}` na URL base. Informe o ID de modelo habilitado para sua conta. Os nomes e a disponibilidade de modelos são definidos por cada provedor.

## Ferramentas, privacidade e segurança

O agente pode listar arquivos, ler arquivos UTF-8 de até 256 KiB, criar ou substituir arquivos de até 512 KiB e executar comandos. Os caminhos de leitura/gravação são canonizados e limitados à pasta atual. Cada gravação e comando exige confirmação. Comandos rodam no Debian/PRoot da sessão, têm timeout de 60 segundos e saída limitada. Cada tarefa usa no máximo oito ciclos de ferramentas.

PRoot não concede root ao Android e não é um sandbox de segurança. O terminal monta `/storage` e `/sdcard` quando disponíveis; um comando aprovado pode acessar esses caminhos e outros recursos montados, dentro das permissões do app. Revise os comandos antes de aprová-los. O agente não executa comandos silenciosamente.

O prompt e o conteúdo de arquivos lidos são enviados ao provedor selecionado. Não inclua dados privados ou segredos sem necessidade. O histórico fica apenas na memória da atividade. As chaves são cifradas por provedor com Android Keystore e ficam em preferências privadas; apagar dados ou reinstalar o app pode remover as credenciais.

## Compatibilidade e limites

OpenRouter, Groq, Cloudflare Workers AI e endpoints compatíveis usam Chat Completions com function calling. Anthropic usa Messages e `tool_use`. As respostas não são transmitidas em streaming. Este agente é uma implementação inicial inspirada no fluxo do OpenCode/Claude Code; ainda não tem MCP, diffs visuais, permissões granulares, histórico persistente, retomada de sessão ou catálogo automático de modelos.
