// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import java.util.List;

/** Small bar chart drawn by hand: values, day labels, one accent colour. */
public final class OplusBarChart extends View {

    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float[] values = new float[0];
    private String[] labels = new String[0];
    private List<String> valueLabels = List.of();
    private boolean[] present = new boolean[0];
    private String empty = "等待更多数据";

    public OplusBarChart(Context context) {
        this(context, null);
    }

    public OplusBarChart(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        bar.setColor(Color.parseColor("#00806b"));
        label.setColor(Color.parseColor("#6b7280"));
        label.setTextSize(10 * density);
        label.setTextAlign(Paint.Align.CENTER);
        value.setColor(Color.parseColor("#111827"));
        value.setTextSize(11 * density);
        value.setTextAlign(Paint.Align.CENTER);
    }

    public void setData(List<Float> data, List<String> captions, String emptyText) {
        setData(data, captions, emptyText, List.of());
    }

    public void setData(List<Float> data, List<String> captions, String emptyText, List<String> valueLabels) {
        this.valueLabels = List.copyOf(valueLabels);
        values = new float[data.size()];
        present = new boolean[data.size()];
        for (int i = 0; i < values.length; i++) values[i] = data.get(i);
        for (int i = 0; i < present.length; i++) present[i] = i >= this.valueLabels.size() || !"—".equals(this.valueLabels.get(i));
        labels = captions.toArray(new String[0]);
        if (emptyText != null) empty = emptyText;
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = (int) (getResources().getDisplayMetrics().density * 132);
        setMeasuredDimension(width, resolveSize(height, heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float density = getResources().getDisplayMetrics().density;
        if (values.length == 0) {
            canvas.drawText(empty, getWidth() / 2f, getHeight() / 2f, label);
            return;
        }
        float max = 1f;
        for (int i = 0; i < values.length; i++) {
            if (present[i]) max = Math.max(max, values[i]);
        }
        float top = 18 * density;
        float bottom = getHeight() - 20 * density;
        float slot = getWidth() / (float) values.length;
        float barWidth = Math.min(28 * density, slot * 0.55f);
        for (int i = 0; i < values.length; i++) {
            float center = slot * i + slot / 2f;
            if (!present[i]) {
                canvas.drawText(valueLabels.get(i), center, bottom - 4 * density, value);
                if (i < labels.length) canvas.drawText(labels[i], center, getHeight() - 6 * density, label);
                continue;
            }
            float height = (bottom - top) * (values[i] / max);
            RectF rect = new RectF(center - barWidth / 2f, bottom - height, center + barWidth / 2f, bottom);
            canvas.drawRoundRect(rect, barWidth / 3f, barWidth / 3f, bar);
            String text = i < valueLabels.size() ? valueLabels.get(i) : shortValue(values[i]);
            canvas.drawText(text, center, bottom - height - 4 * density, value);
            if (i < labels.length) canvas.drawText(labels[i], center, getHeight() - 6 * density, label);
        }
    }

    private String shortValue(float value) {
        if (value >= 10_000) return String.valueOf(Math.round(value / 1000f)) + "k";
        return String.valueOf(Math.round(value));
    }
}
