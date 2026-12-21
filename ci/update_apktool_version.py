#!/usr/bin/env python3
"""Synchronize apktool.yml versionInfo with the patched AndroidManifest.xml."""
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"

if len(sys.argv) != 2:
    raise SystemExit("usage: update_apktool_version.py <decoded-apk-dir>")

root_dir = Path(sys.argv[1])
manifest = root_dir / "AndroidManifest.xml"
yaml_file = root_dir / "apktool.yml"
if not manifest.is_file() or not yaml_file.is_file():
    raise SystemExit("AndroidManifest.xml or apktool.yml is missing")

xml_root = ET.parse(manifest).getroot()
version_code = xml_root.get(ANDROID + "versionCode")
version_name = xml_root.get(ANDROID + "versionName")
if version_code is None or version_name is None:
    raise SystemExit("patched manifest is missing android:versionCode or android:versionName")

lines = yaml_file.read_text(encoding="utf-8").splitlines()
try:
    start = next(i for i, line in enumerate(lines) if line.strip() == "versionInfo:")
except StopIteration:
    raise SystemExit("apktool.yml has no versionInfo section")

end = start + 1
while end < len(lines):
    line = lines[end]
    if line and not line[0].isspace() and not line.lstrip().startswith("#"):
        break
    end += 1

section = lines[start:end]
code_seen = False
name_seen = False
for index in range(1, len(section)):
    if section[index].lstrip().startswith("versionCode:"):
        section[index] = f"  versionCode: {int(version_code)}"
        code_seen = True
    elif section[index].lstrip().startswith("versionName:"):
        section[index] = f"  versionName: {json.dumps(version_name, ensure_ascii=False)}"
        name_seen = True

if not code_seen:
    section.append(f"  versionCode: {int(version_code)}")
if not name_seen:
    section.append(f"  versionName: {json.dumps(version_name, ensure_ascii=False)}")

lines[start:end] = section
yaml_file.write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Apktool versionInfo synchronized: versionCode={version_code}, versionName={version_name}.")
