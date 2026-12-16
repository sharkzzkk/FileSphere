package io.github.abdurazaaqmohammed.feature.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Synchronous, non-streaming adapters for Anthropic Messages and OpenAI Chat Completions APIs. */
final class AiChatClient {
    private AiChatClient() { }

    static JSONObject complete(AiProvider provider, String baseUrl, String apiKey, String model,
                               JSONArray messages, JSONArray tools) throws IOException, JSONException {
        boolean anthropic = provider.anthropic;
        String endpoint = normalize(baseUrl);
        JSONObject body = new JSONObject();
        if (anthropic) {
            endpoint += "/v1/messages";
            JSONArray conversation = new JSONArray();
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.getJSONObject(i);
                if ("system".equals(message.optString("role"))) body.put("system", message.optString("content"));
                else conversation.put(message);
            }
            body.put("model", model).put("max_tokens", 4096).put("messages", conversation).put("tools", anthropicTools(tools));
        } else {
            endpoint += "/chat/completions";
            body.put("model", model).put("messages", messages).put("tools", openAiTools(tools))
                    .put("tool_choice", "auto").put("temperature", 0.2);
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(90000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("Accept", "application/json");
        if (anthropic) {
            connection.setRequestProperty("x-api-key", apiKey);
            connection.setRequestProperty("anthropic-version", "2023-06-01");
        } else connection.setRequestProperty("Authorization", "Bearer " + apiKey);
        try {
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String response = read(stream);
            if (status < 200 || status >= 300) throw new IOException("HTTP " + status + ": " + response);
            return new JSONObject(response);
        } finally { connection.disconnect(); }
    }

    private static JSONArray anthropicTools(JSONArray tools) throws JSONException {
        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject fn = tools.getJSONObject(i).getJSONObject("function");
            result.put(new JSONObject().put("name", fn.getString("name")).put("description", fn.getString("description")).put("input_schema", fn.getJSONObject("parameters")));
        }
        return result;
    }

    private static JSONArray openAiTools(JSONArray tools) throws JSONException {
        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(new JSONObject().put("type", "function").put("function", tools.getJSONObject(i).getJSONObject("function")));
        return result;
    }

    static JSONArray tools() throws JSONException {
        JSONArray tools = new JSONArray();
        tools.put(openAiTool("list_files", "List files in the selected workspace", "{\"path\":{\"type\":\"string\"}}"));
        tools.put(openAiTool("read_file", "Read a UTF-8 file (maximum 256 KB)", "{\"path\":{\"type\":\"string\"}}"));
        tools.put(openAiTool("write_file", "Create or replace a UTF-8 file; ask the user before writing", "{\"path\":{\"type\":\"string\"},\"content\":{\"type\":\"string\"}}"));
        tools.put(openAiTool("run_command", "Run a shell command in the workspace; ask the user before execution", "{\"command\":{\"type\":\"string\"}}"));
        // Anthropic tool schema has the same name/description/input_schema contract.
        return tools;
    }

    private static JSONObject openAiTool(String name, String description, String properties) throws JSONException {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", new JSONObject(properties));
        JSONArray required = new JSONArray();
        if (name.equals("write_file")) { required.put("path"); required.put("content"); }
        else if (name.equals("run_command")) required.put("command");
        else required.put("path");
        schema.put("required", required).put("additionalProperties", false);
        return new JSONObject().put("name", name).put("description", description).put("input_schema", schema)
                .put("type", "function").put("function", new JSONObject().put("name", name)
                        .put("description", description).put("parameters", schema));
    }

    private static String normalize(String url) {
        String result = url == null ? "" : url.trim().replaceAll("/+$", "");
        if (result.isEmpty()) throw new IllegalArgumentException("URL do provedor vazia");
        return result;
    }

    private static String read(InputStream input) throws IOException {
        if (input == null) return "";
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) { out.write(buffer, 0, n); if (out.size() > 2 * 1024 * 1024) throw new IOException("Resposta do provedor excede 2 MB"); }
            return out.toString("UTF-8");
        }
    }
}
