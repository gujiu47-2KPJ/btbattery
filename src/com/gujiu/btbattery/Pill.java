package com.gujiu.btbattery;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 屏幕顶部的电量胶囊（灵动岛式悬浮窗）。
 *
 * 状态栏图标位有限，普通通知一多就把电量图标挤掉。这个胶囊浮在最上层，
 * 不占状态栏位、不受通知排序影响，一眼能看到所有设备。
 *
 * 只需要一个权限：SYSTEM_ALERT_WINDOW（显示在其他应用上层）。
 */
public final class Pill {

    private final Context ctx;
    private WindowManager wm;
    private LinearLayout root;
    private boolean added;

    Pill(Context ctx) {
        this.ctx = ctx;
    }

    static boolean canShow(Context ctx) {
        if (Build.VERSION.SDK_INT >= 23) {
            return Settings.canDrawOverlays(ctx);
        }
        return true;
    }

    void update(List<BatteryService.Info> devices) {
        if (!canShow(ctx)) {
            remove();
            return;
        }
        if (devices.isEmpty()) {
            remove();
            return;
        }
        try {
            if (!added) {
                build();
            }
            root.removeAllViews();
            for (BatteryService.Info info : devices) {
                root.addView(chip(info));
            }
        } catch (Throwable ignored) {
        }
    }

    void remove() {
        try {
            if (added && root != null && wm != null) {
                wm.removeView(root);
            }
        } catch (Throwable ignored) {
        }
        added = false;
        root = null;
    }

    private void build() {
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(10), dp(4), dp(10), dp(4));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6202124);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0x33FFFFFF);
        root.setBackground(bg);

        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(ctx, MainActivity.class);
                i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            }
        });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(6);

        wm.addView(root, lp);
        added = true;
    }

    private View chip(BatteryService.Info info) {
        TextView tv = new TextView(ctx);
        String name = shortName(info.name);
        tv.setText(name + " " + info.level + "%");
        tv.setTextSize(11f);
        tv.setTextColor(color(info.level));
        tv.setPadding(dp(6), 0, dp(6), 0);
        tv.setSingleLine(true);
        return tv;
    }

    private static int color(int level) {
        if (level <= 15) {
            return 0xFFFF5A5A;
        }
        if (level <= 40) {
            return 0xFFFFC24B;
        }
        return Color.WHITE;
    }

    private static String shortName(String name) {
        if (name == null) {
            return "设备";
        }
        String first = name.trim();
        int cut = first.length();
        for (int i = 0; i < first.length(); i++) {
            char c = first.charAt(i);
            if (c == ' ' || c == '-' || c == '_') {
                cut = i;
                break;
            }
        }
        String token = first.substring(0, cut);
        if (token.isEmpty()) {
            token = first;
        }
        return token.length() > 8 ? token.substring(0, 8) : token;
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }
}
