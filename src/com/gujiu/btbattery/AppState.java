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
