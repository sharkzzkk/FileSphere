package io.github.abdurazaaqmohammed.feature.system.shell;

/** Android-independent viewport policy, shared with the regression checks. */
final class TerminalViewportMath {
    private TerminalViewportMath() { }

    static int bottomInset(int navigation, int keyboard, boolean keyboardVisible) {
        return Math.max(0, keyboardVisible ? Math.max(navigation, keyboard) : navigation);
    }

    static int scrollTarget(boolean following, int anchor, int maximum) {
        int safeMaximum = Math.max(0, maximum);
        return following ? safeMaximum : Math.max(0, Math.min(anchor, safeMaximum));
    }
}
