#!/usr/bin/env python3
"""Inject one reset hook when the listener resolves a new live-room query."""
from pathlib import Path
import re
import sys

ROOM_SIGNATURE = "onRoom(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
HELPER = "Lcom/jiwenhui/audiencecounter/AiboAutoOpenDouyin;"

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_auto_open_douyin.py <decoded-apk-dir>")

root = Path(sys.argv[1])
candidates = []
for path in root.glob("smali*/com/jiwenhui/audiencecounter/MainActivity$*.smali"):
    source = path.read_text(encoding="utf-8")
    if ROOM_SIGNATURE in source:
        candidates.append((path, source))

if len(candidates) != 1:
    raise SystemExit(
        "expected exactly one MainActivity listener with onRoom callback; "
        f"found {len(candidates)}"
    )

path, source = candidates[0]
method_re = re.compile(r"(?m)^\.method\b[^\n]*$")
start = next((m.start() for m in method_re.finditer(source)
              if ROOM_SIGNATURE in m.group(0)), -1)
if start < 0:
    raise SystemExit("onRoom callback method not found")
end = source.find(".end method", start)
if end < 0:
    raise SystemExit("unterminated onRoom callback")
block = source[start:end]
if "AiboAutoOpenDouyin;->onNewQuery()V" not in block:
    locals_match = re.search(r"(?m)^[ \t]*\.(?:locals|registers)\s+\d+\s*$", block)
    if not locals_match:
        raise SystemExit("onRoom callback has no .locals/.registers directive")
    insertion = locals_match.end()
    block = (block[:insertion] + "\n    invoke-static {}, " + HELPER
             + "->onNewQuery()V" + block[insertion:])
    source = source[:start] + block + source[end:]

path.write_text(source, encoding="utf-8")
print(f"New-query reset hook inserted into {path}")
