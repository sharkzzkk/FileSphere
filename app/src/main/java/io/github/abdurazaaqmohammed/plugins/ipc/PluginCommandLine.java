package io.github.abdurazaaqmohammed.plugins.ipc;

import java.util.ArrayList;
import java.util.List;

/** Parser for host-only plugin commands; does not evaluate shell substitutions. */
public final class PluginCommandLine {
    private PluginCommandLine() {}
    public static List<String> parse(String line) {
        if (line.length() > 8192) throw new IllegalArgumentException("Command too long");
        List<String> out = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean escaped = false, started = false;
        for (char c : line.toCharArray()) {
            if (escaped) { token.append(c); escaped = false; started = true; continue; }
            if (c == '\\' && quote != '\'') { escaped = true; started = true; continue; }
            if (quote != 0) { if (c == quote) quote = 0; else token.append(c); continue; }
            if (c == '\'' || c == '"') { quote = c; started = true; continue; }
            if (Character.isWhitespace(c)) {
                if (started) { out.add(token.toString()); token.setLength(0); started = false; }
            } else { token.append(c); started = true; }
        }
        if (quote != 0 || escaped) throw new IllegalArgumentException("Unclosed quote or escape");
        if (started) out.add(token.toString());
        if (out.size() > 128) throw new IllegalArgumentException("Too many arguments");
        return out;
    }
}
