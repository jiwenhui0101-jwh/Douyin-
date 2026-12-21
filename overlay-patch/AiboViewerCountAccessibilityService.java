package com.jiwenhui.audiencecounter;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.regex.Pattern;

/**
 * Optional, user-enabled service that finds the small numeric viewer-count
 * label near the top-right of the active Douyin live-room window.
 * It only queries text for small nodes inside the upper-right count-control region.
 */
public final class AiboViewerCountAccessibilityService extends AccessibilityService {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Pattern COUNT = Pattern.compile(
            "^(?:在线(?:人数)?\\s*)?[0-9][0-9,]*(?:\\.[0-9]+)?\\s*(?:万|[wk])?$",
            Pattern.CASE_INSENSITIVE);
    private long lastScanAt;
    private int visited;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                | AccessibilityEvent.TYPE_VIEW_SCROLLED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        info.notificationTimeout = 160;
        info.packageNames = new String[]{DOUYIN_PACKAGE};
        setServiceInfo(info);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null
                || !DOUYIN_PACKAGE.contentEquals(event.getPackageName())) return;
        if (!AiboOverlayPositioning.hasVisibleIsland()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastScanAt < 220L) return;
        lastScanAt = now;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        DisplayMetrics metrics = new DisplayMetrics();
        try {
            WindowManager windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (windowManager == null) return;
            windowManager.getDefaultDisplay().getRealMetrics(metrics);
            Candidate best = new Candidate();
            visited = 0;
            inspect(root, 0, metrics.widthPixels, metrics.heightPixels, best);
            if (best.bounds != null) {
                AiboOverlayPositioning.updateAccessibilityBounds(this, best.bounds);
            }
        } catch (Exception ignored) { }
    }

    private void inspect(AccessibilityNodeInfo node, int depth, int screenW,
                         int screenH, Candidate best) {
        if (node == null || depth > 18 || visited++ > 1800) return;
        // First filter by screen bounds. Only inspect text for small nodes in the upper-right
        // count-control region; chat messages and the rest of the page are not queried for text.
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (isCandidate(bounds, screenW, screenH)) {
            CharSequence raw = node.getText();
            if (raw == null) raw = node.getContentDescription();
            if (raw != null && raw.length() <= 24) {
                String value = raw.toString().trim().replace('\u00a0', ' ');
                if (COUNT.matcher(value).matches()) {
                    Rect target = selectCompactParent(node, bounds, screenW, screenH);
                    double score = score(target, screenW, screenH);
                    if (score < best.score) {
                        best.score = score;
                        best.bounds = target;
                    }
                }
            }
        }
        int childCount = Math.min(node.getChildCount(), 100);
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) inspect(child, depth + 1, screenW, screenH, best);
        }
    }

    private boolean isCandidate(Rect r, int screenW, int screenH) {
        if (r == null || r.isEmpty()) return false;
        if (r.left < screenW * 0.54f) return false;
        if (r.right < screenW * 0.66f) return false;
        if (r.top < 0 || r.top > screenH * 0.24f) return false;
        if (r.width() > screenW * 0.30f || r.height() > screenH * 0.075f) return false;
        return true;
    }

    private Rect selectCompactParent(AccessibilityNodeInfo node, Rect textBounds,
                                     int screenW, int screenH) {
        Rect best = new Rect(textBounds);
        AccessibilityNodeInfo parent = node.getParent();
        for (int i = 0; i < 4 && parent != null; i++) {
            Rect p = new Rect();
            parent.getBoundsInScreen(p);
            if (p.contains(textBounds)
                    && p.left >= screenW * 0.52f
                    && p.top >= 0 && p.top <= screenH * 0.24f
                    && p.width() <= screenW * 0.30f
                    && p.height() <= screenH * 0.075f) {
                if (p.width() >= best.width() && p.height() >= best.height()) best.set(p);
            } else if (!p.isEmpty() && (p.width() > screenW * 0.30f
                    || p.height() > screenH * 0.075f)) {
                break;
            }
            parent = parent.getParent();
        }
        return best;
    }

    private double score(Rect r, int screenW, int screenH) {
        double top = (double) r.top / Math.max(1, screenH);
        double rightGap = (double) (screenW - r.right) / Math.max(1, screenW);
        double centerY = (double) r.centerY() / Math.max(1, screenH);
        return top * 2.0 + rightGap * 1.4 + Math.abs(centerY - 0.085) * 0.5;
    }

    @Override
    public void onInterrupt() { }

    private static final class Candidate {
        Rect bounds;
        double score = Double.MAX_VALUE;
    }
}
