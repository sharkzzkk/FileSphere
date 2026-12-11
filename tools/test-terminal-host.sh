#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
SRC=app/src/main/java/io/github/abdurazaaqmohammed
javac --release 17 -d "$OUT" "$SRC/feature/system/shell/ShellProtocol.java" "$SRC/feature/system/shell/TerminalCompletion.java" "$SRC/feature/system/shell/TerminalNodeBootstrap.java" "$SRC/feature/system/shell/ProotConfig.java" "$SRC/plugins/ipc/PluginCommandLine.java" tools/terminal-tests/TerminalHostSmoke.java tools/terminal-tests/TerminalNodeBootstrapSmoke.java
timeout 45 java -cp "$OUT" io.github.abdurazaaqmohammed.feature.system.shell.TerminalHostSmoke
java -cp "$OUT" io.github.abdurazaaqmohammed.feature.system.shell.TerminalNodeBootstrapSmoke
