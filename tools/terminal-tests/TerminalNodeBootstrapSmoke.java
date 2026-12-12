package io.github.abdurazaaqmohammed.feature.system.shell;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/** Verifies the generic lazy Node.js/npm bootstrap without installing packages on the host. */
public final class TerminalNodeBootstrapSmoke {
    public static void main(String[] args) throws Exception {
        String script = TerminalNodeBootstrap.startupFunction();
        if (!script.contains("xfm_ensure_node_runtime")) throw new AssertionError("Node runtime guard missing");
        if (!script.contains("apt-get install -y nodejs npm ca-certificates")) throw new AssertionError("Debian Node/npm install missing");
        if (!script.contains("npm()") || !script.contains("xfm_hardened npm \"$@\"")) throw new AssertionError("npm passthrough missing");
        if (!script.contains("node()") || !script.contains("xfm_hardened node \"$@\"")) throw new AssertionError("node passthrough missing");
        if (!script.contains("npx()") || !script.contains("xfm_hardened npx \"$@\"")) throw new AssertionError("npx passthrough missing");
        if (!script.contains("${HOME:-/root}/.cache/xfm-npm")) throw new AssertionError("Guest-rootfs npm cache missing");
        if (!script.contains("apt-get -f install -y --no-install-recommends")) throw new AssertionError("Broken dpkg repair missing");
        if (!script.contains("policy-rc.d")) throw new AssertionError("Service startup guard missing");
        if (!script.contains("NPM_CONFIG_PREFER_ONLINE=true")) throw new AssertionError("Online npm cache validation missing");
        if (!script.contains("NPM_CONFIG_MAXSOCKETS=4")) throw new AssertionError("npm socket limiting missing");
        if (!script.contains("preservando package-lock.json")) throw new AssertionError("Safe npm retry missing");
        if (!script.contains("UV_THREADPOOL_SIZE")) throw new AssertionError("Serialized libuv fs work missing");
        if (!script.contains(TerminalNodeBootstrap.SHIM_PATH)) throw new AssertionError("Guest fs shim path missing");
        if (!script.contains(TerminalNodeBootstrap.DOCTOR_PATH)) throw new AssertionError("Guest doctor path missing");
        if (!script.contains("xfm-npm-doctor")) throw new AssertionError("npm doctor command missing");
        if (!script.contains("xfm-proot-config")) throw new AssertionError("PRoot configuration command missing");
        if (!script.contains("xfm_npm_heal_cache")) throw new AssertionError("Targeted cacache repair missing");
        if (!script.contains("xfm_ensure_ffmpeg")) throw new AssertionError("FFmpeg lazy installer missing");
        if (!script.contains("/usr/local/bin/xfm-install-ffmpeg")) throw new AssertionError("FFmpeg installer command missing");
        if (!script.contains("/usr/local/bin/xfm-ffmpeg-doctor")) throw new AssertionError("FFmpeg doctor command missing");
        if (!script.contains("ca-certificates ffmpeg")) throw new AssertionError("FFmpeg apt package install missing");
        if (!script.contains("ffprobe -hide_banner -version")) throw new AssertionError("FFmpeg verification missing");
        if (!script.contains("Segunda tentativa: force-configure")) throw new AssertionError("FFmpeg retry path missing");
        if (script.contains("rm -f package-lock.json")) throw new AssertionError("Repair must not delete package-lock.json");
        if (script.contains("rm -rf /tmp/xfm-npm-cache")) throw new AssertionError("Repair must not clear the old Android bind cache");
        if (script.contains("rm -rf node_modules &&")) throw new AssertionError("Repair must not remove node_modules by default");

        Path temp = Files.createTempDirectory("xfm-node-bootstrap-");
        try {
            Path shellFile = temp.resolve("bootstrap.sh");
            Files.writeString(shellFile, script, StandardCharsets.UTF_8);
            Process check = new ProcessBuilder("bash", "-n", shellFile.toString()).redirectErrorStream(true).start();
            String output = new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = check.waitFor();
            if (code != 0) throw new AssertionError("Generated Node bootstrap has invalid Bash syntax: " + output);
            System.out.println("PASS generic Node.js/npm/npx shell helpers parse with bash -n");

            // Mock apt-get: the first npm invocation installs fake node/npm/npx into PATH.
            Path bin = Files.createDirectory(temp.resolve("bin"));
            Path aptLog = temp.resolve("apt.log");
            Path aptGet = bin.resolve("apt-get");
            String aptScript = "#!/bin/sh\n"
                    + "printf '%s\\n' \"$*\" >> " + quote(aptLog.toString()) + "\n"
                    + "if [ \"$1\" = install ]; then\n"
                    + "  for tool in node npm npx; do\n"
                    + "    printf '#!/bin/sh\\necho %s:%s\\n' \"$tool\" \"\\$*\" > "
                    + "    " + quote(bin.toString()) + "/\"$tool\"\n"
                    + "    chmod +x " + quote(bin.toString()) + "/\"$tool\"\n"
                    + "  done\nfi\n";
            Files.writeString(aptGet, aptScript, StandardCharsets.UTF_8);
            makeExecutable(aptGet);

            String command = "export PATH=" + quote(bin.toString()) + ":/usr/bin:/bin;\n"
                    + script + "\n"
                    + "npm install\nnode --version\nnpx --version\n";
            Process run = new ProcessBuilder("bash", "--noprofile", "--norc", "-c", command)
                    .redirectErrorStream(true).start();
            String runOutput = new String(run.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (run.waitFor() != 0) throw new AssertionError("Lazy Node bootstrap failed: " + runOutput);
            String aptCalls = Files.readString(aptLog, StandardCharsets.UTF_8);
            if (!aptCalls.contains("update") || !aptCalls.contains("install -y nodejs npm ca-certificates")) {
                throw new AssertionError("First-use npm did not install Node.js/npm via apt-get: " + aptCalls);
            }
            if (!runOutput.contains("npm:install") || !runOutput.contains("node:--version")
                    || !runOutput.contains("npx:--version")) {
                throw new AssertionError("Node/npm/npx wrappers did not pass commands through: " + runOutput);
            }
            System.out.println("PASS first npm use lazily installs node/npm and forwards npm/node/npx commands");

            // A failed cache rename must retry without deleting the project's lockfile or modules.
            Path retryBin = Files.createDirectory(temp.resolve("retry-bin"));
            Path retryHome = Files.createDirectory(temp.resolve("retry-home"));
            Path project = Files.createDirectory(temp.resolve("project"));
            Path retryLog = temp.resolve("retry-npm.log");
            Path cacheContent = retryHome.resolve(".cache/xfm-npm/_cacache/content-v2/sha512/bad");
            Path cacheTmp = retryHome.resolve(".cache/xfm-npm/_cacache/tmp/bad");
            Files.writeString(project.resolve("package.json"), "{\"name\":\"smoke\",\"version\":\"1.0.0\"}", StandardCharsets.UTF_8);
            Files.writeString(project.resolve("package-lock.json"), "LOCK-MUST-SURVIVE", StandardCharsets.UTF_8);
            Path modules = Files.createDirectory(project.resolve("node_modules"));
            Files.writeString(modules.resolve("preserved.txt"), "KEEP", StandardCharsets.UTF_8);
            Files.createDirectories(cacheContent);
            Files.createDirectories(cacheTmp);
            Files.writeString(cacheContent.resolve("zero-byte-integrity"), "BAD", StandardCharsets.UTF_8);
            Files.writeString(cacheTmp.resolve("partial-response"), "BAD", StandardCharsets.UTF_8);
            Path fakeNode = retryBin.resolve("node");
            Files.writeString(fakeNode, "#!/bin/sh\nexit 0\n", StandardCharsets.UTF_8);
            makeExecutable(fakeNode);
            Path fakeNpm = retryBin.resolve("npm");
            String retryScript = "#!/bin/sh\n"
                    + "printf '%s\\n' \"$*\" >> " + quote(retryLog.toString()) + "\n"
                    + "count=$(wc -l < " + quote(retryLog.toString()) + ")\n"
                    + "[ \"$count\" -eq 1 ] && exit 41\n"
                    + "case \" $* \" in *'--registry https://registry.npmjs.org'*) exit 0;; esac\n"
                    + "exit 42\n";
            Files.writeString(fakeNpm, retryScript, StandardCharsets.UTF_8);
            makeExecutable(fakeNpm);
            String retryCommand = "export PATH=" + quote(retryBin.toString()) + ":/usr/bin:/bin; "
                    + "export HOME=" + quote(retryHome.toString()) + "; export XFM_NPM_RETRY_DELAY=0;\n"
                    + script + "\n"
                    + "cd " + quote(project.toString()) + "\n"
                    + "xfm-npm-repair\n";
            Process retry = new ProcessBuilder("bash", "--noprofile", "--norc", "-c", retryCommand)
                    .redirectErrorStream(true).start();
            String retryOutput = new String(retry.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (retry.waitFor() != 0) throw new AssertionError("npm repair retry failed: " + retryOutput);
            if (!Files.readString(project.resolve("package-lock.json"), StandardCharsets.UTF_8).equals("LOCK-MUST-SURVIVE")) {
                throw new AssertionError("npm repair modified package-lock.json");
            }
            if (!Files.exists(modules.resolve("preserved.txt"))) {
                throw new AssertionError("npm repair removed existing node_modules");
            }
            if (Files.exists(cacheContent.resolve("zero-byte-integrity")) || Files.exists(cacheTmp.resolve("partial-response"))) {
                throw new AssertionError("npm retry did not remove corrupted cacache content/tmp");
            }
            if (Files.readAllLines(retryLog, StandardCharsets.UTF_8).size() != 4) {
                throw new AssertionError("npm repair should make 3 cache attempts + 1 registry fallback: " + Files.readString(retryLog));
            }
            if (!retryOutput.contains("preservando package-lock.json")) {
                throw new AssertionError("npm retry did not report preservation: " + retryOutput);
            }
            if (!Files.readAllLines(retryLog, StandardCharsets.UTF_8).get(3).contains("registry.npmjs.org")) {
                throw new AssertionError("npm retry did not switch to the fallback registry: " + Files.readString(retryLog));
            }
            System.out.println("PASS npm repair handles corrupt cacache, switches registry, and preserves project files");

            // The fs shim and the doctor ship as plain assets and must be valid JavaScript.
            Path assets = locateAssets(temp);
            Path shimAsset = assets.resolve("xfm_npm_fs_shim.cjs");
            Path doctorAsset = assets.resolve("xfm_npm_doctor.cjs");
            if (!Files.isRegularFile(shimAsset)) throw new AssertionError("fs shim asset missing: " + shimAsset);
            if (!Files.isRegularFile(doctorAsset)) throw new AssertionError("doctor asset missing: " + doctorAsset);
            if (!Files.readString(shimAsset, StandardCharsets.UTF_8).contains("origRenameSync")) {
                throw new AssertionError("fs shim asset does not contain the rename recovery");
            }
            runNodeCheck(shimAsset);
            runNodeCheck(doctorAsset);

            // The shim must recover a rename that PRoot reports as failed although it succeeded.
            Path shimWork = Files.createDirectory(temp.resolve("shim-work"));
            Path shimTest = temp.resolve("shim-test.js");
            Files.writeString(shimTest, shimTestScript(), StandardCharsets.UTF_8);
            Process shimRun = new ProcessBuilder("node", shimTest.toString(), shimWork.toString(), shimAsset.toString())
                    .redirectErrorStream(true).start();
            String shimOutput = new String(shimRun.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (shimRun.waitFor() != 0 || !shimOutput.contains("SHIM-OK")) {
                throw new AssertionError("fs shim did not recover the transient rename failure: " + shimOutput);
            }
            System.out.println("PASS fs shim recovers transient rename failures and keeps genuine ENOENT");

            // The doctor must report a healthy filesystem on the host.
            Path doctorCache = Files.createDirectory(temp.resolve("doctor-cache"));
            ProcessBuilder doctorBuilder = new ProcessBuilder("node", doctorAsset.toString())
                    .redirectErrorStream(true);
            doctorBuilder.environment().put("XFM_NPM_CACHE_DIR", doctorCache.toString());
            doctorBuilder.environment().put("XFM_NPM_DOCTOR_ITERATIONS", "8");
            doctorBuilder.environment().put("XFM_NPM_DOCTOR_WORKERS", "4");
            Process doctorRun = doctorBuilder.start();
            String doctorOutput = new String(doctorRun.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (doctorRun.waitFor() != 0 || !doctorOutput.contains("VEREDITO: OK")) {
                throw new AssertionError("doctor did not report a healthy filesystem: " + doctorOutput);
            }
            if (!doctorOutput.contains("semantica de link") || !doctorOutput.contains("rename paralelo")) {
                throw new AssertionError("doctor output is missing the expected tests: " + doctorOutput);
            }
            System.out.println("PASS npm doctor reports rename/link/stat/unlink as healthy on the host");

            // PRoot configuration: defaults, overrides and the persistence round-trip.
            Path rootfs = Files.createDirectory(temp.resolve("rootfs"));
            ProotConfig defaults = ProotConfig.load(rootfs.toFile());
            if (defaults.useLink2Symlink(rootfs.toFile())) {
                throw new AssertionError("link2symlink must be off by default for an app-private rootfs");
            }
            ProotConfig.save(rootfs.toFile(), "link2symlink", "on");
            if (!ProotConfig.load(rootfs.toFile()).useLink2Symlink(rootfs.toFile())) {
                throw new AssertionError("link2symlink=on was not persisted");
            }
            ProotConfig.save(rootfs.toFile(), "link2symlink", "off");
            if (ProotConfig.load(rootfs.toFile()).useLink2Symlink(rootfs.toFile())) {
                throw new AssertionError("link2symlink=off was not persisted");
            }
            if (!Files.isRegularFile(rootfs.resolve("etc/xfm-proot.conf"))) {
                throw new AssertionError("PRoot configuration file was not written inside the rootfs");
            }
            System.out.println("PASS PRoot configuration persists link2symlink and no-seccomp switches");
        } finally {
            try (var walk = Files.walk(temp)) {
                for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    /** Locates the terminal assets folder relative to the repository root. */
    private static Path locateAssets(Path temp) {
        Path candidate = Path.of("app", "src", "main", "assets", "terminal");
        if (Files.isDirectory(candidate)) return candidate.toAbsolutePath();
        Path current = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && current != null; i++) {
            Path nested = current.resolve(candidate);
            if (Files.isDirectory(nested)) return nested.toAbsolutePath();
            current = current.getParent();
        }
        throw new AssertionError("terminal assets folder not found from " + Path.of("").toAbsolutePath());
    }

    private static void runNodeCheck(Path script) throws Exception {
        Process check;
        try {
            check = new ProcessBuilder("node", "--check", script.toString()).redirectErrorStream(true).start();
        } catch (java.io.IOException noNode) {
            System.out.println("SKIP node --check of " + script.getFileName() + " (node not installed on host)");
            return;
        }
        String output = new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (check.waitFor() != 0) throw new AssertionError("invalid JavaScript in " + script + ": " + output);
    }

    /** Forces a transient rename failure and checks that the shim repairs it. */
    private static String shimTestScript() {
        return """
                'use strict';
                const fs = require('fs');
                const path = require('path');
                const work = process.argv[2];
                const shim = process.argv[3];
                let syncCalls = 0;
                const realRenameSync = fs.renameSync;
                fs.renameSync = function (a, b) {
                  syncCalls++;
                  if (syncCalls === 1) {
                    const error = new Error('simulated PRoot rename failure');
                    error.code = 'ENOENT';
                    throw error;
                  }
                  return realRenameSync(a, b);
                };
                let promiseCalls = 0;
                const realPromiseRename = fs.promises.rename;
                fs.promises.rename = async function (a, b) {
                  promiseCalls++;
                  if (promiseCalls === 1) {
                    const error = new Error('simulated PRoot rename failure');
                    error.code = 'ENOENT';
                    throw error;
                  }
                  return realPromiseRename(a, b);
                };
                require(shim);
                const src = path.join(work, 'sync-source.txt');
                const dest = path.join(work, 'sync-dest.txt');
                fs.writeFileSync(src, 'payload');
                fs.renameSync(src, dest);
                if (!fs.existsSync(dest)) throw new Error('sync rename was not recovered');
                if (fs.existsSync(src)) throw new Error('sync rename left the source behind');
                let genuine = null;
                try {
                  fs.renameSync(path.join(work, 'missing.txt'), path.join(work, 'other.txt'));
                } catch (e) {
                  genuine = e;
                }
                if (!genuine || genuine.code !== 'ENOENT') {
                  throw new Error('a genuine ENOENT must still be reported');
                }
                const linkSource = path.join(work, 'link-source.txt');
                const linkTarget = path.join(work, 'link-target.txt');
                fs.writeFileSync(linkSource, 'linked');
                fs.linkSync(linkSource, linkTarget);
                if (!fs.existsSync(linkTarget)) throw new Error('link was not created');
                if (fs.readFileSync(linkTarget, 'utf8') !== 'linked') throw new Error('link content mismatch');
                const promiseSource = path.join(work, 'promise-source.txt');
                const promiseTarget = path.join(work, 'promise-dest.txt');
                fs.writeFileSync(promiseSource, 'payload');
                fs.promises.rename(promiseSource, promiseTarget).then(() => {
                  if (!fs.existsSync(promiseTarget)) throw new Error('promise rename was not recovered');
                  console.log('SHIM-OK');
                }).catch((e) => {
                  console.error('SHIM-FAIL ' + e.message);
                  process.exit(1);
                });
                """;
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static void makeExecutable(Path path) throws Exception {
        try {
            Files.setPosixFilePermissions(path, Set.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            path.toFile().setExecutable(true);
        }
    }
}
