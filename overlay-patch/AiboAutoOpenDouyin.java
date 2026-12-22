package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Context;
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
 * Opens the exact live room resolved from the user's pasted Douyin share link.
 * Never falls back to the Douyin home launcher.
 */
public final class AiboAutoOpenDouyin {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    private static String targetLiveId = "";
    private static String targetRoomId = "";
    private static boolean attempted;
    private static boolean scheduled;

    private AiboAutoOpenDouyin() { }

    /** Values come from Listener.onRoom(title, liveId, roomId) for this pasted link. */
    public static void setTargetRoom(String liveId, String roomId) {
        synchronized (LOCK) {
            targetLiveId = liveId == null ? "" : liveId.trim();
            targetRoomId = roomId == null ? "" : roomId.trim();
            attempted = false;
            scheduled = false;
        }
        android.util.Log.i("AiboAutoOpen", "target_room_updated web_rid="
                + safeId(liveId) + " room_id=" + safeId(roomId));
    }

    /** Called after FloatingIsland.show()/updateCount() to wait for window attachment. */
    public static void onIslandReady(Object island) {
        if (island == null) return;
        synchronized (LOCK) {
            if (attempted || scheduled) return;
            if (!isNumericId(targetRoomId, 15, 22)
                    && !isNumericId(targetLiveId, 6, 22)) {
                return;
            }
            scheduled = true;
        }
        MAIN.postDelayed(() -> waitForAttachment(island, 0), 120L);
    }

    private static void waitForAttachment(Object island, int retry) {
        Context context = findContext(island);
        View root = findRoot(island);
        boolean attached = false;
        try {
            attached = root != null && root.getParent() != null && root.isAttachedToWindow();
        } catch (Throwable ignored) {
            attached = root != null && root.getParent() != null;
        }

        if (!attached) {
            if (retry < 24) {
                MAIN.postDelayed(() -> waitForAttachment(island, retry + 1), 120L);
            } else {
                synchronized (LOCK) { scheduled = false; }
                log(context, "room_jump_abort reason=overlay_not_attached");
            }
            return;
        }

        final String liveId;
        final String roomId;
        synchronized (LOCK) {
            if (attempted) {
                scheduled = false;
                return;
            }
            liveId = targetLiveId;
            roomId = targetRoomId;
            if (!isNumericId(roomId, 15, 22) && !isNumericId(liveId, 6, 22)) {
                scheduled = false;
                log(context, "room_jump_abort reason=no_valid_target");
                return;
            }
            attempted = true;
            scheduled = false;
        }

        openResolvedRoom(context, liveId, roomId);
    }

    private static void openResolvedRoom(Context context, String liveId, String roomId) {
        if (context == null) {
            android.util.Log.e("AiboAutoOpen", "room_jump_failed reason=context_null");
            return;
        }

        log(context, "room_jump_begin web_rid=" + safeId(liveId)
                + " room_id=" + safeId(roomId));

        // Newer Douyin live-room route; use the exact roomId parsed from the pasted share link.
        if (isNumericId(roomId, 15, 22)
                && tryOpenRoom(context,
                Uri.parse("snssdk1128://webcast_room")
                        .buildUpon().appendQueryParameter("id", roomId).build(),
                "webcast_room_id")) {
            return;
        }

        // Alternative parameter spelling used by Douyin's official live-link examples.
        if (isNumericId(roomId, 15, 22)
                && tryOpenRoom(context,
                Uri.parse("snssdk1128://webcast_room")
                        .buildUpon().appendQueryParameter("room_id", roomId).build(),
                "webcast_room_room_id")) {
            return;
        }

        // Legacy direct live-room route.
        if (isNumericId(roomId, 15, 22)
                && tryOpenRoom(context,
                Uri.parse("snssdk1128://live")
                        .buildUpon()
                        .appendQueryParameter("room_id", roomId)
                        .appendQueryParameter("from", "webview")
                        .appendQueryParameter("refer", "web")
                        .build(),
                "legacy_live_room_id")) {
            return;
        }

        // Final room-specific fallback: open the resolved web_rid URL inside Douyin.
        if (isNumericId(liveId, 6, 22)
                && tryOpenRoom(context,
                Uri.parse("https://live.douyin.com/" + liveId),
                "live_web_url")) {
            return;
        }

        log(context, "room_jump_failed no_route_accepted web_rid=" + safeId(liveId)
                + " room_id=" + safeId(roomId));
        Toast.makeText(context,
                "人数已获取，但抖音没有接管这条直播间链接；没有跳转到首页，避免打开错误直播间。请导出爱播运行日志。",
                Toast.LENGTH_LONG).show();
    }

    private static boolean tryOpenRoom(Context context, Uri uri, String routeName) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.setPackage(DOUYIN_PACKAGE);
            if (!(context instanceof Activity)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(intent);
            log(context, "room_jump_route=" + routeName + " result=startActivity_called");
            return true;
        } catch (Throwable error) {
            log(context, "room_jump_route=" + routeName + " result=failed error="
                    + error.getClass().getSimpleName()
                    + " message=" + String.valueOf(error.getMessage()));
            return false;
        }
    }

    private static String safeId(String value) {
        if (value == null || value.trim().isEmpty()) return "empty";
        return value.trim().replaceAll("[^0-9A-Za-z_-]", "");
    }

    private static boolean isNumericId(String value, int min, int max) {
        if (value == null || value.length() < min || value.length() > max) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static Context findContext(Object island) {
        Object value = readField(island, "context");
        return value instanceof Context ? (Context) value : null;
    }

    private static View findRoot(Object island) {
        Object value = readField(island, "root");
        return value instanceof View ? (View) value : null;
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

    /** Append diagnostics locally without sending room data off-device. */
    private static synchronized void log(Context context, String message) {
        android.util.Log.i("AiboAutoOpen", message);
        if (context == null) return;
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
        byte[] line = (stamp + "  " + message + "\n").getBytes(StandardCharsets.UTF_8);
        File file = new File(context.getFilesDir(), "audience-counter-runtime.log");
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line);
            out.flush();
        } catch (Throwable ignored) { }
    }
}
