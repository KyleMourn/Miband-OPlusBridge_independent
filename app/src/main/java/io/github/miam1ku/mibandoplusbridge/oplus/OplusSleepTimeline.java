// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.oplus;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import io.github.miam1ku.mibandoplusbridge.hook.OHealthSleepPlan;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Draws one night of sleep stages as a single horizontal bar with wake and fall-asleep times. */
public final class OplusSleepTimeline extends View {

    private static final int DEEP = Color.parseColor("#0b5563");
    private static final int REM = Color.parseColor("#7ec8c9");
    private static final int LIGHT = Color.parseColor("#38a3a5");
    private static final int AWAKE = Color.parseColor("#e0b04a");
    private static final int UNSTAGED = Color.parseColor("#c2cbc9");

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private List<OHealthSleepPlan.Segment> segments = new ArrayList<>();
    private long fromMs;
    private long toMs;
    private String startText = "";
    private String endText = "";

    public OplusSleepTimeline(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        track.setColor(Color.parseColor("#eef2f1"));
        label.setColor(Color.parseColor("#6b7280"));
        label.setTextSize(getResources().getDisplayMetrics().scaledDensity * 11f);
    }

    public void setNight(OHealthSleepPlan.Night night) {
        segments = night == null ? new ArrayList<>() : new ArrayList<>(night.segments());
        fromMs = night == null ? 0L : night.fallAsleepMs();
        toMs = night == null ? 0L : night.wakeMs();
        startText = clock(fromMs);
        endText = clock(toMs);
        invalidate();
    }

    private static String clock(long ms) {
        if (ms <= 0L) return "";
        LocalTime time = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime();
        return String.format(Locale.US, "%02d:%02d", time.getHour(), time.getMinute());
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (int) (58 * density));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float left = 0f;
        float right = getWidth();
        float top = 6 * density;
        float height = 26 * density;
        rect.set(left, top, right, top + height);
        canvas.drawRoundRect(rect, height / 2f, height / 2f, track);
        if (segments.isEmpty() || toMs <= fromMs) {
            canvas.drawText("等待睡眠记录同步", left, top + height + 17 * density, label);
            return;
        }
        for (OHealthSleepPlan.Segment segment : segments) {
            float x1 = left + ratio(segment.startMs()) * (right - left);
            float x2 = left + ratio(segment.endMs()) * (right - left);
            if (x2 - x1 < 0.5f) continue;
            bar.setColor(color(segment.sleepState()));
            canvas.drawRect(x1, top, x2, top + height, bar);
        }
        canvas.drawText(startText, left, top + height + 17 * density, label);
        canvas.drawText(endText, right - label.measureText(endText), top + height + 17 * density, label);
    }

    private float ratio(long ms) {
        float value = (float) (ms - fromMs) / (float) (toMs - fromMs);
        return Math.max(0f, Math.min(1f, value));
    }

    private static int color(int sleepState) {
        return switch (sleepState) {
            case OHealthSleepPlan.DEEP -> DEEP;
            case OHealthSleepPlan.REM -> REM;
            case OHealthSleepPlan.LIGHT -> LIGHT;
            case OHealthSleepPlan.AWAKE -> AWAKE;
            default -> UNSTAGED;
        };
    }
}
