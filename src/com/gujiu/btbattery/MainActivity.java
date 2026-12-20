package com.gujiu.btbattery;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.fonts.Font;
import android.graphics.fonts.Font;
import android.graphics.fonts.Font;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 主界面：按 Material 3 的角色/层级/间距令牌重排。
 *
 *  页面标题（Headline）→ 设备卡片（每台一张，宽屏多列）→ 电量趋势 → 胶囊外观 → 低电量提醒 → 操作按钮
 *
 *  - 角色化字号：headline 26 / title 17 / body 14 / label 12，正文不用装饰字体；数字用等宽数字
 *  - 间距令牌：4/8/12/16/20/28，同类间距全页面一致（Gestalt 接近性）
 *  - 触控目标 ≥ 48dp（NNG / Material 无障碍）
 *  - 语义色板：主色 #2E8B3D 只用于「选中 / 主要动作」，其余用中性色阶，对比度 ≥ 4.5:1
 */
public class MainActivity extends Activity {

    // ------------------------------------------------------------ 语义色板（浅/深色）

    private boolean dark() {
        return (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private float density() { return getResources().getDisplayMetrics().density; }

    /** 全页统一字体：直接按文件载入 Noto Sans CJK SC（index 2），绕开被主题手写体改写的 sans-serif 族 */
    private static Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    private static Typeface SANS_MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private void initFonts() {
        Typeface base = null;
        try {
            File f = new File("/system/fonts/NotoSansCJK-Regular.ttc");
            if (f.canRead()) {
                Font font = new Font.Builder(f).setTtcIndex(2).build();
                base = new Typeface.CustomFallbackBuilder(new android.graphics.fonts.FontFamily.Builder(font).build()).build();
            }
        } catch (Throwable ignored) {
        }
        if (base == null) {
            base = Typeface.create("sans-serif", Typeface.NORMAL);
        }
        SANS = base;
        SANS_MED = Typeface.create(base, Typeface.BOLD);
    }

    /** 表面层：页面底 / 卡片 / 卡片内嵌层 */
    private int BG() { return dark() ? 0xFF0F1113 : 0xFFF4F5F7; }
    private int CARD() { return dark() ? 0xFF1B1E21 : 0xFFFFFFFF; }
    /** 卡内浅层（预览槽、输入框式的凹槽） */
    private int TINT() { return dark() ? 0xFF23272B : 0xFFF3F4F6; }
    /** 文本：主文本 / 次文本 / 第三级（标签、数值） */
    private int INK() { return dark() ? 0xFFE9EBEF : 0xFF14171A; }
    private int SUB() { return dark() ? 0xFFA3A9B2 : 0xFF5A636D; }
    private int MUTED() { return dark() ? 0xFF8A919B : 0xFF6E7883; }
    private int LINE() { return dark() ? 0xFF2B3036 : 0xFFE6E8EC; }
    private int barTrack() { return dark() ? 0xFF2B3036 : 0xFFEDEFF2; }
    private int chipOff() { return dark() ? 0xFF272B30 : 0xFFEEF0F3; }
    private int chipOffText() { return dark() ? 0xFFD5D9DE : 0xFF39414A; }
    /** 主色与选中态 */
    private static final int PRIMARY = 0xFF2E8B3D;
    private static final int PRIMARY_ON = Color.WHITE;
    private static final int PRIMARY_SOFT_L = 0xFFE6F2E8;
    private static final int PRIMARY_SOFT_D = 0xFF22392A;
    private int primarySoft() { return dark() ? PRIMARY_SOFT_D : PRIMARY_SOFT_L; }
    private int primaryInk() { return dark() ? 0xFF7FD08F : 0xFF1F6E30; }

    // ------------------------------------------------------------ 常量

    /** 折线配色，按设备顺序取 */
    private static final int[] SERIES = {
            0xFF2E8B3D, 0xFF3A7BD5, 0xFFE0A32E, 0xFF9B59B6, 0xFFD7263D,
    };
    private static final int[] THRESHOLDS = {5, 10, 15, 20};
    private static final long WINDOW = 6 * 3600_000L;

    // 间距令牌（dp）
    private static final int S4 = 4, S8 = 8, S12 = 12, S16 = 16, S20 = 20, S28 = 28;
    private static final int RADIUS_CARD = 24;
    private static final int RADIUS_INNER = 12;

    // 字号角色（sp）
    private static final float TS_HEADLINE = 26f;
    private static final float TS_TITLE = 17f;
    private static final float TS_BODY = 14f;
    private static final float TS_LABEL = 12f;

    // ------------------------------------------------------------ 字段

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout listBox;
    private LinearLayout empty;
    private LinearLayout trendCard;
    private LinearLayout legend;
    private LinearLayout thresholdRow;
    private LinearLayout thresholdRowHeadset;
    private LinearLayout headsetSection;
    private TextView thresholdValue;
    private Chart chart;
    /** 胶囊文字卡片里的控件：字体芯片容器、字号滑块、预览条、透明度滑块 */
    private LinearLayout fontRow;
    private SeekBar sizeBar;
    private TextView sizeValue;
    private LinearLayout previewBox;
    private TextView previewText;
    private PreviewWindow previewWindow;
    private SeekBar alphaBar;
    private TextView alphaValue;
    /** 透明度拖动中的临时值（-1 表示不在拖） */
    private int alphaLive = -1;
    private boolean alphaDrag;
    /** 「自定义」字体提示行：显示当前导入的字体文件名，或提示尚未导入 */
    private TextView fontPathNote;
    /** 请求码：选字体文件（ACTION_OPEN_DOCUMENT） */
    private static final int REQ_PICK_FONT = 4101;
    private final Map<String, Card> cards = new HashMap<>();
    /** 宽屏时设备卡片分几列（横屏 2–3 列，竖屏 1 列） */
    private int devCols = 1;

    private final Runnable autoRefresh = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 3000);
        }
    };

    // ------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 用户重新打开 App = 重新启用，撤销上次的"停止服务"
        AppState.setStopped(this, false);
        initFonts();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG());
        scroll.setFillViewport(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        int screenW = getResources().getDisplayMetrics().widthPixels;
        float dens = density();
        devCols = screenW / dens >= 720 ? 2 : 1;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // 统一左右 20dp，顶部避让状态栏 + 16dp 呼吸区，底部 32dp 收尾
        root.setPadding(dp(20), statusBarPx() + dp(S16), dp(20), dp(32));
        root.setBackgroundColor(BG());
        // 系统主题字体会接管所有 TextView（本机是手写体），整棵界面显式落到 sans-serif 系，
        // 只让「字体芯片」各自保留标本字体族。
        // 监听挂在 ScrollView 上：root 自己的布局变化不会触发 root 自己的 onLayoutChange，
        // 外层 scroll 每次内容变化都能收到，新加入的设备卡也能立即被统一。
        scroll.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                unifyFonts(v);
            }
        });

        root.addView(buildHeader());

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(0, dp(S16), 0, 0);

        empty = buildEmptyState();
        empty.setVisibility(View.GONE);

        trendCard = buildTrendCard();
        cardMargins(trendCard, S16);

        LinearLayout settings = buildSettingCard();
        cardMargins(settings, S16);

        LinearLayout fontCard = buildFontCard();
        cardMargins(fontCard, S16);

        LinearLayout btns = buildButtons();
        cardMargins(btns, S20);

        root.addView(listBox);
        root.addView(empty);
        root.addView(trendCard);
        root.addView(fontCard);
        root.addView(settings);
        root.addView(btns);

        scroll.addView(root);
        setContentView(scroll);

        applySystemBars();
        ask();
    }

    /**
     * 递归把界面里所有 TextView 重新落到各自的 sans-serif 字族（覆盖构造时系统主题注入的手写体）。
     * 字体芯片（tag 以 fontChip: 开头）有自己的标本字体，不动。
     */
    private void unifyFonts(View v) {
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Object tag = tv.getTag();
            if (tag instanceof String && ((String) tag).startsWith("fontChip:")) {
                return;
            }
            boolean bold = tv.getTypeface() != null
                    && (tv.getTypeface().getStyle() & Typeface.BOLD) != 0;
            tv.setTypeface(bold ? SANS_MED : SANS);
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                unifyFonts(g.getChildAt(i));
            }
        }
    }

    private void applySystemBars() {
        try {
            getWindow().setStatusBarColor(BG());
            getWindow().setNavigationBarColor(BG());
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (dark()) {
                getWindow().getDecorView().setSystemUiVisibility(0);
            } else {
                getWindow().getDecorView().setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    private int statusBarPx() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) {
                return getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        return dp(28);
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

    // ------------------------------------------------------------ 公共小工具

    private void cardMargins(View v, int topDp) {
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = dp(topDp);
        v.setLayoutParams(cp);
    }

    /** 统一的卡片容器：白底、24dp 圆角、无描边（用表面色阶+留白分隔，而不是线框） */
    private LinearLayout cardBox() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(S20), dp(S20), dp(S20), dp(S16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD());
        bg.setCornerRadius(dp(RADIUS_CARD));
        card.setBackground(bg);
        card.setElevation(dp(1));
        card.setTag("card");
        return card;
    }

    private GradientDrawable round(int fill, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable roundStroke(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1), stroke);
        return g;
    }

    /** 设计字号(sp)按 1.0 倍密度直接换算成像素，不跟随系统 font_scale（否则整页层级被放大到失控） */
    private float pxOfSp(float sp) {
        return sp * getResources().getDisplayMetrics().density;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxOfSp(sp));
        t.setTextColor(color);
        t.setTypeface(SANS);
        t.setIncludeFontPadding(false);
        return t;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s, TS_TITLE, INK());
        t.setTypeface(SANS_MED);
        return t;
    }

    private TextView caption(String s) {
        TextView t = text(s, TS_LABEL, SUB());
        return t;
    }

    /** 胶囊形小标签（chip），文字随内容 */
    private TextView pillLabel(String s, int fg, int bg) {
        TextView t = text(s, TS_LABEL, fg);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        t.setBackground(round(bg, 999));
        t.setSingleLine(true);
        return t;
    }

    /** 卡片里的一行：左边标题，右边当前值；点击可展开/收起 */
    private LinearLayout sectionRow(String title, TextView right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = sectionTitle(title);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(t, tp);
        if (right != null) {
            row.addView(right);
        }
        return row;
    }

    /** 选中/未选中两套芯片样式（阈值、字体共用一套视觉语言） */
    private void styleChip(TextView chip, boolean on) {
        chip.setBackground(round(on ? PRIMARY : chipOff(), RADIUS_INNER));
        chip.setTextColor(on ? PRIMARY_ON : chipOffText());
        Object tag = chip.getTag();
        String key = tag instanceof String ? (String) tag : null;
        if (key != null && key.startsWith("fontChip:")) {
            // 字体芯片保留各自标本字体族（用于预览字体效果），选中时加粗一级
            String fk = key.substring("fontChip:".length());
            Typeface tf = Pill.typefaceFor(this, fk);
            chip.setTypeface(on ? Typeface.create(tf, Typeface.BOLD) : tf);
        } else {
            chip.setTypeface(on ? SANS_MED : SANS);
        }
    }

    // ------------------------------------------------------------ 页头

    private LinearLayout buildHeader() {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = text("无线设备电量", TS_HEADLINE, INK());
        title.setTypeface(SANS_MED);
        title.setLetterSpacing(-0.01f);
        top.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 页头右侧的胶囊状态小标签：一眼知道当前是开着的
        pillBadge = pillLabel("", primaryInk(), primarySoft());
        top.addView(pillBadge);
        head.addView(top);

        TextView hint = caption("电量常驻通知栏，不用打开这个界面。");
        hint.setPadding(0, dp(S4), 0, 0);
        head.addView(hint);
        return head;
    }

    private TextView pillBadge;

    private LinearLayout buildEmptyState() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(S20), dp(S28), dp(S20), dp(S20));
        box.setBackground(roundStroke(TINT(), LINE(), RADIUS_CARD));

        TextView t1 = text("还没有设备", TS_TITLE, INK());
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(t1);

        TextView t2 = caption("耳机、鼠标、键盘连上后会自动出现在这里。");
        t2.setPadding(0, dp(S8), 0, 0);
        box.addView(t2);
        return box;
    }

    // ------------------------------------------------------------ 操作按钮

    private LinearLayout buildButtons() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button refresh = new Button(this);
        refresh.setText("立即刷新");
        refresh.setAllCaps(false);
        refresh.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxOfSp(15f));
        refresh.setTextColor(INK());
        refresh.setStateListAnimator(null);
        refresh.setBackground(round(chipOff(), 999));
        refresh.setTypeface(SANS_MED);
        refresh.setTypeface(SANS_MED);
        refresh.setMinHeight(dp(48));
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
        pill.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxOfSp(15f));
        pill.setTextColor(Pill.canShow(this) ? primaryInk() : PRIMARY_ON);
        pill.setStateListAnimator(null);
        pill.setBackground(round(Pill.canShow(this) ? primarySoft() : PRIMARY, 999));
        pill.setTypeface(SANS_MED);
        pill.setTypeface(SANS_MED);
        pill.setMinHeight(dp(48));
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

        LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bp1.rightMargin = dp(S12);
        row.addView(refresh, bp1);
        row.addView(pill, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // ------------------------------------------------------------ 趋势卡片

    private LinearLayout buildTrendCard() {
        LinearLayout card = cardBox();
        card.setPadding(dp(S20), dp(S16), dp(S20), dp(S12));

        TextView span = pillLabel("近 6 小时", MUTED(), TINT());
        card.addView(sectionRow("电量趋势", span));

        legend = new LinearLayout(this);
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.setPadding(0, dp(S8), 0, 0);
        card.addView(legend);

        chart = new Chart(this);
        card.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
        return card;
    }

    // ------------------------------------------------------------ 低电量提醒卡片

    private LinearLayout buildSettingCard() {
        LinearLayout card = cardBox();

        // 第一行：标题 + 当前阈值（右侧小胶囊显示「现在是多少」）
        thresholdValue = pillLabel("", primaryInk(), primarySoft());
        card.addView(sectionRow("低电量提醒", thresholdValue));

        TextView d = caption("低于这个电量时，顶部胶囊会弹一句提示");
        d.setPadding(0, dp(S4), 0, 0);
        card.addView(d);

        thresholdRow = buildThresholdRow(false);
        card.addView(thresholdRow);

        // 耳机单独一档：折叠成一行「开关式」文案，展开才显示 4 个档位，省得两排一模一样
        headsetSection = new LinearLayout(this);
        headsetSection.setOrientation(LinearLayout.VERTICAL);
        headsetSection.setPadding(0, dp(S12), 0, 0);

        headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding(0, dp(S8), 0, dp(S8));
        headRow.setMinimumHeight(dp(48));
        TextView ht = text("耳机单独一档", TS_BODY, INK());
        headRow.addView(ht, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headState = pillLabel("跟随上面", MUTED(), TINT());
        headRow.addView(headState);
        headRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                headTouched = true;
                headExpanded = !headExpanded;
                headsetRowBox.setVisibility(headExpanded ? View.VISIBLE : View.GONE);
                renderThreshold();
            }
        });
        headsetSection.addView(headRow);

        headsetRowBox = new LinearLayout(this);
        headsetRowBox.setOrientation(LinearLayout.VERTICAL);
        headsetRowBox.setPadding(0, dp(S4), 0, 0);
        thresholdRowHeadset = buildThresholdRow(true);
        headsetRowBox.addView(thresholdRowHeadset);
        headsetRowBox.setVisibility(View.GONE);
        headsetSection.addView(headsetRowBox);
        card.addView(headsetSection);

        return card;
    }

    private LinearLayout headRow;
    private LinearLayout headsetRowBox;
    private TextView headState;
    private boolean headExpanded;

    /** 一排 5/10/15/20% 的阈值选项；headset=true 时写耳机档，否则写通用档 */
    private LinearLayout buildThresholdRow(final boolean headset) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(S8), 0, 0);
        for (int i = 0; i < THRESHOLDS.length; i++) {
            final int v = THRESHOLDS[i];
            TextView chip = text(v + "%", 15f, chipOffText());
            chip.setTypeface(SANS_MED);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(48));
            chip.setPadding(0, dp(S8), 0, dp(S8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < THRESHOLDS.length - 1) {
                lp.rightMargin = dp(S8);
            }
            chip.setLayoutParams(lp);
            chip.setTag(headset ? "headChip" : "chip");
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (headset && AppState.lowWarnHeadset(MainActivity.this) == v) {
                        // 再点一次已选中的耳机档 = 取消单独档，回到「跟随上面」
                        AppState.setLowWarnHeadset(MainActivity.this, 0);
                    } else if (headset) {
                        AppState.setLowWarnHeadset(MainActivity.this, v);
                    } else {
                        AppState.setLowWarn(MainActivity.this, v);
                    }
                    renderThreshold();
                }
            });
            row.addView(chip);
        }
        return row;
    }

    private void renderThreshold() {
        paintThreshold(thresholdRow, AppState.lowWarn(this));
        int hs = AppState.lowWarnHeadset(this);
        paintThresholdNullable(thresholdRowHeadset, hs);
        if (thresholdValue != null) {
            thresholdValue.setText("当前 " + AppState.lowWarn(this) + "%");
        }
        if (headState != null) {
            headState.setText(hs > 0 ? hs + "%" : "跟随上面");
            // 收起时提示可展开（箭头），展开时显示当前档位
            headState.setText((headExpanded ? "" : "▸ ") + (hs > 0 ? hs + "%" : "跟随上面"));
        }
        if (headsetRowBox != null && headState != null) {
            // 已设置耳机档时默认展开，便于用户看到它生效；手动折叠过就尊重用户
            if (hs > 0 && !headTouched) {
                headExpanded = true;
                headsetRowBox.setVisibility(View.VISIBLE);
            }
        }
    }

    private boolean headTouched;

    private void paintThreshold(LinearLayout row, int cur) {
        if (row == null) {
            return;
        }
        for (int i = 0; i < row.getChildCount(); i++) {
            TextView chip = (TextView) row.getChildAt(i);
            boolean on = THRESHOLDS[i] == cur;
            styleChip(chip, on);
        }
    }

    /** 耳机行：cur=0 表示跟随通用档，没有芯片高亮 */
    private void paintThresholdNullable(LinearLayout row, int cur) {
        if (row == null) {
            return;
        }
        for (int i = 0; i < row.getChildCount(); i++) {
            TextView chip = (TextView) row.getChildAt(i);
            boolean on = cur > 0 && THRESHOLDS[i] == cur;
            styleChip(chip, on);
        }
    }

    // ------------------------------------------------------------ 胶囊文字卡片

    /**
     * 「胶囊文字」卡片：字体样式、字号、预览、透明度。
     * 版式：标题 → 预览（最重要，放最前）→ 字号滑块 → 字体芯片 → 透明度滑块 → 自定义字体提示。
     */
    private LinearLayout buildFontCard() {
        LinearLayout card = cardBox();

        previewBadge = pillLabel("", primaryInk(), primarySoft());
        card.addView(sectionRow("胶囊文字", previewBadge));

        TextView d = caption("字号只把文字左右拉宽（上下高度不变），胶囊跟着变宽，最长约占屏幕 2/5；再长就定宽、分段来回滚动，不会一路拉长遮挡屏幕。");
        d.setPadding(0, dp(S4), 0, 0);
        card.addView(d);

        // ---- 预览（放在最上面：改什么这里立刻看到）
        previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.HORIZONTAL);
        previewBox.setGravity(Gravity.CENTER_VERTICAL);
        previewBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        previewBox.setClipChildren(true);
        previewBox.setClipToPadding(true);
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lb.topMargin = dp(S12);
        card.addView(previewBox, lb);

        previewWindow = new PreviewWindow(this);
        previewWindow.setClipChildren(true);
        previewText = new TextView(this);
        previewText.setTextColor(Color.WHITE);
        previewText.setSingleLine(true);
        previewText.setIncludeFontPadding(false);
        previewText.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        previewWindow.addView(previewText);
        previewBox.addView(previewWindow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 字号滑块
        card.addView(buildSliderBlock("字号", true));

        // ---- 字体芯片（9 个：两行 5 + 4，等宽等高，最小 48dp 触控高）
        TextView fl = caption("字体");
        fl.setPadding(0, dp(S16), 0, 0);
        card.addView(fl);

        fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.VERTICAL);
        fontRow.setPadding(0, dp(S8), 0, 0);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(S8), 0, 0);
        int perRow = (Pill.FONT_KEYS.length + 1) / 2;
        for (int i = 0; i < Pill.FONT_KEYS.length; i++) {
            final String key = Pill.FONT_KEYS[i];
            TextView chip = text(Pill.FONT_LABELS[i], 14f, chipOffText());
            chip.setTypeface(Pill.typefaceFor(this, key));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setMinHeight(dp(48));
            chip.setPadding(dp(2), dp(S8), dp(2), dp(S8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(S8);
            chip.setLayoutParams(lp);
            chip.setTag("fontChip:" + key);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    AppState.setPillFont(MainActivity.this, key);
                    notifyPill();
                    renderFont();
                    if ("custom".equals(key) && Pill.loadCustomFont(MainActivity.this) == null) {
                        pickFontFile();
                    }
                }
            });
            (i < perRow ? row1 : row2).addView(chip);
        }
        fontRow.addView(row1);
        fontRow.addView(row2);
        card.addView(fontRow);

        // ---- 透明度滑块
        card.addView(buildSliderBlock("透明度", false));

        // ---- 自定义字体文件提示
        fontPathNote = caption("");
        fontPathNote.setPadding(0, dp(S12), 0, 0);
        card.addView(fontPathNote);

        return card;
    }

    private TextView previewBadge;

    /**
     * 一行「标签 + 数值 + 滑块」的滑块组：标签/数值在上，滑块在下（滑块占满整行，好拖）。
     * isSize=true 绑字号（8–20sp，0.5 步进），否则绑透明度（0–100）。
     */
    private LinearLayout buildSliderBlock(final String label, final boolean isSize) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, dp(S16), 0, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = caption(label);
        head.addView(l, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = caption("");
        v.setTextColor(INK());
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(v);
        block.addView(head);

        SeekBar bar = new SeekBar(this);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bar.setPadding(dp(16), dp(6), dp(16), dp(6));
        bar.setProgressTintList(ColorStateList.valueOf(PRIMARY));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(barTrack()));
        bar.setThumbTintList(ColorStateList.valueOf(PRIMARY));
        bar.setSplitTrack(false);
        if (isSize) {
            sizeBar = bar;
            sizeValue = v;
            bar.setMax(Math.round((AppState.MAX_SIZE - AppState.MIN_SIZE) * 2f));
            bar.setProgress(Math.round((AppState.pillSize(this) - AppState.MIN_SIZE) * 2f));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) {
                        return;
                    }
                    float sp = AppState.MIN_SIZE + progress / 2f;
                    sizeValue.setText(fmtSize(sp));
                    renderFontPreview(sp);
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    AppState.setPillSize(MainActivity.this, AppState.MIN_SIZE + seekBar.getProgress() / 2f);
                    notifyPill();
                    renderFont();
                }
            });
        } else {
            alphaBar = bar;
            alphaValue = v;
            bar.setMax(100);
            bar.setProgress(AppState.pillAlpha(this));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) {
                        return;
                    }
                    alphaLive = progress;
                    alphaValue.setText(progress + "%");
                    renderFontPreview(currentSize());
                    if (!alphaDrag) {
                        AppState.setPillAlpha(MainActivity.this, progress);
                        notifyPill();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    alphaDrag = true;
                    alphaLive = seekBar.getProgress();
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    alphaDrag = false;
                    alphaLive = -1;
                    AppState.setPillAlpha(MainActivity.this, seekBar.getProgress());
                    notifyPill();
                    renderFont();
                }
            });
        }
        block.addView(bar);
        return block;
    }

    /** 预览用的裁切窗：子 View 一律从左上角摆，宽度就是胶囊文字窗的宽度，超出部分裁掉 */
    private static final class PreviewWindow extends ViewGroup {
        PreviewWindow(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            measureChildren(widthSpec, heightSpec);
            int h = 0;
            for (int i = 0; i < getChildCount(); i++) {
                h = Math.max(h, getChildAt(i).getMeasuredHeight());
            }
            setMeasuredDimension(resolveSize(dp(40), widthSpec), resolveSize(h, heightSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                c.layout(0, 0, Math.min(c.getMeasuredWidth(), r - l), c.getMeasuredHeight());
            }
        }

        private int dp(int v) {
            return (int) (v * getResources().getDisplayMetrics().density);
        }
    }

    private float currentSize() {
        if (sizeBar == null) {
            return AppState.pillSize(this);
        }
        return AppState.MIN_SIZE + sizeBar.getProgress() / 2f;
    }

    /** 刷新字体芯片 / 字号数值 / 透明度数值 / 预览 */
    private void renderFont() {
        if (fontRow == null) {
            return;
        }
        paintChips(fontRow, AppState.pillFont(this));
        if (sizeValue != null) {
            sizeValue.setText(fmtSize(currentSize()));
        }
        if (alphaValue != null) {
            alphaValue.setText(AppState.pillAlpha(this) + "%");
        }
        if (fontPathNote != null) {
            String fn = AppState.pillFontName(this);
            if (fn == null || fn.isEmpty()) {
                fontPathNote.setText("自定义字体：未导入（点「自定义」选择 ttf / otf / ttc 文件）");
            } else {
                fontPathNote.setText("自定义字体：" + fn + "（再次点「自定义」可更换）");
            }
        }
        renderFontPreview(currentSize());
    }

    private String fmtSize(float sp) {
        if (sp == Math.floor(sp)) {
            return ((int) sp) + "sp";
        }
        return sp + "sp";
    }

    private void paintChips(LinearLayout box, String curFont) {
        for (int r = 0; r < box.getChildCount(); r++) {
            ViewGroup row = (ViewGroup) box.getChildAt(r);
            for (int i = 0; i < row.getChildCount(); i++) {
                TextView chip = (TextView) row.getChildAt(i);
                Object tag = chip.getTag();
                String key = tag instanceof String ? (String) tag : "";
                if (key.startsWith("fontChip:")) {
                    key = key.substring("fontChip:".length());
                }
                boolean on = curFont != null && curFont.equals(key);
                styleChip(chip, on); // 内部已按 on 状态设置对应标本字体族
            }
        }
    }

    /** 把自定义字体文件拷进私有目录并校验：成功返回目标文件，失败返回 null */
    private File importFontFile(android.net.Uri uri) {
        try {
            String name = "font_custom.ttf";
            try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        String dn = c.getString(idx);
                        if (dn != null && !dn.trim().isEmpty()) {
                            name = dn.trim();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            File dir = getFilesDir();
            File out = new File(dir, "pill_font" + extOf(name));
            File tmp = new File(dir, "pill_font.tmp");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            try (InputStream is = in; FileOutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = is.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
            }
            if (tmp.length() <= 0 || tmp.length() > 32 * 1024 * 1024) {
                tmp.delete();
                return null;
            }
            if (Pill.probeFontFile(tmp) == null) {
                tmp.delete();
                return null;
            }
            if (out.exists()) {
                out.delete();
            }
            if (!tmp.renameTo(out)) {
                try (InputStream is = new java.io.FileInputStream(tmp); FileOutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        os.write(buf, 0, n);
                    }
                }
                tmp.delete();
            }
            if (Pill.probeFontFile(out) == null) {
                return null;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String e = name.substring(dot).toLowerCase(java.util.Locale.US);
            if (e.length() <= 5) {
                return e;
            }
        }
        return ".ttf";
    }

    private void pickFontFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "font/ttf", "font/otf", "font/ttc", "application/x-font-ttf",
                    "application/x-font-otf", "application/font-sfnt", "application/octet-stream", "*/*"
            });
            startActivityForResult(i, REQ_PICK_FONT);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_FONT || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        android.net.Uri uri = data.getData();
        File f = importFontFile(uri);
        if (f == null) {
            Toast.makeText(this, "不是有效的字体文件（支持 ttf / otf / ttc）", Toast.LENGTH_LONG).show();
            renderFont();
            return;
        }
        String name = f.getName();
        AppState.setCustomPillFont(this, f.getAbsolutePath(), name);
        notifyPill();
        renderFont();
        Toast.makeText(this, "已导入字体：" + name, Toast.LENGTH_SHORT).show();
    }

    /**
     * 预览：字号只横向拉伸时胶囊会变宽、多大开始滚动——一眼看清。
     * 规则与真胶囊一致：显示字宽 = 字宽(默认字高) × (字号 / 默认字号)，窗宽 = min(字宽 + 余量, 屏宽 * Pill.maxWinFraction())，
     * 超过上限 → 封顶滚动。预览条只有卡片那么宽，所以按比例缩小（k = 预览可用宽 / 屏宽）：
     * 字号小 → 条短、字居中；字号大 → 字被横向拉宽、条变长（上下高度不变）；字超上限 → 条封顶、字贴左溢出表示会滚。
     */
    private void renderFontPreview(float sizeSp) {
        if (previewWindow == null || previewText == null) {
            return;
        }
        String fontKey = AppState.pillFont(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float screenW = dm.widthPixels;
        float avail = screenW - dp(40) - dp(32);
        float k = avail / screenW;
        float maxWin = screenW * Pill.maxWinFraction();
        String sample = previewSample();
        float xScale = Math.max(0.5f, sizeSp / AppState.DEF_SIZE);

        // 文字按「默认字高 × k × xScale」铺出来：字号放大即横向变宽，不再用 scaleX（绕中心缩放会裁掉两端字形）
        previewText.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxOfSp(AppState.DEF_SIZE * k * xScale));
        Typeface tf = Pill.typefaceFor(this, fontKey);
        previewText.setTypeface(tf);
        previewText.setText(sample);
        previewText.setScaleX(1f);
        previewText.setScaleY(1f);
        previewText.setX(0f);
        previewText.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        ViewGroup.LayoutParams ptw0 = previewText.getLayoutParams();
        if (ptw0 == null) {
            ptw0 = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        ptw0.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        ptw0.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        previewText.setLayoutParams(ptw0);
        // 量宽度：TextView 在 WRAP_CONTENT 下 getPaint().measureText 得到的就是当前字号的真实显示宽度
        // 逐字量宽求和取大者，宁可宽一点也别把末尾截掉
        float shownTextW = previewText.getPaint().measureText(sample);
        {
            android.graphics.Paint paint = previewText.getPaint();
            float sum = 0f;
            for (int i = 0; i < sample.length(); ) {
                int cp = sample.codePointAt(i);
                int cc = Character.charCount(cp);
                sum += paint.measureText(sample, i, i + cc);
                i += cc;
            }
            if (sum > shownTextW) {
                shownTextW = sum;
            }
        }
        float pad = dp(2 * Pill.winPadDp()) * k;
        float maxWinShown = maxWin * k;
        // 与真胶囊同一规则：字宽 + 左右留白 > 上限就滚（分段滚动，定长窗），否则按内容自适应居中
        boolean scrollNow = shownTextW + pad > maxWinShown + 0.5f;
        float winShown = Math.min(Math.max(shownTextW + pad, dp(40)), maxWinShown);
        if (scrollNow) {
            winShown = maxWinShown;
        }
        // 右侧实测会吃掉约 1 个字符宽（CJK 字体在布局测量与实际绘制之间有取整/字形宽度差），
        // 把整串宽度再按 4% 留余量，避免末尾 (live) 被裁。
        int wantW = Math.max(dp(24), Math.round(winShown * 1.04f) + dp(3));
        // 文字贴着窗宽居中排：TextView 宽度 = 窗宽（居中重力），字号已经乘过 xScale，
        // 再留余量吸收字形取整，避免末尾被裁。
        int textW = wantW;
        ViewGroup.LayoutParams ptw = previewText.getLayoutParams();
        ptw.width = textW;
        ptw.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        previewText.setLayoutParams(ptw);
        previewText.setGravity(scrollNow ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER);
        ViewGroup.LayoutParams wlp = previewWindow.getLayoutParams();
        if (wlp != null) {
            wlp.width = wantW;
            wlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            previewWindow.setLayoutParams(wlp);
        }
        // 底色与徽标
        int a = alphaLive >= 0 ? alphaLive : AppState.pillAlpha(this);
        int alpha = Math.max(77, a * 255 / 100);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor((alpha << 24) | 0x000000);
        pbg.setCornerRadius(dp(18));
        pbg.setStroke(dp(1), 0x33FFFFFF);
        previewBox.setBackground(pbg);
        if (previewBadge != null) {
            previewBadge.setText(scrollNow ? "滚动显示" : "自适应宽度");
        }
    }

    /** 预览用的示例文字：音乐胶囊时用当前歌名，否则用示例 */
    private String previewSample() {
        MediaWatcher.Info m = MediaWatcher.INFO;
        if (m.isMusic() && m.title != null && !m.title.isEmpty()) {
            return "realme 100%   ·   " + m.title;
        }
        return "realme 100%   ·   壁上观 (live)";
    }

    private void notifyPill() {
        // 同进程：直接让服务里的胶囊对象重画
        try {
            BatteryService.notifyPillConfig();
        } catch (Throwable ignored) {
        }
        // 跨进程/收不到时兜底的广播
        try {
            Intent i = new Intent(Pill.ACTION_CONFIG);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 设备列表（宽屏多列）

    private void render() {
        List<BatteryService.Info> list = new ArrayList<>(BatteryService.DEVICES.values());
        Collections.sort(list, new Comparator<BatteryService.Info>() {
            @Override
            public int compare(BatteryService.Info a, BatteryService.Info b) {
                return Integer.compare(a.level, b.level);
            }
        });

        // 同步页头状态胶囊
        boolean on = Pill.canShow(this);
        if (pillBadge != null) {
            pillBadge.setText(on ? "胶囊已开启" : "胶囊未开启");
            pillBadge.setTextColor(on ? primaryInk() : MUTED());
            pillBadge.setBackground(round(on ? primarySoft() : TINT(), 999));
        }

        empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        listBox.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        trendCard.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);

        renderThreshold();
        renderFont();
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
        int cols = list.size() == 1 ? 1 : Math.max(1, Math.min(devCols, 3));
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
            applyCardWidth(c.view, idx, list.size(), cols);
            bind(c, info);
        }
    }

    /** 根据列数设卡片宽度：每列等宽，列间 12dp，最后一行不满列时不拉伸（保持和其他列同宽） */
    private void applyCardWidth(View card, int idx, int total, int cols) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
        if (lp == null) {
            lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        int avail = getResources().getDisplayMetrics().widthPixels - dp(40);
        int gap = dp(12);
        int colW = cols <= 1 ? avail : (avail - gap * (cols - 1)) / cols;
        int col = idx % cols;
        lp.width = colW;
        lp.leftMargin = col == 0 ? 0 : gap;
        // 换行时顶部加间距（第一行不 加）
        lp.topMargin = idx >= cols ? dp(gap) : 0;
        lp.weight = 0;
        card.setLayoutParams(lp);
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
            chip.addView(dot, new LinearLayout.LayoutParams(dp(8), dp(8)));

            TextView label = new TextView(this);
            label.setText(" " + shortName(info.name) + " " + info.level + "%");
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, pxOfSp(TS_LABEL));
            label.setTextColor(SUB());
            chip.addView(label);

            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = dp(S16);
            legend.addView(chip, cp);
        }
        chart.setData(series, WINDOW);
    }

    private Card buildCard() {
        Card c = new Card();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(S20), dp(S16), dp(S20), dp(S16));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD());
        bg.setCornerRadius(dp(RADIUS_CARD));
        card.setBackground(bg);
        card.setElevation(dp(1));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        // 图标放在浅色圆形底上，和右侧的数字形成对称
        c.iconWrap = new LinearLayout(this);
        c.iconWrap.setGravity(Gravity.CENTER);
        c.iconWrap.setBackground(round(TINT(), 999));
        c.icon = new ImageView(this);
        c.iconWrap.addView(c.icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
        head.addView(c.iconWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

        c.name = text("", TS_TITLE, INK());
        c.name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.name.setSingleLine(true);
        c.name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.leftMargin = dp(S12);
        np.rightMargin = dp(S8);
        head.addView(c.name, np);

        c.level = text("", 26f, INK());
        c.level.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.level.setIncludeFontPadding(false);
        head.addView(c.level);

        card.addView(head);

        c.bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        c.bar.setMax(100);
        LinearLayout.LayoutParams barp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barp.topMargin = dp(S12);
        card.addView(c.bar, barp);

        c.sub = text("", TS_BODY, SUB());
        c.sub.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(S12);
        card.addView(c.sub, sp);

        c.view = card;
        return c;
    }

    private void bind(Card c, BatteryService.Info info) {
        int color = levelColor(info.level);
        c.icon.setImageResource(BatteryService.iconFor(info.type));
        c.icon.setColorFilter(color);
        c.name.setText(info.name);
        c.level.setText(info.level + "%");
        c.level.setTextColor(INK());
        c.bar.setProgress(info.level);
        c.bar.setProgressTintList(ColorStateList.valueOf(color));
        c.bar.setProgressBackgroundTintList(ColorStateList.valueOf(barTrack()));

        // 副行拆成两段：设备类型（第一行）、预计/更新信息（第二行加粗一点）
        StringBuilder sb = new StringBuilder();
        sb.append(info.typeLabel());
        if (info.detail != null) {
            sb.append("  ·  ").append(info.detail);
        }
        String remain = Estimate.remainText(this, info.address, info.level);
        String rate = Estimate.rateText(this, info.address, info.level);
        sb.append("  ｜  ");
        if (remain.isEmpty()) {
            sb.append("正在采集耗电数据，几分钟后给出预计可用时间");
        } else {
            sb.append(remain);
            if (!rate.isEmpty()) {
                sb.append("  ·  ").append(rate);
            }
        }
        if (info.at > 0) {
            sb.append("  ·  ").append(ago(info.at)).append("更新");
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

    /** 按电量给语义色：≤15% 危险红、≤40% 警示橙、≤70% 主绿、更高深绿 */
    private int levelColor(int level) {
        if (level <= 15) {
            return 0xFFD93025;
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
        LinearLayout iconWrap;
        ImageView icon;
        TextView name;
        TextView level;
        TextView sub;
        ProgressBar bar;
    }

    private int dp(int v) {
        return Math.round(v * density());
    }
}
