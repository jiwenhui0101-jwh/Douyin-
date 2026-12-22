#!/usr/bin/env python3
"""Inject a one-shot reset at the end of the live-room resolution callback."""
from pathlib import Path
import re
import sys

ROOM_SIGNATURE = "onRoom(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
COUNT_SIGNATURE = "onCount(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"
HELPER = "Lcom/jiwenhui/audiencecounter/AiboAutoOpenDouyin;"

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_auto_open_douyin.py <decoded-apk-dir>")

root = Path(sys.argv[1])
candidates = []
for path in root.glob("smali*/com/jiwenhui/audiencecounter/MainActivity$*.smali"):
    source = path.read_text(encoding="utf-8")
    if ROOM_SIGNATURE in source and COUNT_SIGNATURE in source:
        candidates.append((path, source))

if len(candidates) != 1:
    raise SystemExit(
        "expected exactly one MainActivity listener with onRoom/onCount callbacks; "
        f"found {len(candidates)}"
    )

path, source = candidates[0]
method_re = re.compile(r"(?m)^\.method\b[^\n]*$")

def inject_before_final_return(text: str) -> str:
    start = next((m.start() for m in method_re.finditer(text)
                  if ROOM_SIGNATURE in m.group(0)), -1)
    if start < 0:
        raise SystemExit("onRoom callback method not found")
    end = text.find(".end method", start)
    if end < 0:
        raise SystemExit("unterminated onRoom callback")
    block = text[start:end]
    call_name = "AiboAutoOpenDouyin;->onNewQuery()V"
    if call_name in block:
        return text

    returns = list(re.finditer(r"(?m)^[ \t]*return-void[ \t]*$", block))
    if not returns:
        raise SystemExit("onRoom callback has no return-void")
    insertion = returns[-1].start()
    call = f"    invoke-static {{}}, {HELPER}->onNewQuery()V\n"
    block = block[:insertion] + call + block[insertion:]
    return text[:start] + block + text[end:]

source = inject_before_final_return(source)
path.write_text(source, encoding="utf-8")
print(f"New-query reset hook inserted before onRoom return in {path}")
