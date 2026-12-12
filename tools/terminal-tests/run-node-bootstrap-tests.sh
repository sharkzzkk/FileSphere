#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT_DIR="${TMPDIR:-/tmp}/xfm-node-bootstrap-test-$$"
trap 'rm -rf "$OUT_DIR"' EXIT
mkdir -p "$OUT_DIR/classes"

printf '[1/2] Compilando smoke test do bootstrap...\n'
javac -d "$OUT_DIR/classes" \
  "$ROOT_DIR/app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/TerminalNodeBootstrap.java" \
  "$ROOT_DIR/app/src/main/java/io/github/abdurazaaqmohammed/feature/system/shell/ProotConfig.java" \
  "$ROOT_DIR/tools/terminal-tests/TerminalNodeBootstrapSmoke.java"

printf '[2/2] Executando cenários de instalação, cache corrompido e fallback de registry...\n'
java -cp "$OUT_DIR/classes" \
  io.github.abdurazaaqmohammed.feature.system.shell.TerminalNodeBootstrapSmoke

printf 'PASS: bootstrap Node/npm validado com sintaxe Bash, dpkg guard, cache e retry de registry.\n'
