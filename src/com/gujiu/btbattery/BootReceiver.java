package com.gujiu.btbattery;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean wake = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "android.intent.action.LOCKED_BOOT_COMPLETED".equals(action);
        if (!wake || AppState.isStopped(ctx)) {
            return;
        }
        try {
            Intent i = new Intent(ctx, BatteryService.class);
            i.setAction("boot");
            ctx.startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }
}
