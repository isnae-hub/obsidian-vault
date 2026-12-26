package com.soundcutter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Collections;

/** 파형 편집 화면. 청록색 막대는 저장될 소리, 회색 막대는 빠질 소리. */
public final class CutView extends View {
    interface Listener {
        void onRangeDrag(long ms);
        /** 재생 막대를 끄는 중 */
        void onScrub(long ms);
        /** 손잡이나 재생 막대를 놓음 */
        void onDrop(boolean range);
        void onSeek(long ms);
    }

    static final long MIN_RANGE = 100;
    private static final int NONE = 0, START = 1, END = 2, PAN = 3, SCRUB = 4;
    private static final long[] TICKS = {100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000, 60000, 120000, 300000, 600000, 1800000};

    long duration = 1, startMs, endMs = 1, cursorMs;
    boolean deleting;
    Listener listener;
    private float[] peaks = new float[0];
    private int ready;
    private double viewFrom, viewSpan = 1;
    private int drag = NONE;
    private float downX, lastX, grabOffset;
    private boolean moved;

    private final float dp = getResources().getDisplayMetrics().density;
    private final float pad = 28 * dp;
    private final float slop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int on, off, handle, cursor, shade;
    private final ScaleGestureDetector scale;

    public CutView(Context c, AttributeSet a) {
        super(c, a);
        on = c.getColor(R.color.wave);
        off = c.getColor(R.color.wave_off);
        handle = c.getColor(R.color.handle);
        cursor = c.getColor(R.color.on_ink);
        shade = c.getColor(R.color.ink_soft);
        text.setColor(c.getColor(R.color.on_ink_soft));
        text.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
        text.setTextAlign(Paint.Align.CENTER);
        paint.setStrokeCap(Paint.Cap.ROUND);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        scale = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom(1 / d.getScaleFactor(), ms(d.getFocusX()));
                return true;
            }
        });
    }

    void load(long durationMs) {
        duration = durationMs;
        startMs = cursorMs = 0;
        endMs = durationMs;
        viewFrom = 0;
        viewSpan = durationMs;
        invalidate();
    }

    void setPeaks(float[] p, int readyCount) { peaks = p; ready = readyCount; invalidate(); }

    void zoom(double factor) {
        double mid = viewFrom + viewSpan / 2;
        if (cursorMs > 0 && cursorMs >= viewFrom && cursorMs <= viewFrom + viewSpan) mid = cursorMs;
        zoom(factor, mid);
    }

    private void zoom(double factor, double at) {
        double span = Math.max(Math.min(2000, duration), Math.min(duration, viewSpan * factor));
        viewFrom = at - (at - viewFrom) * span / viewSpan;
        viewSpan = span;
        clamp();
    }

    private void clamp() {
        viewFrom = Math.max(0, Math.min(viewFrom, duration - viewSpan));
        invalidate();
    }

    /** 재생 위치가 화면 밖으로 나가면 따라간다. */
    void follow(long ms) {
        cursorMs = ms;
        if (drag == NONE && (ms < viewFrom || ms > viewFrom + viewSpan)) viewFrom = ms - viewSpan * 0.1;
        clamp();
    }

    private float x(double ms) { return (float) (pad + (ms - viewFrom) / viewSpan * (getWidth() - 2 * pad)); }
    private double ms(float x) { return viewFrom + (x - pad) / (getWidth() - 2 * pad) * viewSpan; }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // 화면 가장자리에서 손잡이를 끌 때 '뒤로 가기' 제스처가 먹지 않게 한다.
        int h = (int) (200 * dp);
        setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, Math.max(0, getHeight() - h), getWidth(), getHeight())));
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float top = 34 * dp, bottom = h - 40 * dp, mid = (top + bottom) / 2;
        float xs = x(startMs), xe = x(endMs);

        paint.setColor(shade);
        if (deleting) {
            c.drawRect(0, top, Math.max(0, xs), bottom, paint);
            c.drawRect(Math.min(w, xe), top, w, bottom, paint);
        } else {
            c.drawRect(Math.max(0, xs), top, Math.min(w, xe), bottom, paint);
        }

        long step = TICKS[TICKS.length - 1];
        for (long t : TICKS) if (t / viewSpan * (w - 2 * pad) >= 64 * dp) { step = t; break; }
        for (long t = (long) Math.ceil(viewFrom / step) * step; t <= viewFrom + viewSpan; t += step)
            c.drawText(step < 1000 ? Mp3.time(t) : Mp3.shortTime(t), x(t), 22 * dp, text);

        float gap = 5 * dp;
        paint.setStrokeWidth(3 * dp);
        double perFrame = duration / (double) Math.max(1, peaks.length);
        // 막대를 시간축에 고정해 두어야 화면을 끌 때 모양이 출렁이지 않는다.
        double bar = gap / (w - 2 * pad) * viewSpan;
        for (long i = (long) Math.floor(ms(0) / bar); i * bar <= ms(w); i++) {
            double t = i * bar;
            if (t < 0 || t > duration) continue;
            int from = (int) (t / perFrame), to = Math.max(from + 1, (int) ((t + bar) / perFrame));
            float v = 0;
            for (int k = from; k < to && k < ready; k++) v = Math.max(v, peaks[k]);
            boolean inside = t >= startMs && t <= endMs;
            paint.setColor(inside != deleting ? on : off);
            float half = Math.max(0.5f, (float) Math.sqrt(v) * ((bottom - top) / 2 - 8 * dp));
            c.drawLine(x(t), mid - half, x(t), mid + half, paint);
        }

        drawHandle(c, xs, -1, top, bottom);
        drawHandle(c, xe, 1, top, bottom);
        // 재생 막대: 위쪽 머리를 잡고 끌면 소리가 따라온다.
        float xc = x(cursorMs), grow = drag == SCRUB ? 3 * dp : 0;
        paint.setColor(cursor);
        paint.setStrokeWidth(3 * dp);
        c.drawLine(xc, top, xc, bottom - 18 * dp, paint);
        c.drawCircle(xc, top + 6 * dp, 11 * dp + grow, paint);
        if (drag != NONE && drag != PAN) {
            long t = drag == START ? startMs : drag == END ? endMs : cursorMs;
            String label = Mp3.time(t);
            float half = text.measureText(label) / 2 + 10 * dp;
            float at = Math.max(half, Math.min(w - half, x(t)));
            c.drawRoundRect(at - half, 3 * dp, at + half, 28 * dp, 8 * dp, 8 * dp, paint);
            int old = text.getColor();
            text.setColor(getContext().getColor(R.color.ink));
            c.drawText(label, at, 20 * dp, text);
            text.setColor(old);
        }
    }

    /** 손잡이 몸통은 구간 바깥쪽에 두어 짧은 구간에서도 서로 겹치지 않는다. */
    private void drawHandle(Canvas c, float x, int side, float top, float bottom) {
        paint.setColor(handle);
        paint.setStrokeWidth(3 * dp);
        c.drawLine(x, top, x, bottom + 4 * dp, paint);
        float a = side < 0 ? x - 24 * dp : x - 1.5f * dp, b = side < 0 ? x + 1.5f * dp : x + 24 * dp;
        c.drawRoundRect(a, bottom - 14 * dp, b, bottom + 30 * dp, 7 * dp, 7 * dp, paint);
        paint.setColor(getContext().getColor(R.color.ink));
        paint.setStrokeWidth(2 * dp);
        float m = (a + b) / 2;
        c.drawLine(m - 3 * dp, bottom, m - 3 * dp, bottom + 16 * dp, paint);
        c.drawLine(m + 3 * dp, bottom, m + 3 * dp, bottom + 16 * dp, paint);
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        scale.onTouchEvent(e);
        if (e.getPointerCount() > 1) { drop(); moved = true; return true; }
        float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = x;
                moved = false;
                // 몸통 중심(선에서 바깥쪽 11dp)까지의 거리로 어느 손잡이인지 고른다.
                float ds = Math.abs(x - (x(startMs) - 11 * dp)), de = Math.abs(x - (x(endMs) + 11 * dp));
                boolean grips = e.getY() > getHeight() - 40 * dp - 34 * dp; // 아래쪽 손잡이 줄
                if (!grips && Math.abs(x - x(cursorMs)) <= 26 * dp) drag = SCRUB;
                else drag = Math.min(ds, de) > 30 * dp ? PAN : ds <= de ? START : END;
                grabOffset = drag == SCRUB ? x(cursorMs) - x : drag == START ? x(startMs) - x : x(endMs) - x;
                invalidate();
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(x - downX) > slop) moved = true;
                if (drag == START || drag == END) {
                    long t = Math.round(ms(x + grabOffset));
                    if (drag == START) setRange(t, endMs);
                    else setRange(startMs, t);
                    if (moved) listener.onRangeDrag(drag == START ? startMs : endMs);
                    edge(x);
                } else if (drag == SCRUB) {
                    if (moved) {
                        cursorMs = Math.max(0, Math.min(duration, Math.round(ms(x + grabOffset))));
                        listener.onScrub(cursorMs);
                        edge(x);
                    }
                } else if (drag == PAN && moved) {
                    viewFrom -= (x - lastX) / (getWidth() - 2 * pad) * viewSpan;
                    clamp();
                }
                lastX = x;
                break;
            case MotionEvent.ACTION_UP:
                if (drag == PAN && !moved) {
                    performClick();
                    listener.onSeek(Math.max(0, Math.min(duration, Math.round(ms(x)))));
                }
                drop();
                break;
            case MotionEvent.ACTION_CANCEL:
                drop();
        }
        return true;
    }

    private void drop() {
        int was = drag;
        drag = NONE;
        invalidate();
        if (moved && (was == START || was == END || was == SCRUB)) listener.onDrop(was != SCRUB);
    }

    /** 확대한 상태에서 화면 끝까지 끌면 파형을 조금씩 넘긴다. */
    private void edge(float x) {
        if (x < pad) viewFrom -= viewSpan * 0.02;
        else if (x > getWidth() - pad) viewFrom += viewSpan * 0.02;
        clamp();
    }

    /** 바뀐 쪽만 움직이고 최소 0.1초를 지킨다. */
    void setRange(long s, long e) {
        if (s != startMs) startMs = Math.max(0, Math.min(s, endMs - MIN_RANGE));
        if (e != endMs) endMs = Math.min(duration, Math.max(e, startMs + MIN_RANGE));
        invalidate();
    }
}
