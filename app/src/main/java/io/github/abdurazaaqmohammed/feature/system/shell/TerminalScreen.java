package io.github.abdurazaaqmohammed.feature.system.shell;

import java.util.ArrayList;
import java.util.Arrays;

/** Minimal line-based VT emulator: overwrite, cursor movement, erase and SGR colours. Pure Java. */
final class TerminalScreen {
    static final int MAX_LINES = 2000;
    private static final int MAX_COLUMNS = 4000;

    static final class Line {
        final StringBuilder text = new StringBuilder();
        int[] fg = new int[16];
        int[] bg = new int[16];
        boolean[] bold = new boolean[16];

        void put(int column, char ch, int foreground, int background, boolean isBold) {
            while (text.length() < column) put(text.length(), ' ', 0, 0, false);
            if (column >= fg.length) {
                int size = Math.max(column + 1, fg.length * 2);
                fg = Arrays.copyOf(fg, size);
                bg = Arrays.copyOf(bg, size);
                bold = Arrays.copyOf(bold, size);
            }
            if (column == text.length()) text.append(ch); else text.setCharAt(column, ch);
            fg[column] = foreground;
            bg[column] = background;
            bold[column] = isBold;
        }
    }

    final ArrayList<Line> lines = new ArrayList<>();
    private int row;
    private int column;
    private int foreground;
    private int background;
    private boolean bold;
    private String pending = "";

    TerminalScreen() { clear(); }

    void clear() {
        lines.clear();
        lines.add(new Line());
        row = 0;
        column = 0;
    }

    void reset() {
        clear();
        pending = "";
        foreground = 0;
        background = 0;
        bold = false;
    }

    void write(String chunk) {
        String value = pending + chunk;
        pending = "";
        int i = 0;
        while (i < value.length()) {
            char ch = value.charAt(i);
            if (ch == '\u001b') {
                int next = escape(value, i);
                if (next < 0) {
                    // Incomplete sequence: wait for the next chunk (bounded, never printed).
                    if (value.length() - i < 4096) pending = value.substring(i);
                    return;
                }
                i = next;
                continue;
            }
            if (ch == '\n') newLine();
            else if (ch == '\r') column = 0;
            else if (ch == '\b') column = Math.max(0, column - 1);
            else if (ch == '\t') {
                // Tabs move to the next stop; they do not erase existing cells.
                column = Math.min(MAX_COLUMNS, (column / 8 + 1) * 8);
            } else if (ch >= 0x20 && ch != 0x7f) print(ch);
            i++;
        }
    }

    private void print(char ch) {
        if (column >= MAX_COLUMNS) newLine();
        lines.get(row).put(column++, ch, foreground, background, bold);
    }

    private void newLine() {
        row++;
        column = 0;
        if (row >= lines.size()) lines.add(new Line());
        if (lines.size() > MAX_LINES) {
            int excess = lines.size() - MAX_LINES * 4 / 5;
            lines.subList(0, excess).clear();
            row = Math.max(0, row - excess);
        }
    }

    /** Returns the index after the sequence, or -1 if it is not complete yet. */
    private int escape(String value, int start) {
        if (start + 1 >= value.length()) return -1;
        char kind = value.charAt(start + 1);
        if (kind == '[') {
            for (int i = start + 2; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c >= '@' && c <= '~') {
                    csi(value.substring(start + 2, i), c);
                    return i + 1;
                }
            }
            return -1;
        }
        if (kind == ']' || kind == 'P' || kind == '_' || kind == '^') {
            for (int i = start + 2; i < value.length(); i++) {
                if (value.charAt(i) == '\u0007') return i + 1;
                if (value.charAt(i) == '\u001b' && i + 1 < value.length() && value.charAt(i + 1) == '\\') return i + 2;
            }
            return -1;
        }
        // Charset selection such as ESC ( B (emitted by tput sgr0) is three characters.
        if (kind == '(' || kind == ')' || kind == '#' || kind == '%') {
            return start + 2 < value.length() ? start + 3 : -1;
        }
        return start + 2;
    }

    private void csi(String parameters, char command) {
        if (!parameters.isEmpty() && "?<=>".indexOf(parameters.charAt(0)) >= 0) return;
        if (command == 'm') { sgr(parameters); return; }
        String[] parts = parameters.split(";", -1);
        int first = number(parts[0]);
        int count = Math.max(1, first);
        Line line = lines.get(row);
        switch (command) {
            case 'A' -> row = Math.max(0, row - count);
            case 'B' -> row = Math.min(lines.size() - 1, row + count);
            case 'C' -> column = Math.min(MAX_COLUMNS, column + Math.min(count, MAX_COLUMNS));
            case 'D' -> column = Math.max(0, column - count);
            case 'E' -> { row = Math.min(lines.size() - 1, row + count); column = 0; }
            case 'F' -> { row = Math.max(0, row - count); column = 0; }
            case 'G' -> column = Math.min(MAX_COLUMNS, count - 1);
            case 'H', 'f' -> {
                // No fixed screen grid: only "home" has a safe meaning in a scrolling transcript.
                column = parts.length > 1 ? Math.min(MAX_COLUMNS, Math.max(1, number(parts[1])) - 1) : 0;
            }
            case 'K' -> {
                if (first == 0 && column < line.text.length()) line.text.setLength(column);
                else if (first == 2) line.text.setLength(0);
                else if (first == 1) {
                    for (int i = 0; i <= column && i < line.text.length(); i++) line.put(i, ' ', 0, 0, false);
                }
            }
            case 'J' -> {
                if (first >= 2) clear();
                else if (first == 0) {
                    if (column < line.text.length()) line.text.setLength(column);
                    lines.subList(row + 1, lines.size()).clear();
                }
            }
            default -> { }
        }
    }

    private static int number(String value) {
        if (value.isEmpty()) return 0;
        try { return Math.max(0, Integer.parseInt(value)); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private void sgr(String parameters) {
        String[] values = parameters.split("[;:]", -1);
        for (int i = 0; i < values.length; i++) {
            int code = number(values[i]);
            if (code == 0) { foreground = 0; background = 0; bold = false; }
            else if (code == 1) bold = true;
            else if (code == 22) bold = false;
            else if (code == 39) foreground = 0;
            else if (code == 49) background = 0;
            else if (code >= 30 && code <= 37) foreground = palette(code - 30);
            else if (code >= 90 && code <= 97) foreground = palette(code - 90 + 8);
            else if (code >= 40 && code <= 47) background = palette(code - 40);
            else if (code >= 100 && code <= 107) background = palette(code - 100 + 8);
            else if ((code == 38 || code == 48) && i + 2 < values.length) {
                int color;
                if (number(values[i + 1]) == 5) {
                    color = color256(number(values[i + 2]));
                    i += 2;
                } else if (number(values[i + 1]) == 2 && i + 4 < values.length) {
                    color = rgb(number(values[i + 2]), number(values[i + 3]), number(values[i + 4]));
                    i += 4;
                } else continue;
                if (code == 38) foreground = color; else background = color;
            }
        }
    }

    /** Termux default ANSI colours (terminal-emulator TerminalColors). */
    private static final int[] PALETTE = {
            0xFF000000, 0xFFCD0000, 0xFF00CD00, 0xFFCDCD00, 0xFF6495ED, 0xFFCD00CD, 0xFF00CDCD, 0xFFE5E5E5,
            0xFF7F7F7F, 0xFFFF0000, 0xFF00FF00, 0xFFFFFF00, 0xFF5C5CFF, 0xFFFF00FF, 0xFF00FFFF, 0xFFFFFFFF};

    private static int palette(int index) { return PALETTE[index]; }

    private static int rgb(int red, int green, int blue) {
        return 0xFF000000 | Math.min(255, red) << 16 | Math.min(255, green) << 8 | Math.min(255, blue);
    }

    private static int color256(int index) {
        int value = Math.min(255, index);
        if (value < 16) return palette(value);
        if (value >= 232) {
            int gray = 8 + (value - 232) * 10;
            return rgb(gray, gray, gray);
        }
        int cube = value - 16;
        return rgb(level(cube / 36), level(cube / 6 % 6), level(cube % 6));
    }

    private static int level(int step) { return step == 0 ? 0 : 55 + step * 40; }
}
