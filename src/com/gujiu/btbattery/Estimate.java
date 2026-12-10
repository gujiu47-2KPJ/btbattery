package com.gujiu.btbattery;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 剩余使用时间估算。
 *
 * 记下每台设备的电量变化，用最近一段时间的平均放电速率倒推还能撑多久。
 * 样本点很少（电量是整数百分比，几分钟才掉 1%），所以窗口要拉长，
 * 只靠「首尾两点」算速率，比线性回归稳，也不会被一次抖动带偏。
 */
final class Estimate {

    /** 只看最近 6 小时，再久的数据参考价值不大 */
    private static final long WINDOW_MS = 6 * 3600_000L;
    /** 至少要有 5 分钟的跨度，否则百分比精度不够，算出来会离谱 */
    private static final long MIN_SPAN_MS = 5 * 60_000L;
    /** 同电量重复上报的最小间隔 */
    private static final long SAME_LEVEL_GAP_MS = 6 * 60_000L;
    /** 两次记录之间的最小间隔，防止扫描频繁时把队列塞满 */
    private static final long MIN_GAP_MS = 40_000L;
    private static final int MAX_SAMPLES = 240;

    private static final String PREF = "estimate";
    private static final String KEY = "hist";

    private static final class Sample {
        final long at;
        final int level;

        Sample(long at, int level) {
            this.at = at;
            this.level = level;
        }
    }

    private static final Map<String, ArrayDeque<Sample>> HIST = new HashMap<>();
    private static boolean loaded;

    private Estimate() {
    }

    /** 每次扫描到新电量时喂进来（同一地址重复喂没关系，内部会去重） */
    static synchronized void feed(Context ctx, String addr, int level) {
        if (addr == null || level < 0 || level > 100) {
            return;
        }
        load(ctx);
        ArrayDeque<Sample> q = HIST.get(addr);
        if (q == null) {
            q = new ArrayDeque<>();
            HIST.put(addr, q);
        }
        long now = System.currentTimeMillis();
        Sample last = q.peekLast();
        // 断连一段时间（放回充电仓）后重新连上，中间的落差不是"使用耗电"，历史作废
        if (last != null && now - last.at > 30 * 60_000L) {
            q.clear();
            last = null;
        }
        if (last != null) {
            long gap = now - last.at;
            if (last.level == level && gap < SAME_LEVEL_GAP_MS) {
                return;
            }
            if (gap < MIN_GAP_MS) {
                return;
            }
        }
        q.addLast(new Sample(now, level));
        while (q.size() > MAX_SAMPLES) {
            q.removeFirst();
        }
        while (!q.isEmpty() && now - q.peekFirst().at > WINDOW_MS) {
            q.removeFirst();
        }
        save(ctx);
    }

    /** 放电速率：% / 小时。正数=在掉电，负数=在充电。样本不够返回 null */
    static synchronized Float rate(Context ctx, String addr) {
        load(ctx);
        ArrayDeque<Sample> q = HIST.get(addr);
        if (q == null || q.size() < 2) {
            return null;
        }
        Sample first = q.peekFirst();
        Sample last = q.peekLast();
        long span = last.at - first.at;
        if (span < MIN_SPAN_MS) {
            return null;
        }
        float drop = first.level - last.level;
        return drop * 3600_000f / span;
    }

    /** 折线图用：返回 [时间戳, 电量] 的点序列，按时间正序 */
    static synchronized List<long[]> history(Context ctx, String addr) {
        load(ctx);
        List<long[]> out = new ArrayList<>();
        ArrayDeque<Sample> q = HIST.get(addr);
        if (q != null) {
            for (Sample s : q) {
                out.add(new long[]{s.at, s.level});
            }
        }
        return out;
    }

    /** "预计可用 4 小时 20 分" / "充电中"；算不出来返回空串 */    static String remainText(Context ctx, String addr, int level) {
        Float r = rate(ctx, addr);
        if (r == null) {
            return "";
        }
        if (r <= -0.2f) {
            return "充电中";
        }
        // 掉得太慢，按小时算出来是几百小时，说"很久"更诚实
        if (r < 0.4f) {
            return "预计可用 3 天以上";
        }
        float hours = level / r;
        if (hours > 72f) {
            return "预计可用 3 天以上";
        }
        return "预计可用 " + duration(hours);
    }

    /** "耗电 8.2%/小时"；算不出来返回空串 */
    static String rateText(Context ctx, String addr, int level) {
        Float r = rate(ctx, addr);
        if (r == null) {
            return "";
        }
        if (r <= -0.2f) {
            return "充电中";
        }
        if (r < 0.4f) {
            return "几乎不掉电";
        }
        String v = r >= 10f ? String.valueOf(Math.round(r)) : String.format("%.1f", r);
        return "耗电 " + v + "%/小时";
    }

    /** 通知栏用的极简版，本身就能接在电量后面读："约 4 小时 20 分" / "充电中" */
    static String shortRemain(Context ctx, String addr, int level) {
        Float r = rate(ctx, addr);
        if (r == null) {
            return "";
        }
        if (r <= -0.2f) {
            return "充电中";
        }
        if (r < 0.4f) {
            return "";
        }
        float hours = level / r;
        if (hours > 72f) {
            return "约 3 天+";
        }
        int total = Math.max(1, Math.round(hours * 60f));
        int h = total / 60;
        int m = total % 60;
        if (h <= 0) {
            return "约 " + m + " 分";
        }
        if (m == 0) {
            return "约 " + h + " 小时";
        }
        return "约 " + h + " 小时 " + m + " 分";
    }

    private static String duration(float hours) {
        int total = Math.max(1, Math.round(hours * 60f));
        int h = total / 60;
        int m = total % 60;
        if (h <= 0) {
            return m + " 分钟";
        }
        if (m == 0) {
            return h + " 小时";
        }
        return h + " 小时 " + m + " 分";
    }

    // ------------------------------------------------------------ 持久化

    private static void load(Context ctx) {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String all = sp.getString(KEY, "");
            if (all == null || all.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            for (String block : all.split("\\|")) {
                // addr,at:lvl;at:lvl;...
                int comma = block.indexOf(',');
                if (comma <= 0) {
                    continue;
                }
                String addr = block.substring(0, comma);
                ArrayDeque<Sample> q = new ArrayDeque<>();
                for (String s : block.substring(comma + 1).split(";")) {
                    int c = s.indexOf(':');
                    if (c <= 0) {
                        continue;
                    }
                    try {
                        long at = Long.parseLong(s.substring(0, c));
                        int lvl = Integer.parseInt(s.substring(c + 1));
                        if (now - at <= WINDOW_MS) {
                            q.addLast(new Sample(at, lvl));
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!q.isEmpty()) {
                    HIST.put(addr, q);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void save(Context ctx) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, ArrayDeque<Sample>> e : HIST.entrySet()) {
                if (sb.length() > 0) {
                    sb.append('|');
                }
                sb.append(e.getKey()).append(',');
                boolean first = true;
                for (Sample s : e.getValue()) {
                    if (!first) {
                        sb.append(';');
                    }
                    first = false;
                    sb.append(s.at).append(':').append(s.level);
                }
            }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY, sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }
}
