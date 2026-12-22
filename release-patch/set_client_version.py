#!/usr/bin/env python3
"""Force the release version in both AndroidManifest.xml and Apktool metadata."""
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
VERSION_CODE = 15
VERSION_NAME = "0.5.6-adaptive-viewer-overlay-auto-open-fix"

if len(sys.argv) != 2:
    raise SystemExit("usage: set_client_version.py <decoded-apk-dir>")

root = Path(sys.argv[1])
manifest = root / "AndroidManifest.xml"
apktool_yml = root / "apktool.yml"
if not manifest.is_file() or not apktool_yml.is_file():
    raise SystemExit("AndroidManifest.xml or apktool.yml is missing")

xml_root = ET.parse(manifest).getroot()
xml_root.set(ANDROID + "versionCode", str(VERSION_CODE))
xml_root.set(ANDROID + "versionName", VERSION_NAME)
ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
ET.ElementTree(xml_root).write(manifest, encoding="utf-8", xml_declaration=True)

lines = apktool_yml.read_text(encoding="utf-8").splitlines()
try:
    start = next(i for i, line in enumerate(lines) if line.strip() == "versionInfo:")
except StopIteration:
    lines.append("versionInfo:")
    start = len(lines) - 1
end = start + 1
while end < len(lines):
    line = lines[end]
    if line and not line[0].isspace() and not line.lstrip().startswith("#"):
        break
    end += 1
section = lines[start:end]
code_seen = False
name_seen = False
for i in range(1, len(section)):
    if section[i].strip().startswith("versionCode:"):
        section[i] = f"  versionCode: {VERSION_CODE}"
        code_seen = True
    elif section[i].strip().startswith("versionName:"):
        section[i] = f"  versionName: {json.dumps(VERSION_NAME, ensure_ascii=False)}"
        name_seen = True
if not code_seen:
    section.append(f"  versionCode: {VERSION_CODE}")
if not name_seen:
    section.append(f"  versionName: {json.dumps(VERSION_NAME, ensure_ascii=False)}")
lines[start:end] = section
apktool_yml.write_text("\n".join(lines) + "\n", encoding="utf-8")

# Verify the metadata immediately, before Apktool builds the package.
check_root = ET.parse(manifest).getroot()
if check_root.get(ANDROID + "versionCode") != str(VERSION_CODE):
    raise SystemExit("Manifest versionCode verification failed")
if check_root.get(ANDROID + "versionName") != VERSION_NAME:
    raise SystemExit("Manifest versionName verification failed")
print(f"Release version forced and verified: {VERSION_CODE} / {VERSION_NAME}")
