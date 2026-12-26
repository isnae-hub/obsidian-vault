package com.soundcutter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/** 파형과 시작/끝 손잡이. 위치는 0~1 비율. */
final class WaveView extends View {
    interface Listener { void onRange(boolean startMoved); }

    float start = 0, end = 1, cursor = -1;
    float[] peaks = new float[0];
    Listener listener;
    private boolean draggingStart;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    WaveView(Context c) { super(c); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), mid = h / 2;
        float density = getResources().getDisplayMetrics().density;
        paint.setStrokeWidth(Math.max(1, w / Math.max(1, peaks.length) * 0.7f));
        for (int i = 0; i < peaks.length; i++) {
            float x = (i + 0.5f) / peaks.length;
            paint.setColor(x >= start && x <= end ? Color.rgb(77, 166, 255) : Color.GRAY);
            float a = Math.max(1, peaks[i] * mid * 0.95f);
            c.drawLine(x * w, mid - a, x * w, mid + a, paint);
        }
        paint.setStrokeWidth(3 * density);
        paint.setColor(Color.rgb(255, 170, 0));
        for (float x : new float[]{start, end}) {
            float px = Math.max(2 * density, Math.min(w - 2 * density, x * w));
            c.drawLine(px, 0, px, h, paint);
            c.drawCircle(px, x == start ? 10 * density : h - 10 * density, 9 * density, paint);
        }
        if (cursor >= 0) {
            paint.setStrokeWidth(2 * density);
            paint.setColor(Color.RED);
            c.drawLine(cursor * w, 0, cursor * w, h, paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = Math.max(0, Math.min(1, e.getX() / getWidth()));
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            getParent().requestDisallowInterceptTouchEvent(true);
            draggingStart = start == end ? x < start
                    : Math.abs(x - start) <= Math.abs(x - end);
        }
        if (e.getAction() == MotionEvent.ACTION_DOWN || e.getAction() == MotionEvent.ACTION_MOVE) {
            if (draggingStart) start = Math.min(x, end);
            else end = Math.max(x, start);
            invalidate();
            if (listener != null) listener.onRange(draggingStart);
        }
        return true;
    }
}
