package io.github.abdurazaaqmohammed.feature.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Bounded coding-agent loop. All file operations stay under the selected workspace. */
final class AiCodeAgent {
    interface Output { void append(String text); boolean confirm(String title, String details); }
    interface CommandRunner { String run(String command) throws Exception; }
    private static final int MAX_ROUNDS = 8;
    private final File root;
    private final AiProvider provider;
    private final String url, key, model;
    private final Output output;
    private final CommandRunner commandRunner;
    private final String workspaceLabel;

    AiCodeAgent(File root, AiProvider provider, String url, String key, String model, Output output) throws IOException {
        this(root, provider, url, key, model, output, null);
    }

    AiCodeAgent(File root, AiProvider provider, String url, String key, String model, Output output,
                CommandRunner commandRunner) throws IOException {
        this(root, provider, url, key, model, output, commandRunner, root.getAbsolutePath());
    }

    AiCodeAgent(File root, AiProvider provider, String url, String key, String model, Output output,
                CommandRunner commandRunner, String workspaceLabel) throws IOException {
        this.root = root.getCanonicalFile();
        if (!this.root.isDirectory() && !this.root.mkdirs()) throw new IOException("Não foi possível criar workspace");
        this.provider = provider; this.url = url; this.key = key; this.model = model;
        this.output = output; this.commandRunner = commandRunner;
        this.workspaceLabel = workspaceLabel == null || workspaceLabel.isEmpty() ? this.root.getAbsolutePath() : workspaceLabel;
    }

    void run(String prompt) throws Exception {
        JSONArray messages = new JSONArray().put(new JSONObject().put("role", "system").put("content",
                "Você é um agente de programação dentro de um gerenciador de arquivos Android. Trabalhe apenas no workspace informado. " +
                "Inspecione arquivos antes de alterá-los. Explique as mudanças propostas. Não afirme sucesso sem confirmação da ferramenta. " +
                "Peça confirmação para gravações e comandos shell; não tente contornar uma recusa. " +
                "Quando criar arte, diagramas ou banners ASCII, use somente caracteres ASCII imprimíveis (códigos 32 a 126), " +
                "sem Braille, emojis, blocos Unicode, espaços não separáveis ou caracteres de largura dupla. " +
                "Coloque a arte em um bloco de código, preserve espaços à esquerda e mantenha cada linha com no máximo 80 colunas. " +
                "Workspace: " + workspaceLabel));
        messages.put(new JSONObject().put("role", "user").put("content", prompt));
        JSONArray tools = AiChatClient.tools();
        for (int round = 0; round < MAX_ROUNDS; round++) {
            JSONObject result = AiChatClient.complete(provider, url, key, model, messages, tools);
            if (provider.anthropic) {
                JSONArray content = result.optJSONArray("content");
                if (content == null) throw new IOException("Resposta Anthropic sem conteúdo");
                boolean hadTools = false;
                for (int i = 0; i < content.length(); i++) {
                    JSONObject block = content.optJSONObject(i); if (block == null) continue;
                    if ("text".equals(block.optString("type"))) output.append(block.optString("text") + "\n");
                    if ("tool_use".equals(block.optString("type"))) hadTools = true;
                }
                if (!hadTools) return;
                messages.put(new JSONObject().put("role", "assistant").put("content", content));
                JSONArray toolResults = new JSONArray();
                for (int i = 0; i < content.length(); i++) {
                    JSONObject block = content.optJSONObject(i);
                    if (block != null && "tool_use".equals(block.optString("type"))) {
                        String value = invoke(block.optString("name"), block.optJSONObject("input"));
                        toolResults.put(new JSONObject().put("type", "tool_result").put("tool_use_id", block.optString("id")).put("content", value));
                    }
                }
                messages.put(new JSONObject().put("role", "user").put("content", toolResults));
            } else {
                JSONArray choices = result.optJSONArray("choices");
                JSONObject message = choices == null || choices.length() == 0 ? null : choices.optJSONObject(0).optJSONObject("message");
                if (message == null) throw new IOException("Resposta OpenAI-compatible inválida");
                String text = message.optString("content", ""); if (!text.isEmpty() && !"null".equals(text)) output.append(text + "\n");
                JSONArray calls = message.optJSONArray("tool_calls");
                if (calls == null || calls.length() == 0) return;
                messages.put(new JSONObject().put("role", "assistant").put("content", message.opt("content")).put("tool_calls", calls));
                for (int i = 0; i < calls.length(); i++) {
                    JSONObject call = calls.getJSONObject(i), fn = call.getJSONObject("function");
                    JSONObject args = new JSONObject(fn.optString("arguments", "{}"));
                    String value = invoke(fn.optString("name"), args);
                    messages.put(new JSONObject().put("role", "tool").put("tool_call_id", call.optString("id")).put("content", value));
                }
            }
        }
        output.append("\nLimite de 8 ciclos de ferramentas atingido. Envie outra mensagem para continuar.\n");
    }

    private String invoke(String name, JSONObject args) throws Exception {
        if (args == null) args = new JSONObject();
        switch (name) {
            case "list_files": return list(resolve(args.optString("path", ".")));
            case "read_file": return read(resolve(args.optString("path", "")));
            case "write_file": {
                File file = resolve(args.optString("path", "")); String content = args.optString("content", "");
                if (content.getBytes(StandardCharsets.UTF_8).length > 512 * 1024) return "Recusado: conteúdo acima de 512 KB.";
                String operation = file.exists() ? "SUBSTITUIR ARQUIVO EXISTENTE" : "Criar arquivo";
                if (!output.confirm("Permitir gravação?", operation + "\n" + file.getAbsolutePath() + " (" + content.length() + " caracteres)")) return "Gravação recusada pelo usuário.";
                File parent = file.getParentFile(); if (parent != null && !parent.exists() && !parent.mkdirs()) return "Falha ao criar diretório pai.";
                try (FileOutputStream stream = new FileOutputStream(file)) { stream.write(content.getBytes(StandardCharsets.UTF_8)); }
                return "Arquivo gravado: " + file.getAbsolutePath();
            }
            case "run_command": {
                String command = args.optString("command", "");
                if (command.trim().isEmpty()) return "Comando vazio.";
                if (!output.confirm("Permitir comando shell?", command + "\n\nDiretório: " + root.getAbsolutePath())) return "Execução recusada pelo usuário.";
                if (commandRunner != null) return commandRunner.run(command);
                Process process = new ProcessBuilder("/system/bin/sh", "-c", command).directory(root).redirectErrorStream(true).start();
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                Thread reader = new Thread(() -> { try (java.io.InputStream in = process.getInputStream()) { byte[] b = new byte[2048]; int n; while ((n = in.read(b)) != -1) { int remaining = 65536 - bytes.size(); if (remaining > 0) bytes.write(b, 0, Math.min(n, remaining)); } } catch (IOException ignored) { } });
                reader.start(); boolean done = process.waitFor(60, TimeUnit.SECONDS);
                if (!done) { process.destroyForcibly(); return "Comando encerrado: excedeu limite de 60 segundos."; }
                reader.join(2000);
                return "exit=" + process.exitValue() + "\n" + bytes.toString("UTF-8");
            }
            default: return "Ferramenta desconhecida: " + name;
        }
    }

    private File resolve(String path) throws IOException {
        File f = new File(path);
        if (!f.isAbsolute()) f = new File(root, path);
        File canonical = f.getCanonicalFile();
        if (!canonical.equals(root) && !canonical.getPath().startsWith(root.getPath() + File.separator)) throw new IOException("Caminho fora do workspace bloqueado: " + path);
        return canonical;
    }

    private String list(File dir) throws IOException {
        if (!dir.isDirectory()) return "Não é um diretório: " + dir.getPath();
        File[] files = dir.listFiles(); if (files == null) return "Diretório sem acesso.";
        StringBuilder out = new StringBuilder(); int count = 0;
        for (File file : files) { if (++count > 300) { out.append("\n... lista truncada"); break; } out.append(file.isDirectory() ? "[dir] " : "[file] ").append(file.getName()).append('\n'); }
        return out.toString();
    }

    private String read(File file) throws IOException {
        if (!file.isFile()) return "Arquivo inexistente: " + file.getPath();
        if (file.length() > 256 * 1024) return "Arquivo acima do limite de leitura de 256 KB.";
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int n; while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }
}
