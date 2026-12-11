package io.github.abdurazaaqmohammed.feature.ai;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Provider presets. OpenAI-compatible endpoints also allow arbitrary custom gateways. */
public final class AiProvider {
    public final String id, label, baseUrl;
    public final boolean anthropic;

    private AiProvider(String id, String label, String baseUrl, boolean anthropic) {
        this.id = id; this.label = label; this.baseUrl = baseUrl; this.anthropic = anthropic;
    }

    public static final List<AiProvider> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new AiProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", false),
            new AiProvider("groq", "Groq", "https://api.groq.com/openai/v1", false),
            new AiProvider("cloudflare", "Cloudflare Workers AI", "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1", false),
            new AiProvider("openai", "OpenAI compatible", "https://api.openai.com/v1", false),
            new AiProvider("anthropic", "Anthropic (Claude API)", "https://api.anthropic.com", true),
            new AiProvider("custom", "OpenAI compatível personalizado", "", false)
    ));

    public static AiProvider byId(String id) {
        for (AiProvider provider : PRESETS) if (provider.id.equals(id)) return provider;
        return PRESETS.get(0);
    }
}
