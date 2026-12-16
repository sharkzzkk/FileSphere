package io.github.abdurazaaqmohammed.ui.editor;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class HexAsciiFormatterTest {
    @Test public void printableAsciiIsPreserved() {
        assertEquals("Hello!  ", HexAsciiFormatter.formatRow(new int[]{72, 101, 108, 108, 111, 33, 32, 32}));
    }

    @Test public void controlAndHighBytesUseDots() {
        assertEquals("...A... ", HexAsciiFormatter.formatRow(new int[]{0, 9, 31, 65, 127, 128, 255, -2}));
    }

    @Test public void missingTailBytesAreSpacesNotDots() {
        assertEquals("AB      ", HexAsciiFormatter.formatRow(new int[]{65, 66, -1, -1}));
    }

    @Test public void nullRowIsRenderedAsEmptyColumns() {
        assertEquals("        ", HexAsciiFormatter.formatRow(null));
    }
}
