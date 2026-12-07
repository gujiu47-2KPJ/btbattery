package com.gujiu.btbattery;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/**
 * realme / OPPO / OnePlus 耳机的 "TL" 协议（realme Link 同款）。
 *
 * 通道：标准 SPP（RFCOMM）00001101-0000-1000-8000-00805F9B34FB
 * 帧：  AA <varint len> 00 00 <packet>      len = packet 长度 + 2
 * 包：  <cmd u16 LE> <seq u8> <len u16 LE> <payload>
 * 应答：cmd 最高位置 1，payload[0] 为状态码（0 = 成功）
 * 电量：cmd 0x0106 → payload = <count> (<type> <level|charging<<7>)...  1 左 2 右 3 仓
 */
public final class RealmeBuds {

    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int CMD_BATTERY = 0x0106;

    private RealmeBuds() {
    }

    /** @return {左, 右, 仓}，读不到的为 -1；整体失败返回 null。 */
    public static int[] read(BluetoothDevice dev) {
        return read(dev, SPP);
    }

    /** 在指定 SPP 通道上试 TL 协议（用于探测未知品牌是否复用同一套帧）。 */
    public static int[] read(BluetoothDevice dev, UUID service) {
        final BluetoothSocket[] ref = new BluetoothSocket[1];
        final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);

        // 看门狗：connect() 没有超时，6 秒后强关 socket 让阻塞的调用抛异常返回
        Thread watchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(6000);
                } catch (InterruptedException e) {
                    return;
                }
                if (!finished.get()) {
                    try {
                        BluetoothSocket s = ref[0];
                        if (s != null) {
                            s.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        watchdog.setDaemon(true);
        watchdog.start();

        try {
            BluetoothSocket socket;
            try {
                socket = dev.createRfcommSocketToServiceRecord(service);
                ref[0] = socket;
                socket.connect();
            } catch (Throwable first) {
                try {
                    if (ref[0] != null) {
                        ref[0].close();
                    }
                } catch (Throwable ignored) {
                }
                socket = dev.createInsecureRfcommSocketToServiceRecord(service);
                ref[0] = socket;
                socket.connect();
            }

            OutputStream os = socket.getOutputStream();
            InputStream is = socket.getInputStream();

            os.write(frame(CMD_BATTERY, 1, new byte[0]));
            os.flush();

            byte[] buf = new byte[1024];
            int n = 0;
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                if (n >= 2) {
                    int need = 4 + ((buf[1] & 0xFF) - 2);
                    if (need > 4 && need <= buf.length && n >= need) {
                        return parse(buf, need);
                    }
                }
                int avail = is.available();
                if (avail > 0) {
                    int r = is.read(buf, n, Math.min(Math.min(avail, buf.length - n), 256));
                    if (r > 0) {
                        n += r;
                    }
                } else {
                    Thread.sleep(30);
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            finished.set(true);
            try {
                if (ref[0] != null) {
                    ref[0].close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static int[] parse(byte[] buf, int total) {
        if ((buf[0] & 0xFF) != 0xAA) {
            return null;
        }
        int packetLen = (buf[1] & 0xFF) - 2;
        if (packetLen < 5) {
            return null;
        }
        int base = 4;
        int cmd = (buf[base] & 0xFF) | ((buf[base + 1] & 0xFF) << 8);
        int len = (buf[base + 3] & 0xFF) | ((buf[base + 4] & 0xFF) << 8);
        if ((cmd & 0x7FFF) != CMD_BATTERY || len < 2) {
            return null;
        }
        int status = buf[base + 5] & 0xFF;
        if (status != 0) {
            return null;
        }
        int[] out = {-1, -1, -1};
        int count = buf[base + 6] & 0xFF;
        int pos = base + 7;
        int end = Math.min(base + 5 + len, total);
        for (int i = 0; i < count && pos + 1 < end; i++) {
            int type = buf[pos] & 0xFF;
            int raw = buf[pos + 1] & 0xFF;
            pos += 2;
            if (type >= 1 && type <= 3) {
                out[type - 1] = raw & 0x7F;
            }
        }
        return out;
    }

    /** 供 SPP 探测复用：按 TL 协议组一帧。 */
    static byte[] tlFrame(int cmd, int seq, byte[] payload) {
        return frame(cmd, seq, payload);
    }

    private static byte[] frame(int cmd, int seq, byte[] payload) {
        int packetLen = 5 + payload.length;
        byte[] packet = new byte[packetLen];
        packet[0] = (byte) (cmd & 0xFF);
        packet[1] = (byte) ((cmd >> 8) & 0xFF);
        packet[2] = (byte) seq;
        packet[3] = (byte) (payload.length & 0xFF);
        packet[4] = (byte) ((payload.length >> 8) & 0xFF);
        System.arraycopy(payload, 0, packet, 5, payload.length);

        int len = packetLen + 2;
        byte[] out = new byte[4 + packetLen];
        out[0] = (byte) 0xAA;
        out[1] = (byte) len;
        out[2] = 0;
        out[3] = 0;
        System.arraycopy(packet, 0, out, 4, packetLen);
        return out;
    }

    private static void readFully(InputStream is, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = is.read(buf, off, buf.length - off);
            if (n <= 0) {
                throw new Exception("eof");
            }
            off += n;
        }
    }
}
