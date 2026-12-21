#!/usr/bin/env python3
"""Patch FloatingIsland hooks for auto alignment, compact pill styling and manual-drag grace."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_overlay_island.py <decoded-apk-dir>")
root = Path(sys.argv[1])
matches = list(root.glob("smali*/com/jiwenhui/audiencecounter/FloatingIsland.smali"))
if len(matches) != 1:
    raise SystemExit(f"expected one FloatingIsland.smali, found {len(matches)}")
path = matches[0]
text = path.read_text(encoding="utf-8")

# Register the live overlay instance before first display and after its root view exists.
show_start = ".method public final show(Ljava/lang/String;)Z"
s = text.find(show_start)
if s < 0:
    raise SystemExit("FloatingIsland.show(String) was not found")
e = text.find(".end method", s)
block = text[s:e]
root_assign = "iput-object v0, p0, Lcom/jiwenhui/audiencecounter/FloatingIsland;->root:Landroid/widget/LinearLayout;"
if "AiboOverlayPositioning;->onIslandShown" not in block:
    if root_assign not in block:
        raise SystemExit("show() root assignment marker was not found")
    block = block.replace(root_assign, root_assign + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandShown(Ljava/lang/Object;)V", 1)
    text = text[:s] + block + text[e:]

# Restyle/reposition whenever the real count is updated.
u = ".method public final updateCount(Ljava/lang/String;)V"
s = text.find(u)
if s < 0:
    raise SystemExit("FloatingIsland.updateCount(String) was not found")
e = text.find(".end method", s)
block = text[s:e]
call = "    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandUpdated(Ljava/lang/Object;)V"
if "AiboOverlayPositioning;->onIslandUpdated" not in block:
    block = block.rstrip() + "\n" + call + "\n"
    text = text[:s] + block + text[e:]

# Clear the weak reference when the island is removed.
h = ".method public final hide()V"
s = text.find(h)
if s < 0:
    raise SystemExit("FloatingIsland.hide() was not found")
e = text.find(".end method", s)
block = text[s:e]
if "AiboOverlayPositioning;->onIslandHidden" not in block:
    marker = "    .line 128"
    if marker not in block:
        raise SystemExit("hide() insertion point was not found")
    block = block.replace(marker, marker + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandHidden(Ljava/lang/Object;)V", 1)
    text = text[:s] + block + text[e:]

# Pause auto placement briefly while the user actively drags the island.
drag = ".method private static final installDrag$lambda$10("
s = text.find(drag)
if s >= 0:
    e = text.find(".end method", s)
    block = text[s:e]
    moved = "iput-boolean v1, p5, Lkotlin/jvm/internal/Ref$BooleanRef;->element:Z"
    if "AiboOverlayPositioning;->noteManualDrag" not in block:
        if moved in block:
            block = block.replace(moved, moved + "\n    invoke-static {p3}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->noteManualDrag(Ljava/lang/Object;)V", 1)
            text = text[:s] + block + text[e:]

path.write_text(text, encoding="utf-8")
print(f"Adaptive viewer-count alignment hooks patched: {path}")
