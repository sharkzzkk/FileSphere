package io.github.abdurazaaqmohammed.feature.system.shell;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Completion of simple shell words; quoted/compound syntax is left to Bash. */
final class TerminalCompletion {
    record Word(int start, String prefix, boolean command) {}
    static Word word(String line, int cursor) {
        String before = line.substring(0, cursor);
        if (before.matches("(?s).*[\"'\\\\].*")) return null;
        int start = cursor;
        while (start > 0 && !Character.isWhitespace(line.charAt(start - 1))
                && ";|&".indexOf(line.charAt(start - 1)) < 0) start--;
        String leading = line.substring(0, start).trim();
        boolean command = leading.isEmpty() || ";|&".indexOf(leading.charAt(leading.length()-1)) >= 0;
        return new Word(start, line.substring(start, cursor), command);
    }
    static String commonPrefix(List<String> items) {
        if (items.isEmpty()) return "";
        String prefix = items.get(0);
        for (String item : items) {
            while (!item.startsWith(prefix)) prefix = prefix.substring(0, prefix.length() - 1);
        }
        return prefix;
    }
    static List<String> sorted(List<String> values) {
        List<String> result = new ArrayList<>(new LinkedHashSet<>(values));
        Collections.sort(result);
        return result;
    }
    static String escape(String word) {
        return word.replaceAll("([^a-zA-Z0-9_./~+-])", "\\\\$1");
    }
}
