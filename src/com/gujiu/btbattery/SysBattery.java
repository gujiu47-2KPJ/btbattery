package com.gujiu.btbattery;

import android.bluetooth.BluetoothDevice;

import java.lang.reflect.Method;

/**
 * 系统缓存的电量：BluetoothDevice.getBatteryLevel()（Android 13+ 的非公开接口，用反射调）。
 *
 * 系统在设备连上时会把 HFP/BAS 拿到的电量存起来，这里直接读缓存 —— 零 I/O、毫秒级。
 * 代价是：系统没读到的设备会返回 -1（例如 realme 耳机拒绝系统 GATT 连接）。
 */
public final class SysBattery {

    private static Method method;
    private static boolean looked;

    private SysBattery() {
    }

    static int read(BluetoothDevice dev) {
        if (!looked) {
            looked = true;
            try {
                method = BluetoothDevice.class.getMethod("getBatteryLevel");
                method.setAccessible(true);
            } catch (Throwable ignored) {
                method = null;
            }
        }
        if (method == null) {
            return -1;
        }
        try {
            Object v = method.invoke(dev);
            if (v instanceof Integer) {
                int level = (Integer) v;
                return (level >= 0 && level <= 100) ? level : -1;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }
}
