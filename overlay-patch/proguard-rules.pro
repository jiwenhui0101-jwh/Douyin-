# These helpers are invoked from the original APK's Smali after R8 has run.
# Keep their class names and members so those cross-DEX calls remain valid.
-keep class com.jiwenhui.audiencecounter.AiboAppearance { *; }
-keep class com.jiwenhui.audiencecounter.AiboOverlayPositioning { *; }
-keep class com.jiwenhui.audiencecounter.AiboViewerCountAccessibilityService { *; }
-keep class com.jiwenhui.audiencecounter.AiboAutoOpenDouyin { *; }
