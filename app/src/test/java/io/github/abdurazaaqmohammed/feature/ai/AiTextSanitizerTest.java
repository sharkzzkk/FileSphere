package io.github.abdurazaaqmohammed.feature.ai;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class AiTextSanitizerTest {
    @Test public void preservesAsciiArtSpacingAndUnicodeDrawingCharacters() {
        String art = "  /\\_/\\  \n ┌──────┐\n │ ████ │\n └──────┘\n⣤⠛⠛⠛⣤";
        assertEquals(art, AiTextSanitizer.normalize(art));
    }

    @Test public void stripsAnsiColorCodesWithoutChangingContent() {
        assertEquals("green text", AiTextSanitizer.normalize("\u001b[32mgreen text\u001b[0m"));
    }

    @Test public void stripsOscWindowAndTitleSequences() {
        assertEquals("visible", AiTextSanitizer.normalize("\u001b]0;hidden title\u0007visible"));
    }

    @Test public void normalizesLineEndingsAndNonBreakingSpaces() {
        assertEquals("one two\nthree", AiTextSanitizer.normalize("one\u00a0two\r\nthree"));
    }
}
