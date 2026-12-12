package io.github.abdurazaaqmohammed.feature.system.shell;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.net.wifi.WifiManager;
import android.text.TextUtils;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import io.github.abdurazaaqmohammed.MPManager.R;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Owns the persistent Debian/PRoot shell and its user-visible action-lock notification. */
public final class TerminalActionLockService extends Service {
    public static final String ACTION_START = "io.github.abdurazaaqmohammed.xfilemanager.terminal.START";
    public static final String ACTION_TOGGLE_LOCK = "io.github.abdurazaaqmohammed.xfilemanager.terminal.TOGGLE_LOCK";
    public static final String ACTION_STOP = "io.github.abdurazaaqmohammed.xfilemanager.terminal.STOP";

    private static final String ACTION_STATE = "io.github.abdurazaaqmohammed.xfilemanager.terminal.STATE";
    private static final String CHANNEL_ID = "terminal_session";
    private static final int NOTIFICATION_ID = 7462;
    private static final int MAX_OUTPUT_CHARS = 120_000;
    private static final String PREFS = "terminal_pack_session";
    private static final String PREF_LOCKED = "action_lock";
    private static final String PREF_CWD = "working_directory";
    private static final String BOT_SHIM_ASSET = "terminal/xfm_bot.sh";
    private static final String BOT_SHIM_PATH = "/usr/local/bin/bot";
    private static final String NPM_SHIM_ASSET = "terminal/xfm_npm_fs_shim.cjs";
    private static final String NPM_DOCTOR_ASSET = "terminal/xfm_npm_doctor.cjs";

    public interface Listener {
        void onOutput(String text);
        void onState(boolean commandRunning, String directory, Integer exitCode, boolean actionLocked);
        void onShellEnded();
        void onSessionStopped();
    }

    public final class LocalBinder extends Binder {
        public TerminalActionLockService getService() { return TerminalActionLockService.this; }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final String markerId = UUID.randomUUID().toString().replace("-", "");
    private final String markerPrefix = "\u001eXFM_" + markerId + ":";
    private final StringBuilder outputLog = new StringBuilder();
    private final StringBuilder markerCarry = new StringBuilder();
    private final Object streamLock = new Object();

    private volatile Listener listener;
    private volatile Process shellProcess;
    private volatile BufferedWriter shellInput;
    private volatile DebianRootfsManager.CancellationToken installCancellation;
    private volatile boolean commandRunning;
    private volatile boolean handshakeReady;
    private volatile boolean stopping;
    private volatile boolean ptyAvailable;
    private volatile boolean noSeccompRuntime;
    private volatile boolean interactiveCommandRunning;
    /** True while ensureShell is scheduling or running bootstrap work. */
    private volatile boolean shellStarting;
    /** Auto-restart at most once after an unexpected shell death. */
    private volatile boolean autoRestartScheduled;
    /** Commands waiting for the next successful handshake, in the order the user entered them. */
    private final java.util.ArrayDeque<String> pendingCommands = new java.util.ArrayDeque<>();
    private volatile String workingDirectory;
    private volatile String setupStatus;
    private volatile Integer lastExitCode;
    private boolean actionLocked;
    private volatile int columns = 80;
    /** Guarded by outputLog: true when the transcript is at the start of a line. */
    private boolean atLineStart = true;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    public static void start(Context context) {
        Intent intent = new Intent(context, TerminalActionLockService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException ignored) {
            // The Activity displays the connection error if the service cannot start.
        }
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, TerminalActionLockService.class).setAction(ACTION_STOP);
        try {
            context.startService(intent);
        } catch (RuntimeException ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        actionLocked = prefs.getBoolean(PREF_LOCKED, false);
        workingDirectory = validDirectory(prefs.getString(PREF_CWD, null));
        if (workingDirectory == null) workingDirectory = "/root";
        if (!DebianRootfsManager.isInstalled(this)) {
            setupStatus = getString(R.string.terminal_pack_connecting);
        }
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (!ACTION_STOP.equals(action)) stopping = false;
        if (ACTION_STOP.equals(action)) {
            stopping = true;
            sendSessionStopped();
            cancelInstallation();
            synchronized (pendingCommands) { pendingCommands.clear(); }
            stopShell();
            releaseKeepAlive();
            stopForegroundCompat();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE_LOCK.equals(action)) {
            toggleActionLock();
        }
        try {
            startForegroundCompat(buildNotification());
        } catch (RuntimeException foregroundFailure) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        refreshKeepAlive();
        ensureShell();
        // If Android kills the session for memory, recreate it; `bot resume` then restarts bots.
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
        if (listener == null) return;
        // Posted under the log lock so a chunk is never delivered both in the replay and live.
        synchronized (outputLog) {
            final String snapshot = outputLog.toString();
            mainHandler.post(() -> {
                if (this.listener != listener) return;
                listener.onOutput("\u0000CLEAR\u0000");
                if (!snapshot.isEmpty()) listener.onOutput(snapshot);
            });
        }
        final boolean busy = commandRunning;
        final String cwd = workingDirectory;
        final Integer code = lastExitCode;
        final boolean locked = actionLocked;
        mainHandler.post(() -> {
            Listener current = this.listener;
            if (current != listener) return;
            current.onState(busy, cwd, code, locked);
        });
    }

    public boolean isActionLocked() { return actionLocked; }
    public boolean isCommandRunning() { return commandRunning; }
    public String getWorkingDirectory() { return workingDirectory; }

    /** Termux-style prompt echoed before each command: green path, bright-white "$". */
    private String echoPrompt() {
        String cwd = workingDirectory == null || workingDirectory.trim().isEmpty() ? "/root" : workingDirectory.trim();
        String path = "/root".equals(cwd) ? "~" : cwd.startsWith("/root/") ? "~" + cwd.substring("/root".length()) : cwd;
        return "\u001b[0;32m" + path + "\u001b[0m \u001b[0;97m$\u001b[0m ";
    }
    public boolean isPtyAvailable() { return ptyAvailable; }
    public boolean canAcceptInput() { return ptyAvailable && commandRunning && interactiveCommandRunning; }
    public boolean isShellReady() { return handshakeReady && isAlive(shellProcess); }

    public void setColumns(int value) { columns = Math.max(20, Math.min(240, value)); }

    public void toggleActionLock() {
        actionLocked = !actionLocked;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_LOCKED, actionLocked).apply();
        notifyState();
    }

    public void executeCommand(String command) {
        if (command == null || command.trim().isEmpty() || actionLocked) return;
        if ("clear".equals(command.trim())) {
            clearOutput();
            lastExitCode = 0;
            notifyState();
            return;
        }
        boolean ready = isShellReady();
        if (commandRunning && ready) return;

        Process process = shellProcess;
        BufferedWriter input = shellInput;
        if (!ready || process == null || input == null || !isAlive(process)) {
            // Queue the command and bring the shell back instead of silently dropping it.
            // `commandRunning` can also mean "startup"; it must not discard user input.
            synchronized (pendingCommands) { pendingCommands.addLast(command); }
            ensureShell();
            appendOutput("[Terminal] Shell not ready — restarting and will run: " + command + "\n");
            return;
        }
        if (commandRunning) return;

        boolean explicitTty = command.startsWith("tty ") && command.length() > 4;
        // With a PTY every command gets real stdin: apt prompts, scripts and Ctrl+C all work.
        boolean wantsInteractive = explicitTty || ShellProtocol.requiresInteractive(command);
        if (explicitTty && !ptyAvailable) {
            appendOutput("[Terminal] PTY support is unavailable. Install util-linux with xfm-setup and restart.\n");
            return;
        }
        // When PTY is available run in PTY mode for best compatibility (Ctrl+C, prompts, spinners).
        boolean interactive = ptyAvailable;
        // When PTY is unavailable, fall back to non-PTY execution (no interactive input).
        String commandToRun = explicitTty ? command.substring(4) : command;
        commandRunning = true;
        interactiveCommandRunning = interactive;
        lastExitCode = null;
        notifyState();
        synchronized (outputLog) {
            appendOutput((atLineStart ? "" : "\n") + echoPrompt() + command + "\n");
        }
        final BufferedWriter writer = input;
        final Process proc = process;
        ioExecutor.execute(() -> {
            try {
                synchronized (streamLock) {
                    if (shellInput != writer || !isAlive(shellProcess) || shellProcess != proc) {
                        throw new java.io.IOException("Shell closed");
                    }
                    String frame = interactive
                            ? "stty cols " + columns + " 2>/dev/null; "
                                    + ShellProtocol.interactiveFrame(commandToRun, markerCommand())
                            : ShellProtocol.frame(commandToRun, markerCommand());
                    writer.write(frame);
                    writer.newLine();
                    writer.flush();
                }
            } catch (Exception failure) {
                commandRunning = false;
                interactiveCommandRunning = false;
                appendOutput(getString(R.string.terminal_pack_write_error, failure.getMessage()) + "\n");
                // Attempt recovery once, ahead of commands queued behind this one.
                synchronized (pendingCommands) { pendingCommands.addFirst(command); }
                ensureShell();
                notifyState();
            }
        });
    }

    /**
     * Stops the current shell (including any foreground process) and starts a fresh session in the
     * last known working directory. The visible transcript and persistent Debian rootfs are kept.
     */
    public void restartShell() {
        if (stopping || actionLocked) return;
        cancelInstallation();
        // Run after any in-flight startup on the single worker. Reset only after stopping that worker,
        // otherwise a shell it was about to launch could keep the old session alive.
        ioExecutor.execute(() -> {
            stopShell();
            shellStarting = false;
            handshakeReady = false;
            commandRunning = false;
            interactiveCommandRunning = false;
            synchronized (pendingCommands) { pendingCommands.clear(); }
            lastExitCode = null;
            autoRestartScheduled = false;
            setupStatus = getString(R.string.terminal_pack_connecting);
            synchronized (streamLock) { markerCarry.setLength(0); }
            ensureShell();
            notifyState();
        });
    }

    /** Sends keystrokes to the foreground process on the pseudo-terminal. */
    public void sendInput(String text) {
        if (TextUtils.isEmpty(text) || actionLocked || !canAcceptInput()) return;
        BufferedWriter input = shellInput;
        if (input == null) return;
        ioExecutor.execute(() -> {
            try {
                synchronized (streamLock) {
                    if (shellInput != input || !isAlive(shellProcess)) return;
                    input.write(text);
                    input.flush();
                }
            } catch (Exception failure) {
                appendOutput(getString(R.string.terminal_pack_write_error, failure.getMessage()) + "\n");
            }
        });
    }

    /** Query actual Bash command/path candidates in the guest, without changing the live session. */
    public void complete(String prefix, boolean command, java.util.function.Consumer<java.util.List<String>> callback) {
        final String cwd = workingDirectory;
        ioExecutor.execute(() -> {
            java.util.List<String> candidates = new java.util.ArrayList<>();
            Process child = null;
            try {
                ProcessBuilder builder = ProotRuntime.createBashProcessBuilder(this,
                        DebianRootfsManager.getRootfsDir(this), cwd);
                builder.command().add("-c");
                String mode = command && !prefix.contains("/") ? "-c" : "-f";
                builder.command().add("compgen " + mode + " -- " + ShellProtocol.quote(prefix)
                        + " | while IFS= read -r item; do if [ -d \"$item\" ] && [ "
                        + ShellProtocol.quote(mode) + " = -f ]; then printf '%s/\\n' \"${item%/}\"; "
                        + "else printf '%s\\n' \"$item\"; fi; done");
                builder.redirectErrorStream(true);
                child = builder.start();
                final Process running = child;
                Runnable timeout = running::destroy;
                mainHandler.postDelayed(timeout, 4000);
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null && candidates.size() < 512) {
                        if (line.startsWith(prefix)) candidates.add(line);
                    }
                } finally { mainHandler.removeCallbacks(timeout); }
            } catch (Exception ignored) {
                // Completion is optional; the typed command is never modified on failure.
            } finally { if (child != null) child.destroy(); }
            java.util.List<String> result = TerminalCompletion.sorted(candidates);
            mainHandler.post(() -> callback.accept(result));
        });
    }

    public void reportHostOutput(String text) { appendOutput(text + "\n"); }

    public void clearOutput() {
        synchronized (outputLog) {
            outputLog.setLength(0);
            atLineStart = true;
        }
        notifyListenerOutput("\u0000CLEAR\u0000");
    }

    private synchronized void ensureShell() {
        if (stopping || isAlive(shellProcess) || shellStarting) {
            notifyState();
            return;
        }
        shellStarting = true;
        ioExecutor.execute(() -> {
            try {
                if (stopping || isAlive(shellProcess)) return;
                synchronized (streamLock) { markerCarry.setLength(0); }
                boolean showWelcome;
                synchronized (outputLog) { showWelcome = outputLog.length() == 0; }
                if (showWelcome) {
                    appendOutput("Welcome to XFM Terminal\n\n"
                            + "Docs: https://www.debian.org/doc/\n"
                            + "Community: https://www.debian.org/support\n\n"
                            + "Working with packages:\n"
                            + " - Search: apt search <query>\n"
                            + " - Install: apt install <package>\n"
                            + " - Upgrade: apt update && apt upgrade\n"
                            + " - Node.js: npm install / npm start (instala no primeiro uso)\n"
                            + " - Armazenamento: cd /storage/emulated/0/Download (ou /downloads)\n"
                            + " - npm em Downloads: bin-links já desativado para funcionar no Android\n"
                            + " - Bots 24h: bot start <nome> · bot list · bot logs <nome> -f\n\n"
                            + "Report issues at https://bugs.debian.org/\n\n");
                }
                setupStatus = getString(R.string.terminal_pack_connecting);
                updateNotification();
                DebianRootfsManager.CancellationToken cancellation =
                        new DebianRootfsManager.CancellationToken();
                installCancellation = cancellation;
                if (stopping) cancellation.cancel();
                try {
                    DebianRootfsManager.installIfNeeded(this, message -> {
                        setupStatus = message;
                        appendOutput("[Debian] " + message + "\n");
                        updateNotification();
                        notifyState();
                    }, cancellation);
                } finally {
                    if (installCancellation == cancellation) installCancellation = null;
                }
                if (stopping) return;
                File rootfs = DebianRootfsManager.getRootfsDir(this);
                try {
                    ptyAvailable = ensurePtySupport(rootfs);
                } catch (Exception ptyFailure) {
                    ptyAvailable = false;
                    appendOutput("[Terminal] PTY setup failed; starting in basic mode: "
                            + ptyFailure.getMessage() + "\n");
                }
                installBotShim(rootfs);
                installNpmHelpers(rootfs);
                ProcessBuilder builder = ptyAvailable
                        ? ProotRuntime.createPtyShellProcessBuilder(this, rootfs, "/root")
                        : ProotRuntime.createBashProcessBuilder(this, rootfs, "/root");
                applyRuntimeCompatibility(builder);
                handshakeReady = false;
                commandRunning = true;
                Process process = builder.start();
                shellProcess = process;
                shellInput = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
                workingDirectory = validDirectory(workingDirectory);
                if (workingDirectory == null) workingDirectory = "/root";
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_CWD, workingDirectory).apply();
                Thread reader = new Thread(() -> readShellOutput(process), "xfile-terminal-output");
                reader.setDaemon(true);
                reader.start();
                synchronized (streamLock) {
                    shellInput.write("cd -- " + shellQuote(workingDirectory) + " >/dev/null 2>&1 || cd /root || cd /");
                    shellInput.newLine();
                    if (ptyAvailable) {
                        // PS2 must be empty or multi-line setup prints "> > >"; trap keeps the status marker after Ctrl+C.
                        shellInput.write("stty -echo 2>/dev/null; PS2=''; trap ':' INT; export LANG=C.UTF-8 PAGER=cat GIT_PAGER=cat; export TERM=xterm-256color COLORTERM=truecolor; "
                                + "export PS1=''; eval \"$(dircolors -b 2>/dev/null)\" 2>/dev/null || true; "
                                + "alias ls='ls --color=auto'; alias grep='grep --color=auto'");
                    }
                    shellInput.newLine();
                    // Friendly aliases for the public Android storage mounted into the guest.
                    shellInput.write("if [ -d /storage/emulated/0/Download ] && [ ! -e /downloads ]; then "
                            + "ln -s /storage/emulated/0/Download /downloads 2>/dev/null || true; fi; "
                            + "if [ -d /storage/emulated/0/Download ] && [ ! -e /sdcard/Download ]; then "
                            + "ln -s /storage/emulated/0/Download /sdcard/Download 2>/dev/null || true; fi; "
                            + "mkdir -p /root/.npm /tmp/npm-cache /tmp/npm-tmp 2>/dev/null || true");
                    shellInput.newLine();
                    shellInput.write(TerminalNodeBootstrap.startupFunction());
                    shellInput.newLine();
                    shellInput.write("xfm_install_pip_commands; hash -r; "
                            + "xfm-setup() { apt-get update && apt-get install -y coreutils findutils grep less procps debianutils ncurses-bin util-linux; }; "
                            + "for tool in ls mkdir cat grep find which less ps apt apt-get; do "
                            + "command -v \"$tool\" >/dev/null 2>&1 || printf 'Missing Debian command: %s (run xfm-setup)\\n' \"$tool\"; done; "
                            + "[ -x " + BOT_SHIM_PATH + " ] && " + BOT_SHIM_PATH + " resume --quiet </dev/null");
                    shellInput.newLine();
                    shellInput.write(markerCommand());
                    shellInput.newLine();
                    shellInput.flush();
                }
                mainHandler.postDelayed(() -> {
                    if (shellProcess == process && !handshakeReady) {
                        appendOutput("Debian startup handshake timed out; restart the session.\n");
                        process.destroy();
                    }
                }, 15000);
                notifyState();
            } catch (Exception failure) {
                Process failedProcess = shellProcess;
                if (failedProcess != null) failedProcess.destroy();
                handshakeReady = false;
                shellProcess = null;
                shellInput = null;
                setupStatus = null;
                commandRunning = false;
                shellStarting = false;
                if (stopping) return;
                appendOutput(getString(R.string.terminal_pack_start_error, failure.getMessage()) + "\n");
                notifyState();
                Listener current = listener;
                if (current != null) mainHandler.post(current::onShellEnded);
            }
            // shellStarting stays true until handshake (acceptStatusMarker) or process death.
            // Early returns above that leave no live process must clear it:
            if (!isAlive(shellProcess)) shellStarting = false;
        });
    }

    private boolean ensurePtySupport(File rootfs) throws Exception {
        File script = new File(rootfs, "usr/bin/script");
        if (!script.isFile()) {
            appendOutput("[Debian] Installing util-linux for pseudo-terminal support...\n");
            ProcessBuilder installBuilder = ProotRuntime.createBashProcessBuilder(this, rootfs, "/root");
            installBuilder.command().add("-c");
            installBuilder.command().add("apt-get update && apt-get install -y util-linux");
            Process installer = installBuilder.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    installer.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) appendOutput("[Debian] " + line + "\n");
            }
            int exitCode = installer.waitFor();
            if (exitCode != 0 || !script.isFile()) {
                appendOutput("[Terminal] util-linux install returned " + exitCode
                        + "; checking the basic shell instead.\n");
            }
        }
        if (script.isFile()) {
            String normalFailure = verifyPtySupport(rootfs, false);
            if (normalFailure == null) {
                noSeccompRuntime = false;
                return true;
            }
            String compatibleFailure = verifyPtySupport(rootfs, true);
            if (compatibleFailure == null) {
                noSeccompRuntime = true;
                appendOutput("[Terminal] PRoot compatibility mode enabled (seccomp disabled).\n");
                return true;
            }
            appendOutput("[Terminal] PTY probe failed in both modes. Normal: " + normalFailure
                    + "; compatibility: " + compatibleFailure + "\n");
        }
        String basicFailure = verifyBasicShell(rootfs, false);
        if (basicFailure == null) {
            noSeccompRuntime = false;
        } else {
            String compatibleFailure = verifyBasicShell(rootfs, true);
            if (compatibleFailure == null) {
                noSeccompRuntime = true;
                appendOutput("[Terminal] PRoot compatibility mode enabled for basic shell.\n");
            } else {
                throw new IOException("PRoot could not start Debian Bash. Normal mode: "
                        + basicFailure + "; compatibility mode: " + compatibleFailure);
            }
        }
        appendOutput("[Terminal] PTY unavailable; using the verified basic shell. "
                + "Interactive `tty` commands and Ctrl+C may be unavailable.\n");
        return false;
    }

    private String verifyPtySupport(File rootfs, boolean disableSeccomp) throws Exception {
        ProcessBuilder probeBuilder = ProotRuntime.createBashProcessBuilder(this, rootfs, "/root");
        probeBuilder.command().add("-c");
        probeBuilder.command().add("/usr/bin/script -q -c "
                + ShellProtocol.quote("printf XFM_PTY_READY") + " /dev/null");
        applyRuntimeCompatibility(probeBuilder, disableSeccomp);
        return runRuntimeProbe(probeBuilder, "XFM_PTY_READY", "PTY");
    }

    private String verifyBasicShell(File rootfs, boolean disableSeccomp) throws Exception {
        ProcessBuilder probeBuilder = ProotRuntime.createBashProcessBuilder(this, rootfs, "/root");
        probeBuilder.command().add("-c");
        probeBuilder.command().add("printf XFM_SHELL_READY");
        applyRuntimeCompatibility(probeBuilder, disableSeccomp);
        return runRuntimeProbe(probeBuilder, "XFM_SHELL_READY", "Bash");
    }

    /** Returns null on success, otherwise a concise diagnostic suitable for the terminal log. */
    private String runRuntimeProbe(ProcessBuilder builder, String readyMarker, String probeName)
            throws Exception {
        builder.redirectErrorStream(true);
        Process probe = builder.start();
        StringBuilder output = new StringBuilder();
        Thread readerThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    probe.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buffer = new char[512];
                int count;
                while ((count = reader.read(buffer)) != -1 && output.length() < 4096) {
                    output.append(buffer, 0, Math.min(count, 4096 - output.length()));
                }
            } catch (IOException ignored) { }
        }, "xfile-terminal-probe-output");
        readerThread.setDaemon(true);
        readerThread.start();
        boolean finished = probe.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
        if (!finished) {
            probe.destroyForcibly();
            probe.waitFor(1, java.util.concurrent.TimeUnit.SECONDS);
        }
        readerThread.join(1000);
        String captured = output.toString().replace('\n', ' ').replace('\r', ' ').trim();
        if (finished && probe.exitValue() == 0 && captured.contains(readyMarker)) return null;
        String reason = !finished ? "timeout" : describeProbeExit(probe.exitValue());
        if (!captured.isEmpty()) reason += ", output=" + captured;
        appendOutput("[Terminal] " + probeName + " probe: " + reason + "\n");
        return reason;
    }

    private static String describeProbeExit(int exitCode) {
        if (exitCode == 159) return "exit=159 (SIGSYS: process killed by a bad-syscall/seccomp restriction)";
        return "exit=" + exitCode;
    }

    private void applyRuntimeCompatibility(ProcessBuilder builder) {
        applyRuntimeCompatibility(builder, noSeccompRuntime);
    }

    private static void applyRuntimeCompatibility(ProcessBuilder builder, boolean disableSeccomp) {
        if (disableSeccomp) builder.environment().put("PROOT_NO_SECCOMP", "1");
    }

    private void writeStatusProbe() {
        BufferedWriter input = shellInput;
        if (input == null) return;
        ioExecutor.execute(() -> {
            try {
                synchronized (streamLock) {
                    if (shellInput != input) return;
                    input.write(markerCommand());
                    input.newLine();
                    input.flush();
                }
            } catch (Exception ignored) { }
        });
    }

    private String markerCommand() {
        return "builtin printf '\\036XFM_" + markerId + ":%s:%s\\037' \"$?\" \"$PWD\"";
    }

    private void readShellOutput(Process process) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buffer = new char[2048];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                processStreamChunk(process, new String(buffer, 0, count));
            }
        } catch (Exception ignored) { }
        if (shellProcess == process) {
            synchronized (streamLock) {
                if (markerCarry.length() > 0) appendOutput(markerCarry.toString());
                markerCarry.setLength(0);
            }
            handshakeReady = false;
            setupStatus = null;
            shellProcess = null;
            shellInput = null;
            commandRunning = false;
            interactiveCommandRunning = false;
            shellStarting = false;
            notifyState();
            Listener current = listener;
            if (current != null) mainHandler.post(current::onShellEnded);
            // Auto-restart once after unexpected death (memory kill, crash, exit).
            if (!stopping && !autoRestartScheduled) {
                autoRestartScheduled = true;
                mainHandler.postDelayed(() -> {
                    if (stopping || isAlive(shellProcess) || shellStarting) return;
                    appendOutput("[Terminal] Session ended unexpectedly — restarting…\n");
                    ensureShell();
                }, 600);
            }
        }
    }

    private void processStreamChunk(Process process, String chunk) {
        synchronized (streamLock) {
            if (shellProcess != process) return;
            markerCarry.append(chunk);
            while (true) {
                String buffered = markerCarry.toString();
                int markerAt = buffered.indexOf(markerPrefix);
                if (!handshakeReady) {
                    // Everything before the first marker is shell setup noise (input echo, prompts).
                    if (markerAt < 0 || buffered.indexOf('\u001f', markerAt) < 0) return;
                    for (String line : buffered.substring(0, markerAt).split("\r?\n")) {
                        if (line.startsWith("Missing Debian command:")) appendOutput(line + "\n");
                    }
                    markerCarry.delete(0, markerAt);
                    buffered = markerCarry.toString();
                    markerAt = 0;
                }
                if (markerAt < 0) {
                    int safeLength = ShellProtocol.safeOutputLength(buffered, markerPrefix);
                    if (safeLength > 0) {
                        appendOutput(buffered.substring(0, safeLength));
                        markerCarry.delete(0, safeLength);
                    }
                    return;
                }
                if (markerAt > 0) {
                    appendOutput(buffered.substring(0, markerAt));
                    markerCarry.delete(0, markerAt);
                    buffered = markerCarry.toString();
                    markerAt = 0;
                }
                int end = buffered.indexOf('\u001f', markerPrefix.length());
                if (end < 0) return;
                String status = buffered.substring(markerPrefix.length(), end);
                markerCarry.delete(0, end + 1);
                acceptStatusMarker(status);
            }
        }
    }

    private void acceptStatusMarker(String status) {
        int separator = status.indexOf(':');
        if (separator <= 0) return;
        try {
            lastExitCode = Integer.parseInt(status.substring(0, separator));
        } catch (NumberFormatException ignored) {
            return;
        }
        String directory = validDirectory(status.substring(separator + 1));
        if (directory != null) {
            workingDirectory = directory;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_CWD, directory).apply();
        }
        handshakeReady = true;
        setupStatus = null;
        commandRunning = false;
        interactiveCommandRunning = false;
        autoRestartScheduled = false;
        shellStarting = false;
        notifyState();
        final String queued;
        synchronized (pendingCommands) { queued = pendingCommands.pollFirst(); }
        if (queued != null && !queued.isEmpty()) {
            mainHandler.post(() -> executeCommand(queued));
        }
    }

    private String validDirectory(String value) {
        if (value == null || value.isEmpty() || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) return null;
        String path = value;
        if (!path.startsWith("/")) return null;
        for (int i = 0; i < path.length(); i++) if (path.charAt(i) < 0x20) return null;
        while (path.contains("//")) path = path.replace("//", "/");
        return path;
    }

    private static String shellQuote(String value) {
        return ShellProtocol.quote(value);
    }

    private static boolean isAlive(Process process) {
        if (process == null) return false;
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException alive) {
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void appendOutput(String text) {
        if (text == null || text.isEmpty()) return;
        synchronized (outputLog) {
            outputLog.append(text);
            atLineStart = text.endsWith("\n");
            if (outputLog.length() > MAX_OUTPUT_CHARS) {
                int trimTo = outputLog.length() - (MAX_OUTPUT_CHARS * 4 / 5);
                int newline = outputLog.indexOf("\n", trimTo);
                outputLog.delete(0, newline >= 0 ? newline + 1 : trimTo);
            }
            notifyListenerOutput(text);
        }
    }

    private void notifyListenerOutput(String text) {
        Listener current = listener;
        if (current == null) return;
        mainHandler.post(() -> {
            if (listener == current) current.onOutput(text);
        });
    }

    private void notifyState() {
        refreshKeepAlive();
        updateNotification();
        Listener current = listener;
        if (current == null) return;
        boolean busy = commandRunning;
        String cwd = workingDirectory;
        Integer code = lastExitCode;
        boolean locked = actionLocked;
        mainHandler.post(() -> {
            Listener latest = listener;
            if (latest == current) latest.onState(busy, cwd, code, locked);
        });
    }

    private void sendSessionStopped() {
        Listener current = listener;
        if (current != null) mainHandler.post(current::onSessionStopped);
    }

    private void stopShell() {
        Process process = shellProcess;
        BufferedWriter input = shellInput;
        handshakeReady = false;
        ptyAvailable = false;
        interactiveCommandRunning = false;
        shellProcess = null;
        shellInput = null;
        commandRunning = false;
        if (input != null) {
            try { input.close(); } catch (Exception ignored) { }
        }
        if (process == null) return;
        // Bots run in their own sessions; stop them cleanly before the PRoot tracer goes away so no
        // process is left running outside the guest. They stay enabled and return with the session.
        Thread shutdown = new Thread(() -> {
            haltBots();
            try { process.destroy(); } catch (Exception ignored) { }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { process.destroyForcibly(); } catch (Exception ignored) { }
            }
        }, "xfile-terminal-shutdown");
        shutdown.setDaemon(true);
        shutdown.start();
    }

    private void haltBots() {
        Process helper = null;
        try {
            File rootfs = DebianRootfsManager.getRootfsDir(this);
            if (!new File(rootfs, BOT_SHIM_PATH.substring(1)).isFile()) return;
            ProcessBuilder builder = ProotRuntime.createBashProcessBuilder(this, rootfs, "/root");
            builder.command().add("-c");
            builder.command().add(BOT_SHIM_PATH + " halt");
            builder.redirectErrorStream(true);
            helper = builder.start();
            long deadline = android.os.SystemClock.uptimeMillis() + 8000;
            while (isAlive(helper) && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(100);
        } catch (Exception ignored) {
            // Best effort: destroying the shell below still ends the guest session.
        } finally {
            if (helper != null) helper.destroy();
        }
    }

    private void installBotShim(File rootfs) {
        try (java.io.InputStream in = getAssets().open(BOT_SHIM_ASSET)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            DebianRootfsManager.installRuntimeFile(rootfs, BOT_SHIM_PATH, out.toByteArray(), 0755);
        } catch (Exception failure) {
            appendOutput("[Terminal] Could not install the bot supervisor: " + failure.getMessage() + "\n");
        }
    }

    /** Installs the npm/PRoot helpers (fs shim and filesystem doctor) inside the guest rootfs. */
    private void installNpmHelpers(File rootfs) {
        installGuestAsset(rootfs, NPM_SHIM_ASSET, TerminalNodeBootstrap.SHIM_PATH, 0644);
        installGuestAsset(rootfs, NPM_DOCTOR_ASSET, TerminalNodeBootstrap.DOCTOR_PATH, 0644);
    }

    private void installGuestAsset(File rootfs, String asset, String guestPath, int mode) {
        try (java.io.InputStream in = getAssets().open(asset)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            DebianRootfsManager.installRuntimeFile(rootfs, guestPath, out.toByteArray(), mode);
        } catch (Exception failure) {
            appendOutput("[Terminal] Could not install " + guestPath + ": " + failure.getMessage() + "\n");
        }
    }

    /**
     * Holds the CPU and Wi-Fi awake only while there is work to keep alive: a foreground command
     * or at least one enabled background bot. An idle terminal lets the device sleep normally.
     */
    private void refreshKeepAlive() {
        if (stopping) return;
        if (commandRunning || hasEnabledBots()) acquireKeepAlive();
        else releaseKeepAlive();
    }

    private boolean hasEnabledBots() {
        try {
            File bots = new File(DebianRootfsManager.getRootfsDir(this), "root/.xfm/bots");
            File[] entries = bots.listFiles();
            if (entries == null) return false;
            for (File entry : entries) if (new File(entry, "enabled").isFile()) return true;
        } catch (RuntimeException ignored) { }
        return false;
    }

    boolean isKeepAliveHeld() {
        PowerManager.WakeLock lock = wakeLock;
        return lock != null && lock.isHeld();
    }

    private synchronized void acquireKeepAlive() {
        try {
            if (wakeLock == null) {
                PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (power != null) {
                    wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xfm:terminal-session");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
            if (wifiLock == null) {
                WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "xfm:terminal-session");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
        } catch (RuntimeException ignored) {
            // Some ROMs refuse locks; the session still works with normal power management.
        }
    }

    private synchronized void releaseKeepAlive() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (RuntimeException ignored) { }
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (RuntimeException ignored) { }
    }

    private void cancelInstallation() {
        DebianRootfsManager.CancellationToken cancellation = installCancellation;
        if (cancellation != null) cancellation.cancel();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.terminal_pack_notification_channel), NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.terminal_pack_notification_channel_desc));
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, TerminalPackActivity.class)
                .putExtra(TerminalPackActivity.EXTRA_TERMINAL_PACK, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(this, 741,
                open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent toggleIntent = PendingIntent.getService(this, 742,
                new Intent(this, TerminalActionLockService.class).setAction(ACTION_TOGGLE_LOCK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopIntent = PendingIntent.getService(this, 743,
                new Intent(this, TerminalActionLockService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String content = actionLocked
                ? getString(R.string.terminal_pack_notification_locked)
                : (setupStatus != null ? setupStatus
                : getString(R.string.terminal_pack_notification_active,
                workingDirectory == null ? "" : workingDirectory));
        if (!actionLocked && setupStatus == null && isKeepAliveHeld()) content += " · CPU ativa";
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.terminal_24px)
                .setContentTitle(getString(R.string.terminal_pack_title))
                .setContentText(content)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(android.R.drawable.ic_lock_idle_lock,
                        getString(actionLocked ? R.string.terminal_pack_unlock : R.string.terminal_pack_action_lock), toggleIntent)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        getString(R.string.terminal_pack_end_session), stopIntent)
                .build();
    }

    private void updateNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && !stopping) manager.notify(NOTIFICATION_ID, buildNotification());
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
    }

    private void sendStateBroadcast() {
        Intent state = new Intent(ACTION_STATE).setPackage(getPackageName())
                .putExtra("locked", actionLocked);
        sendBroadcast(state);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // The user can dismiss the task while keeping the terminal session in the notification.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        stopping = true;
        cancelInstallation();
        stopShell();
        releaseKeepAlive();
        ioExecutor.shutdownNow();
        listener = null;
        stopForegroundCompat();
        super.onDestroy();
    }
}
