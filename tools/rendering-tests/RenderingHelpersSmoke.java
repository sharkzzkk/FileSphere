package io.github.abdurazaaqmohammed.tools;

import io.github.abdurazaaqmohammed.feature.ai.AiTextSanitizer;
import io.github.abdurazaaqmohammed.ui.editor.HexAsciiFormatter;

public final class RenderingHelpersSmoke {
    public static void main(String[] args) {
        String art = "  /\\_/\\  \n ┌──────┐\n │ ████ │\n └──────┘\n⣤⠛⠛⠛⣤";
        check(art.equals(AiTextSanitizer.normalize(art)), "Unicode/ASCII artwork must be preserved exactly");
        check("green text".equals(AiTextSanitizer.normalize("\u001b[32mgreen text\u001b[0m")),
                "ANSI color controls should be removed without losing content");
        check("visible".equals(AiTextSanitizer.normalize("\u001b]0;hidden title\u0007visible")),
                "ANSI OSC title controls should be stripped");
        check("one two\nthree".equals(AiTextSanitizer.normalize("one\u00a0two\r\nthree")),
                "line endings and non-breaking spaces should be normalized");
        check("AB      ".equals(HexAsciiFormatter.formatRow(new int[]{65, 66, -1, -1})),
                "missing bytes must render as blank columns");
        check("...A... ".equals(HexAsciiFormatter.formatRow(new int[]{0, 9, 31, 65, 127, 128, 255, -2})),
                "non-printable bytes must render as dots");
        check("Hello!  ".equals(HexAsciiFormatter.formatRow(new int[]{72, 101, 108, 108, 111, 33, 32, 32})),
                "printable ASCII must be preserved");
        System.out.println("PASS AI art preservation and ANSI cleanup");
        System.out.println("PASS hexadecimal ASCII column handles printable, control and missing bytes");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
