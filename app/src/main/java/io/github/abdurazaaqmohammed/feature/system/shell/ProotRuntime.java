package io.github.abdurazaaqmohammed.feature.system.shell;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.text.TextUtils;
import android.system.Os;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Installs the Android PRoot executable bundled with the APK and builds a Debian shell process. */
public final class ProotRuntime {
    private static final String ASSET_DIR = "proot-android";
    private static final String RUNTIME_DIR = "proot-runtime";
    private static final String READY_FILE = ".proot-ready";
    private static final int BUFFER_SIZE = 32 * 1024;

    private ProotRuntime() { }

    public static File getRuntimeRoot(Context context) {
        return new File(context.getFilesDir(), RUNTIME_DIR);
    }

    public static void ensureInstalled(Context context) throws IOException {
        File runtime = getRuntimeRoot(context);
        File proot = new File(runtime, "root/bin/proot");
        File loader = new File(runtime, "root/libexec/proot/loader");
        File ready = new File(runtime, READY_FILE);
        String abi = assetAbi();
        String runtimeId = abi + ":" + expectedAssetSha256(context, abi);
        if (ready.isFile() && proot.isFile() && loader.isFile() && proot.canExecute()) {
            String installedId;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(ready), StandardCharsets.UTF_8))) {
                installedId = reader.readLine();
            }
            if (runtimeId.equals(installedId)) return;
        }

        File staging = new File(context.getFilesDir(), RUNTIME_DIR + ".staging");
        deleteRecursively(staging);
        if (!staging.mkdirs() && !staging.isDirectory()) {
            throw new IOException("Could not create PRoot staging directory");
        }

        String assetName = ASSET_DIR + "/" + abi + ".tgz";
        File archive = new File(context.getCacheDir(), "proot-" + abi + ".tgz");
        try (InputStream asset = context.getAssets().open(assetName);
             FileOutputStream out = new FileOutputStream(archive)) {
            copy(asset, out);
        } catch (IOException missingAsset) {
            deleteRecursively(staging);
            throw new IOException("No bundled PRoot runtime for ABI " + abi, missingAsset);
        }

        try {
            verifyAsset(context, abi, archive);
            extractPackage(archive, staging);
            File stagedProot = new File(staging, "root/bin/proot");
            File stagedLoader = new File(staging, "root/libexec/proot/loader");
            if (!stagedProot.isFile() || !stagedLoader.isFile()) {
                throw new IOException("The bundled PRoot archive is incomplete");
            }
            stagedProot.setExecutable(true, false);
            stagedLoader.setExecutable(true, false);
            Os.chmod(stagedProot.getAbsolutePath(), 0755);
            Os.chmod(stagedLoader.getAbsolutePath(), 0755);
            File marker = new File(staging, READY_FILE);
            try (FileOutputStream markerOut = new FileOutputStream(marker)) {
                markerOut.write(runtimeId.getBytes(StandardCharsets.UTF_8));
                markerOut.write('\n');
                markerOut.flush();
                markerOut.getFD().sync();
            }

            deleteRecursively(runtime);
            if (!staging.renameTo(runtime)) throw new IOException("Could not install PRoot runtime");
        } catch (Exception failure) {
            deleteRecursively(staging);
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("Could not extract the PRoot runtime", failure);
        } finally {
            // This archive is an APK asset copy, not the installed runtime.
            //noinspection ResultOfMethodCallIgnored
            archive.delete();
        }
    }

    /** Creates the persistent Bash process used by command completion and one-shot helpers. */
    public static ProcessBuilder createBashProcessBuilder(Context context, File rootfs,
                                                           String guestWorkingDirectory) throws IOException {
        ProcessBuilder builder = createBaseProcessBuilder(context, rootfs, guestWorkingDirectory);
        builder.command().add("/bin/bash");
        builder.command().add("--noprofile");
        builder.command().add("--norc");
        return builder;
    }

    /**
     * Creates a Bash session hosted by util-linux script(1). The script process allocates a real
     * pseudo-terminal inside Debian while Java continues to own its input/output streams.
     */
    public static ProcessBuilder createPtyShellProcessBuilder(Context context, File rootfs,
                                                               String guestWorkingDirectory) throws IOException {
        if (rootfs == null || !new File(rootfs, "usr/bin/script").isFile()) {
            throw new IOException("Debian util-linux script(1) is not installed");
        }
        ProcessBuilder builder = createBaseProcessBuilder(context, rootfs, guestWorkingDirectory);
        builder.command().add("/usr/bin/script");
        builder.command().add("-q");
        builder.command().add("-f");
        builder.command().add("-c");
        builder.command().add("stty rows 24 cols 80 -echo; exec /bin/bash --noprofile --norc --noediting -i");
        builder.command().add("/dev/null");
        builder.environment().put("TERM", "xterm-256color");
        builder.environment().put("COLORTERM", "truecolor");
        // The app draws the current-directory prompt after the transcript. Keep the PTY shell
        // prompt empty so a second prompt is not printed into the output stream.
        builder.environment().put("PS1", "");
        return builder;
    }

    /** Backwards-compatible alias for the basic Bash process. */
    public static ProcessBuilder createShellProcessBuilder(Context context, File rootfs,
                                                            String guestWorkingDirectory) throws IOException {
        return createBashProcessBuilder(context, rootfs, guestWorkingDirectory);
    }

    private static ProcessBuilder createBaseProcessBuilder(Context context, File rootfs,
                                                            String guestWorkingDirectory) throws IOException {
        ensureInstalled(context);
        if (rootfs == null || !rootfs.isDirectory()) throw new IOException("Debian rootfs is not installed");
        DebianRootfsManager.ensureServicePolicy(context);
        String guestCwd = normalizeGuestPath(guestWorkingDirectory);
        File runtime = getRuntimeRoot(context);
        File proot = new File(runtime, "root/bin/proot");
        File loader = new File(runtime, "root/libexec/proot/loader");
        if (!proot.canExecute() || !loader.isFile()) throw new IOException("PRoot executable is unavailable");

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("-r");
        args.add(rootfs.getAbsolutePath());
        args.add("-0");
        args.add("-b"); args.add("/dev");
        args.add("-b"); args.add("/proc");
        args.add("-b"); args.add("/sys");
        if (new File("/storage").isDirectory()) {
            args.add("-b"); args.add("/storage");
        }
        if (new File("/sdcard").exists()) {
            args.add("-b"); args.add("/sdcard");
        }
        // Android's app seccomp policy may deny linkat() in guest processes even when
        // the rootfs is on private storage. The patched --link2symlink extension
        // emulates these hard links and serializes its host-side bookkeeping, which
        // keeps dpkg backups working without reintroducing npm cacache races.
        ProotConfig prootConfig = ProotConfig.load(rootfs);
        boolean link2symlink = prootConfig.useLink2Symlink(rootfs);
        if (link2symlink) args.add("--link2symlink");
        args.add("-w"); args.add(guestCwd);

        ProcessBuilder builder = new ProcessBuilder(args);
        builder.directory(context.getFilesDir());
        builder.redirectErrorStream(true);
        builder.environment().put("HOME", "/root");
        builder.environment().put("USER", "root");
        builder.environment().put("LOGNAME", "root");
        builder.environment().put("SHELL", "/bin/bash");
        builder.environment().put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        builder.environment().remove("BASH_ENV");
        builder.environment().remove("ENV");
        // Host-side Android/Termux preloads, libraries and audit hooks are not valid inside
        // the Debian guest. In particular, libtermux-exec would rewrite exec paths or reject
        // Linux binaries; inherited LD_LIBRARY_PATH can shadow Debian's own libraries.
        builder.environment().remove("LD_PRELOAD");
        builder.environment().remove("LD_LIBRARY_PATH");
        builder.environment().remove("LD_AUDIT");
        builder.environment().remove("LD_PROFILE");
        builder.environment().remove("LD_DEBUG");
        builder.environment().remove("LD_SHOW_AUXV");
        builder.environment().put("TERM", "xterm-256color");
        builder.environment().put("PAGER", "cat");
        builder.environment().put("DEBIAN_FRONTEND", "noninteractive");
        builder.environment().put("SYSTEMD_OFFLINE", "1");
        builder.environment().put("SYSTEMD_IGNORE_CHROOT", "1");
        builder.environment().put("LANG", "C.UTF-8");
        builder.environment().put("LC_ALL", "C.UTF-8");
        builder.environment().put("TMPDIR", "/tmp");
        // PRoot keeps the scratch space of its path translation in PROOT_TMP_DIR. It
        // has to survive the whole session: Android is free to delete the cache
        // directory at any moment and a vanished scratch space breaks translation
        // (ENOENT on paths that exist).
        File prootTmp = new File(context.getFilesDir(), "proot-tmp");
        builder.environment().put("PROOT_TMP_DIR", prootTmp.getAbsolutePath());
        builder.environment().put("PROOT_LOADER", loader.getAbsolutePath());
        File loader32 = new File(runtime, "root/libexec/proot/loader32");
        if (loader32.isFile()) builder.environment().put("PROOT_LOADER_32", loader32.getAbsolutePath());
        builder.environment().put("USER_ID", Integer.toString(Process.myUid()));
        if (!prootTmp.isDirectory() && !prootTmp.mkdirs() && !prootTmp.isDirectory()) {
            throw new IOException("Could not create PRoot temporary directory");
        }
        if (link2symlink) {
            // Fake hard links are materialized in this directory. Keeping it in
            // app-private storage avoids polluting the guest and survives reboots.
            File l2s = new File(context.getFilesDir(), "proot-l2s");
            if (!l2s.isDirectory() && !l2s.mkdirs() && !l2s.isDirectory()) {
                throw new IOException("Could not create the PRoot link2symlink directory");
            }
            builder.environment().put("PROOT_L2S_DIR", l2s.getAbsolutePath());
        }
        if (prootConfig.noSeccomp()) {
            // Diagnostic fallback: forces the slower ptrace translation path.
            builder.environment().put("PROOT_NO_SECCOMP", "1");
        }
        return builder;
    }

    public static String normalizeGuestPath(String path) {
        if (path == null || path.trim().isEmpty()) return "/root";
        String normalized = path;
        if (!normalized.startsWith("/")) normalized = "/root/" + normalized;
        while (normalized.contains("//")) normalized = normalized.replace("//", "/");
        if (normalized.indexOf('\n') >= 0 || normalized.indexOf('\r') >= 0 || normalized.indexOf('\u0000') >= 0) {
            return "/root";
        }
        return normalized;
    }

    private static String assetAbi() throws IOException {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null || abis.length == 0) throw new IOException("Android did not report a supported ABI");
        for (String abi : abis) {
            if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)
                    || "x86_64".equals(abi) || "x86".equals(abi)) return abi;
        }
        throw new IOException("No PRoot runtime for device ABI " + TextUtils.join(", ", abis));
    }

    private static void verifyAsset(Context context, String abi, File archive) throws Exception {
        String expected = expectedAssetSha256(context, abi);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[BUFFER_SIZE];
        try (InputStream in = new FileInputStream(archive)) {
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        StringBuilder actual = new StringBuilder(64);
        for (byte value : digest.digest()) actual.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        if (!expected.contentEquals(actual)) throw new IOException("Bundled PRoot checksum mismatch");
    }

    private static String expectedAssetSha256(Context context, String abi) throws IOException {
        String expected = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open(ASSET_DIR + "/SHA256SUMS"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2 && (abi + ".tgz").equals(parts[parts.length - 1])) {
                    expected = parts[0].toLowerCase(Locale.ROOT);
                    break;
                }
            }
        }
        if (expected == null) throw new IOException("No checksum for PRoot ABI " + abi);
        return expected;
    }

    private static void extractPackage(File archive, File targetRoot) throws IOException {
        String canonicalRoot = targetRoot.getCanonicalPath() + File.separator;
        try (InputStream file = new FileInputStream(archive);
             GzipCompressorInputStream gzip = new GzipCompressorInputStream(file);
             TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            byte[] buffer = new byte[BUFFER_SIZE];
            while ((entry = tar.getNextTarEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("../") || name.equals("..")) {
                    throw new IOException("Unsafe path in PRoot archive");
                }
                File dest = new File(targetRoot, name).getCanonicalFile();
                if (!dest.getPath().startsWith(canonicalRoot)) throw new IOException("Unsafe PRoot archive path");
                if (entry.isDirectory()) {
                    if (!dest.isDirectory() && !dest.mkdirs() && !dest.isDirectory()) {
                        throw new IOException("Could not create PRoot directory");
                    }
                    continue;
                }
                File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    throw new IOException("Could not create PRoot parent directory");
                }
                if (entry.isSymbolicLink()) {
                    // The shipped archive contains no symlinks; reject rather than
                    // let an unexpected link redirect subsequent writes.
                    throw new IOException("Unexpected symlink in PRoot archive");
                }
                if (entry.isLink()) {
                    throw new IOException("Unexpected hard link in PRoot archive");
                }
                if (!entry.isFile()) continue;
                try (FileOutputStream out = new FileOutputStream(dest)) {
                    int read;
                    while ((read = tar.read(buffer)) != -1) out.write(buffer, 0, read);
                }
                int mode = entry.getMode() & 0777;
                if (mode != 0) {
                    try { Os.chmod(dest.getAbsolutePath(), mode); }
                    catch (Exception ignored) { dest.setExecutable((mode & 0111) != 0, false); }
                }
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("Could not unpack PRoot archive", failure);
        }
    }

    private static void copy(InputStream in, FileOutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        out.flush();
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
