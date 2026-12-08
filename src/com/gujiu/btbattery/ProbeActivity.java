package com.gujiu.btbattery;

import android.app.Activity;
import android.content.Intent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 探针：连上指定设备，把它的所有 GATT 服务/特征码和可读值全部 dump 出来。
 * 用法：adb shell am start --user 0 -n com.gujiu.btbattery/.ProbeActivity --es addr XX:XX:XX:XX:XX:XX
 */
public class ProbeActivity extends Activity {

    private static final String TAG = "BTPROBE";

    private final StringBuilder out = new StringBuilder();
    private final List<BluetoothGattCharacteristic> queue = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int idx = 0;
    private BluetoothGatt gatt;
    private String addr;
    private TextView view;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        view = new TextView(this);
        view.setTextSize(11);
        ScrollView sv = new ScrollView(this);
        sv.addView(view);
        setContentView(sv);

        addr = getIntent() == null ? null : getIntent().getStringExtra("addr");
        String want = getIntent() == null ? null : getIntent().getStringExtra("name");
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                line("bonded: " + d.getAddress() + "  " + d.getName());
            }
        }
        if (addr == null && want != null && adapter != null) {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                String n = d.getName();
                if (n != null && n.toLowerCase().contains(want.toLowerCase())) {
                    addr = d.getAddress();
                    break;
                }
            }
        }
        if (addr == null && adapter != null) {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                addr = d.getAddress();
                break;
            }
        }
        if (addr == null) {
            line("没有指定设备");
            return;
        }
        line("probe " + addr);
        BluetoothDevice dev = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(addr);
        timeoutMs = 1000L * Math.max(20, getIntent().getIntExtra("timeout", 60));
        if (getIntent().getIntExtra("sdp", 0) == 1) {
            dumpSdp(dev);
            return;
        }
        if (getIntent().getIntExtra("exp", 0) == 1) {
            line(SppVendor.experiment(dev));
            finishProbe();
            return;
        }
        if (getIntent().getIntExtra("at", 0) == 1) {
            listenVendorAt();
            return;
        }
        if (getIntent().getIntExtra("sys", 0) == 1) {
            try {
                java.lang.reflect.Method m = dev.getClass().getMethod("getBatteryLevel");
                Object v = m.invoke(dev);
                line("getBatteryLevel() = " + v);
            } catch (Throwable t) {
                line("getBatteryLevel 不可用: " + t);
            }
            try {
                java.lang.reflect.Method m2 = dev.getClass().getMethod("getBatteryLevel",
                        int.class);
                line("有带参重载");
                m2 = null;
            } catch (Throwable ignored) {
            }
            finishProbe();
            return;
        }
        if (getIntent().getIntExtra("ag", 0) == 1) {
            StringBuilder log = new StringBuilder();
            line("---- 假冒 HFP AG ----");
            int lvl = HfpAg.read(dev, log);
            line(log.toString());
            line("电量 = " + lvl);
            finishProbe();
            return;
        }
        int transport = getIntent().getIntExtra("transport", BluetoothDevice.TRANSPORT_LE);
        connect(dev, transport);
    }

    private long timeoutMs = 60_000L;
    private int attempt = 0;

    private void connect(BluetoothDevice dev, int transport) {
        attempt++;
        boolean auto = getIntent().getIntExtra("auto", 0) == 1;
        line("connect attempt " + attempt + " transport=" + transport + " auto=" + auto);
        try {
            gatt = dev.connectGatt(this, auto, cb, transport);
        } catch (Throwable t) {
            line("connectGatt 失败: " + t);
            return;
        }
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(this::finishProbe, timeoutMs);
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            line("conn status=" + status + " newState=" + newState);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try {
                    g.requestMtu(517);
                } catch (Throwable ignored) {
                }
                g.discoverServices();
                return;
            }
            try {
                g.close();
            } catch (Throwable ignored) {
            }
            gatt = null;
            if (attempt < 3) {
                int transport = attempt == 1 ? BluetoothDevice.TRANSPORT_AUTO : BluetoothDevice.TRANSPORT_BREDR;
                connect(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(addr), transport);
            } else {
                dumpSdp(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(addr));
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            line("mtu=" + mtu + " status=" + status);
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            line("services discovered status=" + status + " count=" + g.getServices().size());
            for (BluetoothGattService s : g.getServices()) {
                line("SERVICE " + s.getUuid() + " type=" + s.getType());
                for (BluetoothGattCharacteristic ch : s.getCharacteristics()) {
                    line("  CHAR " + ch.getUuid() + " props=" + props(ch.getProperties()));
                    if ((ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                        queue.add(ch);
                    }
                }
            }
            next();
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            byte[] v = ch.getValue();
            line("  READ " + ch.getUuid() + " status=" + status + " len=" + (v == null ? 0 : v.length) + " hex=" + hex(v));
            next();
        }
    };

    /** 监听厂商自定义 AT 事件广播（+XAPL / +IPHONEACCEV 等），看耳机是否上报电量。 */
    private void listenVendorAt() {
        android.content.IntentFilter f =
                new android.content.IntentFilter(android.bluetooth.BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT);
        int[] companyIds = {76, 224, 1, 15, 48, 79, 93, 117, 225, 637};
        for (int id : companyIds) {
            f.addCategory(android.bluetooth.BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY + "." + id);
        }
        registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context c, Intent i) {
                String cmd = i.getStringExtra(android.bluetooth.BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD);
                int type = i.getIntExtra(android.bluetooth.BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD_TYPE, -1);
                android.os.Parcelable[] args = i.getParcelableArrayExtra(
                        android.bluetooth.BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS);
                StringBuilder sb = new StringBuilder();
                if (args != null) {
                    for (android.os.Parcelable p : args) {
                        sb.append(p).append(' ');
                    }
                }
                line("AT事件 cmd=" + cmd + " type=" + type + " args=" + sb);
            }
        }, f);
        line("已注册厂商 AT 事件监听，等待 45 秒…（请保持耳机连着并播点声音）");
        handler.postDelayed(this::finishProbe, 45_000);
    }

    /** GATT 连不上时，退回 SDP：看设备到底暴露了哪些服务（有没有厂商私有通道）。 */
    private void dumpSdp(BluetoothDevice dev) {
        line("---- SDP ----");
        try {
            if (dev.getUuids() != null) {
                line("cached uuids:");
                for (android.os.ParcelUuid u : dev.getUuids()) {
                    line("  " + u);
                }
            } else {
                line("cached uuids: none");
            }
        } catch (Throwable t) {
            line("getUuids 失败 " + t);
        }

        registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context c, Intent i) {
                if (!BluetoothDevice.ACTION_UUID.equals(i.getAction())) {
                    return;
                }
                android.os.Parcelable[] uuids = i.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID);
                line("SDP result:");
                if (uuids == null || uuids.length == 0) {
                    line("  (none)");
                } else {
                    for (android.os.Parcelable p : uuids) {
                        line("  " + p);
                    }
                }
                line("---- SPP 通道探测 ----");
                line(SppVendor.probe(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(addr)));
                finishProbe();
            }
        }, new android.content.IntentFilter(BluetoothDevice.ACTION_UUID));

        try {
            boolean ok = dev.fetchUuidsWithSdp();
            line("fetchUuidsWithSdp=" + ok);
        } catch (Throwable t) {
            line("fetchUuidsWithSdp 失败 " + t);
        }
        handler.postDelayed(this::finishProbe, 15_000);
    }

    private void next() {
        if (idx >= queue.size()) {
            finishProbe();
            return;
        }
        BluetoothGattCharacteristic ch = queue.get(idx++);
        boolean ok = false;
        try {
            ok = gatt.readCharacteristic(ch);
        } catch (Throwable ignored) {
        }
        if (!ok) {
            line("  READ " + ch.getUuid() + " 发起失败");
            next();
        }
    }

    private void finishProbe() {
        handler.removeCallbacksAndMessages(null);
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (Throwable ignored) {
            }
            gatt = null;
        }
        try {
            File dir = getExternalFilesDir(null);
            File f = new File(dir, "probe_" + addr.replace(":", "") + ".txt");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(out.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
            line("saved " + f.getAbsolutePath());
        } catch (Throwable t) {
            line("保存失败: " + t);
        }
        Log.i(TAG, out.toString());
    }

    private void line(String s) {
        Log.i(TAG, s);
        out.append(s).append('\n');
        if (view != null) {
            view.setText(out.toString());
        }
    }

    private static String props(int p) {
        StringBuilder sb = new StringBuilder();
        if ((p & 0x02) != 0) sb.append("READ ");
        if ((p & 0x08) != 0) sb.append("WRITE ");
        if ((p & 0x04) != 0) sb.append("WRITE_NO_RESP ");
        if ((p & 0x10) != 0) sb.append("NOTIFY ");
        if ((p & 0x20) != 0) sb.append("INDICATE ");
        if ((p & 0x01) != 0) sb.append("BROADCAST ");
        if ((p & 0x40) != 0) sb.append("SIGNED ");
        return sb.toString().trim();
    }

    private static String hex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02X ", x));
        }
        return sb.toString().trim();
    }
}
