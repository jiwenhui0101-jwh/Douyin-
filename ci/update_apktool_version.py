#!/usr/bin/env python3
"""Increment original apktool.yml versionInfo and sync it to the final manifest."""
from pathlib import Path
import json
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
LICENSE_VERSION_NAME = "0.5.1-offline-license"

if len(sys.argv) != 2:
    raise SystemExit("usage: update_apktool_version.py <decoded-apk-dir>")

root_dir = Path(sys.argv[1])
manifest = root_dir / "AndroidManifest.xml"
yaml_file = root_dir / "apktool.yml"
if not manifest.is_file() or not yaml_file.is_file():
    raise SystemExit("AndroidManifest.xml or apktool.yml is missing")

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
original_code = None
for line in section[1:]:
    stripped = line.strip()
    if stripped.startswith("versionCode:"):
        raw_value = stripped.split(":", 1)[1].strip().strip(chr(39) + chr(34))
        try:
            original_code = int(raw_value)
        except ValueError:
            raise SystemExit(f"apktool.yml versionCode is not numeric: {raw_value!r}")
        break
if original_code is None:
    raise SystemExit("apktool.yml versionInfo has no numeric versionCode")

version_code = original_code + 1
version_name = LICENSE_VERSION_NAME
xml_root = ET.parse(manifest).getroot()
xml_root.set(ANDROID + "versionCode", str(version_code))
xml_root.set(ANDROID + "versionName", version_name)
ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
ET.ElementTree(xml_root).write(manifest, encoding="utf-8", xml_declaration=True)

code_written = False
name_written = False
for index in range(1, len(section)):
    if section[index].strip().startswith("versionCode:"):
        section[index] = f"  versionCode: {version_code}"
        code_written = True
    elif section[index].strip().startswith("versionName:"):
        section[index] = f"  versionName: {json.dumps(version_name, ensure_ascii=False)}"
        name_written = True
if not code_written:
    section.append(f"  versionCode: {version_code}")
if not name_written:
    section.append(f"  versionName: {json.dumps(version_name, ensure_ascii=False)}")

lines[start:end] = section
yaml_file.write_text(chr(10).join(lines) + chr(10), encoding="utf-8")
print(
    f"Version metadata synchronized from original {original_code} to "
    f"versionCode={version_code}, versionName={version_name}."
)
