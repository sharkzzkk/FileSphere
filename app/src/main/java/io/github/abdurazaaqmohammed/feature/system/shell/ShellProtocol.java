package io.github.abdurazaaqmohammed.feature.system.shell;

/** Line-oriented transport for a persistent Bash session hosted by a pseudo-terminal. */
final class ShellProtocol {
    private ShellProtocol() {}

    static String quote(String value) {
        if (value == null) return "''";
        return "'" + value.replace("'", "'\\''") + "'";
    }

    static String frame(String command, String marker) {
        // Regular commands cannot consume the next protocol frame from shell stdin.
        // Run in an `if` condition so a user-enabled `errexit` cannot kill the shell
        // before the status marker. Bash preserves the command status for either branch.
        String eval = "eval " + quote(command) + " </dev/null";
        return "if " + eval + "; then " + marker + "; else " + marker + "; fi";
    }

    /**
     * Long-running or stdin-driven programs need the real PTY so Ctrl+C, arrow keys
     * and interactive prompts work without a special {@code tty} prefix.
     */
    static boolean requiresInteractive(String command) {
        if (command == null) return false;
        String[] segments = command.toLowerCase(java.util.Locale.ROOT).split("&&|\\|\\||[;|]");
        for (String raw : segments) {
            String segment = raw.trim();
            while (segment.startsWith("env ")) segment = segment.substring(4).trim();
            while (segment.startsWith("sudo ")) segment = segment.substring(5).trim();
            // npm/npx/node are almost always better in PTY (prompts, Ctrl+C, spinners, long-running scripts)
            if (segment.matches("^(?:exec\\s+)?npm\\b.*$")) return true;
            if (segment.matches("^(?:exec\\s+)?(?:node|nodejs)\\b.*$")) return true;
            if (segment.matches("^(?:exec\\s+)?npx\\b.*$")) return true;
            if (segment.matches("^(?:exec\\s+)?(?:pnpm|yarn|bun)\\b.*$")) return true;
            // Follow-mode / live logs never exit on their own.
            if (segment.matches("^bot\\s+logs?\\s+.*(?:^|\\s)(?:-f|--follow)(?:\\s.*)?$")) return true;
            if (segment.matches("^(?:exec\\s+)?(?:tail|journalctl|docker\\s+logs|kubectl\\s+logs)\\b.*(?:^|\\s)(?:-f|--follow)(?:\\s.*)?$")) return true;
            // REPLs and full-screen tools.
            if (segment.matches("^(?:exec\\s+)?(?:python3?|ipython|bpython)(?:\\s+-i|\\s*$|\\s+-)")) return true;
            if (segment.matches("^(?:exec\\s+)?(?:python3?|ipython)\\s+-i\\b.*$")) return true;
            if (segment.matches("^(?:exec\\s+)?(?:less|more|man|vim?|nvim|nano|emacs|top|htop|btop|watch|ssh|mosh|mysql|psql|sqlite3|redis-cli|mongo(?:sh)?|ftp|sftp|gdb|lldb)\\b.*$")) return true;
        }
        return false;
    }

    static String interactiveFrame(String command, String marker) {
        // Interactive commands use the PTY descriptor so stdin and terminal signals reach the
        // foreground process. The status marker is emitted only after that process exits.
        // Protect evaluation and marker emission from a user-enabled `errexit`.
        String eval = "eval " + quote(command);
        return "stty echo 2>/dev/null || true; "
                + "if " + eval + "; then xfm_status=0; else xfm_status=$?; fi; "
                + "stty -echo 2>/dev/null || true; "
                + "if (exit $xfm_status); then " + marker + "; else " + marker + "; fi";
    }

    /**
     * Hold back a trailing partial match of {@code prefix} so a status marker split across
     * two reads is never shown as ordinary output.
     */
    static int safeOutputLength(String buffered, String prefix) {
        if (buffered == null || buffered.isEmpty()) return 0;
        if (prefix == null || prefix.isEmpty()) return buffered.length();
        int max = Math.min(buffered.length(), prefix.length() - 1);
        for (int n = max; n > 0; n--) {
            if (buffered.regionMatches(buffered.length() - n, prefix, 0, n)) {
                return buffered.length() - n;
            }
        }
        return buffered.length();
    }
}
