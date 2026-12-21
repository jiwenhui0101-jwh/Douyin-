#!/usr/bin/env python3
"""Patch original MainActivity and FloatingIsland to call the add-on appearance module."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_appearance_smali.py <decoded-apk-dir>")
root = Path(sys.argv[1])

def find_smali(name: str) -> Path:
    matches = list(root.glob(f"smali*/com/jiwenhui/audiencecounter/{name}.smali"))
    if len(matches) != 1:
        raise SystemExit(f"expected exactly one {name}.smali under smali*/com/jiwenhui/audiencecounter, found {len(matches)}")
    return matches[0]

main_path = find_smali("MainActivity")
main = main_path.read_text(encoding="utf-8")

# Add the settings entry and apply the stored image immediately after setContentView.
create_marker = "invoke-virtual {v1, v2}, Lcom/jiwenhui/audiencecounter/MainActivity;->setContentView(Landroid/view/View;)V"
if "AiboAppearance;->installSettingsEntry" not in main:
    if create_marker not in main:
        raise SystemExit("could not locate MainActivity.setContentView call")
    main = main.replace(create_marker, create_marker + "\n\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->installSettingsEntry(Landroid/app/Activity;)V\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applySavedBackground(Landroid/app/Activity;)V", 1)

resume_marker = "invoke-super {p0}, Landroid/app/Activity;->onResume()V"
if "AiboAppearance;->applyCurrentFloatingAlpha" not in main:
    if resume_marker not in main:
        raise SystemExit("could not locate MainActivity.onResume super call")
    main = main.replace(resume_marker, resume_marker + "\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applySavedBackground(Landroid/app/Activity;)V\n    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applyCurrentFloatingAlpha(Landroid/app/Activity;)V", 1)
main_path.write_text(main, encoding="utf-8")

floating_path = find_smali("FloatingIsland")
floating = floating_path.read_text(encoding="utf-8")
method_start = ".method public final show(Ljava/lang/String;)Z"
start = floating.find(method_start)
if start < 0:
    raise SystemExit("could not locate FloatingIsland.show(String)")
end = floating.find(".end method", start)
if end < 0:
    raise SystemExit("unterminated FloatingIsland.show(String)")
block = floating[start:end]
if "AiboAppearance;->applyFloatingIslandAlpha" not in block:
    injection = "    invoke-static/range {p0 .. p0}, Lcom/jiwenhui/audiencecounter/AiboAppearance;->applyFloatingIslandAlpha(Ljava/lang/Object;)V\n\n"
    latest_marker = "iput-object p1, p0, Lcom/jiwenhui/audiencecounter/FloatingIsland;->latestCount:Ljava/lang/String;"
    if latest_marker not in block:
        raise SystemExit("could not locate FloatingIsland.latestCount assignment")
    block = block.replace(latest_marker, latest_marker + "\n\n" + injection, 1)
    floating = floating[:start] + block + floating[end:]
    floating_path.write_text(floating, encoding="utf-8")

print(f"Appearance hooks inserted: {main_path} and {floating_path}")
