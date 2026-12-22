#!/usr/bin/env python3
"""Add the opt-in Douyin viewer-count accessibility service to the decoded APK."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

ANDROID_URI = "http://schemas.android.com/apk/res/android"
NS = "{" + ANDROID_URI + "}"
ET.register_namespace("android", ANDROID_URI)

if len(sys.argv) != 2:
    raise SystemExit("usage: patch_manifest_accessibility.py <decoded-apk-dir>")

root_dir = Path(sys.argv[1])
manifest = root_dir / "AndroidManifest.xml"
if not manifest.is_file():
    raise SystemExit(f"manifest not found: {manifest}")

tree = ET.parse(manifest)
root = tree.getroot()

# Android 11+ package visibility: the client queries Douyin's launcher activity.
queries = root.find("queries")
if queries is None:
    queries = ET.Element("queries")
    root.insert(list(root).index(root.find("application")) if root.find("application") is not None else 0, queries)
if not any(node.get(NS + "name") == "com.ss.android.ugc.aweme"
           for node in queries.findall("package")):
    ET.SubElement(queries, "package", {NS + "name": "com.ss.android.ugc.aweme"})

app = root.find("application")
if app is None:
    raise SystemExit("AndroidManifest.xml has no application element")

service_name = ".AiboViewerCountAccessibilityService"
for service in app.findall("service"):
    if service.get(NS + "name") == service_name:
        raise SystemExit("Aibo accessibility service is already present; refusing duplicate insertion")

service = ET.SubElement(app, "service")
service.set(NS + "name", service_name)
service.set(NS + "label", "爱播人数位置自动识别")
service.set(NS + "permission", "android.permission.BIND_ACCESSIBILITY_SERVICE")
service.set(NS + "exported", "true")
intent = ET.SubElement(service, "intent-filter")
ET.SubElement(intent, "action", {NS + "name": "android.accessibilityservice.AccessibilityService"})
meta = ET.SubElement(service, "meta-data")
meta.set(NS + "name", "android.accessibilityservice")
meta.set(NS + "resource", "@xml/aibo_accessibility_service")

xml_dir = root_dir / "res" / "xml"
xml_dir.mkdir(parents=True, exist_ok=True)
(xml_dir / "aibo_accessibility_service.xml").write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"\n'
    '    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged|typeViewScrolled"\n'
    '    android:accessibilityFeedbackType="feedbackGeneric"\n'
    '    android:notificationTimeout="160"\n'
    '    android:canRetrieveWindowContent="true"\n'
    '    android:accessibilityFlags="flagReportViewIds|flagRetrieveInteractiveWindows"\n'
    '    android:description="@string/aibo_accessibility_description" />\n',
    encoding="utf-8"
)

values = root_dir / "res" / "values"
values.mkdir(parents=True, exist_ok=True)
strings = values / "aibo_accessibility_strings.xml"
strings.write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n'
    '<resources>\n'
    '    <string name="aibo_accessibility_description">仅在抖音直播间查找在线人数显示位置，用于对齐爱播悬浮人数条；不录屏、不上传屏幕内容。</string>\n'
    '</resources>\n',
    encoding="utf-8"
)
tree.write(manifest, encoding="utf-8", xml_declaration=True)
print("Added opt-in Aibo viewer-count accessibility service and XML metadata.")
