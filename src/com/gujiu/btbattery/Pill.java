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
    private static final long CYCLE_MS = 3000;
    private static final long TICK_MS = 1000;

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
    private TextView compactTitle;
    private TextView compactBatt;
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

    private final Runnable cycle = new Runnable() {
        @Override
        public void run() {
            if (added && !expanded && !MediaWatcher.INFO.has() && data != null && data.size() > 1) {
                cursor = (cursor + 1) % data.size();
                renderCompactBattery();
            }
            handler.postDelayed(this, CYCLE_MS);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (added && expanded && MediaWatcher.INFO.has()) {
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
        if (!canShow(ctx) || (noBattery && !MediaWatcher.INFO.has())) {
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
        expanded = false;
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
        compactRow.addView(artSmall);

        compactTitle = new TextView(ctx);
        compactTitle.setTextSize(11f);
        compactTitle.setTextColor(Color.WHITE);
        compactTitle.setSingleLine(true);
        compactTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        compactTitle.setMarqueeRepeatLimit(-1);
        compactTitle.setSelected(true);
        compactTitle.setMaxWidth(dp(150));
        compactRow.addView(compactTitle);

        compactBatt = new TextView(ctx);
        compactBatt.setTextSize(10f);
        compactBatt.setTextColor(0xFFB9BBC2);
        compactBatt.setSingleLine(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = dp(8);
        compactBatt.setLayoutParams(bp);
        compactRow.addView(compactBatt);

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
        head.addView(artBig);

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
        mediaBox.addView(lyric1);

        lyric2 = new TextView(ctx);
        lyric2.setTextSize(10f);
        lyric2.setTextColor(0xFF6E7278);
        lyric2.setSingleLine(true);
        lyric2.setEllipsize(TextUtils.TruncateAt.END);
        mediaBox.addView(lyric2);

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

        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (dragged) {
                    dragged = false;
                    return;
                }
                expanded = !expanded;
                render();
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

    private TextView ctrlBtn(String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(12f);
        t.setTextColor(Color.WHITE);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        return t;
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
        MediaWatcher.Info m = MediaWatcher.INFO;
        boolean hasMedia = m.has();

        if (hasMedia) {
            artSmall.setVisibility(View.VISIBLE);
            setArt(artSmall, m.art);
            compactTitle.setText(m.title);
            compactTitle.setTextColor(Color.WHITE);
            compactBatt.setVisibility(View.VISIBLE);
            compactBatt.setText(lowBatteryText());
        } else {
            artSmall.setVisibility(View.GONE);
            compactBatt.setVisibility(View.GONE);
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

    private void renderCompactBattery() {
        if (data == null || data.isEmpty()) {
            compactTitle.setText("无设备");
            return;
        }
        BatteryService.Info info = data.get(cursor % data.size());
        String text = shortName(info.name) + " " + info.level + "%";
        if (data.size() > 1) {
            text = text + "  " + (cursor % data.size() + 1) + "/" + data.size();
        }
        compactTitle.setText(text);
        compactTitle.setTextColor(color(info.level));
    }

    private void renderMediaExpanded() {
        MediaWatcher.Info m = MediaWatcher.INFO;
        if (!m.has()) {
            return;
        }
        setArt(artBig, m.art);
        bigTitle.setText(m.title);
        bigArtist.setText(m.artist.isEmpty() ? m.album : m.artist);
        btnPlay.setText(m.playing ? "❚❚" : "▶");

        int pct = 0;
        if (m.duration > 0) {
            pct = (int) (m.position * 1000 / m.duration);
        }
        progress.setProgress(Math.max(0, Math.min(1000, pct)));

        boolean hasLyric = Lyrics.load(m.title);
        if (hasLyric) {
            String cur = Lyrics.current(m.position);
            String nxt = Lyrics.next(m.position);
            lyric1.setText(cur == null ? "" : cur);
            lyric2.setText(nxt == null ? "" : nxt);
        } else {
            lyric1.setText("暂无歌词");
            lyric2.setText("把同名 .lrc 放进 Music/lyrics/ 就能显示");
        }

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
        if (data == null || data.isEmpty()) {
            return "";
        }
        BatteryService.Info low = data.get(0);
        return shortName(low.name) + " " + low.level + "%";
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
