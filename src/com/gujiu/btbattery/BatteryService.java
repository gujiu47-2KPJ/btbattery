package com.gujiu.btbattery;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BatteryService extends Service {

    static final String CHANNEL = "btbattery3";
    /** 打开后会对未知头戴逐个试 SPP 厂商通道（慢，默认关）。 */
    static final boolean SP_PROBE_ENABLED = false;
    /** 手写笔电量系统已自带显示，跳过（想恢复改成 false）。 */
    static final boolean SKIP_PEN = true;
    static final long PERIOD = 120_000L;
    private static final long GATT_TIMEOUT_S = 6;

    private static final UUID BAS = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID LEVEL = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final int TYPE_PEN = 0;
    static final int TYPE_MOUSE = 1;
    static final int TYPE_KEYBOARD = 2;
    static final int TYPE_HEADSET = 3;
    static final int TYPE_GAMEPAD = 4;
    static final int TYPE_OTHER = 5;

    /** 当前可读的设备：地址 -> 信息 */
    static final Map<String, Info> DEVICES = new ConcurrentHashMap<>();
    /** 已经发过通知的 id */
    private static final Set<Integer> POSTED = new HashSet<>();
    /** 画好的图标缓存 */
    private static final Map<String, Bitmap> ICONS = new ConcurrentHashMap<>();

    static class Info {
        String name;
        String address;
        int level;
        int type;
        int notifId;
        String detail;

        String typeLabel() {
            switch (type) {
                case TYPE_PEN: return "手写笔";
                case TYPE_MOUSE: return "鼠标";
                case TYPE_KEYBOARD: return "键盘";
                case TYPE_HEADSET: return "耳机";
                case TYPE_GAMEPAD: return "手柄";
                default: return "蓝牙设备";
            }
        }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private BroadcastReceiver receiver;
    private volatile boolean scanning = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            scan();
            handler.postDelayed(this, PERIOD);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "无线设备电量", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);

        try {
            startForeground(1, placeholder());
        } catch (Throwable t) {
            android.util.Log.i("BTBAT", "startForeground 失败: " + t);
            stopSelf();
            return;
        }

        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                scan();
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        registerReceiver(receiver, filter);

        scan();
        handler.postDelayed(tick, PERIOD);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "refresh".equals(intent.getAction())) {
            scan();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (receiver != null) {
            try {
                unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** 前台服务必须有个通知；真通知由 sync() 补上 */
    private Notification placeholder() {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_device)
                .setContentTitle("无线设备电量")
                .setContentText("正在扫描…")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void scan() {
        if (scanning) {
            return;
        }
        scanning = true;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    List<BluetoothDevice> list = bonded(BatteryService.this);
                    for (BluetoothDevice d : list) {
                        String addr = d.getAddress();
                        String name = safeName(d);
                        int type = classify(name, d);
                        int lvl = -1;
                        String detail = null;

                        // 手写笔由系统自带（com.lenovo.penservice）在状态栏显示，这里不再重复
                        if (SKIP_PEN && type == TYPE_PEN) {
                            DEVICES.remove(addr);
                            continue;
                        }

                        // 1) 私有协议优先：realme / OPPO / OnePlus 的 TL 协议（SPP 0x0106）
                        if (type == TYPE_HEADSET && isTlBrand(name)) {
                            int[] buds = RealmeBuds.read(d);
                            if (buds != null) {
                                int left = buds[0];
                                int right = buds[1];
                                int caseLvl = buds[2];
                                lvl = Math.max(left, right);
                                if (lvl < 0) {
                                    lvl = caseLvl;
                                }
                                detail = "L " + (left >= 0 ? left + "%" : "--")
                                        + " · R " + (right >= 0 ? right + "%" : "--")
                                        + (caseLvl >= 0 ? " · 仓 " + caseLvl + "%" : "");
                            }
                        }

                        // 2) 兜底一：标准电池服务 0x180F（手写笔、狼蛛键盘等走这条）
                        if (lvl < 0) {
                            lvl = readLevel(BatteryService.this, d);
                        }

                        // 3) 兜底二：BLE HID Feature Report 私有协议（英菲克 IN9 等）
                        if (lvl < 0 && HidVendor.isInphic(name)) {
                            lvl = HidVendor.readInphic(BatteryService.this, d);
                        }

                        // 4) BR/EDR 单模头戴：假冒 HFP AG 走苹果私有扩展，套出 AT+IPHONEACCEV
                        if (lvl < 0 && type == TYPE_HEADSET) {
                            int hfp = HfpAg.read(d, null);
                            if (hfp >= 0) {
                                lvl = hfp;
                            }
                        }

                        // 5) 兜底四：SPP 厂商通道探测（实测 CIYINSO 的通道是回显，默认关）
                        if (lvl < 0 && type == TYPE_HEADSET && SP_PROBE_ENABLED) {
                            int[] buds = SppVendor.readBattery(d);
                            if (buds != null) {
                                int left = buds[0];
                                int right = buds[1];
                                int caseLvl = buds[2];
                                lvl = Math.max(left, right);
                                if (lvl < 0) {
                                    lvl = caseLvl;
                                }
                                detail = "L " + (left >= 0 ? left + "%" : "--")
                                        + " · R " + (right >= 0 ? right + "%" : "--")
                                        + (caseLvl >= 0 ? " · 仓 " + caseLvl + "%" : "");
                            }
                        }

                        if (lvl >= 0) {
                            Info info = new Info();
                            info.name = name;
                            info.address = addr;
                            info.level = lvl;
                            info.type = type;
                            info.detail = detail;
                            info.notifId = 2000 + (Math.abs(addr.hashCode()) % 100000);
                            DEVICES.put(addr, info);
                        } else {
                            DEVICES.remove(addr);
                        }
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                sync();
                            }
                        });
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            sync();
                        }
                    });
                } catch (Throwable ignored) {
                } finally {
                    scanning = false;
                }
            }
        });
    }

    private synchronized void sync() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        Set<Integer> alive = new HashSet<>();

        Info first = null;
        for (Info info : DEVICES.values()) {
            alive.add(info.notifId);
            nm.notify(info.notifId, buildFor(info));
            POSTED.add(info.notifId);
            if (first == null) {
                first = info;
            }
        }

        for (Integer id : new ArrayList<>(POSTED)) {
            if (!alive.contains(id)) {
                nm.cancel(id);
                POSTED.remove(id);
            }
        }

        // 让第一条设备通知兼任前台通知，避免多出一个"正在扫描"图标
        if (first != null) {
            startForeground(first.notifId, buildFor(first));
        } else {
            startForeground(1, placeholder());
        }
    }

    private Notification buildFor(Info info) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, info.notifId, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(renderIcon(info.type, info.level)))
                .setGroup("dev" + info.notifId)
                .setContentTitle(info.name)
                .setContentText(info.detail != null ? info.detail : info.typeLabel() + " · " + info.level + "%")
                .setSubText(info.detail != null ? info.level + "%" : info.level + "%")
                .setProgress(100, Math.max(0, Math.min(100, info.level)), false)
                .setShowWhen(false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }

    /** 状态栏图标：左边设备图形，右边电池，填充比例就是电量。 */
    private Bitmap renderIcon(int type, int level) {
        String key = type + ":" + level;
        Bitmap cached = ICONS.get(key);
        if (cached != null) {
            return cached;
        }

        int size = 96;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        try {
            Drawable glyph = getDrawable(iconFor(type));
            if (glyph != null) {
                glyph.setBounds(0, 28, 38, 66);
                glyph.draw(c);
            }
        } catch (Throwable ignored) {
        }

        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(6f);
        stroke.setColor(Color.WHITE);

        Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
        solid.setColor(Color.WHITE);

        RectF body = new RectF(44, 30, 86, 64);
        c.drawRoundRect(body, 6, 6, stroke);
        c.drawRoundRect(new RectF(87, 40, 94, 54), 2, 2, solid);

        float ratio = Math.max(0, Math.min(100, level)) / 100f;
        float innerW = 36f * ratio;
        if (innerW > 0) {
            c.drawRect(49, 35, 49 + innerW, 59, solid);
        }

        ICONS.put(key, bmp);
        return bmp;
    }

    static int iconFor(int type) {
        switch (type) {
            case TYPE_PEN: return R.drawable.ic_pen;
            case TYPE_MOUSE: return R.drawable.ic_mouse;
            case TYPE_KEYBOARD: return R.drawable.ic_keyboard;
            case TYPE_HEADSET: return R.drawable.ic_headset;
            case TYPE_GAMEPAD: return R.drawable.ic_gamepad;
            default: return R.drawable.ic_device;
        }
    }

    static boolean isTlBrand(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase();
        return n.contains("realme") || n.contains("oppo") || n.contains("oneplus") || n.contains("enco");
    }

    static int classify(String name, BluetoothDevice d) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.contains("pen") || n.contains("笔") || n.contains("stylus")) {
            return TYPE_PEN;
        }
        int dc = 0;
        try {
            BluetoothClass c = d.getBluetoothClass();
            if (c != null) {
                dc = c.getDeviceClass();
            }
        } catch (Throwable ignored) {
        }
        if (dc == BluetoothClass.Device.PERIPHERAL_KEYBOARD
                || dc == BluetoothClass.Device.PERIPHERAL_KEYBOARD_POINTING) {
            return TYPE_KEYBOARD;
        }
        if (dc == BluetoothClass.Device.PERIPHERAL_POINTING) {
            return TYPE_MOUSE;
        }
        if ((dc & 0x1F00) == BluetoothClass.Device.Major.AUDIO_VIDEO) {
            return TYPE_HEADSET;
        }
        if (dc == 0x2508 || dc == 0x2504) {
            return TYPE_GAMEPAD;
        }
        if (n.contains("buds") || n.contains("headset") || n.contains("headphone") || n.contains("earbud")) {
            return TYPE_HEADSET;
        }
        if (n.contains("keyboard") || n.contains("kbd")) {
            return TYPE_KEYBOARD;
        }
        if (n.contains("mouse")) {
            return TYPE_MOUSE;
        }
        return TYPE_OTHER;
    }

    static List<BluetoothDevice> bonded(Context ctx) {
        List<BluetoothDevice> out = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return out;
        }
        int perm = ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT);
        if (perm != PackageManager.PERMISSION_GRANTED) {
            return out;
        }
        try {
            Set<BluetoothDevice> set = adapter.getBondedDevices();
            if (set != null) {
                out.addAll(set);
            }
        } catch (Throwable t) {
            android.util.Log.i("BTBAT", "getBondedDevices 异常: " + t);
        }
        return out;
    }

    static String safeName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return (n == null || n.isEmpty()) ? d.getAddress() : n;
        } catch (Throwable t) {
            return d.getAddress();
        }
    }

    /** 连 GATT，读标准电池服务 0x180F/0x2A19，断开。读不到返回 -1。 */
    static int readLevel(Context ctx, BluetoothDevice dev) {
        final int[] value = {-1};
        final CountDownLatch done = new CountDownLatch(1);

        BluetoothGattCallback cb = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    try {
                        gatt.discoverServices();
                    } catch (Throwable t) {
                        done.countDown();
                    }
                } else {
                    done.countDown();
                }
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                try {
                    // 有些廉价 BLE 键盘刚发现服务就立刻读会失败，等一下再读
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException ignored) {
                    }
                    BluetoothGattService svc = gatt.getService(BAS);
                    if (svc == null) {
                        gatt.disconnect();
                        done.countDown();
                        return;
                    }
                    BluetoothGattCharacteristic ch = svc.getCharacteristic(LEVEL);
                    if (ch == null) {
                        gatt.disconnect();
                        done.countDown();
                        return;
                    }
                    for (int i = 0; i < 3; i++) {
                        if (gatt.readCharacteristic(ch)) {
                            return;
                        }
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    gatt.disconnect();
                    done.countDown();
                } catch (Throwable t) {
                    done.countDown();
                }
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic ch, int status) {
                byte[] v = ch.getValue();
                if (status == BluetoothGatt.GATT_SUCCESS && v != null && v.length > 0) {
                    value[0] = v[0] & 0xFF;
                    try {
                        gatt.disconnect();
                    } catch (Throwable ignored) {
                    }
                    done.countDown();
                    return;
                }
                // 读被拒（有些设备要求加密链路）→ 改成订阅通知，让设备主动推
                try {
                    gatt.setCharacteristicNotification(ch, true);
                    BluetoothGattDescriptor cccd = ch.getDescriptor(CCCD);
                    if (cccd != null) {
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        } else {
                            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                            gatt.writeDescriptor(cccd);
                        }
                    }
                } catch (Throwable t) {
                    try {
                        gatt.disconnect();
                    } catch (Throwable ignored) {
                    }
                    done.countDown();
                }
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic ch) {
                byte[] v = ch.getValue();
                if (v != null && v.length > 0) {
                    value[0] = v[0] & 0xFF;
                }
                try {
                    gatt.disconnect();
                } catch (Throwable ignored) {
                }
                done.countDown();
            }
        };

        try {
            BluetoothGatt g = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
            if (g == null) {
                return -1;
            }
            if (!done.await(GATT_TIMEOUT_S, TimeUnit.SECONDS)) {
                try {
                    g.disconnect();
                    g.close();
                } catch (Throwable ignored) {
                }
                return -1;
            }
            try {
                g.close();
            } catch (Throwable ignored) {
            }
            return value[0];
        } catch (Throwable t) {
            return -1;
        }
    }

    static String describe() {
        if (DEVICES.isEmpty()) {
            return "暂无已连接且可读电量的设备。\n\n把手写笔从笔槽取出、鼠标键盘打开后再点刷新。";
        }
        StringBuilder sb = new StringBuilder();
        for (Info i : DEVICES.values()) {
            sb.append("· ").append(i.typeLabel()).append("　").append(i.name).append('\n')
              .append("   电量：").append(i.level).append("%\n");
            if (i.detail != null) {
                sb.append("   分耳：").append(i.detail).append('\n');
            }
            sb.append("   地址：").append(i.address).append("\n\n");
        }
        return sb.toString().trim();
    }
}
