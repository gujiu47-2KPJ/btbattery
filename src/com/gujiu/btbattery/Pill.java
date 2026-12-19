package com.gujiu.btbattery;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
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
    /** 胶囊背景不透明度（0-100），长按胶囊调，存 pill_alpha */
    private static final String KEY_ALPHA = "pill_alpha";
    private static final int DEFAULT_ALPHA = 95;
    /** 收起态文字窗固定宽度（dp），跑马灯靠它裁切；告警时放开 */
    private static final int PILL_TEXT_W = 132;
    /** 透明度面板打开时多久自动收起 */
    private static final long ALPHA_PANEL_MS = 6000;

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
    private android.animation.ObjectAnimator tickerAnim;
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

    void remove() {
        hideAlphaPanel();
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

        // 固定宽度的文字窗，里面放一条会缓慢左移的文字
        tickerBox = new LinearLayout(ctx);
        tickerBox.setOrientation(LinearLayout.HORIZONTAL);
        tickerBox.setGravity(Gravity.CENTER_VERTICAL);
        tickerBox.setClipChildren(true);
        tickerBox.setClipToPadding(true);
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(dp(PILL_TEXT_W), dp(18));
        tickerBox.setLayoutParams(tbp);

        tickerTrack = new LinearLayout(ctx);
        tickerTrack.setOrientation(LinearLayout.HORIZONTAL);
        tickerTrack.setGravity(Gravity.CENTER_VERTICAL);
        // 宽度必须给足：父容器只有 96dp，若用 WRAP_CONTENT 会被量成 96dp，
        // 第二份文字直接量不出来，滚动时就出现大片空白
        tickerTrack.setLayoutParams(new LinearLayout.LayoutParams(
                dp(800), ViewGroup.LayoutParams.WRAP_CONTENT));

        ticker = new TextView(ctx);
        ticker.setTextSize(11f);
        ticker.setTextColor(Color.WHITE);
        ticker.setSingleLine(true);
        ticker.setEllipsize(null);
        ticker.setIncludeFontPadding(false);
        tickerTrack.addView(ticker);

        // 第二份文字：第一份滑出后紧接着从右边接上，避免出现空白胶囊
        ticker2 = new TextView(ctx);
        ticker2.setTextSize(11f);
        ticker2.setTextColor(Color.WHITE);
        ticker2.setSingleLine(true);
        ticker2.setEllipsize(null);
        ticker2.setIncludeFontPadding(false);
        LinearLayout.LayoutParams t2p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        t2p.leftMargin = dp(28);
        ticker2.setLayoutParams(t2p);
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
        bigTitle.setTextSize(12f);
        bigTitle.setTextColor(Color.WHITE);
        bigTitle.setSingleLine(true);
        bigTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        bigTitle.setMarqueeRepeatLimit(-1);
        bigTitle.setSelected(true);
        col.addView(bigTitle);

        bigArtist = new TextView(ctx);
        bigArtist.setTextSize(10f);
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
                            sp.edit().putInt("x2", lp.x).putInt("y2", lp.y).apply();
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
        t.setTextSize(12f);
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
        lp.y = sp.getInt("y2", statusBarHeight() - dp(2));
        // 只允许在顶部一条带内，超出就回到默认位置（防止历史脏坐标把胶囊丢到屏幕外）
        if (Math.abs(lp.x) > dp(400) || lp.y < 0 || lp.y > dp(140)) {
            lp.x = 0;
            lp.y = statusBarHeight() - dp(2);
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

        if (hasMedia) {
            artSmall.setVisibility(View.GONE);
            String batt = lowBatteryText();
            // 只有真正在播放才滚动；暂停/未播放时静止显示
            boolean scroll = m.playing;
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
    }

    /** 告警时把文字窗和轨道都放开成自适应宽度，平时恢复固定宽度（跑马灯要靠固定宽度裁切） */
    private void setWarnBox(boolean on) {
        if (tickerBox == null || tickerTrack == null) {
            return;
        }
        ViewGroup.LayoutParams p = tickerBox.getLayoutParams();
        if (p != null) {
            int want = on ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(PILL_TEXT_W);
            if (p.width != want) {
                p.width = want;
                tickerBox.setLayoutParams(p);
            }
        }
        // 轨道平时是 800dp，不放开的话整条胶囊会被撑到屏幕那么宽
        ViewGroup.LayoutParams tp = tickerTrack.getLayoutParams();
        if (tp != null) {
            int want = on ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(800);
            if (tp.width != want) {
                tp.width = want;
                tickerTrack.setLayoutParams(tp);
            }
        }
        if (!on) {
            // 告警时按内容宽度居中算过位移，收回来必须归零，否则文字会被推到可视区外
            tickerTrack.setTranslationX(0f);
        }
        if (!on) {
            // 告警时按内容宽度居中算过位移，收回来必须归零，否则文字会被推到可视区外
            tickerTrack.setTranslationX(0f);
        }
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
            return;
        }
        ticker.setTag(text);
        ticker.setText(text);
        ticker2.setText(text);
        ticker.setTextColor(textColor);
        ticker2.setTextColor(textColor);
        startTicker(allowScroll);
    }

    private void startTicker(final boolean allowScroll) {
        if (tickerAnim != null) {
            tickerAnim.cancel();
            tickerAnim = null;
        }
        if (tickerTrack != null) {
            tickerTrack.setTranslationX(0f);
        }
        ticker.post(new Runnable() {
            @Override
            public void run() {
                if (tickerBox == null || ticker == null || tickerTrack == null) {
                    return;
                }
                float boxW = tickerBox.getWidth();
                String text = ticker.getText().toString();
                float textW = ticker.getPaint().measureText(text);
                if (boxW <= 0) {
                    return;
                }
                if (!allowScroll || textW <= boxW) {
                    // 没歌播放 / 放得下：不滚，居中显示
                    ticker2.setVisibility(View.GONE);
                    tickerTrack.setTranslationX((boxW - textW) / 2f);
                    return;
                }
                // 放不下：两份文字首尾相接，整体匀速左移，无缝循环
                ticker2.setVisibility(View.VISIBLE);
                float step = textW + dp(28);
                long dur = (long) (step / dp(26) * 1000);
                if (dur < 2500) {
                    dur = 2500;
                }
                tickerTrack.setTranslationX(0f);
                tickerAnim = android.animation.ObjectAnimator.ofFloat(
                        tickerTrack, "translationX", 0f, -step);
                tickerAnim.setDuration(dur);
                tickerAnim.setInterpolator(new android.view.animation.LinearInterpolator());
                tickerAnim.setRepeatMode(android.animation.ValueAnimator.RESTART);
                tickerAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                tickerAnim.start();
            }
        });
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

    /** 0-100，越接近 0 越透明 */
    private int alphaPref() {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KEY_ALPHA, DEFAULT_ALPHA);
        } catch (Throwable t) {
            return DEFAULT_ALPHA;
        }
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
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_ALPHA, Math.max(0, Math.min(100, v))).apply();
        } catch (Throwable ignored) {
        }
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
     * 长按胶囊：在胶囊下方弹出一根小面板，拖滑块实时调胶囊背景透明度。
     * 再长按一次 / 点胶囊外 / 6 秒无操作 自动收起。
     */
    private void showAlphaPanel() {
        if (alphaPanel != null) {
            hideAlphaPanel();
            return;
        }
        try {
            LinearLayout panel = new LinearLayout(ctx);
            panel.setOrientation(LinearLayout.HORIZONTAL);
            panel.setGravity(Gravity.CENTER_VERTICAL);
            panel.setPadding(dp(12), dp(6), dp(12), dp(6));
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

            TextView label = new TextView(ctx);
            label.setText("透明度");
            label.setTextSize(12f);
            label.setTextColor(Color.WHITE);
            panel.addView(label);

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
                        // 拖动中：只更新界面，不写盘、不反复新建 Drawable 之外的多余对象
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
            panel.addView(bar);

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
        if (alphaTracking) {
            return;
        }
        handler.postDelayed(alphaPanelTimeout, ALPHA_PANEL_MS);
    }

    private void hideAlphaPanel() {
        handler.removeCallbacks(alphaPanelTimeout);
        View p = alphaPanel;
        alphaPanel = null;
        alphaTracking = false;
        alphaLive = -1;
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
