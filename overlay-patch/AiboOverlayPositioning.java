package com.jiwenhui.audiencecounter;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;

/**
 * Aligns the Aibo count pill with Douyin's visible viewer-count control.
 * It only receives bounds from the opt-in accessibility service; no screen
 * capture, OCR, network upload, or interaction with Douyin controls is used.
 */
public final class AiboOverlayPositioning {
    private static final String TAG = "aibo_viewer_count_pill";
    private static volatile WeakReference<Object> islandRef = new WeakReference<>(null);
    private static volatile long manualPauseUntilMs = 0L;

    private AiboOverlayPositioning() { }

    public static void onIslandShown(Object island) {
        if (island == null) return;
        islandRef = new WeakReference<>(island);
        styleIsland(island);
        // Establish a safe initial position; a matching accessibility node will refine it immediately.
        applyFallback(island);
    }

    public static void onIslandUpdated(Object island) {
        if (island == null) return;
        Object current = islandRef.get();
        if (current == null || current == island) islandRef = new WeakReference<>(island);
        styleIsland(island);
        if (!isAccessibilityEnabled(contextOf(island))) {
            applyFallback(island);
        }
    }

    public static void onIslandHidden(Object island) {
        if (island != null && islandRef.get() == island) {
            islandRef = new WeakReference<>(null);
        }
    }

    public static boolean hasVisibleIsland() {
        Object island = islandRef.get();
        return island != null && getField(island, "root") instanceof View;
    }

    /** Called by the accessibility service only while Douyin is the active package. */
    public static void updateAccessibilityBounds(Context context, Rect screenBounds) {
        if (screenBounds == null || screenBounds.width() < 1 || screenBounds.height() < 1) return;
        if (SystemClock.elapsedRealtime() < manualPauseUntilMs) return;
        Object island = islandRef.get();
        if (island == null) return;
        styleIsland(island);
        applyBounds(island, screenBounds);
    }

    /** Give a user drag priority briefly, then resume auto-alignment on the next Douyin event. */
    public static void noteManualDrag(Object island) {
        if (island != null && islandRef.get() == island) {
            manualPauseUntilMs = SystemClock.elapsedRealtime() + 5000L;
        }
    }

    public static boolean isAccessibilityEnabled(Context context) {
        return isAccessibilityEnabledInternal(context);
    }

    public static void openAccessibilitySettings(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Exception ignored) { }
    }

    private static void styleIsland(Object island) {
        try {
            Object rootValue = getField(island, "root");
            Object countValue = getField(island, "countView");
            if (!(rootValue instanceof LinearLayout) || !(countValue instanceof TextView)) return;
            LinearLayout root = (LinearLayout) rootValue;
            TextView count = (TextView) countValue;
            if (!TAG.equals(root.getTag())) {
                root.removeAllViews();
                LinearLayout.LayoutParams child = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, View.LayoutParams.MATCH_PARENT);
                root.addView(count, child);
                root.setTag(TAG);
            }
            Context context = contextOf(island);
            if (context == null) return;
            float density = context.getResources().getDisplayMetrics().density;
            int padH = dp(density, 3);
            int padV = dp(density, 1);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER);
            root.setPadding(padH, padV, padH, padV);
            root.setClipToPadding(true);
            GradientDrawable background = new GradientDrawable();
            background.setColor(Color.argb(250, 0, 0, 0));
            background.setCornerRadius(dp(density, 8));
            root.setBackground(background);
            root.setElevation(dp(density, 2));
            count.setSingleLine(true);
            count.setMaxLines(1);
            count.setIncludeFontPadding(false);
            count.setGravity(Gravity.CENTER);
            count.setTextSize(12.0f);
            count.setTextColor(Color.WHITE);
            count.setPadding(0, 0, 0, 0);
        } catch (Exception ignored) { }
    }

    private static void applyFallback(Object island) {
        try {
            Context context = contextOf(island);
            if (context == null) return;
            DisplayMetrics metrics = context.getResources().getDisplayMetrics();
            float density = metrics.density;
            int screenW = Math.max(1, metrics.widthPixels);
            int statusBar = 0;
            int statusId = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (statusId > 0) statusBar = context.getResources().getDimensionPixelSize(statusId);
            int left = Math.round(screenW * 0.76f);
            int top = statusBar + dp(density, 11);
            int width = Math.max(dp(density, 46), Math.round(screenW * 0.13f));
            int height = dp(density, 25);
            applyLayout(island, left, top, width, height);
        } catch (Exception ignored) { }
    }

    private static void applyBounds(Object island, Rect rect) {
        try {
            Context context = contextOf(island);
            if (context == null) return;
            float density = context.getResources().getDisplayMetrics().density;
            int marginX = dp(density, 2);
            int marginY = dp(density, 1);
            int left = Math.max(0, rect.left - marginX);
            int top = Math.max(0, rect.top - marginY);
            int width = Math.max(dp(density, 32), rect.width() + marginX * 2);
            int height = Math.max(dp(density, 20), rect.height() + marginY * 2);
            int maxWidth = Math.max(dp(density, 48),
                    Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.32f));
            width = Math.min(width, maxWidth);
            height = Math.min(height, dp(density, 38));
            applyLayout(island, left, top, width, height);
        } catch (Exception ignored) { }
    }

    private static void applyLayout(Object island, int left, int top, int width, int height) {
        try {
            Object managerValue = getField(island, "windowManager");
            Object paramsValue = getField(island, "params");
            Object rootValue = getField(island, "root");
            if (!(managerValue instanceof WindowManager)
                    || !(paramsValue instanceof WindowManager.LayoutParams)
                    || !(rootValue instanceof View)) return;
            WindowManager manager = (WindowManager) managerValue;
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) paramsValue;
            View root = (View) rootValue;
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            params.x = Math.max(0, left);
            params.y = Math.max(0, top);
            params.width = Math.max(1, width);
            params.height = Math.max(1, height);
            root.setMinimumWidth(params.width);
            root.setMinimumHeight(params.height);
            manager.updateViewLayout(root, params);
        } catch (Exception ignored) { }
    }

    private static boolean isAccessibilityEnabled(Context context) {
        return isAccessibilityEnabledInternal(context);
    }

    private static boolean isAccessibilityEnabledInternal(Context context) {
        if (context == null) return false;
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String expected = new ComponentName(context,
                    AiboViewerCountAccessibilityService.class).flattenToString();
            for (String item : enabled.split(":")) {
                if (expected.equalsIgnoreCase(item)) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static Context contextOf(Object island) {
        Object value = getField(island, "context");
        return value instanceof Context ? (Context) value : null;
    }

    private static Object getField(Object target, String name) {
        if (target == null) return null;
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int dp(float density, int value) {
        return Math.round(density * value);
    }
}
