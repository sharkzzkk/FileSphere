package io.github.abdurazaaqmohammed.feature.system.shell;

import io.github.abdurazaaqmohammed.plugins.ipc.PluginCommandLine;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Runs the production frame implementation against a real Bash, not a mocked filesystem. */
public final class TerminalHostSmoke {
    static int passed;
    static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
        passed++; System.out.println("PASS " + description);
    }
    static final String MARKER = "\u001eXFM_TEST:";
    static final String STATUS = "builtin printf '\\036XFM_TEST:%s:%s\\037' \"$?\" \"$PWD\"";
    record Result(int code, String cwd, String output) {}
    static Result run(BufferedWriter writer, Reader reader, String command) throws Exception {
        writer.write(ShellProtocol.frame(command, STATUS)); writer.newLine(); writer.flush();
        StringBuilder b = new StringBuilder(); int c;
        while ((c = reader.read()) != -1 && c != 31) b.append((char)c);
        int m = b.lastIndexOf(MARKER); if (m < 0) throw new AssertionError("No frame: " + b);
        String[] parts = b.substring(m+MARKER.length()).split(":",2);
        return new Result(Integer.parseInt(parts[0]),parts[1],b.substring(0,m));
    }
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("xfm-terminal-test-");
        Process shell = new ProcessBuilder("/bin/bash","--noprofile","--norc").directory(temp.toFile()).redirectErrorStream(true).start();
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(shell.getOutputStream(), StandardCharsets.UTF_8));
             Reader r = new InputStreamReader(shell.getInputStream(), StandardCharsets.UTF_8)) {
            check(run(w,r,"pwd").cwd.equals(temp.toString()),"pwd initial directory");
            check(run(w,r,"mkdir -p 'a b'/nested && cd 'a b'").cwd.equals(temp+"/a b"),"mkdir and persistent cd with spaces");
            check(run(w,r,"pwd").output.trim().equals(temp+"/a b"),"pwd after separate command");
            check(run(w,r,"touch 'note.txt'; printf 'alpha\\nbeta\\n' > note.txt; ls -a").output.contains("note.txt"),"touch, redirection, ls -a");
            check(run(w,r,"cat note.txt | grep beta").output.trim().equals("beta"),"cat and grep pipeline");
            check(run(w,r,"head -n 1 note.txt; tail -n 1 note.txt").output.equals("alpha\nbeta\n"),"head and tail arguments");
            check(run(w,r,"cp note.txt copy.txt; mv copy.txt nested/moved.txt; find . -name moved.txt").output.contains("./nested/moved.txt"),"cp, mv, find");
            check(run(w,r,"chmod 600 note.txt; stat -c %a note.txt").output.trim().equals("600"),"chmod changes actual file mode");
            check(run(w,r,"which ls; whoami; uname -s").output.contains("Linux"),"which, whoami, uname");
            check(run(w,r,"ps -p $$ -o pid=").code==0,"ps real Bash PID");
            check(run(w,r,"sleep 30 & child=$!; kill \"$child\"; wait \"$child\"; true").code==0,"kill own test process");
            check(run(w,r,"apt --version; apt-get --version").output.contains("apt"),"apt and apt-get version");
            check(run(w,r,"cat").code==0,"stdin-reading program cannot eat protocol");
            String ttyFrame = ShellProtocol.interactiveFrame("read -r value; printf '%s' \"$value\"", STATUS);
            check(ttyFrame.contains("stty echo") && !ttyFrame.contains("</dev/null"),"interactive frame opts into PTY input");
            check(ttyFrame.contains("stty -echo") && ttyFrame.contains(STATUS),"interactive frame restores terminal state before marker");
            check(!ShellProtocol.requiresInteractive("npm install"),"npm install remains a normal foreground command");
            check(ShellProtocol.requiresInteractive("npm start"),"npm start automatically receives PTY input and Ctrl+C");
            check(ShellProtocol.requiresInteractive("cd bot && npm start"),"npm start is detected after cd and shell chaining");
            check(ShellProtocol.requiresInteractive("npm run dev"),"npm run scripts automatically receive a PTY");
            check(ShellProtocol.requiresInteractive("npm init"),"interactive npm init wizard automatically receives a PTY");
            check(ShellProtocol.requiresInteractive("npm create vite@latest"),"interactive npm create wizard automatically receives a PTY");
            check(ShellProtocol.requiresInteractive("npm --prefix ./bot start"),"npm --prefix start automatically receives a PTY");
            check(ShellProtocol.requiresInteractive("npm --workspace bot run dev"),"npm workspace scripts automatically receive a PTY");
            check(ShellProtocol.requiresInteractive("npm test"),"npm test automatically receives a PTY for long-running test processes");
            check(ShellProtocol.requiresInteractive("node index.js"),"node scripts automatically receive a PTY");
            check(ShellProtocol.requiresInteractive("npx vite --host 0.0.0.0"),"npx tools automatically receive a PTY");
            check(!ShellProtocol.requiresInteractive("ls -la"),"ordinary shell commands keep isolated stdin");
            check(run(w,r,"echo 'unterminated").code!=0,"syntax error returns exit status");
            check(run(w,r,"echo recovered").output.trim().equals("recovered"),"session survives syntax error");
            check(run(w,r,"set -e").code==0,"user can enable errexit");
            check(run(w,r,"false").code==1,"failed command still emits status with errexit");
            check(run(w,r,"echo recovered").output.trim().equals("recovered"),"session survives failure with errexit");
            check(run(w,r,"set +e").code==0,"user can restore errexit");
            check(run(w,r,"cd /no-such-xfm-test-path").code!=0,"Linux error exit code");
            check(run(w,r,"pwd").cwd.equals(temp+"/a b"),"failed cd preserves directory");
            check(run(w,r,"cd ..; cd 'a b'/nested; cd ../..").cwd.equals(temp.toString()),"relative paths");
            check(run(w,r,"cd " + ShellProtocol.quote(temp+"/a b") + "; rm note.txt nested/moved.txt; rmdir nested; cd ..; rmdir 'a b'").code==0,"absolute paths, rm and rmdir");
            check(!Files.exists(temp.resolve("a b")),"real filesystem changes verified");
            check(run(w,r,"echo \"a'b\"").output.trim().equals("a'b"),"shell quoting preserves literal apostrophe");
            check(ShellProtocol.safeOutputLength("abc"+MARKER.substring(0,3), MARKER)==3,"split status marker retained");
            check(ShellProtocol.safeOutputLength("prompt",MARKER)==6,"ordinary output not delayed");
            check(TerminalCompletion.word("cd /ro",6).prefix().equals("/ro"),"path completion token");
            check(TerminalCompletion.word("pw",2).command(),"command completion token");
            check(TerminalCompletion.commonPrefix(List.of("/root/a","/root/abc")).equals("/root/a"),"common completion prefix");
            check(TerminalCompletion.escape("a b").equals("a\\ b"),"completion escapes spaces");
            check(PluginCommandLine.parse("plugin run com.example uppercase 'hello world' \"\" a\\ b").equals(List.of("plugin","run","com.example","uppercase","hello world","","a b")),"plugin argument parser");
            boolean rejected=false; try { PluginCommandLine.parse("plugin 'unclosed"); } catch(IllegalArgumentException e) { rejected=true; }
            check(rejected,"invalid plugin syntax rejected");
            check(PluginCommandLine.parse("plugin run pkg echo '$(pwd)'").get(4).equals("$(pwd)"),"plugin args are never evaluated as shell code");
            if (run(w,r,"command -v less").code==0) check(run(w,r,"printf 'pager test\\n' | less").output.contains("pager test"),"less pipe mode");
            else System.out.println("SKIP less: not installed on host");
        } finally { shell.destroy(); try (var walk=Files.walk(temp)) { for(Path p:walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); } }
        System.out.println("TOTAL " + passed + " passed");
    }
}
