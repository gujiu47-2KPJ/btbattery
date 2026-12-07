package com.gujiu.btbattery;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.ParcelUuid;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/**
 * 通用 SPP 探测 —— 给没有公开协议的设备（如 CIYINSO Mars Max 这类 BR/EDR 单模头戴）用。
 *
 * 思路和 BatteryHub 一样：不猜协议，先把设备暴露的 RFCOMM 通道全列出来，
 * 逐个试连、抓原始字节，再照着响应写解析。设备到手时跑 probe() 就有数据。
 */
public final class SppVendor {

    /** 标准音频/HID/串口通道，探测时跳过。 */
    private static final String[] STANDARD = {
            "00001101", "00001102", "00001103", "00001104", "00001105", "00001106",
            "00001107", "00001108", "00001109", "0000110a", "0000110b", "0000110c",
            "0000110d", "0000110e", "0000110f", "00001112", "0000111e", "0000111f",
            "0000112d", "0000112f", "00001203", "00001801", "00001800"
    };

    private SppVendor() {
    }

    static boolean isCandidate(UUID u) {
        String s = u.toString().toLowerCase();
        if (s.length() < 8) {
            return false;
        }
        String head = s.substring(4, 8);
        for (String std : STANDARD) {
            if (std.equals(head)) {
                return false;
            }
        }
        return true;
    }

    /** 在厂商通道上试 realme TL 帧；万一这家也复用同一套，就直接通了。 */
    static int[] readBattery(BluetoothDevice dev) {
        ParcelUuid[] uuids = dev.getUuids();
        if (uuids == null) {
            return null;
        }
        for (ParcelUuid p : uuids) {
            UUID u = p.getUuid();
            if (!isCandidate(u)) {
                continue;
            }
            int[] r = RealmeBuds.read(dev, u);
            if (r != null) {
                return r;
            }
        }
        return null;
    }

    /** 列出全部通道并逐个试连，抓 2 秒内的原始字节。 */
    static String probe(BluetoothDevice dev) {
        StringBuilder sb = new StringBuilder();
        ParcelUuid[] uuids = dev.getUuids();
        if (uuids == null || uuids.length == 0) {
            sb.append("没有缓存的 SDP 记录（需要先 fetchUuidsWithSdp）\n");
            return sb.toString();
        }
        for (ParcelUuid p : uuids) {
            UUID u = p.getUuid();
            boolean vendor = isCandidate(u);
            sb.append(vendor ? "[厂商] " : "[标准] ").append(u).append('\n');
            if (vendor) {
                sb.append("   ").append(tryConnect(dev, u)).append('\n');
            }
        }
        return sb.toString();
    }

    /** 对照实验：判断厂商通道是"纯回显"还是"需要特定帧"。 */
    static String experiment(BluetoothDevice dev) {
        ParcelUuid[] uuids = dev.getUuids();
        if (uuids == null) {
            return "无 SDP 缓存";
        }
        StringBuilder sb = new StringBuilder();
        for (ParcelUuid p : uuids) {
            UUID u = p.getUuid();
            if (!isCandidate(u) || u.toString().startsWith("0000111e")) {
                continue;
            }
            sb.append("== ").append(u).append('\n');
            sb.append("  静默监听: ").append(round(dev, u, null)).append('\n');
            sb.append("  发 01:    ").append(round(dev, u, new byte[]{0x01})).append('\n');
            sb.append("  发 AA55:  ").append(round(dev, u, new byte[]{(byte) 0xAA, 0x55, 0x01, 0x00})).append('\n');
            sb.append("  发 TL帧:  ").append(round(dev, u, RealmeBuds.tlFrame(0x0106, 1, new byte[0]))).append('\n');
        }
        return sb.toString();
    }

    private static String round(BluetoothDevice dev, UUID u, byte[] send) {
        BluetoothSocket socket = null;
        try {
            socket = dev.createInsecureRfcommSocketToServiceRecord(u);
            socket.connect();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            if (send != null) {
                out.write(send);
                out.flush();
            }
            byte[] buf = new byte[256];
            int n = 0;
            long end = System.currentTimeMillis() + 1500;
            while (System.currentTimeMillis() < end && n < buf.length) {
                int avail = in.available();
                if (avail > 0) {
                    int r = in.read(buf, n, Math.min(avail, buf.length - n));
                    if (r > 0) {
                        n += r;
                    }
                } else {
                    Thread.sleep(30);
                }
            }
            if (n == 0) {
                return "无数据";
            }
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < n; i++) {
                hex.append(String.format("%02X ", buf[i]));
            }
            return n + " 字节: " + hex;
        } catch (Throwable t) {
            return "失败 " + t.getClass().getSimpleName();
        } finally {
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String tryConnect(BluetoothDevice dev, UUID u) {
        BluetoothSocket socket = null;
        try {
            socket = dev.createInsecureRfcommSocketToServiceRecord(u);
            socket.connect();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            out.write(RealmeBuds.tlFrame(0x0106, 1, new byte[0]));
            out.flush();

            byte[] buf = new byte[256];
            int n = 0;
            long end = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < end && n < buf.length) {
                int avail = in.available();
                if (avail > 0) {
                    int r = in.read(buf, n, Math.min(avail, buf.length - n));
                    if (r > 0) {
                        n += r;
                    }
                } else {
                    Thread.sleep(30);
                }
            }
            if (n == 0) {
                return "连上，2 秒内无数据";
            }
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < n; i++) {
                hex.append(String.format("%02X ", buf[i]));
            }
            return "连上，收到 " + n + " 字节: " + hex;
        } catch (Throwable t) {
            return "连接失败: " + t.getClass().getSimpleName();
        } finally {
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
