package io.github.abdurazaaqmohammed.ui.editor;

/** Formats the printable ASCII side of one eight-byte hex-editor row. */
public final class HexAsciiFormatter {
    public static final int ROW_WIDTH = 8;

    private HexAsciiFormatter() { }

    public static String formatRow(int[] values) {
        StringBuilder result = new StringBuilder(ROW_WIDTH);
        for (int i = 0; i < ROW_WIDTH; i++) {
            int value = values != null && i < values.length ? values[i] : -1;
            if (value < 0) result.append(' ');
            else if (value >= 0x20 && value <= 0x7e) result.append((char) value);
            else result.append('.');
        }
        return result.toString();
    }
}
