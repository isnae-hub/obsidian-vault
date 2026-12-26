package com.soundcutter;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class EditorActivity extends Activity {
    private File file;
    private long duration, startMs, endMs;
    private WaveView wave;
    private TextView range;
    private MediaPlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null) return;
            int at = player.getCurrentPosition();
            if (!player.isPlaying() || at >= endMs) { stop(); return; }
            wave.cursor = (float) at / duration;
            wave.invalidate();
            handler.postDelayed(this, 20);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        file = new File(getIntent().getStringExtra("path"));
        duration = Math.max(1, Wav.durationMs(file));
        endMs = duration;

        LinearLayout root = Ui.page(this);
        TextView name = new TextView(this);
        name.setText(file.getName() + "  (" + Wav.time(duration) + ")");
        name.setTextSize(16);
        root.addView(name);

        wave = new WaveView(this);
        wave.listener = startMoved -> {
            stop();
            if (startMoved) startMs = (long) (wave.start * duration);
            else endMs = (long) (wave.end * duration);
            show();
        };
        root.addView(wave, new LinearLayout.LayoutParams(-1, 0, 1));
        range = new TextView(this);
        range.setTextSize(18);
        range.setGravity(android.view.Gravity.CENTER);
        root.addView(range);

        root.addView(Ui.row(this,
                Ui.button(this, "시작 -0.1", v -> nudge(-100, 0)),
                Ui.button(this, "시작 +0.1", v -> nudge(100, 0)),
                Ui.button(this, "끝 -0.1", v -> nudge(0, -100)),
                Ui.button(this, "끝 +0.1", v -> nudge(0, 100))));
        root.addView(Ui.row(this,
                Ui.button(this, "▶ 선택 구간 듣기", v -> play()),
                Ui.button(this, "■ 정지", v -> stop())));
        root.addView(Ui.button(this, "✂ 선택 구간 잘라서 새 파일로 저장", v -> save()));
        root.addView(Ui.row(this,
                Ui.button(this, "음악 폴더로 내보내기", v -> export(false)),
                Ui.button(this, "공유", v -> export(true)),
                Ui.button(this, "삭제", v -> delete())));
        setContentView(root);
        show();

        new Thread(() -> {
            try {
                float[] p = Wav.peaks(file, 400);
                handler.post(() -> { wave.peaks = p; wave.invalidate(); });
            } catch (Exception e) {
                handler.post(() -> toast("파형을 읽지 못했습니다: " + e.getMessage()));
            }
        }).start();
    }

    @Override protected void onPause() {
        stop();
        super.onPause();
    }

    private void show() {
        range.setText(Wav.time(startMs) + "  ~  " + Wav.time(endMs) + "   (길이 " + Wav.time(endMs - startMs) + ")");
    }

    private void nudge(long startDelta, long endDelta) {
        stop();
        startMs = Math.max(0, Math.min(startMs + startDelta, endMs));
        endMs = Math.max(startMs, Math.min(endMs + endDelta, duration));
        wave.start = (float) startMs / duration;
        wave.end = (float) endMs / duration;
        wave.invalidate();
        show();
    }

    private void play() {
        stop();
        if (endMs <= startMs) return;
        try {
            player = new MediaPlayer();
            player.setDataSource(file.getPath());
            player.prepare();
            player.setOnSeekCompleteListener(p -> {
                p.start();
                handler.post(tick);
            });
            player.seekTo(startMs, MediaPlayer.SEEK_CLOSEST);
        } catch (Exception e) {
            toast("재생 실패: " + e.getMessage());
            stop();
        }
    }

    private void stop() {
        handler.removeCallbacks(tick);
        if (player != null) {
            player.release();
            player = null;
        }
        if (wave != null) {
            wave.cursor = -1;
            wave.invalidate();
        }
    }

    private void save() {
        stop();
        String base = file.getName().replaceFirst("\\.wav$", "");
        File out;
        int n = 1;
        do out = new File(file.getParentFile(), base + "_cut" + n++ + ".wav");
        while (out.exists());
        try {
            Wav.trim(file, out, startMs, endMs);
            toast("저장했습니다: " + out.getName());
        } catch (Exception e) {
            out.delete();
            toast("저장 실패: " + e.getMessage());
        }
    }

    /** 공용 '음악/SoundCutter' 폴더로 복사. 앱을 지워도 남는다. */
    private void export(boolean share) {
        ContentResolver resolver = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
        values.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/SoundCutter");
        Uri uri = null;
        try {
            uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            try (InputStream in = new FileInputStream(file); OutputStream out = resolver.openOutputStream(uri)) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
        } catch (Exception e) {
            if (uri != null) resolver.delete(uri, null, null);
            toast("내보내기 실패: " + e.getMessage());
            return;
        }
        if (!share) {
            toast("음악/SoundCutter 폴더에 저장했습니다");
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND).setType("audio/wav")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "공유"));
    }

    private void delete() {
        new AlertDialog.Builder(this)
                .setMessage(file.getName() + " 파일을 삭제할까요?")
                .setPositiveButton("삭제", (d, w) -> {
                    stop();
                    if (file.delete()) finish();
                    else toast("삭제하지 못했습니다");
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
