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
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 顶部电量胶囊 —— 仿系统「流体云 / 灵动岛」的第三方实现。
 *
 * 收起态：一个圆角胶囊，显示电量最低那台设备（+ 设备数角标）。
 * 展开态：向下弹出卡片，逐台列出电量与明细。
 *
 * 只能做到「看起来像」：它是一层 TYPE_APPLICATION_OVERLAY，永远在状态栏之下，
 * 不能改变状态栏布局，也拿不到 SystemUI 的动画/事件管线。详见 README 的对比。
 */
public final class Pill {

    private final Context ctx;
    private WindowManager wm;
    private LinearLayout root;
    private LinearLayout list;
    private TextView head;
    private boolean added;
    private boolean expanded;
    private List<BatteryService.Info> data;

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
        this.data = devices;
        if (!canShow(ctx) || devices.isEmpty()) {
            remove();
            return;
        }
        try {
            if (!added) {
                build();
            }
            render();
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
        list = null;
        head = null;
        expanded = false;
    }

    private void build() {
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(14), dp(6), dp(14), dp(6));
        root.setBackground(round(0xF21C1D20, 22));

        head = new TextView(ctx);
        head.setTextSize(12f);
        head.setTextColor(Color.WHITE);
        head.setGravity(Gravity.CENTER);
        head.setSingleLine(true);
        root.addView(head);

        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setVisibility(View.GONE);
        root.addView(list);

        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!expanded) {
                    expanded = true;
                    render();
                    animateIn();
                } else {
                    Intent i = new Intent(ctx, MainActivity.class);
                    i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                }
            }
        });

        int y = statusBarHeight() + dp(2);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = y;

        wm.addView(root, lp);
        added = true;
    }

    private void render() {
        if (data == null || data.isEmpty() || head == null) {
            return;
        }
        BatteryService.Info low = data.get(0);
        if (expanded) {
            head.setText("无线设备电量");
            list.removeAllViews();
            for (BatteryService.Info info : data) {
                list.addView(row(info));
            }
            list.setVisibility(View.VISIBLE);
        } else {
            head.setText(data.size() > 1
                    ? shortName(low.name) + " " + low.level + "%  ·" + data.size()
                    : shortName(low.name) + " " + low.level + "%");
            head.setTextColor(color(low.level));
            list.setVisibility(View.GONE);
        }
    }

    private View row(BatteryService.Info info) {
        LinearLayout line = new LinearLayout(ctx);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setPadding(0, dp(4), 0, dp(2));

        TextView name = new TextView(ctx);
        name.setText(shortName(info.name));
        name.setTextSize(12f);
        name.setTextColor(0xFFB9BBC2);

        TextView val = new TextView(ctx);
        val.setText(info.level + "%");
        val.setTextSize(12f);
        val.setTextColor(color(info.level));
        val.setPadding(dp(10), 0, 0, 0);

        line.addView(name);
        line.addView(val);
        return line;
    }

    private void animateIn() {
        try {
            root.setScaleX(0.92f);
            root.setScaleY(0.92f);
            root.animate().scaleX(1f).scaleY(1f).setDuration(180)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } catch (Throwable ignored) {
        }
    }

    private GradientDrawable round(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), 0x1FFFFFFF);
        return d;
    }

    private int statusBarHeight() {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) {
                return ctx.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return dp(28);
    }

    private static int color(int level) {
        if (level <= 15) {
            return 0xFFFF5A5A;
        }
        if (level <= 40) {
            return 0xFFFFC24B;
        }
        return 0xFFFFFFFF;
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
