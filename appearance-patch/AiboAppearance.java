package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;

/** Shared appearance preferences and integration points called from the original APK. */
public final class AiboAppearance {
    public static final String PREFS = "aibo_appearance";
    static final String KEY_BACKGROUND_URI = "background_uri";
    static final String KEY_BACKGROUND_ALPHA_ENABLED = "background_alpha_enabled";
    static final String KEY_BACKGROUND_ALPHA_PERCENT = "background_alpha_percent";
    static final String KEY_FLOATING_ALPHA_ENABLED = "floating_alpha_enabled";
    static final String KEY_FLOATING_ALPHA_PERCENT = "floating_alpha_percent";

    private AiboAppearance() { }

    public static void installSettingsEntry(Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup)) return;
            ViewGroup contentGroup = (ViewGroup) content;
            if (contentGroup.getChildCount() == 0) return;
            View root = contentGroup.getChildAt(0);
            if (!(root instanceof ViewGroup)) return;

            ScrollView scroll = null;
            ViewGroup rootGroup = (ViewGroup) root;
            for (int i = 0; i < rootGroup.getChildCount(); i++) {
                View child = rootGroup.getChildAt(i);
                if (child instanceof ScrollView) {
                    scroll = (ScrollView) child;
                    break;
                }
            }
            if (scroll == null || scroll.getChildCount() == 0) return;
            View columnView = scroll.getChildAt(0);
            if (!(columnView instanceof LinearLayout)) return;
            LinearLayout column = (LinearLayout) columnView;
            boolean entryExists = false;
            for (int i = 0; i < column.getChildCount(); i++) {
                View child = column.getChildAt(i);
                if ("aibo_appearance_entry".equals(child.getTag())) {
                    entryExists = true;
                    break;
                }
            }
            if (entryExists) return;

            TextView entry = new TextView(activity);
            entry.setText("外观自定义\n更换主界面背景图片 · 调节透明度");
            entry.setTextSize(14f);
            entry.setTextColor(Color.WHITE);
            entry.setGravity(Gravity.CENTER_VERTICAL);
            entry.setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 18), dp(activity, 14));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.argb(125, 8, 18, 34));
            bg.setCornerRadius(dp(activity, 18));
            bg.setStroke(dp(activity, 1), Color.argb(120, 255, 196, 136));
            entry.setBackground(bg);
            entry.setOnClickListener(v -> {
                try {
                    activity.startActivity(new Intent(activity, AppearanceSettingsActivity.class));
                } catch (Exception ignored) { }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(activity, 14);
            column.addView(entry, lp);
            entry.setTag("aibo_appearance_entry");
        } catch (Exception ignored) { }
    }

    /** Applies the selected image or the bundled default image, plus independent background opacity. */
    public static void applySavedBackground(Activity activity) {
        try {
            android.content.SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String value = prefs.getString(KEY_BACKGROUND_URI, null);

            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup)) return;
            ViewGroup contentGroup = (ViewGroup) content;
            if (contentGroup.getChildCount() == 0) return;
            View root = contentGroup.getChildAt(0);
            if (!(root instanceof ViewGroup)) return;
            ViewGroup rootGroup = (ViewGroup) root;
            if (rootGroup.getChildCount() == 0) return;
            View background = rootGroup.getChildAt(0);
            if (!(background instanceof ImageView)) return;

            Bitmap bitmap = null;
            if (value != null && !value.trim().isEmpty()) {
                bitmap = decodeUserImage(activity, Uri.parse(value));
            }
            if (bitmap == null) {
                InputStream bundled = null;
                try {
                    bundled = activity.getAssets().open("爱播.webp");
                    bitmap = BitmapFactory.decodeStream(bundled);
                } finally {
                    try { if (bundled != null) bundled.close(); } catch (Exception ignored) { }
                }
            }
            ImageView image = (ImageView) background;
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (bitmap != null) image.setImageBitmap(bitmap);
            float imageAlpha = 1.0f;
            if (prefs.getBoolean(KEY_BACKGROUND_ALPHA_ENABLED, false)) {
                int percent = prefs.getInt(KEY_BACKGROUND_ALPHA_PERCENT, 85);
                percent = Math.max(30, Math.min(100, percent));
                imageAlpha = percent / 100.0f;
            }
            image.setAlpha(imageAlpha);
        } catch (Exception ignored) { }
    }

    /** Applies the separate floating-window opacity preference, including live updates. */
    public static void applyFloatingWindowAlpha(Context context, WindowManager manager,
                                                View root, WindowManager.LayoutParams params) {
        if (params == null || context == null) return;
        float alpha = 1.0f;
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (prefs.getBoolean(KEY_FLOATING_ALPHA_ENABLED, false)) {
                int percent = prefs.getInt(KEY_FLOATING_ALPHA_PERCENT, 85);
                percent = Math.max(35, Math.min(100, percent));
                alpha = percent / 100.0f;
            }
        } catch (Exception ignored) { }
        params.alpha = alpha;
        if (root != null && manager != null) {
            try {
                manager.updateViewLayout(root, params);
            } catch (Exception ignored) { }
        }
    }

    /** Applies the stored alpha to a FloatingIsland without modifying its register layout. */
    public static void applyFloatingIslandAlpha(Object island) {
        if (island == null) return;
        try {
            Class<?> type = island.getClass();
            java.lang.reflect.Field contextField = type.getDeclaredField("context");
            java.lang.reflect.Field managerField = type.getDeclaredField("windowManager");
            java.lang.reflect.Field rootField = type.getDeclaredField("root");
            java.lang.reflect.Field paramsField = type.getDeclaredField("params");
            contextField.setAccessible(true);
            managerField.setAccessible(true);
            rootField.setAccessible(true);
            paramsField.setAccessible(true);
            Context context = (Context) contextField.get(island);
            WindowManager manager = (WindowManager) managerField.get(island);
            View root = (View) rootField.get(island);
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) paramsField.get(island);
            applyFloatingWindowAlpha(context, manager, root, params);
        } catch (Exception ignored) { }
    }

    /** Immediately updates an already-visible floating window when MainActivity resumes. */
    public static void applyCurrentFloatingAlpha(Activity activity) {
        try {
            java.lang.reflect.Field islandField = activity.getClass().getDeclaredField("floatingIsland");
            islandField.setAccessible(true);
            applyFloatingIslandAlpha(islandField.get(activity));
        } catch (Exception ignored) { }
    }

    private static Bitmap decodeUserImage(Context context, Uri uri) {
        InputStream first = null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        try {
            bounds.inJustDecodeBounds = true;
            first = context.getContentResolver().openInputStream(uri);
            if (first == null) return null;
            BitmapFactory.decodeStream(first, null, bounds);
        } catch (Exception e) {
            return null;
        } finally {
            try { if (first != null) first.close(); } catch (Exception ignored) { }
        }

        int screenW = Math.max(1, context.getResources().getDisplayMetrics().widthPixels);
        int screenH = Math.max(1, context.getResources().getDisplayMetrics().heightPixels);
        int sample = 1;
        while (bounds.outWidth / sample > screenW * 2 || bounds.outHeight / sample > screenH * 2) {
            sample *= 2;
        }
        InputStream second = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            second = context.getContentResolver().openInputStream(uri);
            if (second == null) return null;
            return BitmapFactory.decodeStream(second, null, options);
        } catch (Exception e) {
            return null;
        } finally {
            try { if (second != null) second.close(); } catch (Exception ignored) { }
        }
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}