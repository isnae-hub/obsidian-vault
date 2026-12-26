package com.soundcutter;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** 다른 앱에서 공유한 링크를 받아 메인 화면으로 넘긴다. 화면은 없다. */
public class ShareActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent in = getIntent();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_SEND)
                    .putExtra(Intent.EXTRA_TEXT, in.getStringExtra(Intent.EXTRA_TEXT))
                    .putExtra(Intent.EXTRA_SUBJECT, in.getStringExtra(Intent.EXTRA_SUBJECT))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        finish();
    }
}
