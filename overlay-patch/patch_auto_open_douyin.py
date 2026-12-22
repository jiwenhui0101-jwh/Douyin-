#!/usr/bin/env python3
"""Inject one-shot Douyin auto-open calls into the existing listener callbacks."""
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


def inject_before_return(text: str, signature: str, call: str) -> str:
    marker = ".method "
    start = -1
    for match in re.finditer(r"(?m)^\.method\b[^\n]*$", text):
        if signature in match.group(0):
            start = match.start()
            break
    if start < 0:
        raise SystemExit(f"callback method not found: {signature}")

    end = text.find(".end method", start)
    if end < 0:
        raise SystemExit(f"unterminated callback method: {signature}")
    block = text[start:end]
    if call.split("->")[-1].split("(")[0] in block:
        return text

    returns = list(re.finditer(r"(?m)^[ \t]*return-void[ \t]*$", block))
    if not returns:
        raise SystemExit(f"return-void not found in callback: {signature}")
    insertion = returns[-1].start()
    block = block[:insertion] + call + "\n" + block[insertion:]
    return text[:start] + block + text[end:]


source = inject_before_return(
    source,
    ROOM_SIGNATURE,
    "    invoke-static/range {p2 .. p3}, "
    + HELPER
    + "->onRoom(Ljava/lang/String;Ljava/lang/String;)V",
)
source = inject_before_return(
    source,
    COUNT_SIGNATURE,
    "    invoke-static {p0}, "
    + HELPER
    + "->onCountReady(Ljava/lang/Object;)V",
)
path.write_text(source, encoding="utf-8")

# Update the old tutorial sentence if it is present in the decoded MainActivity.
main_matches = list(root.glob("smali*/com/jiwenhui/audiencecounter/MainActivity.smali"))
if len(main_matches) == 1:
    main_path = main_matches[0]
    main = main_path.read_text(encoding="utf-8")
    old = "灵动岛显示人数后，点一下即可返回本软件。"
    new = "获取到人数后自动跳转抖音直播间，灵动岛继续显示实时人数。"
    if old in main:
        main_path.write_text(main.replace(old, new, 1), encoding="utf-8")

print(f"Auto-open Douyin hooks inserted into {path}")
