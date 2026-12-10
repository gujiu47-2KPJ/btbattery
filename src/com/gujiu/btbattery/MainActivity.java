package com.gujiu.btbattery;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 主界面：每台设备一张卡片，电量 + 预计还能用多久。
 * 通知栏已经有全部信息，这里主要是看细节和调开关。
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFFF5F6F8;
    private static final int CARD = 0xFFFFFFFF;
    private static final int INK = 0xFF14161A;
    private static final int SUB = 0xFF8A8F98;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout listBox;
    private TextView empty;
    private final Map<String, Card> cards = new HashMap<>();

    private final Runnable autoRefresh = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 用户重新打开 App = 重新启用，撤销上次的"停止服务"
        AppState.setStopped(this, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(28), dp(20), dp(28));
        root.setBackgroundColor(BG);

        TextView title = new TextView(this);
        title.setText("无线设备电量");
        title.setTextSize(26);
        title.setTextColor(INK);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

        TextView hint = new TextView(this);
        hint.setText("电量会常驻通知栏，不用打开这个界面。");
        hint.setTextSize(13);
        hint.setTextColor(SUB);
        hint.setPadding(0, dp(6), 0, 0);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, dp(18), 0, 0);

        empty = new TextView(this);
        empty.setText("还没有已连接的设备\n\n耳机 / 鼠标 / 键盘连上后会自动出现在这里。");
        empty.setTextSize(14);
        empty.setTextColor(SUB);
        empty.setLineSpacing(dp(4), 1f);
        empty.setPadding(dp(4), dp(18), 0, 0);
        empty.setVisibility(View.GONE);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(24), 0, 0);

        Button refresh = new Button(this);
        refresh.setText("立即刷新");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                kick();
                render();
            }
        });

        Button pill = new Button(this);
        pill.setText(Pill.canShow(this) ? "胶囊已开启" : "开启顶部胶囊");
        pill.setAllCaps(false);
        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!Pill.canShow(MainActivity.this)) {
                    try {
                        Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Throwable ignored) {
                    }
                } else {
                    kick();
                }
            }
        });

        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bp.rightMargin = dp(6);
        btns.addView(refresh, bp);
        btns.addView(pill, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(title);
        root.addView(hint);
        root.addView(listBox);
        root.addView(empty);
        root.addView(btns);
        scroll.addView(root);
        setContentView(scroll);

        ask();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(autoRefresh);
        handler.post(autoRefresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(autoRefresh);
        super.onPause();
    }

    private void ask() {
        ArrayList<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1);
        } else {
            kick();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        kick();
    }

    private void kick() {
        try {
            Intent i = new Intent(this, BatteryService.class);
            i.setAction("refresh");
            startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 列表

    private void render() {
        List<BatteryService.Info> list = new ArrayList<>(BatteryService.DEVICES.values());
        Collections.sort(list, new Comparator<BatteryService.Info>() {
            @Override
            public int compare(BatteryService.Info a, BatteryService.Info b) {
                return Integer.compare(a.level, b.level);
            }
        });

        empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        listBox.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);

        Map<String, BatteryService.Info> alive = new HashMap<>();
        for (BatteryService.Info i : list) {
            alive.put(i.address, i);
        }
        // 先摘掉已经离线的卡片
        for (String addr : new ArrayList<>(cards.keySet())) {
            if (!alive.containsKey(addr)) {
                Card c = cards.remove(addr);
                listBox.removeView(c.view);
            }
        }
        for (int idx = 0; idx < list.size(); idx++) {
            BatteryService.Info info = list.get(idx);
            Card c = cards.get(info.address);
            if (c == null) {
                c = buildCard();
                cards.put(info.address, c);
                listBox.addView(c.view, idx);
            } else {
                int cur = listBox.indexOfChild(c.view);
                if (cur != idx) {
                    listBox.removeView(c.view);
                    listBox.addView(c.view, idx);
                }
            }
            bind(c, info);
        }
    }

    private Card buildCard() {
        Card c = new Card();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0xFFE9EBEF);
        card.setBackground(bg);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.bottomMargin = dp(12);
        card.setLayoutParams(cp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        c.icon = new ImageView(this);
        head.addView(c.icon, new LinearLayout.LayoutParams(dp(22), dp(22)));

        c.name = new TextView(this);
        c.name.setTextSize(15);
        c.name.setTextColor(INK);
        c.name.setSingleLine(true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.leftMargin = dp(10);
        c.name.setLayoutParams(np);
        head.addView(c.name);

        c.level = new TextView(this);
        c.level.setTextSize(22);
        c.level.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        c.level.setIncludeFontPadding(false);
        head.addView(c.level);

        card.addView(head);

        c.bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        c.bar.setMax(100);
        LinearLayout.LayoutParams barp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barp.topMargin = dp(10);
        c.bar.setLayoutParams(barp);
        card.addView(c.bar);

        c.sub = new TextView(this);
        c.sub.setTextSize(12);
        c.sub.setTextColor(SUB);
        c.sub.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(8);
        c.sub.setLayoutParams(sp);
        card.addView(c.sub);

        c.view = card;
        return c;
    }

    private void bind(Card c, BatteryService.Info info) {
        int color = levelColor(info.level);
        c.icon.setImageResource(BatteryService.iconFor(info.type));
        c.icon.setColorFilter(color);
        c.name.setText(info.name);
        c.level.setText(info.level + "%");
        c.level.setTextColor(color);
        c.bar.setProgress(info.level);
        c.bar.setProgressTintList(ColorStateList.valueOf(color));
        c.bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFEDEFF2));

        StringBuilder sb = new StringBuilder(info.typeLabel());
        if (info.detail != null) {
            sb.append("　·　").append(info.detail);
        }
        String remain = Estimate.remainText(this, info.address, info.level);
        String rate = Estimate.rateText(this, info.address, info.level);
        sb.append('\n');
        if (remain.isEmpty()) {
            sb.append("正在采集耗电数据，几分钟后给出预计可用时间");
        } else {
            sb.append(remain);
            if (!rate.isEmpty()) {
                sb.append("　·　").append(rate);
            }
        }
        c.sub.setText(sb.toString());
    }

    /** 电量越低越红，和通知栏 / 小球保持一致 */
    private static int levelColor(int level) {
        if (level <= 10) {
            return 0xFFD7263D;
        }
        if (level <= 20) {
            return 0xFFE8590C;
        }
        if (level <= 40) {
            return 0xFFC98A00;
        }
        if (level <= 70) {
            return 0xFF2E8B3D;
        }
        return 0xFF1E7F45;
    }

    private static final class Card {
        LinearLayout view;
        ImageView icon;
        TextView name;
        TextView level;
        TextView sub;
        ProgressBar bar;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
