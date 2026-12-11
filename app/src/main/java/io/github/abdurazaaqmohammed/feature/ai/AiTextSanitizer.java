package io.github.abdurazaaqmohammed.feature.ai;

/** Normalizes line endings and strips terminal control sequences without damaging artwork. */
public final class AiTextSanitizer {
    private AiTextSanitizer() { }

    public static String normalize(String value) {
        if (value == null || value.isEmpty()) return "";
        String text = value.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00a0', ' ').replace('\u2007', ' ').replace('\u202f', ' ').replace('\u3000', ' ');
        text = text.replaceAll("\\u001B\\[[0-?]*[ -/]*[@-~]", "");
        text = text.replaceAll("\\u001B\\][^\\u0007]*(?:\\u0007|\\u001B\\\\)", "");
        return text;
    }
}
