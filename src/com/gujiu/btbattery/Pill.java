package com.gujiu.btbattery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;

/**
 * 顶部胶囊 —— 电量 + 音乐二合一。
 *
 * 收起态
 *   无音乐：轮播各设备电量
 *   有音乐：封面 + 歌名跑马灯 + 电量，挤在一行
 * 展开态
 *   无音乐：逐台列出电量
 *   有音乐：封面 + 歌名/歌手 + 进度 + 歌词双行 + 播放控制，设备电量做成小标签嵌在控制行右侧
 */
public final class Pill {

    private static final String PREF = "pill";
    private static final long CYCLE_MS = 5500;
    private static final long FADE_OUT_MS = 160;
    private static final long FADE_IN_MS = 220;
    private static final long TICK_MS = 1000;
    /** 透明度面板打开时多久自动收起 */
    private static final long ALPHA_PANEL_MS = 6000;

    // ---- 字体 / 字号（主界面「胶囊文字」卡片调，存 AppState.pill_font / pill_size）----
    /**
     * 胶囊文字窗的最大宽度（视口宽度的比例）：字号小、文字放得下时胶囊按内容自适应；
     * 文字比这个上限还宽，就把窗口封顶，多余的挪进跑马灯滚动。
     */
    private static final float MAX_WIN_FRACTION = 0.40f;
    static float maxWinFraction() { return MAX_WIN_FRACTION; }
    /** 文字窗左右留白（dp），预览与真胶囊共用同一规则 */
    static int winPadDp() { return WIN_PAD_DP; }
    /** 跑马灯两份文字之间的间距（dp） */
    private static final int GAP_DP = 40;
    /**
     * 文字窗左右留白（dp）：量宽时按「字宽 + 2×WIN_PAD」算，居中时文字两端各留一点气，
     * 既不贴边裁字，也让胶囊看起来比文字略宽、不像被硬塞进去的。
     */
    private static final int WIN_PAD_DP = 12;
    /**
     * 字体样式。顺序和主界面芯片一一对应。
     * sans / bold / serif / mono 直接用系统自带的 Typeface；
     * round / italic 用「系统字体 + 样式」，圆润体没有的话退回默认字体再伪粗一点，不至于变回普通字。
     */
    static final String[] FONT_KEYS = {"sans", "bold", "round", "serif", "mono", "italic", "casual", "narrow", "custom"};
    static final String[] FONT_LABELS = {"默认", "粗体", "圆润", "衬线", "等宽", "斜体", "手写", "窄体", "自定义"};
    /** 自定义字体缓存：路径 -> Typeface（路径不存在或文件坏了就返回 null） */
    private static String customFontPath = "";
    private static Typeface customFontTf;

    static boolean isKnownFont(String key) {
        if (key == null) {
            return false;
        }
        for (String k : FONT_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * key -> Typeface。round 优先找系统里的圆体字族（靠字形名能匹配到就匹配到），
     * 找不到就退回系统字体（不报错）；italic 在默认字体上作斜。
     */
    /** 自定义字体：从私有目录加载。文件不在了（用户清数据/删文件）返回 null，调用方退回默认字体 */
    static Typeface loadCustomFont(Context ctx) {
        try {
            String path = AppState.pillFontPath(ctx);
            if (path.isEmpty()) {
                return null;
            }
            if (path.equals(customFontPath) && customFontTf != null) {
                return customFontTf;
            }
            java.io.File f = new java.io.File(path);
            if (!f.exists() || f.length() <= 0) {
                return null;
            }
            Typeface tf = Typeface.createFromFile(f);
            if (tf == null) {
                return null;
            }
            customFontPath = path;
            customFontTf = tf;
            return tf;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 带 Context 的字体解析：custom 从私有目录加载，失败退回默认 */
    static Typeface typefaceFor(Context ctx, String key) {
        if ("custom".equals(key)) {
            Typeface c = ctx == null ? customFontTf : loadCustomFont(ctx);
            if (c != null) {
                return c;
            }
            return Typeface.DEFAULT;
        }
        return typeface(key);
    }

    /** 校验导入的字体文件能不能被系统解析（返回 null 表示不是合法字体） */
    static Typeface probeFontFile(java.io.File f) {
        try {
            return Typeface.createFromFile(f);
        } catch (Throwable t) {
            return null;
        }
    }

    static Typeface typeface(String key) {
        try {
            if ("bold".equals(key)) {
                return Typeface.DEFAULT_BOLD;
            }
            if ("casual".equals(key)) {
                // 系统自带的手写体族（fonts.xml 里的 casual）；中文缺字时系统自动回退到黑体
                return Typeface.create("casual", Typeface.NORMAL);
            }
            if ("narrow".equals(key)) {
                // 窄体：sans-serif-condensed，同样缺字回退
                return Typeface.create("sans-serif-condensed", Typeface.NORMAL);
            }
            if ("serif".equals(key)) {
                return Typeface.create("serif", Typeface.NORMAL);
            }
            if ("mono".equals(key)) {
                return Typeface.create("monospace", Typeface.NORMAL);
            }
            if ("round".equals(key)) {
                Typeface r = Typeface.create("sans-serif-soft-round", Typeface.NORMAL);
                if (r != null && r != Typeface.DEFAULT) {
                    return r;
                }
                for (String fam : new String[]{"sans-serif-rounded", "sans-serif-medium"}) {
                    try {
                        Typeface t = Typeface.create(fam, Typeface.NORMAL);
                        if (t != null) {
                            return t;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return Typeface.create("sans-serif-soft", Typeface.NORMAL);
            }
            if ("italic".equals(key)) {
                return Typeface.create(Typeface.DEFAULT, Typeface.ITALIC);
            }
        } catch (Throwable ignored) {
        }
        return Typeface.DEFAULT;
    }

    /**
     * 用字体的真实度量去量文字宽度：TextView 里先设好字体再量，比 Paint.setTypeface 可靠，
     * 合成斜体 / 圆体也能量对。量完复原。文字先用当前 tv 的字符；调用方记得在测量前把字体设上。
     */
    static float measure(TextView tv, String fontKey) {
        return measure(tv, typeface(fontKey));
    }

    /** 用指定 Typeface 量字宽（自定义字体时调用方先解析好） */
    static float measure(TextView tv, Typeface tf) {
        Typeface keep = tv.getTypeface();
        tv.setTypeface(tf);
        CharSequence cs = tv.getText();
        float w = tv.getPaint().measureText(cs == null ? "" : cs.toString());
        tv.setTypeface(keep);
        return w;
    }

    /** 按「字宽 × 横向拉伸 + 左右留白 vs 上限（视口宽 * MAX_WIN_FRACTION）」判断这行字在当前字号下会不会滚动 */
    static boolean willScroll(Context ctx, TextView tv, String fontKey) {
        float maxWin = ctx.getResources().getDisplayMetrics().widthPixels * MAX_WIN_FRACTION;
        float pad = 2f * WIN_PAD_DP * ctx.getResources().getDisplayMetrics().density;
        float xScale = Math.max(0.5f, AppState.pillSize(ctx) / AppState.DEF_SIZE);
        return measure(tv, typefaceFor(ctx, fontKey)) * xScale + pad > maxWin;
    }

    /** 收起态里除字号外、按字体比例缩放的附属文字（展开卡片、控制键、电量小标签） */
    private static final float EXPAND_TITLE_SCALE = 12f / 11f;

    private final Context ctx;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private WindowManager wm;
    private LinearLayout root;
    private LinearLayout compactRow;
    private LinearLayout expandBox;
    private LinearLayout mediaBox;
    private LinearLayout batteryList;
    private LinearLayout battChips;

    private ImageView artSmall;
    private ImageView artBig;
    private LinearLayout tickerBox;
    private LinearLayout tickerTrack;
    private TextView ticker;
    private TextView ticker2;
    private android.animation.ValueAnimator tickerAnim;
    /** 双击后变成的侧边悬浮球 */
    private TextView ballText;
    private View ball;
    private WindowManager.LayoutParams ballLp;
    private boolean ballMode;
    /** 双击后变成的侧边悬浮球 */
    private TextView bigTitle;
    private TextView bigArtist;
    private TextView lyric1;
    private TextView lyric2;
    private TextView btnPrev;
    private TextView btnPlay;
    private TextView btnNext;
    private ProgressBar progress;

    private boolean added;
    private boolean expanded;
    private boolean dragged;
    private List<BatteryService.Info> data;
    private int cursor;

    /** 电量掉到阈值以下就在胶囊里弹提示（阈值可在主界面调，默认 10%） */
    private static final long WARN_MS = 8000;
    /** 已经弹过提示的设备，电量回升后移出，下次再掉下来还能再弹 */
    private final java.util.Set<String> warned = new java.util.HashSet<>();
    private String warnText = "";
    private long warnUntil;
    /** 轮播淡出淡入过程中，别让别处的 render 把透明度抢回 1 */
    private boolean fading;
    /** 长按胶囊弹出的透明度调节面板（顶部悬浮条） */
    private View alphaPanel;
    /** 主界面调完字号/字体/透明度后发广播，胶囊立即按新设置重画（服务和界面在不同进程生命周期里） */
    private BroadcastReceiver configReceiver;
    /** 当前已套用到收起态的字体样式 key 和字号（sp），用于判断要不要重套 */
    private String appliedFontKey = "";
    private float appliedFontSize = -1f;
    /** 当前横向拉伸系数 = 字号 / 默认字号（只拉左右，不改上下字高） */
    private float appliedXScale = 1f;
    /** 透明度、字号拖动中的实时预览值（都不写盘，松手才落盘） */
    private boolean sizeTracking;
    private float sizeLive = -1f;
    private final Runnable alphaPanelTimeout = new Runnable() {
        @Override
        public void run() {
            hideAlphaPanel();
        }
    };
    /** 面板里「拖动中」标志：拖动时只改界面不落盘，松手再写入，避免每次 move 都写盘 */
    private boolean alphaTracking;
    /** 拖动过程中的临时值（0-100），松手后弃用；-1 表示不在拖动 */
    private int alphaLive = -1;

    private final Runnable warnEnd = new Runnable() {
        @Override
        public void run() {
            render();
        }
    };

    private final Runnable cycle = new Runnable() {
        @Override
        public void run() {
            if (added && !expanded && !MediaWatcher.INFO.isMusic()
                    && data != null && data.size() > 1) {
                nextDevice();
            }
            handler.postDelayed(this, CYCLE_MS);
        }
    };

    /** 换下一台：淡出 → 换字 → 淡入，别硬切，硬切看着很跳 */
    private void nextDevice() {
        if (tickerBox == null || data == null || data.isEmpty()) {
            return;
        }
        fading = true;
        tickerBox.animate().cancel();
        tickerBox.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction(new Runnable() {
            @Override
            public void run() {
                cursor = (cursor + 1) % data.size();
                renderCompactBattery();
                fading = false;
                if (tickerBox != null) {
                    tickerBox.animate().alpha(1f).setDuration(FADE_IN_MS).start();
                }
            }
        }).start();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (added && expanded && MediaWatcher.INFO.isMusic()) {
                MediaWatcher.refresh();
                renderMediaExpanded();
            }
            handler.postDelayed(this, TICK_MS);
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

    void update(final List<BatteryService.Info> devices) {
        // 扫描在子线程，View 操作必须回主线程
        handler.post(new Runnable() {
            @Override
            public void run() {
                updateOnMain(devices);
            }
        });
    }

    private void updateOnMain(List<BatteryService.Info> devices) {
        this.data = devices;
        boolean noBattery = devices == null || devices.isEmpty();
        if (!canShow(ctx) || (noBattery && !MediaWatcher.INFO.isMusic())) {
            remove();
            return;
        }
        try {
            if (!added) {
                build();
                registerConfigReceiver();
                handler.postDelayed(cycle, CYCLE_MS);
                handler.postDelayed(tick, TICK_MS);
                MediaWatcher.onChange = new Runnable() {
                    @Override
                    public void run() {
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                render();
                            }
                        });
                    }
                };
            }
            if (data != null && cursor >= data.size()) {
                cursor = 0;
            }
            checkWarn();
            render();
        } catch (Throwable t) {
            android.util.Log.i("BTBAT", "pill render 失败: " + t);
        }
    }

    /**
     * 有设备掉到 10% 以下就在胶囊里弹一句提示，8 秒后自动收回去。
     * 只在「刚跨过阈值」时弹一次，电量回升到阈值以上才重新武装，不会一直刷屏。
     */
    private void checkWarn() {
        long now = System.currentTimeMillis();
        if (data == null || data.isEmpty()) {
            warned.clear();
            return;
        }
        java.util.Set<String> stillLow = new java.util.HashSet<>();
        BatteryService.Info hit = null;
        for (BatteryService.Info i : data) {
            // 耳机单独一档阈值：耳机用 lowWarnHeadset，其余用通用 lowWarn
            int low = AppState.lowWarnFor(ctx, i.type);
            if (i.level > low) {
                continue;
            }
            stillLow.add(i.address);
            if (!warned.contains(i.address) && (hit == null || i.level < hit.level)) {
                hit = i;
            }
        }
        warned.retainAll(stillLow);
        if (hit == null) {
            return;
        }
        warned.add(hit.address);
        warnText = "⚠ " + shortName(hit.name) + " 仅剩 " + hit.level + "%";
        warnUntil = now + WARN_MS;
        // 弹提示时先收起卡片，否则提示会被展开的内容挡住
        expanded = false;
        handler.removeCallbacks(warnEnd);
        handler.postDelayed(warnEnd, WARN_MS + 150);
    }

    private boolean warning() {
        return !warnText.isEmpty() && System.currentTimeMillis() < warnUntil;
    }

    /**
     * 主界面「胶囊文字」卡片改了字号 / 字体 / 透明度后发这条广播，胶囊立刻按新设置重画，不用等下一轮扫描。
     */
    static final String ACTION_CONFIG = "com.gujiu.btbattery.PILL_CONFIG";

    private void registerConfigReceiver() {
        if (configReceiver != null) {
            return;
        }
        configReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                repaintSoon();
            }
        };
        try {
            IntentFilter f = new IntentFilter(ACTION_CONFIG);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(configReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                ctx.registerReceiver(configReceiver, f);
            }
        } catch (Throwable t) {
            configReceiver = null;
        }
    }

    /** 主界面改了设置：攒一小会儿再重画（拖动滑块会连续来很多次），省得每一下都重排跑马灯 */
    private final Runnable pendingRepaint = new Runnable() {
        @Override
        public void run() {
            try {
                render();
            } catch (Throwable ignored) {
            }
        }
    };

    void repaintSoon() {
        handler.removeCallbacks(pendingRepaint);
        handler.postDelayed(pendingRepaint, 120);
    }

    private void unregisterConfigReceiver() {
        if (configReceiver == null) {
            return;
        }
        try {
            ctx.unregisterReceiver(configReceiver);
        } catch (Throwable ignored) {
        }
        configReceiver = null;
    }

    void remove() {
        hideAlphaPanel();
        unregisterConfigReceiver();
        try {
            if (added && root != null && wm != null) {
                wm.removeView(root);
            }
        } catch (Throwable ignored) {
        }
        // 没设备连着了，小球也别挂在屏幕上
        try {
            if (ballMode && ball != null && wm != null) {
                wm.removeView(ball);
            }
        } catch (Throwable ignored) {
        }
        added = false;
        root = null;
        expanded = false;
        ballMode = false;
    }

    // ---------------------------------------------------------------- 构建

    private void build() {
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);

        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(10), dp(4), dp(10), dp(4));
        root.setBackground(round(0xF2000000, 18));

        compactRow = new LinearLayout(ctx);
        compactRow.setOrientation(LinearLayout.HORIZONTAL);
        compactRow.setGravity(Gravity.CENTER_VERTICAL);

        artSmall = new ImageView(ctx);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(dp(20), dp(20));
        ap.rightMargin = dp(6);
        artSmall.setLayoutParams(ap);
        artSmall.setVisibility(View.GONE);
        roundClip(artSmall, dp(5));
        // 封面已去掉（用户要求简化）

        // 文字窗：宽度按「字号 → 字宽 → 最大允许宽」算，见 applyTextStyle；里面放一条会缓慢左移的文字
        tickerBox = new LinearLayout(ctx);
        tickerBox.setOrientation(LinearLayout.HORIZONTAL);
        tickerBox.setGravity(Gravity.CENTER_VERTICAL);
        tickerBox.setClipChildren(true);
        tickerBox.setClipToPadding(true);
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(dp(132), dp(18));
        tickerBox.setLayoutParams(tbp);

        tickerTrack = new LinearLayout(ctx);
        tickerTrack.setOrientation(LinearLayout.HORIZONTAL);
        tickerTrack.setGravity(Gravity.CENTER_VERTICAL);
        // 宽度必须给足：父容器只有 96dp，若用 WRAP_CONTENT 会被量成 96dp，
        // 第二份文字直接量不出来，滚动时就出现大片空白
        tickerTrack.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ticker = new TextView(ctx);
        ticker.setTextSize(AppState.DEF_SIZE);
        ticker.setTextColor(Color.WHITE);
        ticker.setSingleLine(true);
        ticker.setEllipsize(null);
        ticker.setIncludeFontPadding(false);
        tickerTrack.addView(ticker);

        // 第二份文字：第一份滑出后紧接着从右边接上，避免出现空白胶囊
        ticker2 = new TextView(ctx);
        ticker2.setTextSize(AppState.DEF_SIZE);
        ticker2.setTextColor(Color.WHITE);
        ticker2.setSingleLine(true);
        ticker2.setEllipsize(null);
        ticker2.setIncludeFontPadding(false);
        // 间距放在 ticker2 自己的左内边距里：scaleX 绕 View 中心缩放，左内边距也会被拉宽，
        // startTicker 里会把这段间距按 scaleX 扣掉，两份文字之间始终是固定的 28dp。
        ticker2.setPadding(dp(28), 0, 0, 0);
        ticker2.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tickerTrack.addView(ticker2);

        tickerBox.addView(tickerTrack);
        compactRow.addView(tickerBox);

        root.addView(compactRow);

        expandBox = new LinearLayout(ctx);
        expandBox.setOrientation(LinearLayout.VERTICAL);
        expandBox.setVisibility(View.GONE);
        root.addView(expandBox);

        mediaBox = new LinearLayout(ctx);
        mediaBox.setOrientation(LinearLayout.VERTICAL);
        mediaBox.setVisibility(View.GONE);
        mediaBox.setPadding(0, dp(6), 0, dp(2));
        expandBox.addView(mediaBox);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        artBig = new ImageView(ctx);
        LinearLayout.LayoutParams ap2 = new LinearLayout.LayoutParams(dp(48), dp(48));
        ap2.rightMargin = dp(8);
        artBig.setLayoutParams(ap2);
        roundClip(artBig, dp(8));
        // 大封面已去掉

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        col.setLayoutParams(cp);

        bigTitle = new TextView(ctx);
        bigTitle.setTextSize(AppState.DEF_SIZE * EXPAND_TITLE_SCALE);
        bigTitle.setTextColor(Color.WHITE);
        bigTitle.setSingleLine(true);
        bigTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        bigTitle.setMarqueeRepeatLimit(-1);
        bigTitle.setSelected(true);
        col.addView(bigTitle);

        bigArtist = new TextView(ctx);
        bigArtist.setTextSize(AppState.DEF_SIZE * 10f / 11f);
        bigArtist.setTextColor(0xFF9AA0A6);
        bigArtist.setSingleLine(true);
        bigArtist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(bigArtist);

        progress = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        pp.topMargin = dp(4);
        progress.setLayoutParams(pp);
        col.addView(progress);

        head.addView(col);
        mediaBox.addView(head);

        lyric1 = new TextView(ctx);
        lyric1.setTextSize(11f);
        lyric1.setTextColor(Color.WHITE);
        lyric1.setSingleLine(true);
        lyric1.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(6);
        lyric1.setLayoutParams(lp1);
        // 歌词已去掉

        lyric2 = new TextView(ctx);
        lyric2.setTextSize(10f);
        lyric2.setTextColor(0xFF6E7278);
        lyric2.setSingleLine(true);
        lyric2.setEllipsize(TextUtils.TruncateAt.END);


        LinearLayout ctrl = new LinearLayout(ctx);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER_VERTICAL);
        ctrl.setPadding(0, dp(6), 0, 0);

        btnPrev = ctrlBtn("◀◀");
        btnPlay = ctrlBtn("▶");
        btnNext = ctrlBtn("▶▶");
        btnPrev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MediaWatcher.send(0);
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MediaWatcher.send(1);
            }
        });
        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MediaWatcher.send(2);
            }
        });
        ctrl.addView(btnPrev);
        ctrl.addView(btnPlay);
        ctrl.addView(btnNext);

        battChips = new LinearLayout(ctx);
        battChips.setOrientation(LinearLayout.HORIZONTAL);
        battChips.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cpp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        battChips.setLayoutParams(cpp);
        ctrl.addView(battChips);

        mediaBox.addView(ctrl);

        batteryList = new LinearLayout(ctx);
        batteryList.setOrientation(LinearLayout.VERTICAL);
        batteryList.setPadding(0, dp(4), 0, 0);
        batteryList.setVisibility(View.GONE);
        expandBox.addView(batteryList);


        final WindowManager.LayoutParams lp = params();

        final android.view.GestureDetector gd = new android.view.GestureDetector(ctx,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        toBall();
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        expanded = !expanded;
                        render();
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        showAlphaPanel();
                    }
                });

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
                        gd.onTouchEvent(e);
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
                        gd.onTouchEvent(e);
                        return false;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
                            sp.edit().putInt("x2", lp.x).putInt("y2", lp.y + statusBarHeight()).apply();
                        } else {
                            gd.onTouchEvent(e);
                        }
                        return dragged;
                    case MotionEvent.ACTION_OUTSIDE:
                        // 点胶囊以外的地方 = 收起卡片 / 关掉透明度面板，和 PC 端托盘弹窗一个习惯
                        hideAlphaPanel();
                        if (expanded) {
                            expanded = false;
                            render();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        wm.addView(root, lp);
        added = true;
    }

    private TextView ctrlBtn(String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(AppState.DEF_SIZE * EXPAND_TITLE_SCALE);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
    }

    /** 双击胶囊：收成侧边悬浮球 */
    private void toBall() {
        if (ballMode || wm == null) {
            return;
        }
        try {
            wm.removeView(root);
        } catch (Throwable ignored) {
        }
        ballMode = true;
        expanded = false;
        if (ball == null) {
            ballText = new TextView(ctx);
            ballText.setGravity(Gravity.CENTER);
            ballText.setTextSize(11f);
            ballText.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            ballText.setTextColor(Color.WHITE);
            ballText.setIncludeFontPadding(false);
            ball = ballText;
            ball.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    fromBall();
                }
            });
        }
        applyBall();
        if (ballLp == null) {
            ballLp = new WindowManager.LayoutParams(dp(36), dp(36),
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    android.graphics.PixelFormat.TRANSLUCENT);
            ballLp.gravity = Gravity.TOP | Gravity.START;
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            int sw = ctx.getResources().getDisplayMetrics().widthPixels;
            int sh = ctx.getResources().getDisplayMetrics().heightPixels;
            ballLp.x = sp.getInt("bx", dp(8));
            ballLp.y = sp.getInt("by", sh / 2);
            // 老版本在 CENTER_VERTICAL 下存的坐标是负值，换 TOP 后会跑到屏幕外
            if (ballLp.x < 0 || ballLp.x > sw - dp(36)) {
                ballLp.x = dp(8);
            }
            if (ballLp.y < 0 || ballLp.y > sh - dp(36)) {
                ballLp.y = sh / 2;
            }
        }
        ball.setOnTouchListener(new View.OnTouchListener() {
            private int downX;
            private int downY;
            private int startX;
            private int startY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = (int) e.getRawX();
                        downY = (int) e.getRawY();
                        startX = ballLp.x;
                        startY = ballLp.y;
                        moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) e.getRawX() - downX;
                        int dy = (int) e.getRawY() - downY;
                        if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) {
                            moved = true;
                            ballLp.x = startX + dx;
                            ballLp.y = startY + dy;
                            try {
                                wm.updateViewLayout(ball, ballLp);
                            } catch (Throwable ignored) {
                            }
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                                    .edit().putInt("bx", ballLp.x).putInt("by", ballLp.y).apply();
                            return true;
                        }
                        return false;
                    default:
                        return false;
                }
            }
        });
        try {
            wm.addView(ball, ballLp);
        } catch (Throwable ignored) {
        }
    }

    /** 小球画成电量数字，颜色随电量走 */
    private void applyBall() {
        if (ball == null || ballText == null) {
            return;
        }
        BatteryService.Info i = activeAudio();
        if (i == null && data != null && !data.isEmpty()) {
            // 没在放音频：退而显示最低那台，至少别让球空着
            i = data.get(0);
            for (BatteryService.Info x : data) {
                if (x.level < i.level) {
                    i = x;
                }
            }
        }
        int lvl = i == null ? -1 : i.level;
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(ballColor(lvl));
        d.setStroke(dp(1), 0x40FFFFFF);
        ball.setBackground(d);
        ballText.setText(lvl < 0 ? "—" : String.valueOf(lvl));
        ballText.setTextSize(lvl >= 100 ? 9.5f : 11f);
    }

    /** 电量越低越红，一眼能看出还剩多少 */
    private static int ballColor(int level) {
        if (level < 0) {
            return 0xF21A1B1E;
        }
        if (level <= 10) {
            return 0xFFD7263D;
        }
        if (level <= 20) {
            return 0xFFE8590C;
        }
        if (level <= 40) {
            return 0xFFE0A32E;
        }
        if (level <= 70) {
            return 0xFF3FA845;
        }
        return 0xFF1E9E54;
    }

    /** 单击悬浮球：先回到长条胶囊（收起态），再点一次才展开 */
    private void fromBall() {
        if (!ballMode || wm == null) {
            return;
        }
        try {
            wm.removeView(ball);
        } catch (Throwable ignored) {
        }
        ballMode = false;
        expanded = false;
        try {
            wm.addView(root, params());
            render();
        } catch (Throwable ignored) {
        }
    }

    private WindowManager.LayoutParams params() {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // y 要的是「胶囊顶边离屏幕上沿的距离」，但本机框架给 CENTER_HORIZONTAL 窗口的 y
        // 是从状态栏下沿算起的（会多出状态栏高度），所以存/读时扣掉状态栏高度，否则胶囊会掉到状态栏下面
        int sb = statusBarHeight();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        // 点别处要能收到 ACTION_OUTSIDE，用来收起展开的卡片
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        int w = ctx.getResources().getDisplayMetrics().widthPixels;
        lp.x = sp.getInt("x2", 0);
        // 存的是「屏幕上的 y」：没存过就贴着状态栏下沿；框架 y = 存的 y - 状态栏高
        lp.y = sp.getInt("y2", sb) - sb;
        // 只允许在顶部一条带内，超出就回到默认位置（防止历史脏坐标把胶囊丢到屏幕外）
        if (Math.abs(lp.x) > dp(400) || lp.y < -dp(60) || lp.y > dp(140)) {
            lp.x = 0;
            lp.y = 0;
        }
        return lp;
    }

    // ---------------------------------------------------------------- 渲染

    private void render() {
        if (!added || root == null) {
            return;
        }
        if (ballMode) {
            applyBall();
            return;
        }
        if (warning()) {
            showWarning();
            return;
        }
        setWarnBox(false);
        root.setBackground(round(bgFill(0), 18));
        // 轮播淡出被打断时，透明图可能停在 0，这里兜一下
        if (!fading && tickerBox != null && tickerBox.getAlpha() < 1f) {
            tickerBox.animate().cancel();
            tickerBox.setAlpha(1f);
        }
        MediaWatcher.Info m = MediaWatcher.INFO;
        boolean hasMedia = m.isMusic();
        // 设置变了（字号/字体）但文案没变时，setTicker 不会重算窗宽，这里先套一遍
        if (!appliedMatches()) {
            applyTextStyle();
        }

        if (hasMedia) {
            artSmall.setVisibility(View.GONE);
            String batt = lowBatteryText();
            // 胶囊文字永远允许滚动：字号/文字超过上限就滚（暂停时也滚，否则大字号暂停时文字会被裁掉）
            boolean scroll = true;
            if (batt.isEmpty()) {
                setTicker(m.title, Color.WHITE, scroll);
            } else {
                setTicker(batt + "   ·   " + m.title, Color.WHITE, scroll);
            }
        } else {
            artSmall.setVisibility(View.GONE);
            renderCompactBattery();
        }

        // 展开且是音乐卡片时，收起行隐藏：封面/歌名/电量卡片里都有了，避免重复占高度
        boolean hideCompact = expanded && hasMedia;
        compactRow.setVisibility(hideCompact ? View.GONE : View.VISIBLE);

        // 展开且是音乐卡片时，收起行隐藏：封面/歌名/电量卡片里都有了，避免重复占高度

        expandBox.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (expanded) {
            mediaBox.setVisibility(hasMedia ? View.VISIBLE : View.GONE);
            batteryList.setVisibility(hasMedia ? View.GONE : View.VISIBLE);
            if (hasMedia) {
                renderMediaExpanded();
            } else {
                renderBatteryList();
            }
        }
    }

    /** 告警态：红底 + 红字，收起卡片，整条胶囊只留这一句 */
    private void showWarning() {
        compactRow.setVisibility(View.VISIBLE);
        expandBox.setVisibility(View.GONE);
        // 告警红底不吃用户透明度：胶囊调得再透明，低电量提示也得看得清
        root.setBackground(round(0xF2A3241C, 18));
        setWarnBox(true);
        if (tickerBox != null) {
            // 告警必须看得见：打断轮播动画、把透明度拉回来
            fading = false;
            tickerBox.animate().cancel();
            tickerBox.setAlpha(1f);
        }
        setTickerPlain(warnText, 0xFFFF8A80);
    }

    /** 告警文案不滚动，直接排开、按内容宽度撑开胶囊 */
    private void setTickerPlain(String text, int textColor) {
        if (ticker == null || tickerTrack == null || tickerBox == null) {
            return;
        }
        if (tickerAnim != null) {
            tickerAnim.cancel();
            tickerAnim = null;
        }
        tickerTrack.setTranslationX(0f);
        ticker.setTag(text);
        ticker.setText(text);
        ticker.setTextColor(textColor);
        ticker2.setText("");
        ticker2.setVisibility(View.GONE);
        // 告警时窗宽和轨道宽度都会放开，窗口尺寸变了要重新排一次
        relayoutTicker();
    }

    /** 文字窗 / 轨道尺寸改了之后请求重新测量，否则固定住的宽度不会立刻生效 */
    private void relayoutTicker() {
        if (tickerBox == null) {
            return;
        }
        try {
            tickerBox.requestLayout();
            if (tickerTrack != null) {
                tickerTrack.requestLayout();
            }
            if (root != null) {
                root.requestLayout();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 告警时把文字窗和轨道都放开成自适应宽度（按内容撑开胶囊）；
     * 平时由 applyTextStyle 设成「按当前文字算出来的窗宽」，这里只是关掉告警自适应、恢复成那一款。
     */
    private void setWarnBox(boolean on) {
        if (tickerBox == null || tickerTrack == null) {
            return;
        }
        if (on) {
            ViewGroup.LayoutParams p = tickerBox.getLayoutParams();
            if (p != null && p.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
                p.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                tickerBox.setLayoutParams(p);
            }
            ViewGroup.LayoutParams tp = tickerTrack.getLayoutParams();
            if (tp != null && tp.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
                tp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                tickerTrack.setLayoutParams(tp);
            }
            relayoutTicker();
        } else {
            // 收回来必须归零，否则告警时按内容宽度居中算过的位移会把文字推到可视区外
            tickerTrack.setTranslationX(0f);
            applyTextStyle();
        }
    }

    /**
     * 把字体 / 字号套到收起态（及展开态）文字上，并按当前收起态文字重新算文字窗宽度。
     *
     * 「字号」= 横向拉伸（scaleX = 字号 / 默认字号）：字高、行高、胶囊上下留白一律不变，只把文字左右拉宽/压窄，
     * 不会把胶囊撑高、破坏圆角胶囊的美观。
     * 「胶囊随字号变化」的做法：
     *  1. 字号变大 → 文字变宽 → 文字窗按「当前文字实际宽度（字宽 × 拉伸系数）+ 左右留白」加宽，
     *     上限 = 视口宽 * MAX_WIN_FRACTION（0.40，最长约 2/5 屏宽）；
     *  2. 文字放得下（≤ 上限）时，胶囊按文字内容自适应，静止居中；
     *  3. 文字比上限还宽时，窗口封顶，分段滚动显示（先停住看清开头 → 滑到结尾 → 停住 → 回到开头）。
     */
    private void applyTextStyle() {
        if (ticker == null || tickerBox == null || tickerTrack == null) {
            return;
        }
        String fontKey = AppState.pillFont(ctx);
        float size = sizeTracking && sizeLive > 0 ? sizeLive : AppState.pillSize(ctx);
        appliedFontKey = fontKey;
        appliedFontSize = size;
        float xScale = Math.max(0.5f, size / AppState.DEF_SIZE);
        appliedXScale = xScale;
        Typeface tf = typefaceFor(ctx, fontKey);

        // 收起态：字号固定为默认字高，只改字体 + 横向 scaleX
        ticker.setTextSize(AppState.DEF_SIZE);
        ticker2.setTextSize(AppState.DEF_SIZE);
        ticker.setTypeface(tf);
        ticker2.setTypeface(tf);
        ticker.setScaleX(xScale);
        ticker2.setScaleX(xScale);
        ticker.setScaleY(1f);
        ticker2.setScaleY(1f);
        // 行高固定为默认字高对应的行高，不随字号变化（上下高度保持原来的大小）
        float lineH = Math.max(dp(18), AppState.DEF_SIZE * 1.45f * ctx.getResources().getDisplayMetrics().scaledDensity);
        // 自定义/衬线等字体可能有更高的上升/下降部（或回退字形），行高不够就会被裁掉上下；只放大窗口高度，不改文字大小
        CharSequence curText0 = ticker.getText();
        if (curText0 != null && curText0.length() > 0) {
            android.graphics.Paint.FontMetrics fm = ticker.getPaint().getFontMetrics();
            float fmH = fm.descent - fm.ascent + dp(2);
            if (fmH > lineH) {
                lineH = Math.min(fmH, lineH * 1.6f);
            }
        }
        LinearLayout.LayoutParams tbp = (LinearLayout.LayoutParams) tickerBox.getLayoutParams();
        if (tbp != null && tbp.height != (int) lineH) {
            tbp.height = (int) lineH;
            tickerBox.setLayoutParams(tbp);
        }

        // 展开卡片里的标题/歌手/控制键：只换字体、字号保持原样。
        // 主行文字是用「默认字高 + scaleX 横向拉伸」做的，放大后位图会被拉伸得发虚；
        // 这些小字本来就不需要拉伸，直接把字号设到目标值渲染（字形清晰）。
        float def = AppState.DEF_SIZE;
        if (bigTitle != null) {
            bigTitle.setTextSize(def * EXPAND_TITLE_SCALE);
            bigTitle.setTypeface(tf);
        }
        if (bigArtist != null) {
            bigArtist.setTextSize(def * 10f / 11f);
            bigArtist.setTypeface(tf);
        }
        if (btnPrev != null) {
            float bs = def * 12f / 11f;
            btnPrev.setTextSize(bs);
            btnPlay.setTextSize(bs);
            btnNext.setTextSize(bs);
            btnPrev.setTypeface(tf);
            btnPlay.setTypeface(tf);
            btnNext.setTypeface(tf);
        }

        // 按当前文字算窗宽：maxWinPx 是绝对上限，文字够短就按内容收
        CharSequence cur = ticker.getText();
        String text = cur == null ? "" : cur.toString();
        float maxWin = maxWinPx();
        // 先按默认字高量原始字宽，再乘横向拉伸系数得到真实显示宽度。
        // 注意：自定义字体里没有的字形，系统会逐字回退到别的字体（中文常见），
        // 回退字形的高度其实比默认字高大，所以用「字距基准线 ascent/descent」判断一行实际占多高。
        float textW = 0f;
        if (!text.isEmpty()) {
            // 逐字量宽再累加：scaleX 是绕「未拉伸的视图中心」缩放的，
            // 各字形在拉伸后实际落在不同位置，末尾可能多溢出一小截；
            // 逐字结果乘 xScale 才是真正占的宽度，避免滚动判定误判为"放得下"。
            float rawW = measure(ticker, tf);
            textW = rawW * xScale;
            float sum = 0f;
            android.graphics.Paint paint = ticker.getPaint();
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                int cc = Character.charCount(cp);
                sum += paint.measureText(text, i, i + cc);
                i += cc;
            }
            float glyphW = sum * xScale;
            if (glyphW > textW) {
                textW = glyphW;
            }
        }
        // 没设备时给个最小宽度，不然胶囊缩成一个点；左右各留 WIN_PAD_DP 的气，不贴边
        float need = Math.max(textW + dp(2 * WIN_PAD_DP), dp(40));
        int win = (int) Math.min(need, maxWin);
        ViewGroup.LayoutParams p = tickerBox.getLayoutParams();
        if (p != null && p.width != win) {
            p.width = win;
            tickerBox.setLayoutParams(p);
        }
        // 轨道自适应宽度：放得下时整个轨道就是文字本身，放不下时 startTicker 用两份文字首尾相接滚动
        ViewGroup.LayoutParams tp = tickerTrack.getLayoutParams();
        if (tp != null && tp.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
            tp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            tickerTrack.setLayoutParams(tp);
        }
        relayoutTicker();
    }

    /** 文字窗最大宽度（px）：视口宽 * MAX_WIN_FRACTION，到顶就封窗、分段滚动 */
    private float maxWinPx() {
        return ctx.getResources().getDisplayMetrics().widthPixels * MAX_WIN_FRACTION;
    }

    private float density() {
        return ctx.getResources().getDisplayMetrics().density;
    }

    private void renderCompactBattery() {
        if (data == null || data.isEmpty()) {
            setTicker("无设备", Color.WHITE, false);
            return;
        }
        BatteryService.Info info = data.get(cursor % data.size());
        String text = shortName(info.name) + " " + info.level + "%";
        if (data.size() > 1) {
            text = text + "  " + (cursor % data.size() + 1) + "/" + data.size();
        }
        setTicker(text, color(info.level), false);
    }

    /**
     * 固定宽度 + 缓慢左移。
     * 文字比窗口宽时，从右侧滑入、整条滑出后再从右侧接上，形成循环跑马灯；
     * 文字放得下就居中不动。
     */
    private void setTicker(String text, int textColor) {
        setTicker(text, textColor, true);
    }

    private void setTicker(String text, int textColor, boolean allowScroll) {
        if (ticker == null || tickerBox == null) {
            return;
        }
        if (text == null) {
            text = "";
        }
        if (text.equals(ticker.getTag())) {
            ticker.setTextColor(textColor);
            // 字号/字体可能刚改过、文字没变：按当前设置重新定窗宽，再决定滚不滚
            if (!appliedMatches()) {
                applyTextStyle();
                startTicker(allowScroll);
            }
            return;
        }
        ticker.setTag(text);
        ticker.setText(text);
        ticker2.setText(text);
        ticker.setTextColor(textColor);
        ticker2.setTextColor(textColor);
        applyTextStyle();
        startTicker(allowScroll);
    }

    /** 已套用的字体/字号和当前设置（含拖动预览值）是否一致 */
    private boolean appliedMatches() {
        String f = AppState.pillFont(ctx);
        float s = sizeTracking && sizeLive > 0 ? sizeLive : AppState.pillSize(ctx);
        return f.equals(appliedFontKey) && s == appliedFontSize;
    }

    private void startTicker(final boolean allowScrollFlag) {
        // 胶囊文字始终允许滚动：字号/文字超过上限就滚，否则文字会被窗宽裁掉
        final boolean allowScroll = true;
        if (tickerAnim != null) {
            tickerAnim.cancel();
            tickerAnim = null;
        }
        if (tickerTrack != null) {
            tickerTrack.setTranslationX(0f);
        }
        // 每次 startTicker 用新 Runnable 实例、只 post 一次并延后 50ms：等 setLayoutParams 后的重新测量完成，
        // 否则 tickerBox.getWidth() 还是旧窗宽，滚动/居中会算错。
        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                applyTickerRun();
            }
        };
        ticker.removeCallbacks(pendingTick);
        pendingTick = apply;
        ticker.postDelayed(apply, 50);
        // 再迟到 160ms 复核一次：等 tickerBox/tickerTrack 布局完成后再决定滚动还是居中，避免首判用了旧窗宽
        final Runnable again = new Runnable() {
            @Override
            public void run() {
                applyTickerRun();
            }
        };
        ticker.removeCallbacks(pendingTick2);
        pendingTick2 = again;
        ticker.postDelayed(again, 160);
    }

    private Runnable pendingTick;
    private Runnable pendingTick2;

    /** 把 ticker/ticker2 的字号与 scaleX 还原成默认样式（居中/非滚动时用 scaleX 拉伸） */
    private void restoreTickerScale() {
        if (ticker == null || ticker2 == null) {
            return;
        }
        ticker.setTextSize(AppState.DEF_SIZE);
        ticker2.setTextSize(AppState.DEF_SIZE);
        ticker.setScaleX(appliedXScale);
        ticker2.setScaleX(appliedXScale);
        ticker.setScaleY(1f);
        ticker2.setScaleY(1f);
    }

    /** startTicker 延后执行的落点：量宽、决定居中还是滚动、开跑马灯动画 */
    private void applyTickerRun() {
        // 胶囊文字永远允许滚动（字号/文字超过上限就滚，否则会被窗宽裁掉）
        final boolean allowScroll = true;
        if (tickerBox == null || ticker == null || tickerTrack == null) {
            return;
        }
        float boxW = tickerBox.getWidth();
        ViewGroup.LayoutParams lp0 = tickerBox.getLayoutParams();
        if (lp0 != null && lp0.width > 0) {
            boxW = lp0.width;
        }
        if (boxW <= 0) {
            return;
        }
        Context c = ctx;
        // 先还原成默认样式再量（上一次可能停在「滚动放大字号」状态）
        restoreTickerScale();
        // 显示字宽 = 逐字量宽之和（默认字高下）× xScale，与 applyTextStyle 同一套算法
        float rawTextW = measure(ticker, typefaceFor(c, AppState.pillFont(c)));
        try {
            android.graphics.Paint paint = ticker.getPaint();
            CharSequence csq = ticker.getText();
            String tx = csq == null ? "" : csq.toString();
            if (!tx.isEmpty()) {
                float sum = 0f;
                for (int i = 0; i < tx.length(); ) {
                    int cp = tx.codePointAt(i);
                    int cc = Character.charCount(cp);
                    sum += paint.measureText(tx, i, i + cc);
                    i += cc;
                }
                if (sum > rawTextW) {
                    rawTextW = sum;
                }
            }
        } catch (Throwable ignored) {
        }
        float textW = rawTextW * appliedXScale;
        float winPx = maxWinPx();
        float padPx2 = dp(2 * WIN_PAD_DP);
        // 滚动判定：显示字宽 + 左右留白放不进窗宽就滚（窗宽封顶在 maxWin）
        boolean needScroll = allowScroll && textW + padPx2 > boxW + 0.5f;
        if (!needScroll) {
            // 放得下：不滚，居中显示（scaleX 拉伸，上下字高不变）
            ticker2.setVisibility(View.GONE);
            restoreTickerScale();
            float dx = (boxW - textW) / 2f;
            tickerTrack.setTranslationX(dx < 0 ? 0f : dx);
            return;
        }
        // 要滚：窗宽封顶在 maxWin（若窗宽还没跟上，重算一次）
        int win2 = (int) Math.min(Math.max(textW + padPx2, dp(40)), winPx);
        ViewGroup.LayoutParams p2 = tickerBox.getLayoutParams();
        if (p2 != null && p2.width != win2) {
            p2.width = win2;
            tickerBox.setLayoutParams(p2);
        }
        boxW = win2;
        // 滚动时不用 scaleX（绕中心缩放会超出窗宽被裁），改用「字号 × xScale」把字放大铺开。
        // 只保留一份文字（ticker），滑到结尾停住再回到开头；ticker2 隐藏（不需要两份相接）。
        ticker2.setVisibility(View.GONE);
        float dispSp = AppState.DEF_SIZE * appliedXScale;
        ticker.setTextSize(dispSp);
        ticker.setScaleX(1f);
        ticker.setScaleY(1f);
        float rawGap = ticker2.getPaddingLeft();
        if (rawGap <= 0) {
            rawGap = dp(GAP_DP);
        }
        int padPx = Math.max(1, Math.round(rawGap / appliedXScale));
        if (ticker2.getPaddingLeft() != padPx) {
            ticker2.setPadding(padPx, 0, 0, 0);
        }
        // 分段滚动：先停 1.6s（看清开头）→ 慢慢左移一段 → 停 1.6s（看清结尾）→ 再移回开头，循环。
        // 比起永不停歇的跑马灯，分段进出更像"给你时间读完"，也不会一直闪动挡视线。
        float travel = Math.max(1f, textW + padPx2 - boxW);
        final float travelFinal = travel;
        // 走完全程的时间 = 停留（两端各 1.6s）+ 移动；按 22dp/s 匀速算移动段
        long moveMs = Math.min(42000L, Math.max(6000L, (long) ((travel / dp(22) + 3.2f) * 1000)));
        tickerTrack.setTranslationX(0f);
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(moveMs);
        va.setInterpolator(new android.view.animation.LinearInterpolator());
        va.setRepeatMode(android.animation.ValueAnimator.RESTART);
        va.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        va.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator animation) {
                float v = animation.getAnimatedFraction();
                // 前 1.6s 停在开头，中间匀速滑到结尾，最后 1.6s 停在结尾
                float pauseFrac = Math.min(0.35f, 1600f / Math.max(1f, (float) animation.getDuration()));
                float t;
                if (v < pauseFrac) {
                    t = 0f;
                } else if (v > 1f - pauseFrac) {
                    t = 1f;
                } else {
                    t = (v - pauseFrac) / (1f - 2f * pauseFrac);
                }
                tickerTrack.setTranslationX(-(travelFinal * t));
            }
        });
        tickerAnim = va;
        va.start();
    }

    private void renderMediaExpanded() {
        MediaWatcher.Info m = MediaWatcher.INFO;
        if (!m.isMusic()) {
            return;
        }
        bigTitle.setText(m.title);
        bigArtist.setText(m.artist.isEmpty() ? m.album : m.artist);
        btnPlay.setText(m.playing ? "❚❚" : "▶");

        int pct = 0;
        if (m.duration > 0) {
            pct = (int) (m.position * 1000 / m.duration);
        }
        progress.setProgress(Math.max(0, Math.min(1000, pct)));

        battChips.removeAllViews();
        if (data != null) {
            for (BatteryService.Info info : data) {
                TextView chip = new TextView(ctx);
                chip.setText(shortName(info.name) + " " + info.level + "%");
                chip.setTextSize(9f);
                chip.setTextColor(color(info.level));
                chip.setPadding(dp(6), dp(2), dp(6), dp(2));
                chip.setBackground(round(0x33FFFFFF, 8));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                p.leftMargin = dp(4);
                chip.setLayoutParams(p);
                battChips.addView(chip);
            }
        }
    }

    private void renderBatteryList() {
        if (data == null || data.isEmpty() || batteryList == null) {
            return;
        }
        batteryList.removeAllViews();
        for (BatteryService.Info info : data) {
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
            batteryList.addView(line);
        }
    }

    private String lowBatteryText() {
        BatteryService.Info i = activeAudio();
        if (i == null) {
            return "";
        }
        return shortName(i.name) + " " + i.level + "%";
    }

    /**
     * 只显示「当前正在使用的耳机电量」：从系统音频输出里取出正在用的蓝牙设备地址，
     * 再和扫描到的设备对上。键鼠手柄一律不显示。
     */
    private BatteryService.Info activeAudio() {
        if (data == null || data.isEmpty()) {
            return null;
        }
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) {
                return null;
            }
            android.media.AudioDeviceInfo[] outs =
                    am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS);
            if (outs == null) {
                return null;
            }
            for (android.media.AudioDeviceInfo d : outs) {
                int t = d.getType();
                if (t != android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        && t != android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    continue;
                }
                String addr = d.getAddress();
                if (addr == null) {
                    continue;
                }
                for (BatteryService.Info i : data) {
                    if (addr.equalsIgnoreCase(i.address)) {
                        return i;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void setArt(ImageView view, Bitmap bmp) {
        if (bmp == null) {
            view.setBackground(round(0x33FFFFFF, 6));
            view.setImageDrawable(null);
        } else {
            view.setBackground(null);
            view.setImageBitmap(bmp);
        }
    }

    private void roundClip(View v, final int radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        v.setClipToOutline(true);
    }

    private GradientDrawable round(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), 0x1FFFFFFF);
        return d;
    }

    // ------------------------------------------------------------ 透明度

    /** 0-100，越接近 0 越透明；和主界面共用 AppState.pillAlpha */
    private int alphaPref() {
        return AppState.pillAlpha(ctx);
    }

    /**
     * 按用户设置的透明度给胶囊底色换 alpha。isWarn=false 是普通胶囊（黑底），true 是告警红底。
     * 背景色自己带 alpha（普通 0xFF000000 / 告警 0xFFA3241C），这里只覆盖高位。
     * 下限锁到 30：滑块能拖到 0，但 0 会让文字彻底失去衬底，看不清。
     */
    private int bgFill(int isWarn) {
        int a = alphaTracking && alphaLive >= 0 ? alphaLive : alphaPref();
        if (a < 0) {
            a = 0;
        }
        if (a > 100) {
            a = 100;
        }
        int alpha = a * 255 / 100;
        if (alpha < 77) {
            alpha = 77;
        }
        int base = isWarn != 0 ? 0xFFA3241C : 0xFF000000;
        return (alpha << 24) | (base & 0x00FFFFFF);
    }

    private void saveAlpha(int v) {
        AppState.setPillAlpha(ctx, v);
    }

    private void applyPillBg() {
        if (root == null) {
            return;
        }
        try {
            root.setBackground(round(bgFill(0), 18));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 长按胶囊：在胶囊下方弹出一根小面板，拖滑块实时调胶囊背景透明度（以及字号）。
     * 再长按一次 / 点胶囊外 / 6 秒无操作 自动收起。
     */
    private void showAlphaPanel() {
        if (alphaPanel != null) {
            hideAlphaPanel();
            return;
        }
        try {
            LinearLayout panel = new LinearLayout(ctx);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(dp(12), dp(8), dp(12), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6202124);
            bg.setCornerRadius(dp(14));
            bg.setStroke(dp(1), 0x33FFFFFF);
            panel.setBackground(bg);
            panel.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent e) {
                    if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                        hideAlphaPanel();
                        return true;
                    }
                    return false;
                }
            });

            // 透明度一行
            LinearLayout alphaRow = new LinearLayout(ctx);
            alphaRow.setOrientation(LinearLayout.HORIZONTAL);
            alphaRow.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(alphaRow);

            TextView label = new TextView(ctx);
            label.setText("透明度");
            label.setTextSize(12f);
            label.setTextColor(Color.WHITE);
            alphaRow.addView(label);

            SeekBar bar = new SeekBar(ctx);
            bar.setMax(100);
            bar.setProgress(alphaPref());
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(160),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.leftMargin = dp(8);
            bar.setLayoutParams(bp);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) {
                        return;
                    }
                    armAlphaPanelTimeout();
                    int v = Math.max(0, Math.min(100, progress));
                    if (alphaTracking) {
                        // 拖动中：只更新界面，不写盘
                        alphaLive = v;
                        applyPillBg();
                    } else {
                        // 点击轨道（非拖动）直接落盘
                        saveAlpha(v);
                        applyPillBg();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    alphaTracking = true;
                    alphaLive = seekBar.getProgress();
                    armAlphaPanelTimeout();
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    alphaTracking = false;
                    alphaLive = -1;
                    saveAlpha(seekBar.getProgress());
                    armAlphaPanelTimeout();
                }
            });
            alphaRow.addView(bar);

            // 字号一行
            LinearLayout sizeRow = new LinearLayout(ctx);
            sizeRow.setOrientation(LinearLayout.HORIZONTAL);
            sizeRow.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(sizeRow);

            TextView slabel = new TextView(ctx);
            slabel.setText("字号");
            slabel.setTextSize(12f);
            slabel.setTextColor(Color.WHITE);
            sizeRow.addView(slabel);

            SeekBar sbar = new SeekBar(ctx);
            sbar.setMax(Math.round((AppState.MAX_SIZE - AppState.MIN_SIZE) * 2f));
            sbar.setProgress(Math.round((AppState.pillSize(ctx) - AppState.MIN_SIZE) * 2f));
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(160),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = dp(8);
            sbar.setLayoutParams(sp);
            sbar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) {
                        return;
                    }
                    armAlphaPanelTimeout();
                    float v = AppState.MIN_SIZE + progress / 2f;
                    sizeLive = v;
                    // 拖动中实时套用（不写盘），看胶囊变大/变窄/开始滚动的效果
                    applyTextStyle();
                    reTicker();
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    sizeTracking = true;
                    sizeLive = AppState.MIN_SIZE + seekBar.getProgress() / 2f;
                    armAlphaPanelTimeout();
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    sizeTracking = false;
                    sizeLive = -1f;
                    AppState.setPillSize(ctx, AppState.MIN_SIZE + seekBar.getProgress() / 2f);
                    applyTextStyle();
                    reTicker();
                    armAlphaPanelTimeout();
                }
            });
            sizeRow.addView(sbar);

            alphaPanel = panel;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = statusBarHeight() + dp(40);
            wm.addView(panel, lp);
            armAlphaPanelTimeout();
        } catch (Throwable t) {
            alphaPanel = null;
        }
    }

    private void armAlphaPanelTimeout() {
        handler.removeCallbacks(alphaPanelTimeout);
        if (alphaTracking || sizeTracking) {
            return;
        }
        handler.postDelayed(alphaPanelTimeout, ALPHA_PANEL_MS);
    }

    /** 字号/字体变了之后按当前状态重跑一次滚动判定（告警态、没在播放的音乐不滚） */
    private void reTicker() {
        if (ticker == null || tickerBox == null) {
            return;
        }
        if (warning()) {
            return;
        }
        startTicker(true);
    }

    private void hideAlphaPanel() {
        handler.removeCallbacks(alphaPanelTimeout);
        View p = alphaPanel;
        alphaPanel = null;
        alphaTracking = false;
        alphaLive = -1;
        sizeTracking = false;
        sizeLive = -1f;
        if (p != null && wm != null) {
            try {
                wm.removeView(p);
            } catch (Throwable ignored) {
            }
        }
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
