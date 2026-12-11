package io.github.abdurazaaqmohammed.feature.system.shell;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import okhttp3.OkHttpClient;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Installs an app-private Debian Trixie root filesystem from Docker Hub. */
public final class DebianRootfsManager {
    private static final String REPOSITORY = "library/debian";
    private static final String TAG = "trixie-slim";
    private static final String MARKER = ".mp-debian-rootfs-installed";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MAX_SYMLINKS = 40;
    private static final String MANIFEST_ACCEPT =
            "application/vnd.oci.image.index.v1+json, "
                    + "application/vnd.docker.distribution.manifest.list.v2+json, "
                    + "application/vnd.oci.image.manifest.v1+json, "
                    + "application/vnd.docker.distribution.manifest.v2+json";

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build();

    private DebianRootfsManager() { }

    public interface ProgressListener {
        void onProgress(String message);
    }

    public static final class CancellationToken {
        private volatile boolean cancelled;
        private volatile Call activeCall;

        public void cancel() {
            cancelled = true;
            Call call = activeCall;
            if (call != null) call.cancel();
        }

        private void check() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Debian environment installation cancelled");
            }
        }

        private void startCall(Call call) throws InterruptedIOException {
            check();
            activeCall = call;
            if (cancelled) {
                call.cancel();
                check();
            }
        }

        private void finishCall(Call call) {
            if (activeCall == call) activeCall = null;
        }
    }

    /** Returns the final rootfs directory (whether or not it has been installed). */
    public static File getRootfsDir(Context context) {
        return new File(new File(new File(context.getApplicationContext().getFilesDir(), "linux"),
                "debian"), "rootfs");
    }

    public static boolean isInstalled(Context context) {
        File root = getRootfsDir(context);
        File marker = new File(root, MARKER);
        if (!root.isDirectory() || !new File(root, "bin/bash").isFile()
                || !new File(root, "etc/os-release").isFile()) return false;
        try {
            android.system.StructStat stat = Os.lstat(marker.getAbsolutePath());
            return OsConstants.S_ISREG(stat.st_mode) && marker.length() > 0;
        } catch (ErrnoException ignored) {
            return false;
        }
    }

    /**
     * Debian packages must not start daemons inside the app's PRoot guest.
     * Keeping this policy in the guest also fixes already-installed rootfs
     * images before a later apt/dpkg invocation (not only fresh installs).
     */
    public static void ensureServicePolicy(Context context) throws IOException {
        File root = getRootfsDir(context.getApplicationContext());
        if (!root.isDirectory()) return;
        byte[] policy = "#!/bin/sh\nexit 101\n".getBytes(StandardCharsets.UTF_8);
        writeGuestFile(root, "/usr/sbin/policy-rc.d", policy, 0755);
    }

    /** Downloads and installs the selected Docker Hub image if no valid install marker exists. */
    public static synchronized void installIfNeeded(Context context, ProgressListener progress)
            throws Exception {
        installIfNeeded(context, progress, new CancellationToken());
    }

    public static synchronized void installIfNeeded(Context context, ProgressListener progress,
                                                     CancellationToken cancellation) throws Exception {
        Context app = context.getApplicationContext();
        cancellation.check();
        if (isInstalled(app)) {
            notifyProgress(progress, "Debian Trixie rootfs is already installed.");
            return;
        }

        File base = getRootfsDir(app).getParentFile();
        if (!base.isDirectory() && !base.mkdirs()) {
            throw new IOException("Could not create private Debian storage directory");
        }
        File rootfs = getRootfsDir(app);
        File staging = new File(base, "rootfs.staging");
        File work = new File(base, "download-work");
        deleteTree(staging);
        deleteTree(work);
        if (!staging.mkdirs()) throw new IOException("Could not create rootfs staging directory");
        if (!work.mkdirs()) throw new IOException("Could not create temporary download directory");

        boolean success = false;
        try {
            cancellation.check();
            notifyProgress(progress, "Requesting Docker Hub pull authorization…");
            String token = requestRegistryToken(cancellation);
            ManifestTarget target = selectManifest(token, cancellation);
            notifyProgress(progress, "Selected Debian image for " + target.archDescription + ".");
            JsonObject image = fetchManifest(token, target.digest, cancellation);
            JsonArray layers = image.getAsJsonArray("layers");
            if (layers == null || layers.size() == 0) {
                throw new IOException("Docker Hub returned an image with no filesystem layers");
            }

            List<DirectoryMode> directoryModes = new ArrayList<>();
            int layerNumber = 0;
            for (JsonElement item : layers) {
                cancellation.check();
                layerNumber++;
                JsonObject descriptor = item.getAsJsonObject();
                String digest = requiredString(descriptor, "digest");
                long size = descriptor.has("size") ? descriptor.get("size").getAsLong() : -1L;
                String mediaType = descriptor.has("mediaType")
                        ? descriptor.get("mediaType").getAsString() : "";
                notifyProgress(progress, "Downloading Debian layer " + layerNumber + "/"
                        + layers.size() + (size > 0 ? " (" + humanSize(size) + ")…" : "…"));
                File blob = new File(work, "layer-" + layerNumber + ".blob");
                downloadAndVerifyBlob(token, digest, size, blob, progress,
                        layerNumber, layers.size(), cancellation);
                notifyProgress(progress, "Applying Debian layer " + layerNumber + "/"
                        + layers.size() + "…");
                applyLayer(staging, blob, mediaType, directoryModes, cancellation);
                if (!blob.delete()) blob.deleteOnExit();
            }

            writeResolverIfAvailable(app, staging, progress);
            cancellation.check();
            writePkgShim(staging);
            ensureServicePolicyForRoot(staging);
            writeGuestFile(staging, "/" + MARKER,
                    ("docker.io/" + REPOSITORY + ":" + TAG + "\n").getBytes(StandardCharsets.UTF_8), 0600);
            applyDirectoryModes(staging, directoryModes);

            cancellation.check();
            notifyProgress(progress, "Publishing the completed Debian rootfs…");
            deleteTree(rootfs);
            if (!staging.renameTo(rootfs)) {
                throw new IOException("Could not atomically publish the installed rootfs");
            }
            success = true;
            notifyProgress(progress, "Debian Trixie rootfs installation complete.");
        } finally {
            deleteTree(work);
            if (!success) deleteTree(staging);
        }
    }

    /**
     * Maps an absolute Linux guest path to a contained app-private file. Existing guest symlinks
     * are interpreted relative to the guest root (not the Android host root).
     */
    public static File mapGuestPath(Context context, String guestPath) throws IOException {
        if (guestPath == null || !guestPath.startsWith("/")) {
            throw new IOException("Guest path must be absolute");
        }
        return resolveGuestPath(getRootfsDir(context), guestPath);
    }

    private static String requestRegistryToken(CancellationToken cancellation) throws IOException {
        String scope = encode("repository:" + REPOSITORY + ":pull");
        String url = "https://auth.docker.io/token?service=registry.docker.io&scope=" + scope;
        JsonObject response = getJson(url, null, null, cancellation);
        String token = optionalString(response, "token");
        if (token == null || token.isEmpty()) token = optionalString(response, "access_token");
        if (token == null || token.isEmpty()) throw new IOException("Docker Hub did not return a pull token");
        return token;
    }

    private static ManifestTarget selectManifest(String token, CancellationToken cancellation) throws IOException {
        JsonObject manifest = getJson("https://registry-1.docker.io/v2/" + REPOSITORY
                + "/manifests/" + TAG, "Bearer " + token, MANIFEST_ACCEPT, cancellation);
        JsonArray manifests = manifest.has("manifests") ? manifest.getAsJsonArray("manifests") : null;
        if (manifests == null) {
            return new ManifestTarget(TAG, currentPlatformDescription());
        }

        List<String> preferredAbis = Build.SUPPORTED_ABIS == null
                ? Collections.<String>emptyList() : Arrays.asList(Build.SUPPORTED_ABIS);
        for (String abi : preferredAbis) {
            Platform wanted = platformForAbi(abi);
            if (wanted == null) continue;
            for (JsonElement item : manifests) {
                JsonObject descriptor = item.getAsJsonObject();
                JsonObject platform = descriptor.has("platform")
                        ? descriptor.getAsJsonObject("platform") : null;
                if (platform == null) continue;
                if (!"linux".equals(stringOrEmpty(platform, "os"))) continue;
                if (!wanted.architecture.equals(stringOrEmpty(platform, "architecture"))) continue;
                String variant = stringOrEmpty(platform, "variant");
                if (wanted.variant != null && !wanted.variant.equals(variant)) continue;
                return new ManifestTarget(requiredString(descriptor, "digest"), wanted.description);
            }
        }
        throw new IOException("Docker Hub has no Linux manifest matching this device ABI");
    }

    private static String currentPlatformDescription() throws IOException {
        if (Build.SUPPORTED_ABIS != null) {
            for (String abi : Build.SUPPORTED_ABIS) {
                Platform p = platformForAbi(abi);
                if (p != null) return p.description;
            }
        }
        throw new IOException("Unsupported device CPU architecture");
    }

    private static Platform platformForAbi(String abi) {
        if ("arm64-v8a".equals(abi)) return new Platform("arm64", null, "arm64");
        if ("armeabi-v7a".equals(abi)) return new Platform("arm", "v7", "arm/v7");
        if ("x86_64".equals(abi)) return new Platform("amd64", null, "amd64");
        if ("x86".equals(abi)) return new Platform("386", null, "386");
        return null;
    }

    private static JsonObject fetchManifest(String token, String digest,
                                           CancellationToken cancellation) throws IOException {
        JsonObject result = getJson("https://registry-1.docker.io/v2/" + REPOSITORY
                + "/manifests/" + encodePathPart(digest), "Bearer " + token,
                MANIFEST_ACCEPT, cancellation);
        if (!result.has("layers")) throw new IOException("Docker Hub returned an invalid image manifest");
        return result;
    }

    private static JsonObject getJson(String url, String authorization, String accept,
                                      CancellationToken cancellation)
            throws IOException {
        Request.Builder builder = new Request.Builder().url(url).get();
        if (authorization != null) builder.header("Authorization", authorization);
        if (accept != null) builder.header("Accept", accept);
        Call call = HTTP.newCall(builder.build());
        cancellation.startCall(call);
        try (Response response = call.execute()) {
            cancellation.check();
            if (!response.isSuccessful()) {
                throw new IOException("Registry request failed (HTTP " + response.code() + "): " + url);
            }
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Registry returned an empty response");
            return JsonParser.parseString(body.string()).getAsJsonObject();
        } catch (IllegalStateException | com.google.gson.JsonSyntaxException e) {
            throw new IOException("Registry returned invalid JSON", e);
        } finally {
            cancellation.finishCall(call);
        }
    }

    /** Retries transient registry/network/digest failures without touching other layers. */
    private static void downloadAndVerifyBlob(String token, String digest, long expectedSize,
                                              File output, ProgressListener progress,
                                              int layerNumber, int layerCount,
                                              CancellationToken cancellation) throws IOException {
        if (!digest.matches("sha256:[0-9a-fA-F]{64}")) {
            throw new IOException("Unsupported image layer digest: " + digest);
        }
        IOException lastFailure = null;
        final int maxAttempts = 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            cancellation.check();
            try {
                downloadAndVerifyBlobOnce(token, digest, expectedSize, output, progress,
                        layerNumber, layerCount, cancellation);
                return;
            } catch (IOException failure) {
                lastFailure = failure;
                cancellation.check(); // Preserve explicit cancellation, not a network retry.
                if (attempt >= maxAttempts) throw failure;
                notifyProgress(progress, "Retrying Debian layer " + layerNumber + "/" + layerCount
                        + " (attempt " + (attempt + 1) + "/" + maxAttempts + ")…");
                try { Thread.sleep(250L * attempt); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    InterruptedIOException cancelled = new InterruptedIOException(
                            "Debian environment installation cancelled");
                    cancelled.initCause(interrupted);
                    throw cancelled;
                }
                cancellation.check();
            }
        }
        throw lastFailure == null ? new IOException("Debian layer download failed") : lastFailure;
    }

    private static void downloadAndVerifyBlobOnce(String token, String digest, long expectedSize,
                                                  File output, ProgressListener progress,
                                                  int layerNumber, int layerCount,
                                                  CancellationToken cancellation) throws IOException {
        if (!digest.matches("sha256:[0-9a-fA-F]{64}")) {
            throw new IOException("Unsupported image layer digest: " + digest);
        }
        String url = "https://registry-1.docker.io/v2/" + REPOSITORY
                + "/blobs/" + encodePathPart(digest);
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + token).get().build();
        MessageDigest sha = newSha256();
        long written = 0;
        long lastProgressBytes = 0;
        Call call = HTTP.newCall(request);
        cancellation.startCall(call);
        try (Response response = call.execute()) {
            cancellation.check();
            if (!response.isSuccessful()) {
                throw new IOException("Layer download failed (HTTP " + response.code() + ")");
            }
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Registry returned an empty layer");
            try (InputStream in = body.byteStream(); OutputStream out = new BufferedOutputStream(
                    new FileOutputStream(output))) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    cancellation.check();
                    out.write(buffer, 0, count);
                    sha.update(buffer, 0, count);
                    written += count;
                    if (expectedSize > 0 && (written - lastProgressBytes >= 4L * 1024 * 1024
                            || written == expectedSize)) {
                        notifyProgress(progress, "Downloading Debian layer " + layerNumber + "/"
                                + layerCount + " (" + humanSize(written) + " / "
                                + humanSize(expectedSize) + ")…");
                        lastProgressBytes = written;
                    }
                }
            }
        } finally {
            cancellation.finishCall(call);
        }
        cancellation.check();
        String actual = "sha256:" + hex(sha.digest());
        if (!actual.equalsIgnoreCase(digest)) {
            throw new IOException("Downloaded layer SHA-256 did not match its descriptor");
        }
        if (expectedSize >= 0 && written != expectedSize) {
            throw new IOException("Downloaded layer size did not match its descriptor");
        }
    }

    private static void applyLayer(File root, File blob, String mediaType,
                                   List<DirectoryMode> directoryModes,
                                   CancellationToken cancellation) throws IOException {
        List<Whiteout> whiteouts = new ArrayList<>();
        scanWhiteouts(root, blob, mediaType, whiteouts, cancellation);
        for (Whiteout whiteout : whiteouts) {
            cancellation.check();
            applyWhiteout(root, whiteout);
        }

        List<HardLink> hardLinks = new ArrayList<>();
        try (TarArchiveInputStream tar = openTar(blob, mediaType)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                cancellation.check();
                String entryName = entry.getName();
                if (entryName == null || entryName.indexOf('\0') >= 0) {
                    throw new IOException("Invalid tar entry path");
                }
                String guestPath = normalizeTarPath(entryName);
                if (guestPath == null || "/".equals(guestPath) || isWhiteoutPath(guestPath)) continue;
                if (entry.isCharacterDevice() || entry.isBlockDevice() || entry.isFIFO()) {
                    continue;
                }
                if (entry.isDirectory()) {
                    File dir = ensureGuestDirectory(root, guestPath);
                    directoryModes.add(new DirectoryMode(guestPath, entry.getMode() & 0777));
                } else if (entry.isSymbolicLink()) {
                    File dest = destinationForEntry(root, guestPath);
                    removeLeaf(dest);
                    String linkTarget = entry.getLinkName();
                    if (linkTarget == null || linkTarget.indexOf('\0') >= 0) {
                        throw new IOException("Invalid symlink target in rootfs layer");
                    }
                    Os.symlink(linkTarget, dest.getAbsolutePath());
                } else if (entry.isLink()) {
                    destinationForEntry(root, guestPath);
                    String target = normalizeTarPath(entry.getLinkName());
                    if (target == null) throw new IOException("Invalid hard-link target in rootfs layer");
                    hardLinks.add(new HardLink(guestPath, target, entry.getMode() & 0777));
                } else if (entry.isFile()) {
                    File dest = destinationForEntry(root, guestPath);
                    removeLeaf(dest);
                    ensureParentDirectory(root, guestPath);
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                        copy(tar, out, cancellation);
                    }
                    Os.chmod(dest.getAbsolutePath(), entry.getMode() & 0777);
                }
            }
        } catch (ErrnoException e) {
            throw new IOException("Could not apply Debian filesystem layer", e);
        }

        for (HardLink link : hardLinks) createHardLink(root, link);
    }

    private static void applyDirectoryModes(File root, List<DirectoryMode> directoryModes)
            throws IOException {
        List<DirectoryMode> effectiveModes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = directoryModes.size() - 1; i >= 0; i--) {
            DirectoryMode mode = directoryModes.get(i);
            if (seen.add(mode.guestPath)) effectiveModes.add(mode);
        }
        Collections.sort(effectiveModes, (left, right) -> Integer.compare(
                componentCount(right.guestPath), componentCount(left.guestPath)));
        for (DirectoryMode mode : effectiveModes) {
            try {
                File dir = resolveGuestPath(root, mode.guestPath);
                if (isDirectoryNoFollow(dir)) Os.chmod(dir.getAbsolutePath(), mode.mode);
            } catch (ErrnoException e) {
                throw new IOException("Could not restore rootfs directory permissions", e);
            }
        }
    }

    private static int componentCount(String path) {
        int count = 0;
        for (int i = 0; i < path.length(); i++) if (path.charAt(i) == '/') count++;
        return count;
    }

    private static void scanWhiteouts(File root, File blob, String mediaType,
                                      List<Whiteout> whiteouts,
                                      CancellationToken cancellation) throws IOException {
        try (TarArchiveInputStream tar = openTar(blob, mediaType)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                cancellation.check();
                String guest = normalizeTarPath(entry.getName());
                if (guest == null) continue;
                String leaf = leafName(guest);
                if (".wh..wh..opq".equals(leaf)) {
                    String parent = parentPath(guest);
                    whiteouts.add(new Whiteout(parent, null, true));
                } else if (leaf.startsWith(".wh.") && leaf.length() > 4) {
                    String targetName = leaf.substring(4);
                    String target = "/" + targetName;
                    String parent = parentPath(guest);
                    if (!"/".equals(parent)) target = parent + "/" + targetName;
                    whiteouts.add(new Whiteout(parent, target, false));
                }
            }
        }
    }

    private static void applyWhiteout(File root, Whiteout whiteout) throws IOException {
        if (whiteout.opaque) {
            File directory = resolveGuestPath(root, whiteout.parent);
            if (!isDirectoryNoFollow(directory)) return;
            File[] children = directory.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        } else {
            deleteGuestLeaf(root, whiteout.target);
        }
    }

    private static void createHardLink(File root, HardLink link) throws IOException {
        File source;
        File dest = destinationForEntry(root, link.destination);
        try {
            source = resolveGuestPath(root, link.target);
            android.system.StructStat stat = Os.lstat(source.getAbsolutePath());
            if (!OsConstants.S_ISREG(stat.st_mode)) return;
            removeLeaf(dest);
            ensureParentDirectory(root, link.destination);
            Os.link(source.getAbsolutePath(), dest.getAbsolutePath());
        } catch (ErrnoException firstFailure) {
            // Some archives place a hard link before its target. A safe regular-file copy is a
            // useful fallback; if the target still does not exist, leave the layer incomplete.
            try {
                source = resolveGuestPath(root, link.target);
                android.system.StructStat stat = Os.lstat(source.getAbsolutePath());
                if (!OsConstants.S_ISREG(stat.st_mode)) return;
                removeLeaf(dest);
                ensureParentDirectory(root, link.destination);
                try (InputStream in = new FileInputStream(source);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                    copy(in, out);
                }
                Os.chmod(dest.getAbsolutePath(), link.mode);
            } catch (ErrnoException e) {
                throw new IOException("Could not create a Debian hard link", e);
            }
        }
    }

    private static File destinationForEntry(File root, String guestPath) throws IOException {
        String parent = parentPath(guestPath);
        ensureGuestDirectory(root, parent);
        return new File(resolveGuestPath(root, parent), leafName(guestPath));
    }

    private static void ensureParentDirectory(File root, String guestPath) throws IOException {
        ensureGuestDirectory(root, parentPath(guestPath));
    }

    private static File ensureGuestDirectory(File root, String guestPath) throws IOException {
        File dir = resolveGuestPath(root, guestPath);
        if (dir.equals(root)) return dir;
        try {
            android.system.StructStat stat = Os.lstat(dir.getAbsolutePath());
            if (OsConstants.S_ISDIR(stat.st_mode)) return dir;
            removeLeaf(dir);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ENOENT) throw new IOException("Could not inspect rootfs directory", e);
        }
        File parent = dir.getParentFile();
        if (parent != null && !parent.equals(dir)) {
            String parentGuest = parentPath(guestPath);
            if (!parentGuest.equals(guestPath)) ensureGuestDirectory(root, parentGuest);
        }
        try {
            Os.mkdir(dir.getAbsolutePath(), 0755);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EEXIST) throw new IOException("Could not create rootfs directory", e);
            try {
                android.system.StructStat stat = Os.lstat(dir.getAbsolutePath());
                if (!OsConstants.S_ISDIR(stat.st_mode)) throw new IOException("Rootfs path is not a directory");
            } catch (ErrnoException inspect) {
                throw new IOException("Could not verify rootfs directory", inspect);
            }
        }
        return dir;
    }

    private static void deleteGuestLeaf(File root, String guestPath) throws IOException {
        String parentPath = parentPath(guestPath);
        File parent = resolveGuestPath(root, parentPath);
        File leaf = new File(parent, leafName(guestPath));
        deleteTree(leaf);
    }

    /** Resolve guest symlinks ourselves so absolute links remain guest-root-relative. */
    private static File resolveGuestPath(File root, String guestPath) throws IOException {
        if (guestPath == null || !guestPath.startsWith("/")) throw new IOException("Guest path must be absolute");
        Deque<String> pending = new ArrayDeque<>();
        addComponents(pending, guestPath);
        List<String> resolved = new ArrayList<>();
        int symlinks = 0;
        while (!pending.isEmpty()) {
            String component = pending.removeFirst();
            if (component.isEmpty() || ".".equals(component)) continue;
            if ("..".equals(component)) {
                if (resolved.isEmpty()) throw new IOException("Guest path escapes rootfs");
                resolved.remove(resolved.size() - 1);
                continue;
            }
            resolved.add(component);
            File candidate = fileForComponents(root, resolved);
            try {
                android.system.StructStat stat = Os.lstat(candidate.getAbsolutePath());
                if (OsConstants.S_ISLNK(stat.st_mode)) {
                    if (++symlinks > MAX_SYMLINKS) throw new IOException("Too many guest symlinks");
                    String target = Os.readlink(candidate.getAbsolutePath());
                    resolved.remove(resolved.size() - 1);
                    if (target.startsWith("/")) resolved.clear();
                    Deque<String> replacement = new ArrayDeque<>();
                    addComponents(replacement, target);
                    while (!pending.isEmpty()) replacement.addLast(pending.removeFirst());
                    pending = replacement;
                }
            } catch (ErrnoException e) {
                if (e.errno != OsConstants.ENOENT) throw new IOException("Could not resolve guest path", e);
            }
        }
        File result = fileForComponents(root, resolved);
        String rootPath = root.getAbsoluteFile().getPath();
        String resultPath = result.getAbsoluteFile().getPath();
        if (!resultPath.equals(rootPath) && !resultPath.startsWith(rootPath + File.separator)) {
            throw new IOException("Guest path escapes rootfs");
        }
        return result;
    }

    private static void addComponents(Deque<String> into, String path) {
        String[] parts = path.split("/");
        for (String part : parts) if (!part.isEmpty()) into.addLast(part);
    }

    private static File fileForComponents(File root, List<String> components) {
        File result = root.getAbsoluteFile();
        for (String component : components) result = new File(result, component);
        return result;
    }

    private static void removeLeaf(File file) throws IOException {
        deleteTree(file);
    }

    private static void deleteTree(File file) throws IOException {
        try {
            android.system.StructStat stat = Os.lstat(file.getAbsolutePath());
            if (OsConstants.S_ISDIR(stat.st_mode)) {
                Os.chmod(file.getAbsolutePath(), 0700);
                File[] children = file.listFiles();
                if (children != null) for (File child : children) deleteTree(child);
                Os.remove(file.getAbsolutePath());
            } else {
                Os.remove(file.getAbsolutePath());
            }
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.ENOENT && e.errno != OsConstants.ENOTDIR) {
                throw new IOException("Could not remove temporary rootfs data", e);
            }
        }
    }

    private static boolean isDirectoryNoFollow(File file) throws IOException {
        try {
            return OsConstants.S_ISDIR(Os.lstat(file.getAbsolutePath()).st_mode);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) return false;
            throw new IOException("Could not inspect rootfs directory", e);
        }
    }

    private static void writeResolverIfAvailable(Context context, File root, ProgressListener progress) {
        try {
            ConnectivityManager manager = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) return;
            Network network = manager.getActiveNetwork();
            LinkProperties properties = network == null ? null : manager.getLinkProperties(network);
            if (properties == null || properties.getDnsServers().isEmpty()) return;
            StringBuilder resolv = new StringBuilder();
            for (java.net.InetAddress address : properties.getDnsServers()) {
                String host = address.getHostAddress();
                if (host != null && !host.isEmpty()) resolv.append("nameserver ").append(host).append('\n');
            }
            if (resolv.length() == 0) return;
            writeGuestFile(root, "/etc/resolv.conf", resolv.toString().getBytes(StandardCharsets.UTF_8), 0644);
            notifyProgress(progress, "Configured Debian DNS from the active network.");
        } catch (Exception ignored) {
            // Keep the distribution's resolver configuration when Android exposes no usable DNS.
        }
    }

    private static void writePkgShim(File root) throws IOException {
        String script = "#!/bin/sh\n"
                + "command=${1-}\n"
                + "if [ $# -gt 0 ]; then shift; fi\n"
                + "case \"$command\" in\n"
                + "  update) exec apt-get update \"$@\" ;;\n"
                + "  upgrade) exec apt-get upgrade -y \"$@\" ;;\n"
                + "  install) exec apt-get install -y \"$@\" ;;\n"
                + "  remove) exec apt-get remove -y \"$@\" ;;\n"
                + "  search) exec apt-cache search \"$@\" ;;\n"
                + "  show) exec apt show \"$@\" ;;\n"
                + "  *) echo 'Usage: pkg {update|upgrade|install|remove|search|show} [arguments...]' >&2; exit 2 ;;\n"
                + "esac\n";
        writeGuestFile(root, "/usr/local/bin/pkg", script.getBytes(StandardCharsets.UTF_8), 0755);
    }

    private static void ensureServicePolicyForRoot(File root) throws IOException {
        byte[] policy = "#!/bin/sh\nexit 101\n".getBytes(StandardCharsets.UTF_8);
        writeGuestFile(root, "/usr/sbin/policy-rc.d", policy, 0755);
    }

    /** Writes an app-managed helper (such as the bot supervisor) into an installed rootfs. */
    static void installRuntimeFile(File root, String guestPath, byte[] contents, int mode)
            throws IOException {
        writeGuestFile(root, guestPath, contents, mode);
    }

    private static void writeGuestFile(File root, String guestPath, byte[] contents, int mode)
            throws IOException {
        File dest = destinationForEntry(root, guestPath);
        removeLeaf(dest);
        ensureParentDirectory(root, guestPath);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
            out.write(contents);
        }
        try {
            Os.chmod(dest.getAbsolutePath(), mode);
        } catch (ErrnoException e) {
            throw new IOException("Could not set rootfs file permissions", e);
        }
    }

    private static TarArchiveInputStream openTar(File blob, String mediaType) throws IOException {
        BufferedInputStream input = new BufferedInputStream(new FileInputStream(blob));
        input.mark(4);
        int first = input.read();
        int second = input.read();
        input.reset();
        InputStream tarInput = input;
        boolean gzip = "application/vnd.oci.image.layer.v1.tar+gzip".equals(mediaType)
                || "application/vnd.docker.image.rootfs.diff.tar.gzip".equals(mediaType)
                || (first == 0x1f && second == 0x8b);
        if (gzip) tarInput = new GzipCompressorInputStream(input, true);
        return new TarArchiveInputStream(tarInput);
    }

    private static String normalizeTarPath(String name) throws IOException {
        if (name == null || name.indexOf('\0') >= 0) throw new IOException("Invalid tar path");
        String guest = name.startsWith("/") ? name : "/" + name;
        Deque<String> components = new ArrayDeque<>();
        for (String part : guest.split("/")) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (components.isEmpty()) throw new IOException("Tar path attempts to escape rootfs");
                components.removeLast();
            } else {
                components.addLast(part);
            }
        }
        StringBuilder normalized = new StringBuilder();
        for (String part : components) normalized.append('/').append(part);
        return normalized.length() == 0 ? "/" : normalized.toString();
    }

    private static boolean isWhiteoutPath(String path) {
        String leaf = leafName(path);
        return leaf.startsWith(".wh.");
    }

    private static String leafName(String path) {
        if ("/".equals(path)) return "";
        int slash = path.lastIndexOf('/');
        return path.substring(slash + 1);
    }

    private static String parentPath(String path) {
        if (path == null || "/".equals(path)) return "/";
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        copy(in, out, null);
    }

    private static void copy(InputStream in, OutputStream out,
                             CancellationToken cancellation) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (cancellation != null) cancellation.check();
            out.write(buffer, 0, count);
        }
    }

    private static String requiredString(JsonObject object, String name) throws IOException {
        String value = optionalString(object, name);
        if (value == null || value.isEmpty()) throw new IOException("Registry manifest is missing " + name);
        return value;
    }

    private static String optionalString(JsonObject object, String name) {
        return object.has(name) && !object.get(name).isJsonNull()
                ? object.get(name).getAsString() : null;
    }

    private static String stringOrEmpty(JsonObject object, String name) {
        String value = optionalString(object, name);
        return value == null ? "" : value;
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError("UTF-8 is required by the Java runtime", impossible);
        }
    }

    private static String encodePathPart(String value) {
        return value.replace(":", "%3A");
    }

    private static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 is unavailable", e);
        }
    }

    private static String hex(byte[] value) {
        StringBuilder out = new StringBuilder(value.length * 2);
        for (byte b : value) out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return out.toString();
    }

    private static String humanSize(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static void notifyProgress(ProgressListener listener, String message) {
        if (listener != null) listener.onProgress(message);
    }

    private static final class ManifestTarget {
        final String digest;
        final String archDescription;
        ManifestTarget(String digest, String archDescription) {
            this.digest = digest;
            this.archDescription = archDescription;
        }
    }

    private static final class Platform {
        final String architecture;
        final String variant;
        final String description;
        Platform(String architecture, String variant, String description) {
            this.architecture = architecture;
            this.variant = variant;
            this.description = description;
        }
    }

    private static final class Whiteout {
        final String parent;
        final String target;
        final boolean opaque;
        Whiteout(String parent, String target, boolean opaque) {
            this.parent = parent;
            this.target = target;
            this.opaque = opaque;
        }
    }

    private static final class HardLink {
        final String destination;
        final String target;
        final int mode;
        HardLink(String destination, String target, int mode) {
            this.destination = destination;
            this.target = target;
            this.mode = mode;
        }
    }

    private static final class DirectoryMode {
        final String guestPath;
        final int mode;
        DirectoryMode(String guestPath, int mode) {
            this.guestPath = guestPath;
            this.mode = mode;
        }
    }
}
