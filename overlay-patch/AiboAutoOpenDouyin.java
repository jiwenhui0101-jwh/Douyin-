package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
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
 * Starts the installed Douyin app after the count pill is actually attached
 * to the screen. The overlay is a WindowManager view and remains above apps.
 */
public final class AiboAutoOpenDouyin {
    private static final String DOUYIN_PACKAGE = "com.ss.android.ugc.aweme";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static boolean attempted;
    private static boolean scheduled;

    private AiboAutoOpenDouyin() { }

    /** Reset the one-shot guard when the listener resolves a new query/room. */
    public static void onNewQuery() {
        synchronized (LOCK) {
            attempted = false;
            scheduled = false;
        }
    }

    /**
     * Called from AiboOverlayPositioning when show()/updateCount() has
     * configured the floating island. Wait for WindowManager attachment.
     */
    public static void onIslandReady(Object island) {
        if (island == null) return;
        synchronized (LOCK) {
            if (attempted || scheduled) return;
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
                log(context, "auto_open_abort reason=overlay_not_attached");
            }
            return;
        }

        synchronized (LOCK) {
            if (attempted) {
                scheduled = false;
                return;
            }
            attempted = true;
            scheduled = false;
        }

        launchDouyin(context);
    }

    private static void launchDouyin(Context context) {
        if (context == null) {
            android.util.Log.e("AiboAutoOpen", "auto_open_failed reason=context_null");
            return;
        }

        try {
            PackageManager pm = context.getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(DOUYIN_PACKAGE);
            if (launch == null) {
                log(context, "auto_open_failed reason=launch_intent_null package="
                        + DOUYIN_PACKAGE);
                Toast.makeText(context, "找不到抖音启动入口，请确认抖音已安装。",
                        Toast.LENGTH_LONG).show();
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            if (!(context instanceof Activity)) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(launch);
            log(context, "auto_open_success method=package_launch_intent");
        } catch (Throwable error) {
            log(context, "auto_open_failed error=" + error.getClass().getSimpleName()
                    + " message=" + String.valueOf(error.getMessage()));
            try {
                Toast.makeText(context, "自动打开抖音失败：" + error.getClass().getSimpleName(),
                        Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        }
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
