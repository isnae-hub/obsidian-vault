package com.soundcutter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** 녹음 중 들어오는 소리 크기를 오른쪽에서 왼쪽으로 흘려 보여 준다. */
public final class LiveWaveView extends View {
    private final float[] levels = new float[400];
    private int count;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;

    public LiveWaveView(Context c, AttributeSet a) {
        super(c, a);
        paint.setColor(c.getColor(R.color.wave));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3 * dp);
    }

    void reset() { count = 0; invalidate(); }

    void add(float level) {
        levels[count++ % levels.length] = level;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float mid = getHeight() / 2f, x = getWidth() - 2 * dp;
        for (int i = 1; i <= levels.length && x > 0; i++, x -= 6 * dp) {
            float v = i <= count ? levels[(count - i) % levels.length] : 0;
            float half = Math.max(0.5f, (float) Math.sqrt(v) * (mid - 3 * dp));
            c.drawLine(x, mid - half, x, mid + half, paint);
        }
    }
}
