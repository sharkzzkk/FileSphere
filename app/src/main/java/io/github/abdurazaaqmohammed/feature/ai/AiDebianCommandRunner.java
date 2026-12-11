package io.github.abdurazaaqmohammed.feature.ai;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.github.abdurazaaqmohammed.feature.system.shell.DebianRootfsManager;
import io.github.abdurazaaqmohammed.feature.system.shell.ProotRuntime;

/** Executes an approved agent command inside the same Debian/PRoot guest as the terminal. */
final class AiDebianCommandRunner implements AiCodeAgent.CommandRunner {
    private static final int MAX_OUTPUT = 64 * 1024;
    private final Context context;
    private final String guestCwd;

    AiDebianCommandRunner(Context context, String guestCwd) {
        this.context = context.getApplicationContext();
        this.guestCwd = guestCwd;
    }

    @Override public String run(String command) throws Exception {
        if (!DebianRootfsManager.isInstalled(context)) throw new IOException("Debian ainda não foi instalado.");
        ProcessBuilder builder = ProotRuntime.createShellProcessBuilder(context,
                DebianRootfsManager.getRootfsDir(context), guestCwd);
        List<String> args = new ArrayList<>(builder.command());
        int bash = args.lastIndexOf("/bin/bash");
        if (bash < 0) throw new IOException("Não foi possível preparar o shell Debian.");
        args.subList(bash, args.size()).clear();
        args.add("/bin/bash"); args.add("--noprofile"); args.add("--norc"); args.add("-c"); args.add(command);
        builder.command(args).redirectErrorStream(true);
        Process process = builder.start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> copyBounded(process.getInputStream(), output), "ai-debian-output");
        reader.setDaemon(true); reader.start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
            reader.join(1000);
            return "Comando encerrado: excedeu o limite de 60 segundos.\n" + output.toString("UTF-8");
        }
        reader.join(2000);
        return "exit=" + process.exitValue() + "\n" + output.toString("UTF-8");
    }

    private static void copyBounded(InputStream input, ByteArrayOutputStream output) {
        try (InputStream in = input) {
            byte[] buffer = new byte[2048]; int n;
            while ((n = in.read(buffer)) != -1) {
                synchronized (output) {
                    int remaining = MAX_OUTPUT - output.size();
                    if (remaining > 0) output.write(buffer, 0, Math.min(n, remaining));
                }
            }
        } catch (IOException ignored) { }
    }
}
