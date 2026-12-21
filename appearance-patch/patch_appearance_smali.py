#!/usr/bin/env python3
"""Patch original MainActivity and FloatingIsland for appearance + adaptive count placement."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_appearance_smali.py <decoded-apk-dir>")
root = Path(sys.argv[1])

def find_smali(name: str) -> Path:
    matches = list(root.glob(f"smali*/com/jiwenhui/audiencecounter/{name}.smali"))
    if len(matches) != 1:
        raise SystemExit(
            f"expected exactly one {name}.smali under smali*/com/jiwenhui/audiencecounter, found {len(matches)}"
        )
    return matches[0]

main_path = find_smali("MainActivity")
main = main_path.read_text(encoding="utf-8")

create_marker = "invoke-virtual {v1, v2}, Lcom/jiwenhui/audiencecounter/MainActivity;->setContentView(Landroid/view/View;)V"
if "AiboAppearance;->installSettingsEntry" not in main:
    if create_marker not in main:
        raise SystemExit("could not locate MainActivity.setContentView call")
    main = main.replace(
        create_marker,
        create_marker
        + "\n\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->installSettingsEntry(Landroid/app/Activity;)V"
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applySavedBackground(Landroid/app/Activity;)V",
        1,
    )

resume_marker = "invoke-super {p0}, Landroid/app/Activity;->onResume()V"
if "AiboAppearance;->applyCurrentFloatingAlpha" not in main:
    if resume_marker not in main:
        raise SystemExit("could not locate MainActivity.onResume super call")
    main = main.replace(
        resume_marker,
        resume_marker
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applySavedBackground(Landroid/app/Activity;)V"
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applyCurrentFloatingAlpha(Landroid/app/Activity;)V",
        1,
    )
main_path.write_text(main, encoding="utf-8")

floating_path = find_smali("FloatingIsland")
floating = floating_path.read_text(encoding="utf-8")

# Keep the existing alpha feature, then register/style the island once the root is attached.
show_start = ".method public final show(Ljava/lang/String;)Z"
start = floating.find(show_start)
if start < 0:
    raise SystemExit("could not locate FloatingIsland.show(String)")
end = floating.find(".end method", start)
if end < 0:
    raise SystemExit("unterminated FloatingIsland.show(String)")
block = floating[start:end]
latest_marker = "iput-object p1, p0, Lcom/jiwenhui/audiencecounter/FloatingIsland;->latestCount:Ljava/lang/String;"
if "AiboAppearance;->applyFloatingIslandAlpha" not in block:
    if latest_marker not in block:
        raise SystemExit("could not locate FloatingIsland.latestCount assignment")
    block = block.replace(
        latest_marker,
        latest_marker
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applyFloatingIslandAlpha(Ljava/lang/Object;)V",
        1,
    )
root_assign = "iput-object v0, p0, Lcom/jiwenhui/audiencecounter/FloatingIsland;->root:Landroid/widget/LinearLayout;"
if "AiboOverlayPositioning;->onIslandShown" not in block:
    if root_assign not in block:
        raise SystemExit("could not locate FloatingIsland root assignment")
    block = block.replace(
        root_assign,
        root_assign
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandShown(Ljava/lang/Object;)V",
        1,
    )
floating = floating[:start] + block + floating[end:]

# Re-apply the compact black pill after each count update.
update_start = ".method public final updateCount(Ljava/lang/String;)V"
start = floating.find(update_start)
if start < 0:
    raise SystemExit("could not locate FloatingIsland.updateCount(String)")
end = floating.find(".end method", start)
block = floating[start:end]
if "AiboOverlayPositioning;->onIslandUpdated" not in block:
    marker = "    return-void"
    if marker not in block:
        raise SystemExit("could not locate updateCount return")
    block = block.replace(
        marker,
        "    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandUpdated(Ljava/lang/Object;)V\n"
        + marker,
        1,
    )
    floating = floating[:start] + block + floating[end:]

# Release the service's weak reference when the floating island is hidden.
hide_start = ".method public final hide()V"
start = floating.find(hide_start)
if start < 0:
    raise SystemExit("could not locate FloatingIsland.hide()")
end = floating.find(".end method", start)
block = floating[start:end]
if "AiboOverlayPositioning;->onIslandHidden" not in block:
    marker = "    .line 128"
    if marker not in block:
        raise SystemExit("could not locate hide() insertion marker")
    block = block.replace(
        marker,
        marker
        + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->onIslandHidden(Ljava/lang/Object;)V",
        1,
    )
    floating = floating[:start] + block + floating[end:]

# Prevent a drag gesture from being immediately overridden by an accessibility event.
drag_start = ".method private static final installDrag$lambda$10("
start = floating.find(drag_start)
if start >= 0:
    end = floating.find(".end method", start)
    block = floating[start:end]
    marker = "iput-boolean v1, p5, Lkotlin/jvm/internal/Ref$BooleanRef;->element:Z"
    if "AiboOverlayPositioning;->noteManualDrag" not in block and marker in block:
        block = block.replace(
            marker,
            marker
            + "\n    invoke-static {p3}, Lcom/jiwenhui/audiencecounter/AiboOverlayPositioning;->noteManualDrag(Ljava/lang/Object;)V",
            1,
        )
        floating = floating[:start] + block + floating[end:]

floating_path.write_text(floating, encoding="utf-8")
print(f"Appearance and adaptive alignment hooks inserted: {main_path} and {floating_path}")
