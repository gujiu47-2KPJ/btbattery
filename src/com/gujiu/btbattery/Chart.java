package com.gujiu.btbattery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 电量历史折线图（纯 Canvas 手绘，不引第三方库）。
 *
 * X 轴是时间，Y 轴是 0-100%。多条线各用各的颜色，点就是每次采到的样本。
 * 刚装上没数据时画一句提示，不画空网格。
 */
public class Chart extends View {

    static final class Series {
        String name;
        int color;
        List<long[]> pts = new ArrayList<>();
    }

    private final List<Series> data = new ArrayList<>();
    private long windowMs = 6 * 3600_000L;

    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axis = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF plot = new RectF();

    public Chart(Context ctx) {
        super(ctx);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(dp(1));
        grid.setColor(isDark() ? 0xFF2A2E33 : 0xFFEFF1F4);

        axis.setStyle(Paint.Style.STROKE);
        axis.setStrokeWidth(dp(1));
        axis.setColor(isDark() ? 0xFF3A3F45 : 0xFFE3E6EA);

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(2));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);

        dot.setStyle(Paint.Style.FILL);

        text.setColor(0xFF9AA0A6);
        text.setTextSize(dp(10));
    }

    void setData(List<Series> list, long windowMs) {
        data.clear();
        if (list != null) {
            data.addAll(list);
        }
        this.windowMs = windowMs;
        invalidate();
    }

    private boolean isDark() {
        return (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onDraw(Canvas c) {
        // 主题可能在运行中切（深色/浅色），每次绘制重新取网格色
        grid.setColor(isDark() ? 0xFF2A2E33 : 0xFFEFF1F4);
        axis.setColor(isDark() ? 0xFF3A3F45 : 0xFFE3E6EA);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float left = dp(30);
        float right = w - dp(8);
        float top = dp(8);
        float bottom = h - dp(20);
        plot.set(left, top, right, bottom);

        long now = System.currentTimeMillis();
        long earliest = now;
        boolean any = false;
        for (Series s : data) {
            if (!s.pts.isEmpty()) {
                any = true;
                earliest = Math.min(earliest, s.pts.get(0)[0]);
            }
        }
        // 数据太少时别让曲线挤在最右边一小截：至少按 30 分钟铺满
        long span = Math.max(30 * 60_000L, Math.min(windowMs, now - earliest));
        if (!any) {
            span = windowMs;
        }
        long from = now - span;

        // 横向网格 + 百分比刻度
        for (int i = 0; i <= 4; i++) {
            float y = bottom - (bottom - top) * i / 4f;
            c.drawLine(left, y, right, y, i == 0 ? axis : grid);
            String label = String.valueOf(i * 25);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText(label, left - dp(6), y + dp(3.5f), text);
        }

        if (!any) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(dp(12));
            text.setColor(0xFF9AA0A6);
            c.drawText("还没有足够的数据", (left + right) / 2, (top + bottom) / 2 - dp(4), text);
            text.setTextSize(dp(10));
            c.drawText("继续用几分钟就会出曲线", (left + right) / 2, (top + bottom) / 2 + dp(14), text);
            text.setTextSize(dp(10));
            return;
        }

        // 时间刻度：左端 / 中间 / 现在
        text.setColor(0xFF9AA0A6);
        text.setTextSize(dp(10));
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(ago(span), left, h - dp(4), text);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText(ago(span / 2), (left + right) / 2, h - dp(4), text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText("现在", right, h - dp(4), text);

        for (Series s : data) {
            if (s.pts.isEmpty()) {
                continue;
            }
            path.reset();
            boolean started = false;
            float lastX = left;
            float lastY = bottom;
            for (long[] p : s.pts) {
                float x = left + (right - left) * (p[0] - from) / (float) span;
                if (x < left) {
                    x = left;
                }
                if (x > right) {
                    x = right;
                }
                float y = bottom - (bottom - top) * Math.max(0, Math.min(100, p[1])) / 100f;
                if (!started) {
                    path.moveTo(x, y);
                    started = true;
                } else {
                    path.lineTo(x, y);
                }
                lastX = x;
                lastY = y;
            }
            line.setColor(s.color);
            c.drawPath(path, line);

            // 采样点小圆 + 最新点加粗
            dot.setColor(s.color);
            for (long[] p : s.pts) {
                float x = left + (right - left) * (p[0] - from) / (float) span;
                if (x < left - dp(1) || x > right + dp(1)) {
                    continue;
                }
                float y = bottom - (bottom - top) * Math.max(0, Math.min(100, p[1])) / 100f;
                c.drawCircle(x, y, dp(1.6f), dot);
            }
            c.drawCircle(lastX, lastY, dp(3.2f), dot);
        }
    }

    /** "6 小时前" / "30 分钟前" 这种，只给 X 轴用 */
    private String ago(long ms) {
        long min = ms / 60_000L;
        if (min >= 60) {
            long h = min / 60;
            return "-" + h + "h";
        }
        return "-" + Math.max(1, min) + "min";
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
