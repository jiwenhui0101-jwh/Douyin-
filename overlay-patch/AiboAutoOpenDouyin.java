package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.widget.Toast;

import java.lang.reflect.Field;

/**
 * Opens the already-resolved Douyin live room after the first successful
 * audience-count callback and after the floating overlay was shown.
 *
 * This helper does not read the clipboard, make network requests, or alter
 * the existing audience polling lifecycle.
 */
public final class AiboAutoOpenDouyin {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Object LOCK = new Object();

    private static String pendingLiveId = "";
    private static String pendingRoomId = "";
    private static boolean attempted;

    private AiboAutoOpenDouyin() { }

    /** Called when the current pasted/shared link has resolved to a room. */
    public static void onRoom(String liveId, String roomId) {
        synchronized (LOCK) {
            pendingLiveId = liveId == null ? "" : liveId.trim();
            pendingRoomId = roomId == null ? "" : roomId.trim();
            attempted = false;
        }
    }

    /** Called once per count callback; the overlay must already be visible. */
    public static void onCountReady(Object listener) {
        final Activity activity = findActivity(listener);
        if (activity == null) return;

        final String liveId;
        final String roomId;
        synchronized (LOCK) {
            if (attempted || !hasVisibleOverlay(activity)) return;
            if (!isNumericId(pendingRoomId, 15, 22)
                    && !isNumericId(pendingLiveId, 6, 22)) return;
            attempted = true;
            liveId = pendingLiveId;
            roomId = pendingRoomId;
        }

        Runnable open = () -> {
            if (activity.isFinishing()) return;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return;
            } catch (Throwable ignored) { }

            boolean launched = false;
            if (isNumericId(roomId, 15, 22)) {
                Intent deepLink = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("snssdk1128://live?room_id=" + roomId));
                deepLink.setPackage(DOUYIN_PACKAGE);
                launched = tryStart(activity, deepLink);
            }

            // A web-room URL is a fallback for versions that do not expose
            // the internal room_id deep-link handler.
            if (!launched && isNumericId(liveId, 6, 22)) {
                Uri webRoom = Uri.parse("https://live.douyin.com/" + liveId);
                Intent appLink = new Intent(Intent.ACTION_VIEW, webRoom);
                appLink.setPackage(DOUYIN_PACKAGE);
                launched = tryStart(activity, appLink);
                if (!launched) {
                    Intent verifiedWebLink = new Intent(Intent.ACTION_VIEW, webRoom);
                    launched = tryStart(activity, verifiedWebLink);
                }
            }

            if (!launched) {
                Toast.makeText(activity,
                        "人数已获取，但无法自动打开抖音，请确认已安装抖音。",
                        Toast.LENGTH_LONG).show();
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            open.run();
        } else {
            activity.runOnUiThread(open);
        }
    }

    private static boolean tryStart(Activity activity, Intent intent) {
        try {
            // Start directly and handle ActivityNotFoundException. Avoid relying on
            // resolveActivity(), which can be filtered by Android package visibility.
            activity.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasVisibleOverlay(Activity activity) {
        try {
            Field field = activity.getClass().getDeclaredField("floatingIsland");
            field.setAccessible(true);
            return field.get(activity) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Activity findActivity(Object callback) {
        if (callback == null) return null;
        try {
            Class<?> type = callback.getClass();
            while (type != null) {
                for (Field field : type.getDeclaredFields()) {
                    if (!Activity.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    Object value = field.get(callback);
                    if (value instanceof Activity) return (Activity) value;
                }
                type = type.getSuperclass();
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean isNumericId(String value, int min, int max) {
        if (value == null || value.length() < min || value.length() > max) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
