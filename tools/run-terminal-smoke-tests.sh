#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
cd "$ROOT"
javac -d "$OUT" \
  app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/ShellProtocol.java \
  app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/TerminalCompletion.java \
  app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/TerminalNodeBootstrap.java \
  app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/ProotConfig.java \
  app/src/main/java/io/github/abdurazaaqmohammed/plugins/ipc/PluginCommandLine.java \
  tools/terminal-tests/TerminalHostSmoke.java \
  tools/terminal-tests/TerminalNodeBootstrapSmoke.java
java -cp "$OUT" io.github.abdurazaaqmohammed.feature.system.shell.TerminalHostSmoke
java -cp "$OUT" io.github.abdurazaaqmohammed.feature.system.shell.TerminalNodeBootstrapSmoke

# Pure-Java smoke checks for the AI text renderer and hex-editor ASCII column.
bash tools/test-rendering-helpers.sh
