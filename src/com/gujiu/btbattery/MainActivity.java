package com.gujiu.btbattery;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

public class MainActivity extends Activity {

    private TextView body;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 用户重新打开 App = 重新启用，撤销上次的"停止服务"
        AppState.setStopped(this, false);
        // 用户重新打开 App = 重新启用，撤销上次的"停止服务"
        AppState.setStopped(this, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.TOP);
        root.setPadding(56, 120, 56, 56);
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("无线设备电量");
        title.setTextSize(26);
        title.setTextColor(Color.BLACK);

        TextView hint = new TextView(this);
        hint.setText("每台设备一条常驻通知，状态栏显示对应图标；下拉通知栏可看百分比。");
        hint.setTextSize(14);
        hint.setTextColor(Color.GRAY);
        hint.setPadding(0, 16, 0, 0);

        body = new TextView(this);
        body.setTextSize(17);
        body.setPadding(0, 40, 0, 0);
        body.setTextColor(Color.DKGRAY);

        Button refresh = new Button(this);
        refresh.setText("立即刷新");
        refresh.setOnClickListener(v -> {
            try {
                Intent i = new Intent(this, BatteryService.class);
                i.setAction("refresh");
                startForegroundService(i);
            } catch (Throwable ignored) {
            }
            refresh();
        });

        Button pill = new Button(this);
        pill.setText(Pill.canShow(this) ? "顶部电量胶囊：已开启" : "开启顶部电量胶囊");
        pill.setOnClickListener(v -> {
            if (!Pill.canShow(this)) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Throwable ignored) {
                }
            } else {
                Intent i = new Intent(this, BatteryService.class);
                i.setAction("refresh");
                try {
                    startForegroundService(i);
                } catch (Throwable ignored) {
                }
            }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 48;

        root.addView(title);
        root.addView(hint);
        root.addView(body);
        root.addView(refresh, lp);
        root.addView(pill, lp);
        scroll.addView(root);
        setContentView(scroll);

        ask();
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
            go();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        go();
    }

    private void go() {
        try {
            Intent i = new Intent(this, BatteryService.class);
            i.setAction("refresh");
            startForegroundService(i);
        } catch (Throwable t) {
            body.setText("启动服务失败：" + t);
            return;
        }
        refresh();
        body.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
                body.postDelayed(this, 3000);
            }
        }, 3000);
    }

    private void refresh() {
        body.setText(BatteryService.describe());
    }
}
