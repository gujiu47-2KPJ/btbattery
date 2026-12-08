package com.gujiu.btbattery;

import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地歌词（.lrc）。
 *
 * 系统没有公开的歌词接口，各家音乐 App 也不共享，所以这里走最稳的一条路：
 * 按「歌名」去几个固定目录找同名 .lrc，解析 [mm:ss.xx] 时间轴，按播放进度高亮当前行。
 *
 * 支持目录（任一命中即可）：
 *   /sdcard/Music/lyrics/歌名.lrc
 *   /sdcard/Download/歌名.lrc
 *   /sdcard/Android/data/com.gujiu.btbattery/files/lyrics/歌名.lrc
 */
public final class Lyrics {

    private static java.io.File appDir;

    private static String loadedFor = "";
    private static long lastTry;
    private static final List<Line> LINES = new ArrayList<>();

    private Lyrics() {
    }

    /** 由 BatteryService 在启动时注入，用于拿到应用专属外部目录 */
    static void init(android.content.Context ctx) {
        try {
            appDir = ctx.getExternalFilesDir("lyrics");
            if (appDir != null && !appDir.exists()) {
                appDir.mkdirs();
            }
        } catch (Throwable ignored) {
        }
    }

    static final class Line {
        long time;
        String text;
    }

    /** 换歌时重新加载；返回是否有歌词 */
    static boolean load(String title) {
        if (title == null) {
            title = "";
        }
        long now = System.currentTimeMillis();
        if (title.equals(loadedFor)) {
            // 命中缓存：有歌词直接返回；没歌词的每 5 秒重试一次，
            // 否则用户后来放进来的 .lrc 永远不会被读到
            if (!LINES.isEmpty()) {
                return true;
            }
            if (now - lastTry < 5000) {
                return false;
            }
        }
        loadedFor = title;
        lastTry = now;
        LINES.clear();
        if (title.isEmpty()) {
            return false;
        }
        File f = find(title);
        if (f == null) {
            return false;
        }
        parse(f);
        return !LINES.isEmpty();
    }

    /** 按进度取当前行；没有歌词返回 null */
    static String current(long positionMs) {
        if (LINES.isEmpty()) {
            return null;
        }
        String cur = null;
        for (Line l : LINES) {
            if (l.time <= positionMs) {
                cur = l.text;
            } else {
                break;
            }
        }
        if (cur == null) {
            cur = LINES.get(0).text;
        }
        return cur;
    }

    /** 当前行的下一行，做「双行显示」用 */
    static String next(long positionMs) {
        if (LINES.isEmpty()) {
            return null;
        }
        for (int i = 0; i < LINES.size(); i++) {
            if (LINES.get(i).time > positionMs) {
                return LINES.get(i).text;
            }
        }
        return null;
    }

    private static File find(String title) {
        String safe = title.replace('/', '_').replace('\\', '_').trim();
        File[] dirs = new File[]{
                appDir,
                new File(Environment.getExternalStorageDirectory(), "Music/lyrics"),
                new File(Environment.getExternalStorageDirectory(), "Download"),
        };
        for (File d : dirs) {
            if (d == null) {
                continue;
            }
            File f = new File(d, safe + ".lrc");
            if (f.exists() && f.length() > 0) {
                return f;
            }
        }
        return null;
    }

    private static void parse(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int close = line.indexOf(']');
                if (!line.startsWith("[") || close < 0) {
                    continue;
                }
                String tag = line.substring(1, close);
                if (tag.length() < 5 || tag.indexOf(':') < 0) {
                    continue;
                }
                long ms = toMs(tag);
                if (ms < 0) {
                    continue;
                }
                String text = line.substring(close + 1).trim();
                if (text.isEmpty()) {
                    continue;
                }
                Line l = new Line();
                l.time = ms;
                l.text = text;
                LINES.add(l);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** "01:23.45" -> 83450 */
    private static long toMs(String tag) {
        try {
            int c = tag.indexOf(':');
            int min = Integer.parseInt(tag.substring(0, c).trim());
            String rest = tag.substring(c + 1).trim();
            double sec = Double.parseDouble(rest);
            return (long) (min * 60000 + sec * 1000);
        } catch (Throwable t) {
            return -1;
        }
    }
}
