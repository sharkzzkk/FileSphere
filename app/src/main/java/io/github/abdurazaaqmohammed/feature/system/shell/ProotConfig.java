package io.github.abdurazaaqmohammed.feature.system.shell;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.Locale;

/**
 * Runtime switches for the bundled PRoot process.
 *
 * <p>Android's app seccomp policy can deny guest {@code linkat()} operations with
 * EPERM even when the rootfs is on private storage. The PRoot {@code --link2symlink}
 * extension emulates hard links with symlinks. Its bundled implementation serializes
 * host-side bookkeeping to avoid races with concurrent npm cache writes, so automatic
 * mode enables it by default. It can still be explicitly disabled for diagnostics.
 */
final class ProotConfig {
    /** Guest path of the configuration file (inside the rootfs). */
    static final String GUEST_PATH = "/etc/xfm-proot.conf";

    private static final String KEY_LINK2SYMLINK = "link2symlink";
    private static final String KEY_NO_SECCOMP = "no-seccomp";

    private final String link2symlink;
    private final boolean noSeccomp;

    private ProotConfig(String link2symlink, boolean noSeccomp) {
        this.link2symlink = link2symlink;
        this.noSeccomp = noSeccomp;
    }

    /** Reads the configuration stored in the rootfs; missing file means "auto". */
    static ProotConfig load(File rootfs) {
        String mode = "auto";
        boolean seccompOff = false;
        File file = guestFile(rootfs);
        if (file.isFile()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    int separator = trimmed.indexOf('=');
                    if (separator <= 0) continue;
                    String key = trimmed.substring(0, separator).trim().toLowerCase(Locale.ROOT);
                    String value = trimmed.substring(separator + 1).trim().toLowerCase(Locale.ROOT);
                    if (KEY_LINK2SYMLINK.equals(key)) {
                        mode = ("on".equals(value) || "off".equals(value)) ? value : "auto";
                    } else if (KEY_NO_SECCOMP.equals(key)) {
                        seccompOff = "1".equals(value) || "on".equals(value) || "true".equals(value);
                    }
                }
            } catch (IOException ignored) {
                // Unreadable configuration keeps the safe defaults.
            }
        }
        return new ProotConfig(mode, seccompOff);
    }

    /** Writes a single key into the guest configuration file. */
    static void save(File rootfs, String key, String value) throws IOException {
        File file = guestFile(rootfs);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Could not create the PRoot configuration directory");
        }
        StringBuilder content = new StringBuilder();
        if (file.isFile()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith(key + "=")) continue;
                    if (!trimmed.isEmpty()) content.append(line).append('\n');
                }
            }
        }
        content.append(key).append('=').append(value).append('\n');
        try (PrintWriter writer = new PrintWriter(file, "UTF-8")) {
            writer.print(content);
        }
    }

    private static File guestFile(File rootfs) {
        return new File(rootfs, GUEST_PATH.substring(1));
    }

    /**
     * Decides whether the {@code --link2symlink} extension must be loaded.
     *
     * <p>"on" and "off" are explicit overrides. "auto" enables the extension
     * because Android's app sandbox may reject guest hard-link syscalls even on
     * a filesystem that otherwise supports hard links.
     */
    boolean useLink2Symlink(File rootfs) {
        if ("on".equals(link2symlink)) return true;
        if ("off".equals(link2symlink)) return false;
        return true;
    }

    /** True when the PRoot seccomp fast path must be disabled (ptrace fallback). */
    boolean noSeccomp() {
        return noSeccomp;
    }

    String link2symlinkMode() {
        return link2symlink;
    }

    /** Human readable summary used by the terminal diagnostics. */
    String describe(File rootfs) {
        return "link2symlink=" + link2symlink
                + " (efetivo: " + (useLink2Symlink(rootfs) ? "on" : "off") + ")"
                + ", no-seccomp=" + (noSeccomp ? "on" : "off");
    }
}
