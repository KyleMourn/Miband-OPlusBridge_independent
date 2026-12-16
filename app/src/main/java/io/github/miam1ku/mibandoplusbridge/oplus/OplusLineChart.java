// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Time-of-day line chart: x is minutes since midnight, y is the metric value. */
public final class OplusLineChart extends View {
    private static final float MAX_CONNECTED_GAP_MINUTES = 60f;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final List<float[]> points = new ArrayList<>();
    private float minValue;
    private float maxValue;
    private String emptyText = "等待数据同步";
    private int accent = Color.parseColor("#00806b");

    public OplusLineChart(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        line.setStrokeWidth(2f * density);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        dot.setStyle(Paint.Style.FILL);
        grid.setColor(Color.parseColor("#dde5e3"));
        grid.setStrokeWidth(1f);
        grid.setPathEffect(new DashPathEffect(new float[] { 4f * density, 4f * density }, 0f));
        label.setColor(Color.parseColor("#6b7280"));
        label.setTextSize(getResources().getDisplayMetrics().scaledDensity * 11f);
    }

    public void setAccent(int color) {
        accent = color;
        line.setColor(color);
        dot.setColor(color);
        invalidate();
    }

    public void setEmptyText(String text) {
        emptyText = text;
        invalidate();
    }

    public void setData(List<float[]> data) {
        points.clear();
        points.addAll(data);
        points.sort(java.util.Comparator.comparingDouble(point -> point[0]));
        minValue = Float.MAX_VALUE;
        maxValue = -Float.MAX_VALUE;
        for (float[] point : points) {
            minValue = Math.min(minValue, point[1]);
            maxValue = Math.max(maxValue, point[1]);
        }
        if (points.isEmpty()) {
            minValue = 0f;
            maxValue = 0f;
        } else if (maxValue - minValue < 1f) {
            minValue -= 1f;
            maxValue += 1f;
        } else {
            float pad = (maxValue - minValue) * 0.12f;
            minValue -= pad;
            maxValue += pad;
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (int) (152 * density));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float left = 4f * density;
        float right = getWidth() - 32f * density;
        float top = 8f * density;
        float bottom = getHeight() - 22f * density;
        if (points.isEmpty()) {
            canvas.drawText(emptyText, left + 4f * density, (top + bottom) / 2f, label);
            return;
        }
        for (int i = 0; i <= 2; i++) {
            float y = top + (bottom - top) * i / 2f;
            canvas.drawLine(left, y, right, y, grid);
            float value = maxValue - (maxValue - minValue) * i / 2f;
            String text = format(value);
            canvas.drawText(text, right + 4f * density, y + 4f * density, label);
        }
        int[] tickMinutes = { 0, 360, 720, 1080, 1440 };
        for (int tick : tickMinutes) {
            float x = left + (right - left) * tick / 1440f;
            canvas.drawText(String.valueOf(tick / 60), x - (tick == 1440 ? 4f * density : 0f),
                    bottom + 15f * density, label);
        }
        path.reset();
        for (int i = 0; i < points.size(); i++) {
            float[] point = points.get(i);
            float x = left + (right - left) * Math.max(0f, Math.min(1440f, point[0])) / 1440f;
            float y = bottom - (bottom - top) * (point[1] - minValue) / (maxValue - minValue);
            if (i > 0 && connects(points.get(i - 1)[0], point[0])) {
                path.lineTo(x, y);
            } else {
                path.moveTo(x, y);
            }
        }
        canvas.drawPath(path, line);
        for (int i = 0; i < points.size(); i++) {
            float[] point = points.get(i);
            boolean linkedBefore = i > 0 && connects(points.get(i - 1)[0], point[0]);
            boolean linkedAfter = i + 1 < points.size() && connects(point[0], points.get(i + 1)[0]);
            if (points.size() > 160 && (linkedBefore || linkedAfter)) continue;
            float x = left + (right - left) * Math.max(0f, Math.min(1440f, point[0])) / 1440f;
            float y = bottom - (bottom - top) * (point[1] - minValue) / (maxValue - minValue);
            canvas.drawCircle(x, y, 2f * density, dot);
        }
    }

    static boolean connects(float earlier, float later) {
        float gap = later - earlier;
        return gap >= 0f && gap <= MAX_CONNECTED_GAP_MINUTES;
    }

    private static String format(float value) {
        if (value >= 100f) return String.format(Locale.US, "%.0f", value);
        if (value >= 10f) return String.format(Locale.US, "%.0f", value);
        return String.format(Locale.US, "%.1f", value);
    }
}
