package com.soundcutter;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;

final class Ui {
    static LinearLayout page(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        l.setPadding(pad, pad, pad, pad);
        l.setFitsSystemWindows(true);
        return l;
    }

    static Button button(Activity a, String text, View.OnClickListener click) {
        Button b = new Button(a);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        return b;
    }

    static LinearLayout row(Activity a, View... views) {
        LinearLayout l = new LinearLayout(a);
        for (View v : views) l.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        return l;
    }
}
