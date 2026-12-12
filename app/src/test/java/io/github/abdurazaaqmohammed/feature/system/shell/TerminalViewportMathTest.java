package io.github.abdurazaaqmohammed.feature.system.shell;

/** Standalone checks: javac + java, no Android/JUnit dependency. */
public final class TerminalViewportMathTest {
    private static void equal(int expected, int actual, String rule) {
        if (expected != actual) throw new AssertionError(rule + ": expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) {
        equal(320, TerminalViewportMath.bottomInset(24, 320, true), "IME/nav must not add");
        equal(24, TerminalViewportMath.bottomInset(24, 0, true), "early IME keeps navigation safety");
        equal(24, TerminalViewportMath.bottomInset(24, 320, false), "closed keyboard ignores stale IME height");
        equal(0, TerminalViewportMath.bottomInset(0, 0, false), "gesture-free viewport has no blank reserve");
        equal(720, TerminalViewportMath.scrollTarget(false, 720, 1800), "incoming output preserves reading offset");
        equal(720, TerminalViewportMath.scrollTarget(false, 720, 1450), "keyboard opening preserves reading offset");
        equal(720, TerminalViewportMath.scrollTarget(false, 720, 2000), "keyboard closing preserves reading offset");
        equal(1300, TerminalViewportMath.scrollTarget(false, 1300, 2400), "reflow anchor survives font change");
        equal(480, TerminalViewportMath.scrollTarget(false, 480, 1400), "rotation anchor does not reset to top");
        equal(2000, TerminalViewportMath.scrollTarget(true, 720, 2000), "follow mode follows final line");
        equal(600, TerminalViewportMath.scrollTarget(false, 720, 600), "short transcript clamps to end");
        equal(0, TerminalViewportMath.scrollTarget(false, -1, 600), "negative offsets clamp safely");
        System.out.println("12 viewport policy checks passed");
    }
}
