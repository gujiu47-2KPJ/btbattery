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
