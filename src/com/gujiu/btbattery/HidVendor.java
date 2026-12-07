package com.gujiu.btbattery;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 第二条路（私有协议兜底）：通过 BLE HID 的 Feature Report 通道直接问设备。
 *
 * 为什么可行：BLE HID 服务 0x1812 里的 Report 特征（0x2A4E）等价于 Windows 的
 * HidD_SetFeature / HidD_GetFeature —— 写它就是 Set_Report(Feature)，读它就是 Get_Report(Feature)。
 * 所以 Windows 上那些逆向出来的帧，可以原样搬过来。
 *
 * 英菲克 IN9（来自 MRXie-zf/InphicBatteryTray-IN9，MIT，逆向自原厂 INPHIC HUB）：
 *   通道   Feature Report，报告 ID 0x0C，帧长 33 字节
 *   握手   0C 01 F0 00 <seq> 01 01 FF        （只写，不读）
 *   查询   0C 01 20 00 <seq> 00 00           （写 → 等 10ms → 读回 33 字节）
 *   响应   buf[2]==0x20 回显；buf[6]!=0 有效；buf[0x12]=电量%；buf[0x13]=1 放电 / 2 充电
 *
 * 狼蛛 AULA：官方软件读电量走的是系统标准电池服务（见 FaizAsta/Aula-F75-software 的
 * bluetoothBattery()），没有私有协议 —— 所以它走第一条路（0x180F）就够了，
 * 这里保留 probe() 用于验证它的 HID 布局。
 */
public final class HidVendor {

    private static final UUID HID_SERVICE = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT_MAP = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT_FEATURE = UUID.fromString("00002a4e-0000-1000-8000-00805f9b34fb");
    private static final UUID REPORT_REFERENCE = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb");

    private static final int REPORT_ID = 0x0C;
    private static final int FRAME_LEN = 33;
    private static final int CMD_HANDSHAKE = 0xF0;
    private static final int CMD_INFO = 0x20;
    private static final int LEVEL_OFFSET = 0x12;

    private HidVendor() {
    }

    static boolean isInphic(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase();
        return n.contains("inphic") || n.contains("英菲克") || n.contains("in9") || n.contains("in09");
    }

    /** 英菲克 IN9 电量；失败返回 -1。 */
    static int readInphic(Context ctx, BluetoothDevice dev) {
        Link link = new Link(ctx, dev);
        try {
            if (!link.open()) {
                return -1;
            }
            BluetoothGattCharacteristic ch = link.findFeatureReport(REPORT_ID);
            if (ch == null) {
                return -1;
            }
            link.write(ch, frame(CMD_HANDSHAKE, 1, 1, 1, true));
            sleep(15);
            for (int i = 0; i < 3; i++) {
                if (!link.write(ch, frame(CMD_INFO, 1, 0, 0, false))) {
                    continue;
                }
                sleep(15);
                byte[] raw = link.read(ch);
                if (raw == null || raw.length <= LEVEL_OFFSET) {
                    continue;
                }
                if ((raw[2] & 0xFF) != CMD_INFO || raw[6] == 0) {
                    continue;
                }
                int level = raw[LEVEL_OFFSET] & 0xFF;
                if (level >= 0 && level <= 100) {
                    return level;
                }
            }
            return -1;
        } catch (Throwable t) {
            return -1;
        } finally {
            link.close();
        }
    }

    /** 把设备的 HID 布局 dump 出来，设备到手时用来核对报告 ID。 */
    static String probe(Context ctx, BluetoothDevice dev) {
        Link link = new Link(ctx, dev);
        StringBuilder sb = new StringBuilder();
        try {
            if (!link.open()) {
                return "连接失败";
            }
            BluetoothGattService svc = link.gatt.getService(HID_SERVICE);
            if (svc == null) {
                return "没有 0x1812 HID 服务";
            }
            for (BluetoothGattCharacteristic c : svc.getCharacteristics()) {
                sb.append("char ").append(c.getUuid()).append(" props=").append(c.getProperties());
                BluetoothGattDescriptor d = c.getDescriptor(REPORT_REFERENCE);
                if (d != null) {
                    byte[] v = link.readDescriptor(d);
                    if (v != null && v.length >= 2) {
                        sb.append(" reportId=").append(v[0] & 0xFF).append(" type=").append(v[1] & 0xFF);
                    }
                }
                sb.append('\n');
            }
            BluetoothGattCharacteristic map = svc.getCharacteristic(REPORT_MAP);
            if (map != null) {
                byte[] m = link.read(map);
                if (m != null) {
                    sb.append("report map ").append(m.length).append(" bytes: ");
                    for (byte b : m) {
                        sb.append(String.format("%02X ", b));
                    }
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "probe 异常: " + t;
        } finally {
            link.close();
        }
    }

    private static byte[] frame(int cmd, int sel, int p1, int p2, boolean tail) {
        byte[] b = new byte[FRAME_LEN];
        b[0] = (byte) REPORT_ID;
        b[1] = (byte) sel;
        b[2] = (byte) cmd;
        b[3] = 0x00;
        b[4] = (byte) (SEQ++ & 0xFF);
        b[5] = (byte) p1;
        b[6] = (byte) p2;
        if (tail) {
            b[7] = (byte) 0xFF;
        }
        return b;
    }

    private static int SEQ = 1;

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** 一次连接的同步封装：每个 GATT 操作都等回调。 */
    private static final class Link extends BluetoothGattCallback {
        final Context ctx;
        final BluetoothDevice dev;
        BluetoothGatt gatt;
        private CountDownLatch latch;
        private byte[] lastValue;
        private boolean lastOk;

        Link(Context ctx, BluetoothDevice dev) {
            this.ctx = ctx;
            this.dev = dev;
        }

        boolean open() {
            latch = new CountDownLatch(1);
            gatt = dev.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null || !await(8)) {
                return false;
            }
            latch = new CountDownLatch(1);
            gatt.discoverServices();
            return await(8);
        }

        void close() {
            try {
                if (gatt != null) {
                    gatt.disconnect();
                    gatt.close();
                }
            } catch (Throwable ignored) {
            }
            gatt = null;
        }

        private boolean await(int sec) {
            try {
                return latch.await(sec, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return false;
            }
        }

        BluetoothGattCharacteristic findFeatureReport(int reportId) {
            BluetoothGattService svc = gatt.getService(HID_SERVICE);
            if (svc == null) {
                return null;
            }
            BluetoothGattCharacteristic fallback = null;
            for (BluetoothGattCharacteristic c : svc.getCharacteristics()) {
                if (!c.getUuid().equals(REPORT_FEATURE)) {
                    continue;
                }
                if (fallback == null) {
                    fallback = c;
                }
                BluetoothGattDescriptor d = c.getDescriptor(REPORT_REFERENCE);
                if (d != null) {
                    byte[] v = readDescriptor(d);
                    if (v != null && v.length >= 1 && (v[0] & 0xFF) == reportId) {
                        return c;
                    }
                }
            }
            return fallback;
        }

        @SuppressWarnings("deprecation")
        boolean write(BluetoothGattCharacteristic ch, byte[] value) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    int rc = gatt.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                    return rc == 0;
                }
                ch.setValue(value);
                return gatt.writeCharacteristic(ch);
            } catch (Throwable ignored) {
                return false;
            }
        }

        byte[] read(BluetoothGattCharacteristic ch) {
            lastValue = null;
            latch = new CountDownLatch(1);
            try {
                if (!gatt.readCharacteristic(ch)) {
                    return null;
                }
            } catch (Throwable t) {
                return null;
            }
            if (!await(5)) {
                return null;
            }
            return lastValue;
        }

        byte[] readDescriptor(BluetoothGattDescriptor d) {
            lastValue = null;
            latch = new CountDownLatch(1);
            try {
                if (!gatt.readDescriptor(d)) {
                    return null;
                }
            } catch (Throwable t) {
                return null;
            }
            if (!await(5)) {
                return null;
            }
            return lastValue;
        }

        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                release();
            } else {
                release();
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            release();
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            lastValue = ch.getValue();
            lastOk = status == BluetoothGatt.GATT_SUCCESS;
            release();
        }

        @Override
        public void onDescriptorRead(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            lastValue = d.getValue();
            lastOk = status == BluetoothGatt.GATT_SUCCESS;
            release();
        }

        private void release() {
            if (latch != null) {
                latch.countDown();
            }
        }
    }
}
