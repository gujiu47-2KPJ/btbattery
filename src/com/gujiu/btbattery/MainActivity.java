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
 * 主界面：趋势折线图 + 每台设备一张卡片。
 * 通知栏已经有全部信息，这里主要用来看历史和调设置。
 */
public class MainActivity extends Activity {

    // 浅色 / 深色两套配色，运行时按系统 uiMode 选（values-night 的 AppTheme 只管窗口底色）
    private boolean dark() {
        return (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private int BG() { return dark() ? 0xFF101214 : 0xFFF5F6F8; }
    private int CARD() { return dark() ? 0xFF1B1E22 : 0xFFFFFFFF; }
    private int INK() { return dark() ? 0xFFE8EAED : 0xFF14161A; }
    private int SUB() { return dark() ? 0xFF9AA0A6 : 0xFF8A8F98; }
    private int LINE() { return dark() ? 0xFF2A2E33 : 0xFFE9EBEF; }
    /** 卡片里进度条的轨道色 / 阈值选中态以外的底色 */
    private int barTrack() { return dark() ? 0xFF2A2E33 : 0xFFEDEFF2; }
    private int chipOff() { return dark() ? 0xFF2A2E33 : 0xFFF1F2F4; }
    private int chipOffText() { return dark() ? 0xFFC4C7CC : 0xFF4A4F57; }

    /** 折线配色，按设备顺序取 */
    private static final int[] SERIES = {
            0xFF2E8B3D, 0xFF3A7BD5, 0xFFE0A32E, 0xFF9B59B6, 0xFFD7263D,
    };
    private static final int[] THRESHOLDS = {5, 10, 15, 20};
    private static final long WINDOW = 6 * 3600_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout listBox;
    private TextView empty;
    private LinearLayout trendCard;
    private LinearLayout legend;
    private LinearLayout thresholdRow;
    private LinearLayout thresholdRowHeadset;
    private Chart chart;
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
        scroll.setBackgroundColor(BG());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(56), dp(20), dp(28));
        root.setBackgroundColor(BG());

        TextView title = new TextView(this);
        title.setText("无线设备电量");
        title.setTextSize(26);
        title.setTextColor(INK());
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

        TextView hint = new TextView(this);
        hint.setText("电量常驻通知栏，不用打开这个界面。");
        hint.setTextSize(13);
        hint.setTextColor(SUB());
        hint.setPadding(0, dp(6), 0, 0);

        trendCard = buildTrendCard();

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, dp(12), 0, 0);

        empty = new TextView(this);
        empty.setText("还没有已连接的设备\n\n耳机 / 鼠标 / 键盘连上后会自动出现在这里。");
        empty.setTextSize(14);
        empty.setTextColor(SUB());
        empty.setLineSpacing(dp(4), 1f);
        empty.setPadding(dp(4), dp(18), 0, 0);
        empty.setVisibility(View.GONE);

        LinearLayout setting = buildSettingCard();

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(20), 0, 0);

        Button refresh = new Button(this);
        refresh.setText("立即刷新");
        refresh.setAllCaps(false);
        refresh.setTextColor(INK());
        // 系统 Button 的底色是 Material 的深灰按钮色，深色模式下白字配灰底看不清，统一换成卡片色
        GradientDrawable refreshBg = new GradientDrawable();
        refreshBg.setColor(dark() ? 0xFF2A2E33 : 0xFFEDEFF2);
        refreshBg.setCornerRadius(dp(10));
        refresh.setBackground(refreshBg);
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
        pill.setTextColor(INK());
        // 系统 Button 的底色是 Material 的深灰按钮色，深色模式下白字配灰底看不清，统一换成卡片色
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(dark() ? 0xFF2A2E33 : 0xFFEDEFF2);
        pillBg.setCornerRadius(dp(10));
        pill.setBackground(pillBg);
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
        root.addView(trendCard);
        root.addView(listBox);
        root.addView(empty);
        root.addView(setting);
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

    // ------------------------------------------------------------ 趋势卡片

    private LinearLayout buildTrendCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD());
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), LINE());
        card.setBackground(bg);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(18);
        card.setLayoutParams(cp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView t = new TextView(this);
        t.setText("电量趋势");
        t.setTextSize(14);
        t.setTextColor(INK());
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

        TextView span = new TextView(this);
        span.setText("近 6 小时");
        span.setTextSize(12);
        span.setTextColor(SUB());
        span.setGravity(Gravity.END);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        span.setLayoutParams(sp);

        head.addView(t);
        head.addView(span);
        card.addView(head);

        legend = new LinearLayout(this);
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setPadding(0, dp(8), 0, 0);
        card.addView(legend);

        chart = new Chart(this);
        card.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));

        return card;
    }

    private LinearLayout buildSettingCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD());
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), LINE());
        card.setBackground(bg);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(16);
        card.setLayoutParams(cp);

        TextView t = new TextView(this);
        t.setText("低电量提醒");
        t.setTextSize(14);
        t.setTextColor(INK());
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(t);

        TextView d = new TextView(this);
        d.setText("低于这个电量时，顶部胶囊会弹一句提示");
        d.setTextSize(12);
        d.setTextColor(SUB());
        d.setPadding(0, dp(4), 0, 0);
        card.addView(d);

        thresholdRow = buildThresholdRow(false);
        card.addView(thresholdRow);

        TextView hd = new TextView(this);
        hd.setText("耳机单独一档（不设则跟随上面）");
        hd.setTextSize(12);
        hd.setTextColor(SUB());
        hd.setPadding(0, dp(10), 0, 0);
        card.addView(hd);

        thresholdRowHeadset = buildThresholdRow(true);
        card.addView(thresholdRowHeadset);
        return card;
    }

    /** 一排 5/10/15/20% 的阈值选项；headset=true 时写耳机档，否则写通用档 */
    private LinearLayout buildThresholdRow(final boolean headset) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        for (final int v : THRESHOLDS) {
            TextView chip = new TextView(this);
            chip.setText(v + "%");
            chip.setTextSize(13);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, dp(7), 0, dp(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (headset) {
                        AppState.setLowWarnHeadset(MainActivity.this, v);
                    } else {
                        AppState.setLowWarn(MainActivity.this, v);
                    }
                    render();
                }
            });
            row.addView(chip);
        }
        return row;
    }

    private void renderThreshold() {
        paintThreshold(thresholdRow, AppState.lowWarn(this));
        paintThreshold(thresholdRowHeadset, AppState.lowWarnHeadset(this));
    }

    private void paintThreshold(LinearLayout row, int cur) {
        if (row == null) {
            return;
        }
        for (int i = 0; i < row.getChildCount(); i++) {
            TextView chip = (TextView) row.getChildAt(i);
            boolean on = THRESHOLDS[i] == cur;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(9));
            bg.setColor(on ? 0xFF2E8B3D : chipOff());
            chip.setBackground(bg);
            chip.setTextColor(on ? Color.WHITE : chipOffText());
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
        trendCard.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);

        renderThreshold();
        if (!list.isEmpty()) {
            renderChart(list);
        }

        Map<String, BatteryService.Info> alive = new HashMap<>();
        for (BatteryService.Info i : list) {
            alive.put(i.address, i);
        }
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

    private void renderChart(List<BatteryService.Info> list) {
        legend.removeAllViews();
        List<Chart.Series> series = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            BatteryService.Info info = list.get(i);
            int color = SERIES[i % SERIES.length];

            Chart.Series s = new Chart.Series();
            s.name = info.name;
            s.color = color;
            s.pts = Estimate.history(this, info.address);
            series.add(s);

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);

            View dot = new View(this);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(color);
            dot.setBackground(d);
            chip.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));

            TextView label = new TextView(this);
            label.setText(" " + shortName(info.name) + " " + info.level + "%");
            label.setTextSize(11);
            label.setTextColor(SUB());
            chip.addView(label);

            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = dp(12);
            legend.addView(chip, cp);
        }
        chart.setData(series, WINDOW);
    }

    private Card buildCard() {
        Card c = new Card();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD());
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), LINE());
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
        c.name.setTextColor(INK());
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
        c.sub.setTextColor(SUB());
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
        c.bar.setProgressBackgroundTintList(ColorStateList.valueOf(barTrack()));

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
        if (info.at > 0) {
            sb.append("　·　").append(ago(info.at)).append("更新");
        }
        c.sub.setText(sb.toString());
    }

    private static String ago(long at) {
        long ms = System.currentTimeMillis() - at;
        if (ms < 60_000L) {
            return "刚刚";
        }
        if (ms < 3600_000L) {
            return (ms / 60_000L) + " 分钟前";
        }
        return (ms / 3600_000L) + " 小时前";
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
