#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
cd "$ROOT"
javac --release 17 -d "$OUT" \
  app/src/main/java/io/github/abdurazaaqmohammed/feature/ai/AiTextSanitizer.java \
  app/src/main/java/io/github/abdurazaaqmohammed/ui/editor/HexAsciiFormatter.java \
  tools/rendering-tests/RenderingHelpersSmoke.java
java -cp "$OUT" io.github.abdurazaaqmohammed.tools.RenderingHelpersSmoke
python3 - <<'PY'
import xml.etree.ElementTree as ET
from pathlib import Path
root = Path('app/src/main/res/layout')
for path in (root / 'activity_terminal_pack.xml', root / 'item_hex_row.xml'):
    ET.parse(path)
print('PASS changed Android XML layouts parse')
asset = Path('app/src/main/assets/terminal_banner.txt').read_bytes()
assert asset and all(0x20 <= b <= 0x7e or b in (0x0a, 0x0d) for b in asset), 'banner is not printable ASCII'
print('PASS terminal banner contains printable ASCII only')
PY
