package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** User-facing appearance controls for background image and independent opacity settings. */
public final class AppearanceSettingsActivity extends Activity {
    private static final int REQUEST_PICK_IMAGE = 7310;
    private static final int COLOR_BG = Color.rgb(8, 13, 23);
    private SharedPreferences prefs;
    private TextView selectedImageLabel;
    private TextView backgroundAlphaValueLabel;
    private SeekBar backgroundAlphaSeek;
    private Switch backgroundAlphaSwitch;
    private TextView alphaValueLabel;
    private SeekBar alphaSeek;
    private Switch alphaSwitch;
    private TextView overlayAccessibilityStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(AiboAppearance.PREFS, MODE_PRIVATE);
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(COLOR_BG);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(22), dp(20), dp(28));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);

        TextView title = text("外观设置", 26, Color.WHITE, true);
        page.addView(title);
        TextView intro = text("每位用户都可以使用自己喜欢的主播图片，并分别设置背景图和悬浮面板透明度。", 13,
                Color.rgb(180, 196, 216), false);
        intro.setPadding(0, dp(8), 0, dp(18));
        page.addView(intro);

        LinearLayout autoAlignCard = card();
        LinearLayout.LayoutParams autoAlignLp = matchWrap();
        autoAlignLp.bottomMargin = dp(16);
        page.addView(autoAlignCard, autoAlignLp);
        autoAlignCard.addView(text("直播间人数位自动贴合", 17, Color.WHITE, true));
        TextView autoAlignHint = text(
                "开启后，爱播会在抖音直播间前台时识别右上角人数控件的位置和大小，让黑色人数条自动覆盖对齐。只读取人数控件的屏幕边界，不录屏、不识别聊天内容，也不会上传屏幕信息。未开启时使用屏幕比例定位，仍可手动拖动。",
                12, Color.rgb(190, 204, 222), false);
        autoAlignHint.setPadding(0, dp(7), 0, dp(12));
        autoAlignCard.addView(autoAlignHint);
        overlayAccessibilityStatus = text("", 13, Color.rgb(255, 199, 135), true);
        overlayAccessibilityStatus.setPadding(0, 0, 0, dp(10));
        autoAlignCard.addView(overlayAccessibilityStatus);
        Button openAccessibility = button("前往系统无障碍设置");
        openAccessibility.setOnClickListener(v -> AiboOverlayPositioning.openAccessibilitySettings(this));
        autoAlignCard.addView(openAccessibility, matchWrap());
        refreshOverlayAccessibilityStatus();

        LinearLayout imageCard = card();
        imageCard.addView(text("主界面背景", 17, Color.WHITE, true));
        TextView imageHint = text("从手机相册选择一张图片作为爱播主界面背景。图片只保存在本机，不会上传。", 12,
                Color.rgb(190, 204, 222), false);
        imageHint.setPadding(0, dp(7), 0, dp(12));
        imageCard.addView(imageHint);
        selectedImageLabel = text(currentImageDescription(), 12, Color.rgb(255, 199, 135), false);
        selectedImageLabel.setPadding(0, 0, 0, dp(12));
        imageCard.addView(selectedImageLabel);

        Button choose = button("从相册选择背景图片");
        choose.setOnClickListener(v -> pickImage());
        imageCard.addView(choose, matchWrap());
        Button reset = button("恢复默认背景");
        reset.setOnClickListener(v -> {
            prefs.edit().remove(AiboAppearance.KEY_BACKGROUND_URI).apply();
            selectedImageLabel.setText("当前：默认背景图");
            Toast.makeText(this, "已恢复默认背景", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams resetLp = matchWrap();
        resetLp.topMargin = dp(9);
        imageCard.addView(reset, resetLp);
        page.addView(imageCard);

        LinearLayout backgroundAlphaCard = card();
        LinearLayout.LayoutParams backgroundAlphaCardLp = matchWrap();
        backgroundAlphaCardLp.topMargin = dp(16);
        page.addView(backgroundAlphaCard, backgroundAlphaCardLp);
        backgroundAlphaCard.addView(text("主界面背景图透明度", 17, Color.WHITE, true));
        TextView backgroundAlphaHint = text("单独调整背景图片本身的透明度，不影响按钮、文字、人数数据和悬浮面板。关闭时背景图保持 100% 不透明。", 12,
                Color.rgb(190, 204, 222), false);
        backgroundAlphaHint.setPadding(0, dp(7), 0, dp(12));
        backgroundAlphaCard.addView(backgroundAlphaHint);

        backgroundAlphaSwitch = new Switch(this);
        backgroundAlphaSwitch.setText("启用背景透明度调节");
        backgroundAlphaSwitch.setTextColor(Color.WHITE);
        backgroundAlphaSwitch.setTextSize(14);
        backgroundAlphaSwitch.setChecked(prefs.getBoolean(AiboAppearance.KEY_BACKGROUND_ALPHA_ENABLED, false));
        backgroundAlphaCard.addView(backgroundAlphaSwitch, matchWrap());

        backgroundAlphaValueLabel = text("背景透明度：" + readBackgroundAlphaPercent() + "%", 13,
                Color.rgb(255, 199, 135), true);
        backgroundAlphaValueLabel.setPadding(0, dp(14), 0, dp(5));
        backgroundAlphaCard.addView(backgroundAlphaValueLabel);
        backgroundAlphaSeek = new SeekBar(this);
        backgroundAlphaSeek.setMax(100);
        backgroundAlphaSeek.setMin(30);
        backgroundAlphaSeek.setProgress(readBackgroundAlphaPercent());
        backgroundAlphaCard.addView(backgroundAlphaSeek, matchWrap());
        backgroundAlphaSeek.setEnabled(backgroundAlphaSwitch.isChecked());

        backgroundAlphaSwitch.setOnCheckedChangeListener((buttonView, checked) -> {
            prefs.edit().putBoolean(AiboAppearance.KEY_BACKGROUND_ALPHA_ENABLED, checked).apply();
            backgroundAlphaSeek.setEnabled(checked);
            backgroundAlphaValueLabel.setText(checked ? "背景透明度：" + readBackgroundAlphaPercent() + "%" : "背景透明度调节已关闭（100% 不透明）");
        });
        backgroundAlphaSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int safe = Math.max(30, Math.min(100, progress));
                backgroundAlphaValueLabel.setText("背景透明度：" + safe + "%");
                if (fromUser) prefs.edit().putInt(AiboAppearance.KEY_BACKGROUND_ALPHA_PERCENT, safe).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        LinearLayout alphaCard = card();
        LinearLayout.LayoutParams alphaCardLp = matchWrap();
        alphaCardLp.topMargin = dp(16);
        page.addView(alphaCard, alphaCardLp);
        alphaCard.addView(text("悬浮人数面板透明度", 17, Color.WHITE, true));
        TextView alphaHint = text("这是另一项独立设置，不影响主界面背景图片。关闭时悬浮人数面板保持 100% 不透明。", 12,
                Color.rgb(190, 204, 222), false);
        alphaHint.setPadding(0, dp(7), 0, dp(12));
        alphaCard.addView(alphaHint);

        alphaSwitch = new Switch(this);
        alphaSwitch.setText("启用悬浮面板透明度调节");
        alphaSwitch.setTextColor(Color.WHITE);
        alphaSwitch.setTextSize(14);
        alphaSwitch.setChecked(prefs.getBoolean(AiboAppearance.KEY_FLOATING_ALPHA_ENABLED, false));
        alphaCard.addView(alphaSwitch, matchWrap());

        alphaValueLabel = text("面板透明度：" + readAlphaPercent() + "%", 13, Color.rgb(255, 199, 135), true);
        alphaValueLabel.setPadding(0, dp(14), 0, dp(5));
        alphaCard.addView(alphaValueLabel);
        alphaSeek = new SeekBar(this);
        alphaSeek.setMax(100);
        alphaSeek.setMin(35);
        alphaSeek.setProgress(readAlphaPercent());
        alphaCard.addView(alphaSeek, matchWrap());
        alphaSeek.setEnabled(alphaSwitch.isChecked());

        alphaSwitch.setOnCheckedChangeListener((buttonView, checked) -> {
            prefs.edit().putBoolean(AiboAppearance.KEY_FLOATING_ALPHA_ENABLED, checked).apply();
            alphaSeek.setEnabled(checked);
            alphaValueLabel.setText(checked ? "面板透明度：" + readAlphaPercent() + "%" : "面板透明度调节已关闭（100% 不透明）");
        });
        alphaSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int safe = Math.max(35, Math.min(100, progress));
                alphaValueLabel.setText("面板透明度：" + safe + "%");
                if (fromUser) prefs.edit().putInt(AiboAppearance.KEY_FLOATING_ALPHA_PERCENT, safe).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        TextView note = text("设置会自动保存。更换背景或调整任一透明度后，返回主界面立即生效。", 11,
                Color.rgb(150, 168, 190), false);
        note.setPadding(dp(4), dp(18), dp(4), dp(12));
        page.addView(note);

        Button back = button("完成");
        back.setOnClickListener(v -> finish());
        page.addView(back, matchWrap());
    }


    @Override
    protected void onResume() {
        super.onResume();
        refreshOverlayAccessibilityStatus();
    }

    private void refreshOverlayAccessibilityStatus() {
        if (overlayAccessibilityStatus == null) return;
        boolean enabled = AiboOverlayPositioning.isAccessibilityEnabled(this);
        overlayAccessibilityStatus.setText(enabled
                ? "自动贴合：已开启"
                : "自动贴合：未开启（当前使用屏幕比例定位）");
    }

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_PICK_IMAGE);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开系统图片选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_IMAGE || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if (flags != 0) getContentResolver().takePersistableUriPermission(uri, flags);
            prefs.edit().putString(AiboAppearance.KEY_BACKGROUND_URI, uri.toString()).apply();
            selectedImageLabel.setText("当前：已选择自定义背景图片");
            Toast.makeText(this, "背景图片已保存，返回主界面生效", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "保存图片权限失败，请重新选择图片", Toast.LENGTH_LONG).show();
        }
    }

    private String currentImageDescription() {
        String uri = prefs.getString(AiboAppearance.KEY_BACKGROUND_URI, null);
        return uri == null || uri.trim().isEmpty() ? "当前：默认背景图" : "当前：已选择自定义背景图片";
    }

    private int readBackgroundAlphaPercent() {
        return Math.max(30, Math.min(100,
                prefs.getInt(AiboAppearance.KEY_BACKGROUND_ALPHA_PERCENT, 85)));
    }

    private int readAlphaPercent() {
        return Math.max(35, Math.min(100,
                prefs.getInt(AiboAppearance.KEY_FLOATING_ALPHA_PERCENT, 85)));
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(17), dp(16), dp(17));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(255, 19, 30, 46));
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), Color.argb(95, 220, 232, 248));
        card.setBackground(bg);
        return card;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button button(String caption) {
        Button button = new Button(this);
        button.setText(caption);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTextColor(Color.rgb(35, 25, 18));
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(255, 190, 112)));
        return button;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}