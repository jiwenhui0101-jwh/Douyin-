package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Opens the resolved Douyin live room only after a successful count callback
 * and after the floating count pill is attached to the screen.
 */
public final class AiboAutoOpenDouyin {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static String pendingLiveId = "";
    private static String pendingRoomId = "";
    private static boolean attempted;

    private AiboAutoOpenDouyin() { }

    /** Listener signature is onRoom(title, liveId, roomId); the smali hook passes the last two. */
    public static void onRoom(String liveId, String roomId) {
        synchronized (LOCK) {
            pendingLiveId = liveId == null ? "" : liveId.trim();
            pendingRoomId = roomId == null ? "" : roomId.trim();
            attempted = false;
        }
    }

    /** Called after MainActivity.onCount has updated the pill with a real count. */
    public static void onCountReady(Object listener) {
        final Activity activity = findActivity(listener);
        if (activity == null) {
            android.util.Log.w("AiboAutoOpen", "auto_open_activity_not_found");
            return;
        }
        // Let WindowManager finish attaching the overlay before switching apps.
        MAIN.postDelayed(() -> openWhenOverlayReady(activity, 0), 180L);
    }

    private static void openWhenOverlayReady(Activity activity, int retry) {
        if (activity == null || activity.isFinishing()) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return;
        } catch (Throwable ignored) { }

        if (!hasVisibleOverlay(activity)) {
            if (retry < 12) {
                MAIN.postDelayed(() -> openWhenOverlayReady(activity, retry + 1), 120L);
            } else {
                log(activity, "auto_open_abort reason=overlay_not_attached");
            }
            return;
        }

        final String liveId;
        final String roomId;
        synchronized (LOCK) {
            if (attempted) return;
            liveId = pendingLiveId;
            roomId = pendingRoomId;
            if (!isNumericId(roomId, 15, 22) && !isNumericId(liveId, 6, 22)) {
                log(activity, "auto_open_abort reason=room_id_invalid");
                return;
            }
            attempted = true;
        }

        log(activity, "auto_open_begin overlay_attached=true room_id_valid="
                + isNumericId(roomId, 15, 22) + " live_id_valid=" + isNumericId(liveId, 6, 22));

        boolean launched = false;

        // Standard Douyin live-room scheme.
        if (!launched && isNumericId(roomId, 15, 22)) {
            Uri uri = Uri.parse("snssdk1128://live?room_id=" + roomId
                    + "&from=webview&refer=web");
            launched = tryDouyinRoute(activity, uri, "scheme_live");
        }

        // Newer live-room route used by some Douyin builds.
        if (!launched && isNumericId(roomId, 15, 22)) {
            Uri uri = Uri.parse("snssdk1128://webcast_room?room_id=" + roomId);
            launched = tryDouyinRoute(activity, uri, "scheme_webcast_room");
        }

        // Open the live page inside Douyin's own web container.
        if (!launched && isNumericId(liveId, 6, 22)) {
            Uri uri = Uri.parse("snssdk1128://webview")
                    .buildUpon()
                    .appendQueryParameter("url", "https://live.douyin.com/" + liveId)
                    .appendQueryParameter("from", "webview")
                    .appendQueryParameter("refer", "web")
                    .build();
            launched = tryDouyinRoute(activity, uri, "scheme_webview");
        }

        // Try Douyin's verified live URL handler as a final room-specific route.
        if (!launched && isNumericId(liveId, 6, 22)) {
            Uri uri = Uri.parse("https://live.douyin.com/" + liveId);
            launched = tryDouyinRoute(activity, uri, "app_link_live_url");
        }

        if (launched) {
            log(activity, "auto_open_result=room_route_started");
            return;
        }

        // Keep the user's requested app switch visible even if this Douyin build
        // rejects all known room routes; do not claim that the room itself opened.
        try {
            Intent launch = activity.getPackageManager()
                    .getLaunchIntentForPackage(DOUYIN_PACKAGE);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                activity.startActivity(launch);
                log(activity, "auto_open_result=douyin_home_fallback room_route=failed");
                Toast.makeText(activity,
                        "已打开抖音，但当前版本未接管直播间链接；请把爱播运行日志发给我。",
                        Toast.LENGTH_LONG).show();
                return;
            }
        } catch (Throwable error) {
            log(activity, "auto_open_home_fallback_failed=" + error.getClass().getSimpleName());
        }

        log(activity, "auto_open_result=failed douyin_not_launchable");
        Toast.makeText(activity,
                "未能启动抖音，请确认已安装抖音并把爱播运行日志发给我。",
                Toast.LENGTH_LONG).show();
    }

    private static boolean tryDouyinRoute(Activity activity, Uri uri, String routeName) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.setPackage(DOUYIN_PACKAGE);
            activity.startActivity(intent);
            log(activity, "auto_open_route=" + routeName + " result=started");
            return true;
        } catch (Throwable error) {
            log(activity, "auto_open_route=" + routeName + " result=failed error="
                    + error.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean hasVisibleOverlay(Activity activity) {
        Object island = readField(activity, "floatingIsland");
        Object root = readField(island, "root");
        if (!(root instanceof View)) return false;
        View view = (View) root;
        try {
            return view.getParent() != null && view.isAttachedToWindow() && view.isShown();
        } catch (Throwable ignored) {
            return view.getParent() != null;
        }
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Activity findActivity(Object callback) {
        if (callback == null) return null;
        Class<?> type = callback.getClass();
        while (type != null) {
            for (Field field : type.getDeclaredFields()) {
                try {
                    if (!Activity.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    Object value = field.get(callback);
                    if (value instanceof Activity) return (Activity) value;
                } catch (Throwable ignored) { }
            }
            type = type.getSuperclass();
        }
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

    /** Append to the same local diagnostic file exported by the existing app. */
    private static void log(Activity activity, String message) {
        if (activity == null) return;
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        byte[] line = (stamp + "  " + message + "\n").getBytes(StandardCharsets.UTF_8);
        File file = new File(activity.getFilesDir(), "audience-counter-runtime.log");
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line);
            out.flush();
        } catch (Throwable ignored) { }
        android.util.Log.i("AiboAutoOpen", message);
    }
}
