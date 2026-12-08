package com.gujiu.btbattery;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 假冒 HFP AG（Audio Gateway），从耳机嘴里套电量。
 *
 * 背景：CIYINSO Mars Max 是 BR/EDR 单模，没有 LE、没有 GATT、厂商 SPP 是回显口。
 * 但 Windows 能显示它的电量 —— Windows 的蓝牙栈通过 HFP 拿到了电平并存成设备属性。
 * 走的是苹果私有扩展：
 *
 *   HF(耳机) → AG(我们):  AT+XAPL=<vendor>-<product>-<ver>,<features>
 *   AG(我们) → HF:        +XAPL=iPhone,7
 *   HF(耳机) → AG(我们):  AT+IPHONEACCEV=1,1,<0..9>      ← 电量，0..9 对应 10%..100%
 *
 * 所以只要连到它的 HFP AG 通道（0x111E），把 AT 指令按规范应答，耳机就会主动报电量。
 * 这条连接是独立于系统那一路的，不影响正在播放的音频。
 */
public final class HfpAg {

    private static final UUID AG = UUID.fromString("0000111e-0000-1000-8000-00805f9b34fb");

    private HfpAg() {
    }

    /** @return 电量百分比；读不到返回 -1。log 里记录完整 AT 交互。 */
    static int read(BluetoothDevice dev, StringBuilder log) {
        BluetoothSocket socket = null;
        try {
            socket = dev.createInsecureRfcommSocketToServiceRecord(AG);
            socket.connect();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            StringBuilder line = new StringBuilder();
            byte[] buf = new byte[256];
            long deadline = System.currentTimeMillis() + 15_000;
            int level = -1;

            while (System.currentTimeMillis() < deadline) {
                int avail = in.available();
                if (avail <= 0) {
                    Thread.sleep(30);
                    continue;
                }
                int n = in.read(buf, 0, Math.min(avail, buf.length));
                if (n <= 0) {
                    continue;
                }
                for (int i = 0; i < n; i++) {
                    char c = (char) (buf[i] & 0xFF);
                    if (c == '\r' || c == '\n') {
                        if (line.length() > 0) {
                            String cmd = line.toString().trim();
                            line.setLength(0);
                            if (log != null) {
                                log.append("<< ").append(cmd).append('\n');
                            }
                            int got = handle(cmd, out, log);
                            if (got >= 0) {
                                level = got;
                                deadline = Math.min(deadline, System.currentTimeMillis() + 500);
                            }
                        }
                    } else if (line.length() < 200) {
                        line.append(c);
                    }
                }
            }
            return level;
        } catch (Throwable t) {
            if (log != null) {
                log.append("异常: ").append(t).append('\n');
            }
            return -1;
        } finally {
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 处理一条 AT 指令，返回解析到的电量（没有则 -1）。 */
    private static int handle(String cmd, OutputStream out, StringBuilder log) throws Exception {
        String up = cmd.toUpperCase();

        if (up.startsWith("AT+IPHONEACCEV")) {
            return parseAccev(cmd, log);
        }
        if (up.startsWith("AT+XAPL")) {
            // 假装自己是 iPhone，这是耳机肯吐电量的前提
            reply(out, log, "+XAPL=iPhone,7");
            return -1;
        }
        if (up.startsWith("AT+BRSF")) {
            reply(out, log, "+BRSF: 1023");
            return -1;
        }
        if (up.startsWith("AT+CIND=?")) {
            reply(out, log, "+CIND: (\"service\",(0-1)),(\"call\",(0-1)),(\"callsetup\",(0-3)),"
                    + "(\"battchg\",(0-5)),(\"signal\",(0-5)),(\"roam\",(0-1))");
            return -1;
        }
        if (up.startsWith("AT+CIND?")) {
            reply(out, log, "+CIND: 1,0,0,5,5,0");
            return -1;
        }
        if (up.startsWith("AT+CHLD=?")) {
            reply(out, log, "+CHLD: (0,1,2,3)");
            return -1;
        }
        if (up.startsWith("AT+CLIP")) {
            reply(out, log, "+CLIP: 1");
            return -1;
        }
        if (up.startsWith("AT+CMER") || up.startsWith("AT+CHLD") || up.startsWith("AT+VGS")
                || up.startsWith("AT+VGM") || up.startsWith("AT+NREC") || up.startsWith("AT+BIA")
                || up.startsWith("AT+CMEE") || up.startsWith("AT+COPS") || up.startsWith("AT+CLCC")) {
            reply(out, log, null);
            return -1;
        }
        if (up.startsWith("AT")) {
            reply(out, log, null);
        }
        return -1;
    }

    private static void reply(OutputStream out, StringBuilder log, String body) throws Exception {
        StringBuilder sb = new StringBuilder();
        if (body != null) {
            sb.append("\r\n").append(body).append("\r\n");
        }
        sb.append("\r\nOK\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (log != null) {
            log.append(">> ").append(body == null ? "OK" : body + " / OK").append('\n');
        }
    }

    /** AT+IPHONEACCEV=1,1,3 → 键 1 是电量档位 0..9，映射到 10%..100%。 */
    private static int parseAccev(String cmd, StringBuilder log) {
        try {
            int eq = cmd.indexOf('=');
            if (eq < 0) {
                return -1;
            }
            String[] parts = cmd.substring(eq + 1).split(",");
            if (parts.length < 3) {
                return -1;
            }
            int pairs = Integer.parseInt(parts[0].trim());
            for (int i = 0; i < pairs && 1 + i * 2 + 1 < parts.length; i++) {
                int key = Integer.parseInt(parts[1 + i * 2].trim());
                int val = Integer.parseInt(parts[2 + i * 2].trim());
                if (key == 1) {
                    int pct = (val + 1) * 10;
                    if (pct > 100) {
                        pct = 100;
                    }
                    if (log != null) {
                        log.append("电量档位=").append(val).append(" → ").append(pct).append("%\n");
                    }
                    return pct;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }
}
