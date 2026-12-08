package com.gujiu.btbattery;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Process;

/** 通知栏「停止」按钮：主动结束后台蓝牙电量进程 */
public class StopReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        // 先禁用组件并置标志，否则系统会自动重连通知监听服务把进程拉活
        AppState.setStopped(ctx, true);
        try {
            ctx.stopService(new Intent(ctx, BatteryService.class));
            ctx.stopService(new Intent(ctx, MediaWatcher.class));
            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancelAll();
            }
        } catch (Throwable ignored) {
        }
        // 彻底结束进程，避免被广播/定时器重新拉起
        Process.killProcess(Process.myPid());
    }
}
