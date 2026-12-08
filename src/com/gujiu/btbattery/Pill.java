package com.gujiu.btbattery;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 顶部电量胶囊 —— 仿系统「流体云」的第三方实现，但刻意做小、做安静。
 *
 * 收起态：一个很小的圆角条，循环轮播各设备电量（每 3 秒切一台）。
 * 展开态：点一下向下弹出卡片，逐台列出；6 秒无操作自动收回。
 * 位置：默认贴状态栏下方靠左，可拖动，位置会记住。
 *
 * 限制：TYPE_APPLICATION_OVERLAY 永远在状态栏之下，不能参与状态栏布局，
 * 只能"少挡一点"，不可能像真流体云那样让状态栏图标让位。
 */
public final class Pill {

    private static final String PREF = "pill";
    private static final long CYCLE_MS = 3000;
    private static final long AUTO_COLLAPSE_MS = 6000;

    private final Context ctx;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout root;
    private LinearLayout list;
    private TextView head;
    private boolean added;
    private boolean expanded;
    private boolean dragged;
    private List<BatteryService.Info> data;
    private int cursor;

    private final Runnable cycle = new Runnable() {
        @Override
        public void run() {
            if (added && !expanded && data != null && data.size() > 1) {
                cursor = (cursor + 1) % data.size();
                renderHead();
            }
            handler.postDelayed(this, CYCLE_MS);
        }
    };

    private final Runnable collapse = new Runnable() {
        @Override
        public void run() {
            if (expanded) {
                expanded = false;
                render();
            }
        }
    };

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
                handler.postDelayed(cycle, CYCLE_MS);
            }
            if (cursor >= devices.size()) {
                cursor = 0;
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
        root.setPadding(dp(14), dp(4), dp(14), dp(4));
        root.setBackground(round(0xF2000000, 20));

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
                if (dragged) {
                    dragged = false;
                    return;
                }
                expanded = !expanded;
                render();
                if (expanded) {
                    handler.removeCallbacks(collapse);
                    handler.postDelayed(collapse, AUTO_COLLAPSE_MS);
                }
            }
        });

        root.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                Intent i = new Intent(ctx, MainActivity.class);
                i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return true;
            }
        });

        final WindowManager.LayoutParams lp = params();
        root.setOnTouchListener(new View.OnTouchListener() {
            private int downX;
            private int downY;
            private int startX;
            private int startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = (int) e.getRawX();
                        downY = (int) e.getRawY();
                        startX = lp.x;
                        startY = lp.y;
                        dragged = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) e.getRawX() - downX;
                        int dy = (int) e.getRawY() - downY;
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                            dragged = true;
                            lp.x = startX + dx;
                            lp.y = startY + dy;
                            try {
                                wm.updateViewLayout(root, lp);
                            } catch (Throwable ignored) {
                            }
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
                            sp.edit().putInt("x2", lp.x).putInt("y2", lp.y).apply();
                        }
                        return dragged;
                    default:
                        return false;
                }
            }
        });

        wm.addView(root, lp);
        added = true;
    }

    private WindowManager.LayoutParams params() {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                android.graphics.PixelFormat.TRANSLUCENT);
        // 岛形：水平居中，贴着状态栏下沿
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        lp.x = sp.getInt("x2", 0);
        lp.y = sp.getInt("y2", statusBarHeight() - dp(2));
        // 越界保护：老版本存的是 START 重力下的坐标，换重力后会跑到屏幕外
        if (Math.abs(lp.x) > w || lp.y < 0 || lp.y > dp(200)) {
            lp.x = 0;
            lp.y = statusBarHeight() - dp(2);
        }
        return lp;
    }

    private void render() {
        if (data == null || data.isEmpty() || head == null) {
            return;
        }
        if (expanded) {
            head.setText("设备电量");
            head.setTextColor(Color.WHITE);
            list.removeAllViews();
            for (BatteryService.Info info : data) {
                list.addView(row(info));
            }
            list.setVisibility(View.VISIBLE);
        } else {
            list.setVisibility(View.GONE);
            renderHead();
        }
    }

    private void renderHead() {
        if (data == null || data.isEmpty()) {
            return;
        }
        BatteryService.Info info = data.get(cursor % data.size());
        String text = shortName(info.name) + " " + info.level + "%";
        if (data.size() > 1) {
            text = text + "  " + (cursor % data.size() + 1) + "/" + data.size();
        }
        head.setText(text);
        head.setTextColor(color(info.level));
    }

    private View row(BatteryService.Info info) {
        LinearLayout line = new LinearLayout(ctx);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setPadding(0, dp(3), 0, dp(1));

        TextView name = new TextView(ctx);
        name.setText(shortName(info.name));
        name.setTextSize(11f);
        name.setTextColor(0xFFB9BBC2);

        TextView val = new TextView(ctx);
        val.setText(info.level + "%");
        val.setTextSize(11f);
        val.setTextColor(color(info.level));
        val.setPadding(dp(8), 0, 0, 0);

        line.addView(name);
        line.addView(val);
        return line;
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
