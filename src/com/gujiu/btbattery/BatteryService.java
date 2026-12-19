package com.gujiu.btbattery;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothHeadset;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class BatteryService extends Service {

    static final String CHANNEL = "btbattery4";
    /** 打开后会对未知头戴逐个试 SPP 厂商通道（慢，默认关）。 */
    static final boolean SP_PROBE_ENABLED = false;
    /** 手写笔电量系统已自带显示，跳过（想恢复改成 false）。 */
    static final boolean SKIP_PEN = true;
    /** 单条通知模式：所有设备挤进一条通知，只占一个状态栏图标（空间有限时强烈建议开）。 */
    static final boolean SINGLE_NOTIFICATION = true;

    /** 在线但读不到电量的设备（设备名），列在展开视图里，不占图标位。 */
    private static final Map<String, String> UNREADABLE = new ConcurrentHashMap<>();
    static final long PERIOD = 60_000L;
    /** 一台设备都没有时放慢扫描：没必要每分钟空转开射频，费电 */
    static final long IDLE_PERIOD = 5 * 60_000L;
    private static final long GATT_TIMEOUT_S = 4;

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

    /** 主界面调完胶囊外观后直接拿来通知 Pill（同进程走对象引用，比广播稳妥） */
    static void notifyPillConfig() {
        Pill p = PILL_INSTANCE;
        if (p != null) {
            p.repaintSoon();
        }
    }

    static class Info {
        String name;
        String address;
        int level;
        int type;
        int notifId;
        String detail;
        /** 这次读到电量的时间，用来显示「x 分钟前」 */
        long at;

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
    /** 并行探测线程池：每台设备一条，互不等待 */
    private final ExecutorService workers = Executors.newFixedThreadPool(6);
    /** 经典蓝牙的 profile 代理：只有拿到代理，getConnectedDevices 才会返回 A2DP/HFP 设备 */
    private BluetoothHeadset headsetProxy;
    private BluetoothA2dp a2dpProxy;
    /** 记住每台设备上次成功的路径，避免每次重试死路 */
    private static final Map<String, Integer> BEST_PATH = new ConcurrentHashMap<>();
    /** 失败退避：某条路径刚失败过就先别试，避免每分钟重复开射频连接 */
    private static final Map<String, Long> FAIL_UNTIL = new ConcurrentHashMap<>();
    private static final long FAIL_BACKOFF_MS = 5 * 60_000L;

    static final int PATH_TL = 0;
    static final int PATH_BAS = 1;
    static final int PATH_HID = 2;
    static final int PATH_HFP = 3;
    static final int PATH_SYS = 4;
    private BroadcastReceiver receiver;
    private Pill pill;
    /** 给 Pill 用的单例（同进程），主界面改了胶囊外观就直接通知它重画 */
    private static volatile Pill PILL_INSTANCE;
    private volatile boolean scanning = false;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            scan();
            handler.postDelayed(this, period());
        }
    };

    /** 有设备 1 分钟一轮；完全没设备 5 分钟一轮 */
    private long period() {
        return (DEVICES.isEmpty() && UNREADABLE.isEmpty()) ? IDLE_PERIOD : PERIOD;
    }

    @Override
    public void onCreate() {
        super.onCreate();

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "无线设备电量", NotificationManager.IMPORTANCE_HIGH);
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
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        registerReceiver(receiver, filter);

        pill = new Pill(this);
        PILL_INSTANCE = pill;
        Lyrics.init(this);
        initProxies();
        scan();
        handler.postDelayed(tick, PERIOD);
    }

    /** 拿 HEADSET / A2DP 的 profile 代理（异步，拿到之前经典设备按"先探着"处理） */
    private void initProxies() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return;
        }
        try {
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = (BluetoothHeadset) proxy;
                    } else if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = (BluetoothA2dp) proxy;
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = null;
                    } else if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = null;
                    }
                }
            }, BluetoothProfile.HEADSET);
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = (BluetoothHeadset) proxy;
                    } else if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = (BluetoothA2dp) proxy;
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.HEADSET) {
                        headsetProxy = null;
                    } else if (profile == BluetoothProfile.A2DP) {
                        a2dpProxy = null;
                    }
                }
            }, BluetoothProfile.A2DP);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (AppState.isStopped(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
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

    /** 通知栏「停止」按钮 */
    private android.app.PendingIntent stopIntent() {
        Intent stop = new Intent(this, StopReceiver.class);
        return PendingIntent.getBroadcast(this, 1001, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** 通知栏「刷新」按钮：不用开 App 也能马上重扫一次 */
    private Notification.Action refreshAction() {
        Intent i = new Intent(this, BatteryService.class).setAction("refresh");
        PendingIntent pi = PendingIntent.getService(this, 1002, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        android.graphics.drawable.Icon icon =
                android.graphics.drawable.Icon.createWithResource(
                        this, android.R.drawable.ic_popup_sync);
        return new Notification.Action.Builder(icon, "刷新", pi).build();
    }

    private Notification.Action stopAction() {
        android.graphics.drawable.Icon icon = android.graphics.drawable.Icon.createWithResource(
                this, android.R.drawable.ic_menu_close_clear_cancel);
        return new Notification.Action.Builder(icon, "停止服务", stopIntent()).build();
    }


    private Notification placeholder() {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_device)
                .setContentTitle("无线设备电量")
                .setContentText("正在扫描…")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(refreshAction())
                .addAction(stopAction())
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
                long t0 = System.currentTimeMillis();
                UNREADABLE.clear();
                Set<String> online = new HashSet<>();
                try {
                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                    if (adapter == null || !adapter.isEnabled()) {
                        // 蓝牙都关了，还留着上一轮的电量只会误导人
                        DEVICES.clear();
                        return;
                    }
                    online = connectedAddresses(BatteryService.this);
                    List<BluetoothDevice> list = bonded(BatteryService.this);
                    List<BluetoothDevice> targets = new ArrayList<>();

                    // profile 代理拿到了就说明「连接列表」是准的：一条都没有 = 真的没设备连着。
                    // 这时必须清空，否则 getBatteryLevel() 的系统缓存会一直吐旧值。
                    if (online.isEmpty() && (headsetProxy != null || a2dpProxy != null)) {
                        DEVICES.clear();
                        return;
                    }

                    for (BluetoothDevice d : list) {
                        String addr = d.getAddress();
                        String name = safeName(d);
                        int type = classify(name, d);

                        // 手写笔由系统自带（com.lenovo.penservice）显示，不重复
                        if (SKIP_PEN && type == TYPE_PEN) {
                            DEVICES.remove(addr);
                            continue;
                        }
                        // 只探在线设备：离线的立刻移除，不再为它白等超时
                        boolean classicKnown = headsetProxy != null || a2dpProxy != null;
                        boolean unknownButAudio = !classicKnown && type == TYPE_HEADSET;
                        if (!online.isEmpty() && !online.contains(addr) && !unknownButAudio) {
                            DEVICES.remove(addr);
                            continue;
                        }
                        targets.add(d);
                    }

                    if (!targets.isEmpty()) {
                        final CountDownLatch latch = new CountDownLatch(targets.size());
                        for (final BluetoothDevice d : targets) {
                            workers.execute(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        probe(d);
                                    } catch (Throwable ignored) {
                                    } finally {
                                        latch.countDown();
                                    }
                                }
                            });
                        }
                        latch.await(25, TimeUnit.SECONDS);
                    }
                } catch (Throwable ignored) {
                } finally {
                    scanning = false;
                    android.util.Log.i("BTBAT", "scan " + (System.currentTimeMillis() - t0)
                            + "ms, online=" + online.size() + ", shown=" + DEVICES.size());
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            sync();
                        }
                    });
                }
            }
        });
    }

    /** 探一台设备：优先走上次成功的路径，失败再依次退让。 */
    private void probe(BluetoothDevice d) {
        String addr = d.getAddress();
        String name = safeName(d);
        int type = classify(name, d);

        int lvl = -1;
        String detail = null;

        for (int path : pathOrder(addr, type, name)) {
            String key = addr + "#" + path;
            Long until = FAIL_UNTIL.get(key);
            if (until != null && System.currentTimeMillis() < until) {
                continue;
            }
            Result r = runPath(path, d, name);
            if (r != null) {
                lvl = r.level;
                detail = r.detail;
                BEST_PATH.put(addr, path);
                FAIL_UNTIL.remove(key);
                break;
            }
            // 只有真正动射频的路径才需要退避，读系统缓存失败是瞬时的，不惩罚
            if (path != PATH_SYS) {
                FAIL_UNTIL.put(key, System.currentTimeMillis() + FAIL_BACKOFF_MS);
            }
        }

        if (lvl < 0) {
            // 在线但读不到：记下来，展开视图里标"—"，不占图标位
            if (!DEVICES.containsKey(addr)) {
                UNREADABLE.put(addr, name);
            }
            return;
        }
        UNREADABLE.remove(addr);
        Estimate.feed(BatteryService.this, addr, lvl);
        Info info = new Info();
        info.name = name;
        info.address = addr;
        info.level = lvl;
        info.type = type;
        info.detail = detail;
        info.at = System.currentTimeMillis();
        info.notifId = 2000 + (Math.abs(addr.hashCode()) % 100000);
        DEVICES.put(addr, info);
        handler.post(new Runnable() {
            @Override
            public void run() {
                sync();
            }
        });
    }

    static class Result {
        int level;
        String detail;
    }

    private Result runPath(int path, BluetoothDevice d, String name) {
        Result r = null;
        switch (path) {
            case PATH_SYS: {
                int v = SysBattery.read(d);
                if (v >= 0) {
                    r = new Result();
                    r.level = v;
                }
                break;
            }
            case PATH_TL: {
                int[] buds = RealmeBuds.read(d);
                if (buds != null) {
                    r = budsResult(buds);
                }
                break;
            }
            case PATH_BAS: {
                int v = readLevel(BatteryService.this, d);
                if (v >= 0) {
                    r = new Result();
                    r.level = v;
                }
                break;
            }
            case PATH_HID: {
                int v = HidVendor.readInphic(BatteryService.this, d);
                if (v >= 0) {
                    r = new Result();
                    r.level = v;
                }
                break;
            }
            case PATH_HFP: {
                int v = HfpAg.read(d, null);
                if (v >= 0) {
                    r = new Result();
                    r.level = v;
                }
                break;
            }
            default:
                break;
        }
        return r;
    }

    private static Result budsResult(int[] buds) {
        int left = buds[0];
        int right = buds[1];
        int caseLvl = buds[2];
        int lvl = Math.max(left, right);
        if (lvl < 0) {
            lvl = caseLvl;
        }
        if (lvl < 0) {
            return null;
        }
        Result r = new Result();
        r.level = lvl;
        r.detail = "L " + (left >= 0 ? left + "%" : "--")
                + " · R " + (right >= 0 ? right + "%" : "--")
                + (caseLvl >= 0 ? " · 仓 " + caseLvl + "%" : "");
        return r;
    }

    /** 每台设备的路径优先级；上次成功的排最前，避免每次都重试死路。 */
    private int[] pathOrder(String addr, int type, String name) {
        int[] base;
        if (type == TYPE_HEADSET) {
            base = isTlBrand(name) ? new int[]{PATH_SYS, PATH_TL, PATH_HFP, PATH_BAS}
                    : new int[]{PATH_SYS, PATH_HFP, PATH_BAS};
        } else if (HidVendor.isInphic(name)) {
            base = new int[]{PATH_SYS, PATH_BAS, PATH_HID};
        } else {
            base = new int[]{PATH_SYS, PATH_BAS};
        }
        Integer best = BEST_PATH.get(addr);
        if (best == null || best == base[0]) {
            return base;
        }
        int[] reordered = new int[base.length];
        reordered[0] = best;
        int i = 1;
        for (int p : base) {
            if (p != best && i < reordered.length) {
                reordered[i++] = p;
            }
        }
        return reordered;
    }

    /** 当前真正连着的设备（GATT / HFP / A2DP 任一路在线）。 */
    Set<String> connectedAddresses(Context ctx) {
        Set<String> out = new HashSet<>();
        try {
            android.bluetooth.BluetoothManager bm = ctx.getSystemService(android.bluetooth.BluetoothManager.class);
            if (bm == null) {
                return out;
            }
            int[] profiles = {BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER,
                    BluetoothProfile.HEADSET, BluetoothProfile.A2DP};
            for (int p : profiles) {
                try {
                    List<BluetoothDevice> l = bm.getConnectedDevices(p);
                    if (l != null) {
                        for (BluetoothDevice d : l) {
                            out.add(d.getAddress());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (headsetProxy != null) {
                try {
                    for (BluetoothDevice d : headsetProxy.getConnectedDevices()) {
                        out.add(d.getAddress());
                    }
                } catch (Throwable ignored) {
                }
            }
            if (a2dpProxy != null) {
                try {
                    for (BluetoothDevice d : a2dpProxy.getConnectedDevices()) {
                        out.add(d.getAddress());
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private synchronized void sync() {
        NotificationManager nm = getSystemService(NotificationManager.class);

        // 顶部胶囊：与通知同一份数据，只占悬浮层不占状态栏
        try {
            List<Info> sorted = new ArrayList<>(DEVICES.values());
            Collections.sort(sorted, new Comparator<Info>() {
                @Override
                public int compare(Info a, Info b) {
                    return Integer.compare(a.level, b.level);
                }
            });
            pill.update(sorted);
        } catch (Throwable ignored) {
        }

        if (SINGLE_NOTIFICATION) {
            // 节流：所有设备合成一条，只占一个状态栏图标
            if (DEVICES.isEmpty()) {
                startForeground(1, placeholder());
            } else {
                startForeground(1, buildSummary());
            }
            for (Integer id : new ArrayList<>(POSTED)) {
                nm.cancel(id);
            }
            POSTED.clear();
            return;
        }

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

        if (first != null) {
            startForeground(first.notifId, buildFor(first));
        } else {
            startForeground(1, placeholder());
        }
    }

    /** 单条汇总通知：图标取电量最低那台的形状，正文一行列完，展开每台一行。 */
    private Notification buildSummary() {
        List<Info> list = new ArrayList<>(DEVICES.values());
        Collections.sort(list, new Comparator<Info>() {
            @Override
            public int compare(Info a, Info b) {
                return Integer.compare(a.level, b.level);
            }
        });

        Info lowest = list.get(0);
        StringBuilder line = new StringBuilder();
        Notification.InboxStyle inbox = new Notification.InboxStyle();
        for (int i = 0; i < list.size(); i++) {
            Info info = list.get(i);
            String shortName = shortName(info);
            String est = Estimate.shortRemain(this, info.address, info.level);
            if (i > 0) {
                line.append(" · ");
            }
            line.append(shortName).append(' ').append(info.level).append('%');
            if (i == 0 && !est.isEmpty()) {
                line.append("（").append(est).append('）');
            }
            inbox.addLine(shortName + "　" + info.level + "%"
                    + (est.isEmpty() ? "" : "　" + est));
        }
        // 读不到的在线设备也列出来（不占图标位，只占文字）
        for (String name : UNREADABLE.values()) {
            inbox.addLine(shortNameOf(name) + "　不支持读取");
        }

        String title;
        String text;
        String lowestEst = Estimate.shortRemain(this, lowest.address, lowest.level);
        if (list.size() == 1) {
            title = lowest.name;
            text = lowest.level + "%"
                    + (lowest.detail != null ? "　" + lowest.detail : "")
                    + (lowestEst.isEmpty() ? "" : "　·　" + lowestEst);
        } else {
            title = "无线设备电量 · " + list.size() + " 台";
            text = line.toString();
        }

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(renderIcon(lowest.type, lowest.level)))
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(inbox)
                .setShowWhen(false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(refreshAction())
                .addAction(stopAction())
                .build();
    }

    /** 通知里用的短名：优先用设备类型，太长就截断。 */
    private static String shortName(Info info) {
        return shortNameOf(info.name);
    }

    private static String shortNameOf(String name) {
        if (name == null) {
            return "设备";
        }
        // 取第一个词当短名（realme / CIYINSO / Inphic / AULA），比"耳机 耳机"清楚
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

    private Notification buildFor(Info info) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, info.notifId, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(Icon.createWithBitmap(renderIcon(info.type, info.level)))
                .setGroup("dev" + info.notifId)
                .setContentTitle(info.name)
                .setContentText(info.level + "%"
                        + (info.detail != null ? "　" + info.detail : "")
                        + (Estimate.shortRemain(this, info.address, info.level).isEmpty()
                        ? "" : "　·　" + Estimate.shortRemain(this, info.address, info.level)))
                .setSubText(Estimate.shortRemain(this, info.address, info.level))
                .setProgress(100, Math.max(0, Math.min(100, info.level)), false)
                .setShowWhen(false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(refreshAction())
                .addAction(stopAction())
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

    static String describe(Context ctx) {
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
            String remain = Estimate.remainText(ctx, i.address, i.level);
            String rate = Estimate.rateText(ctx, i.address, i.level);
            if (!remain.isEmpty()) {
                sb.append("   ").append(remain);
                if (!rate.isEmpty()) {
                    sb.append("　·　").append(rate);
                }
                sb.append('\n');
            }
            sb.append("   地址：").append(i.address).append("\n\n");
        }
        return sb.toString().trim();
    }
}
