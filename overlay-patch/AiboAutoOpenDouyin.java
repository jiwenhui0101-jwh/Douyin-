package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Auto-opens the current Douyin live room after MainActivity successfully receives a count. */
public final class AiboAutoOpenDouyin {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static String pendingLiveId = "";
    private static String pendingRoomId = "";
    private static boolean attempted;

    private AiboAutoOpenDouyin() { }

    /** Called from the original onRoom(title, liveId, roomId) callback with its outer Activity. */
    public static void onRoomFromActivity(Activity activity, String liveId, String roomId) {
        synchronized (LOCK) {
            pendingLiveId = liveId == null ? "" : liveId.trim();
            pendingRoomId = roomId == null ? "" : roomId.trim();
            attempted = false;
        }
        log(activity, "auto_open_room_callback live_id_valid="
                + isNumericId(liveId, 6, 22) + " room_id_valid="
                + isNumericId(roomId, 15, 22));
    }

    /** Called as the final operation of onCount(), after FloatingIsland.show() has returned. */
    public static void onCountReadyActivity(Activity activity) {
        if (activity == null) {
            android.util.Log.e("AiboAutoOpen", "auto_open_count_callback_activity_null");
            return;
        }
        boolean registered = false;
        try {
            registered = AiboOverlayPositioning.hasVisibleIsland();
        } catch (Throwable ignored) { }
        log(activity, "auto_open_count_callback_received overlay_registered=" + registered);
        // Do not let a brittle overlay visibility probe suppress the app switch.
        MAIN.postDelayed(() -> openCurrentRoom(activity), 250L);
    }

    private static void openCurrentRoom(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            log(activity, "auto_open_abort activity_finishing");
            return;
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) {
                log(activity, "auto_open_abort activity_destroyed");
                return;
            }
        } catch (Throwable ignored) { }

        final String liveId;
        final String roomId;
        synchronized (LOCK) {
            if (attempted) {
                log(activity, "auto_open_skip already_attempted");
                return;
            }
            attempted = true;
            liveId = pendingLiveId;
            roomId = pendingRoomId;
        }

        log(activity, "auto_open_begin room_id_valid=" + isNumericId(roomId, 15, 22)
                + " live_id_valid=" + isNumericId(liveId, 6, 22));

        boolean roomIntentStarted = false;

        // The common Douyin live-room route.
        if (isNumericId(roomId, 15, 22)) {
            roomIntentStarted = tryDouyinRoute(activity,
                    Uri.parse("snssdk1128://live?room_id=" + roomId
                            + "&from=webview&refer=web"),
                    "live_room_id");
        }

        // Current community-maintained route uses the query key "id".
        if (!roomIntentStarted && isNumericId(roomId, 15, 22)) {
            Uri uri = Uri.parse("snssdk1128://webcast_room")
                    .buildUpon().appendQueryParameter("id", roomId).build();
            roomIntentStarted = tryDouyinRoute(activity, uri, "webcast_room_id");
        }

        // Retain the alternative key for older app builds.
        if (!roomIntentStarted && isNumericId(roomId, 15, 22)) {
            Uri uri = Uri.parse("snssdk1128://webcast_room")
                    .buildUpon().appendQueryParameter("room_id", roomId).build();
            roomIntentStarted = tryDouyinRoute(activity, uri, "webcast_room_room_id");
        }

        // Ask Douyin's own web container to open the resolved live page.
        if (!roomIntentStarted && isNumericId(liveId, 6, 22)) {
            Uri uri = Uri.parse("snssdk1128://webview")
                    .buildUpon()
                    .appendQueryParameter("url", "https://live.douyin.com/" + liveId)
                    .appendQueryParameter("from", "webview")
                    .appendQueryParameter("refer", "web")
                    .build();
            roomIntentStarted = tryDouyinRoute(activity, uri, "webview_live_url");
        }

        if (!roomIntentStarted && isNumericId(liveId, 6, 22)) {
            roomIntentStarted = tryDouyinRoute(activity,
                    Uri.parse("https://live.douyin.com/" + liveId), "https_live_url");
        }

        if (roomIntentStarted) {
            log(activity, "auto_open_result=room_intent_dispatched");
            return;
        }

        // Last-resort visible behavior: launch Douyin even when its current build
        // rejects all known room routes. The log clearly distinguishes home fallback.
        try {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage(DOUYIN_PACKAGE);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
                activity.startActivity(launch);
                log(activity, "auto_open_result=home_fallback_no_room_route_accepted");
                Toast.makeText(activity,
                        "已打开抖音首页，但当前抖音版本未接管直播间跳转。请导出爱播运行日志。",
                        Toast.LENGTH_LONG).show();
                return;
            }
            log(activity, "auto_open_home_fallback_failed launch_intent_null");
        } catch (Throwable error) {
            log(activity, "auto_open_home_fallback_failed error="
                    + error.getClass().getSimpleName());
        }

        log(activity, "auto_open_result=failed_douyin_not_launchable");
        Toast.makeText(activity,
                "自动启动抖音失败。请确认已安装抖音，并导出爱播运行日志。",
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

    private static boolean isNumericId(String value, int min, int max) {
        if (value == null || value.length() < min || value.length() > max) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** Reuse the app's existing exported runtime log file. */
    private static synchronized void log(Activity activity, String message) {
        if (activity == null) {
            android.util.Log.w("AiboAutoOpen", message);
            return;
        }
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        byte[] line = (stamp + "  " + message + "\n").getBytes(StandardCharsets.UTF_8);
        File file = new File(activity.getFilesDir(), "audience-counter-runtime.log");
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line);
            out.flush();
        } catch (Throwable error) {
            android.util.Log.e("AiboAutoOpen", "runtime_log_write_failed", error);
        }
        android.util.Log.i("AiboAutoOpen", message);
    }
}
