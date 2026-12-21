package com.jiwenhui.audiencecounter;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class LicenseActivity extends Activity {
    private EditText tokenInput;
    private TextView status;
    private String deviceCode;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(16, 22, 32));
        getWindow().setNavigationBarColor(Color.rgb(16, 22, 32));
        String old = LicenseVerifier.savedToken(this);
        if (old != null) {
            String result = LicenseVerifier.verify(this, old);
            if (result == null) { openMain(); return; }
        }
        try { deviceCode = LicenseVerifier.deviceCode(this); }
        catch (Exception e) { deviceCode = "机器码生成失败：" + e.getMessage(); }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(22), dp(20), dp(18));
        root.setBackgroundColor(Color.rgb(246, 248, 251));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        content.addView(label("爱播 · 设备授权", 25, Color.rgb(24, 34, 48), true));
        content.addView(label("本软件采用离线一机一码。将机器码发给软件提供者，收到授权码后粘贴激活。", 14, Color.rgb(86, 98, 114), false), match());
        TextView code = label(deviceCode, 17, Color.rgb(24, 104, 190), true);
        code.setPadding(dp(12), dp(16), dp(12), dp(16));
        code.setBackgroundColor(Color.WHITE);
        content.addView(code, match());
        Button copy = new Button(this); copy.setText("复制机器码");
        copy.setOnClickListener(v -> {
            ClipboardManager cb = (ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
            cb.setPrimaryClip(ClipData.newPlainText("爱播机器码", deviceCode));
            status.setText("机器码已复制，请发送给软件提供者。");
        });
        content.addView(copy, match());
        content.addView(label("授权码", 14, Color.rgb(45, 57, 72), true));
        tokenInput = new EditText(this);
        tokenInput.setHint("粘贴 AC1. 开头的完整授权码");
        tokenInput.setMinLines(4); tokenInput.setMaxLines(8);
        tokenInput.setGravity(Gravity.TOP | Gravity.START);
        tokenInput.setTextSize(13); tokenInput.setPadding(dp(12), dp(12), dp(12), dp(12));
        tokenInput.setBackgroundColor(Color.WHITE);
        content.addView(tokenInput, match());
        Button activate = new Button(this); activate.setText("验证并激活");
        activate.setOnClickListener(v -> activate());
        content.addView(activate, match());
        status = label("状态：等待激活", 13, Color.rgb(86, 98, 114), false);
        content.addView(status, match());
        content.addView(label("授权绑定当前手机。恢复出厂设置或设备标识变化，可能需要重新签发。", 12, Color.rgb(130, 140, 153), false), match());
        setContentView(root);
    }

    private void activate() {
        String token = tokenInput.getText().toString().trim();
        if (token.isEmpty()) {
            showActivationError("请先粘贴完整的授权激活码。");
            return;
        }
        String error = LicenseVerifier.verify(this, token);
        if (error != null) {
            status.setText("状态：激活失败，请检查授权码。");
            showActivationError(error);
            return;
        }
        LicenseVerifier.saveToken(this, token);
        status.setText("授权验证成功。");
        openMain();
    }

    private void showActivationError(String detail) {
        new AlertDialog.Builder(this)
                .setTitle("激活码不正确")
                .setMessage("激活失败，请核对当前手机对应的完整激活码。\n\n原因：" + detail)
                .setPositiveButton("重新输入", (dialog, which) -> {
                    tokenInput.requestFocus();
                    tokenInput.setSelection(tokenInput.getText().length());
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openMain() {
        Intent intent = new Intent();
        intent.setClassName(getPackageName(), getPackageName() + ".MainActivity");
        startActivity(intent);
        finish();
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(8), 0, dp(8)); return t;
    }
    private LinearLayout.LayoutParams match() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    private int dp(int n) { return (int)(n * getResources().getDisplayMetrics().density); }
}
