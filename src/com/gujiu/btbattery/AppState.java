package com.gujiu.btbattery;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/**
 * 用户主动停止后的状态。
 *
 * 关键：只 killProcess 不够 —— MediaWatcher 是通知监听服务，
 * 只要组件还启用且授权还在，系统会自动重连把它拉活。
 * 所以停止时必须「禁用组件 + 置标志位」，下次打开 App 再恢复。
 */
public final class AppState {

    private static final String PREF = "btbattery";
    private static final String KEY_STOPPED = "user_stopped";
    private static final String KEY_LOW_WARN = "low_warn";
    private static final String KEY_LOW_WARN_HEADSET = "low_warn_headset";
    private static final String KEY_PILL_ALPHA = "pill_alpha";
    private static final String KEY_PILL_FONT = "pill_font";
    private static final String KEY_PILL_FONT_PATH = "pill_font_path";
    private static final String KEY_PILL_FONT_NAME = "pill_font_name";
    private static final String KEY_PILL_SIZE = "pill_size";

    /** 胶囊背景不透明度（0-100），默认 95 */
    static final int DEF_ALPHA = 95;
    /** 胶囊字号范围（sp）与默认值 */
    static final float MIN_SIZE = 8f;
    static final float MAX_SIZE = 20f;
    static final float DEF_SIZE = 11f;
    static final String DEF_FONT = "sans";

    private AppState() {
    }

    static boolean isStopped(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getBoolean(KEY_STOPPED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 低电量提醒阈值（默认 10%），由主界面调节，Pill 每次判定时读 */
    static int lowWarn(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KEY_LOW_WARN, 10);
        } catch (Throwable t) {
            return 10;
        }
    }

    static void setLowWarn(Context ctx, int v) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_LOW_WARN, v).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 耳机单独一档的低电量阈值。没单独设过时跟随通用阈值，
     * 这样默认行为和以前一致，用户调了耳机档才分开。
     */
    static int lowWarnHeadset(Context ctx) {
        try {
            int fallback = lowWarn(ctx);
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            return sp.getInt(KEY_LOW_WARN_HEADSET, fallback);
        } catch (Throwable t) {
            return 10;
        }
    }

    static void setLowWarnHeadset(Context ctx, int v) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_LOW_WARN_HEADSET, v).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 按设备类型取阈值：耳机用耳机档，其余用通用档 */
    static int lowWarnFor(Context ctx, int type) {
        return type == BatteryService.TYPE_HEADSET ? lowWarnHeadset(ctx) : lowWarn(ctx);
    }

    /** 胶囊背景不透明度 0-100（主界面或长按胶囊调），Pill 每次画背景时读 */
    static int pillAlpha(Context ctx) {
        try {
            return clamp(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getInt(KEY_PILL_ALPHA, DEF_ALPHA), 0, 100);
        } catch (Throwable t) {
            return DEF_ALPHA;
        }
    }

    static void setPillAlpha(Context ctx, int v) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_PILL_ALPHA, clamp(v, 0, 100)).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 胶囊字体样式 key：sans / bold / round / serif / mono / italic / custom */
    static String pillFont(Context ctx) {
        try {
            String f = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_PILL_FONT, DEF_FONT);
            if (f != null && Pill.isKnownFont(f)) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        return DEF_FONT;
    }

    /** 自定义字体：复制到应用私有目录后的绝对路径；为空表示没设 */
    static String pillFontPath(Context ctx) {
        try {
            String p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_PILL_FONT_PATH, "");
            return p == null ? "" : p;
        } catch (Throwable t) {
            return "";
        }
    }

    static String pillFontName(Context ctx) {
        try {
            String n = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_PILL_FONT_NAME, "");
            return n == null ? "" : n;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 保存自定义字体（路径已在私有目录），并切到 custom */
    static void setCustomPillFont(Context ctx, String path, String name) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PILL_FONT_PATH, path == null ? "" : path)
                    .putString(KEY_PILL_FONT_NAME, name == null ? "" : name)
                    .putString(KEY_PILL_FONT, "custom")
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    static void setPillFont(Context ctx, String key) {
        if (key == null || !Pill.isKnownFont(key)) {
            key = DEF_FONT;
        }
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY_PILL_FONT, key).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 胶囊收起态字号（sp），8–20，默认 11 */
    static float pillSize(Context ctx) {
        try {
            float v = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getFloat(KEY_PILL_SIZE, DEF_SIZE);
            if (Float.isNaN(v)) {
                return DEF_SIZE;
            }
            return Math.max(MIN_SIZE, Math.min(MAX_SIZE, v));
        } catch (Throwable t) {
            return DEF_SIZE;
        }
    }

    static void setPillSize(Context ctx, float v) {
        v = Math.max(MIN_SIZE, Math.min(MAX_SIZE, v));
        // 存成 0.5 的整数倍更容易对齐，滑块本来就是半档一调
        v = Math.round(v * 2f) / 2f;
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putFloat(KEY_PILL_SIZE, v).apply();
        } catch (Throwable ignored) {
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** stopped=true：禁用会被系统自动拉起的组件；false：恢复 */
    static void setStopped(Context ctx, boolean stopped) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_STOPPED, stopped).apply();
        } catch (Throwable ignored) {
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            int state = stopped
                    ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
            pm.setComponentEnabledSetting(
                    new ComponentName(ctx, MediaWatcher.class),
                    state, PackageManager.DONT_KILL_APP);
            pm.setComponentEnabledSetting(
                    new ComponentName(ctx, BootReceiver.class),
                    state, PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) {
        }
    }
}
