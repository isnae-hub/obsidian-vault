package com.soundcutter;

import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.soundcutter.databinding.ActivityEditorBinding;
import com.soundcutter.databinding.DialogNameBinding;

import java.io.File;
import java.io.IOException;

public class EditorActivity extends androidx.appcompat.app.AppCompatActivity {
    private ActivityEditorBinding ui;
    private Store store;
    private Mp3 mp3;
    private MediaPlayer player;
    private long[] playRanges;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null) return;
            ui.wave.follow(sourcePosition(player.getCurrentPosition()));
            handler.postDelayed(this, 16);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = ActivityEditorBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());
        store = new Store(this);
        ui.title.setText(getIntent().getStringExtra("title"));
        ui.back.setOnClickListener(v -> finish());
        ui.wave.listener = new CutView.Listener() {
            @Override public void onRangeChanged() { stop(); ui.wave.cursorMs = -1; showTimes(); }
            @Override public void onSeek(long ms) {
                boolean on = player != null;
                stop();
                ui.wave.cursorMs = ms;
                ui.wave.invalidate();
                if (on) play();
            }
        };
        ui.mode.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            stop();
            ui.wave.deleting = id == R.id.mode_delete;
            ui.wave.cursorMs = -1;
            // 전체가 선택된 상태로 지우기를 누르면 남는 게 없으므로 가운데를 제안한다.
            if (ui.wave.deleting && mp3 != null && ui.wave.startMs == 0 && ui.wave.endMs == ui.wave.duration) {
                ui.wave.setRange(ui.wave.duration / 3, ui.wave.endMs);
                ui.wave.setRange(ui.wave.startMs, ui.wave.duration * 2 / 3);
            }
            ui.wave.invalidate();
            showTimes();
        });
        ui.startMinus.setOnClickListener(v -> nudge(-100, 0));
        ui.startPlus.setOnClickListener(v -> nudge(100, 0));
        ui.endMinus.setOnClickListener(v -> nudge(0, -100));
        ui.endPlus.setOnClickListener(v -> nudge(0, 100));
        ui.zoomIn.setOnClickListener(v -> ui.wave.zoom(0.5));
        ui.zoomOut.setOnClickListener(v -> ui.wave.zoom(2));
        ui.play.setOnClickListener(v -> { if (player != null) pause(); else play(); });
        ui.save.setOnClickListener(v -> askName());
        enable(false);
        new Thread(this::load).start();
    }

    private void enable(boolean on) {
        for (View v : new View[]{ui.wave, ui.modeKeep, ui.modeDelete, ui.startMinus, ui.startPlus, ui.endMinus, ui.endPlus,
                ui.zoomIn, ui.zoomOut, ui.play, ui.save}) v.setEnabled(on);
    }

    private void load() {
        Mp3 m;
        try {
            m = new Mp3(store.copyToCache(getIntent().getData(), "edit", "source.mp3"));
        } catch (IOException | RuntimeException e) {
            handler.post(() -> { ui.loading.hide(); message("열 수 없는 파일입니다: " + e.getMessage()); });
            return;
        }
        handler.post(() -> {
            if (isDestroyed()) { m.closed = true; return; }
            mp3 = m;
            ui.wave.load(m.durationMs());
            enable(true);
            showTimes();
        });
        m.peaks((p, ready) -> handler.post(() -> { ui.loading.hide(); ui.wave.setPeaks(p, ready); }));
    }

    @Override protected void onStop() {
        pause();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (mp3 != null) try { mp3.close(); } catch (IOException ignored) { }
        super.onDestroy();
    }

    private void showTimes() {
        ui.startTime.setText(Mp3.time(ui.wave.startMs));
        ui.endTime.setText(Mp3.time(ui.wave.endMs));
        long left = 0;
        long[] r = resultRanges();
        for (int i = 0; i < r.length; i += 2) left += r[i + 1] - r[i];
        ui.save.setEnabled(left >= CutView.MIN_RANGE);
        ui.save.setText("MP3로 저장  (" + Mp3.time(left) + ")");
    }

    private void nudge(long ds, long de) {
        stop();
        ui.wave.cursorMs = -1;
        ui.wave.setRange(ui.wave.startMs + ds, ui.wave.endMs + de);
        showTimes();
    }

    /** 저장될 구간들 */
    private long[] resultRanges() {
        return ui.wave.deleting ? new long[]{0, ui.wave.startMs, ui.wave.endMs, ui.wave.duration}
                : new long[]{ui.wave.startMs, ui.wave.endMs};
    }

    // ---- 미리듣기: 저장될 결과와 똑같은 MP3를 만들어 재생한다 ----

    private void play() {
        long from = ui.wave.cursorMs;
        long[] r = resultRanges();
        if (from < 0 && ui.wave.deleting) from = Math.max(0, ui.wave.startMs - 3000); // 이어지는 부분부터
        if (from >= r[r.length - 1] - 50) from = -1;
        for (int i = 0; i < r.length; i += 2) {
            r[i] = Math.min(Math.max(r[i], from), r[i + 1]);
        }
        try {
            File f = new File(getCacheDir(), "preview.mp3");
            mp3.write(f, r);
            player = new MediaPlayer();
            player.setDataSource(f.getPath());
            player.prepare();
            player.setOnCompletionListener(p -> { stop(); ui.wave.cursorMs = -1; ui.wave.invalidate(); });
            playRanges = r;
            player.start();
            ui.play.setImageResource(R.drawable.ic_pause);
            ui.play.setContentDescription(getString(R.string.pause));
            handler.post(tick);
        } catch (IOException | RuntimeException e) {
            stop();
            message("재생하지 못했습니다: " + e.getMessage());
        }
    }

    /** 미리듣기 재생 위치를 원본 파형의 위치로 바꾼다. */
    private long sourcePosition(long at) {
        for (int i = 0; i < playRanges.length; i += 2) {
            long length = playRanges[i + 1] - playRanges[i];
            if (at < length || i + 2 == playRanges.length) return Math.min(playRanges[i] + at, playRanges[i + 1]);
            at -= length;
        }
        return at;
    }

    private void pause() {
        if (player == null) return;
        ui.wave.cursorMs = sourcePosition(player.getCurrentPosition());
        stop();
    }

    private void stop() {
        handler.removeCallbacks(tick);
        if (player != null) { player.release(); player = null; }
        ui.play.setImageResource(R.drawable.ic_play);
        ui.play.setContentDescription(getString(R.string.play));
    }

    // ---- 저장 ----

    private void askName() {
        pause();
        DialogNameBinding d = DialogNameBinding.inflate(getLayoutInflater());
        d.input.setText(getIntent().getStringExtra("title") + " 편집");
        new MaterialAlertDialogBuilder(this).setTitle(R.string.save_mp3)
                .setMessage("원본은 그대로 두고 새 파일로 저장합니다.\n" + store.folderName())
                .setView(d.getRoot())
                .setPositiveButton(R.string.save, (x, w) -> {
                    String t = String.valueOf(d.input.getText()).trim();
                    save(t.isEmpty() ? getIntent().getStringExtra("title") + " 편집" : t);
                })
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void save(String title) {
        enable(false);
        ui.save.setText(R.string.saving);
        long[] ranges = resultRanges();
        new Thread(() -> {
            File f = new File(getCacheDir(), "result.mp3");
            try {
                mp3.write(f, ranges);
                boolean chosen = store.save(f, title);
                setResult(RESULT_OK, new Intent().putExtra("message", chosen ? "저장했습니다: " + title + ".mp3"
                        : "지정한 폴더를 쓸 수 없어 Music/SoundCutter에 저장했습니다"));
                handler.post(this::finish);
            } catch (IOException | RuntimeException e) {
                handler.post(() -> { enable(true); showTimes(); message("저장하지 못했습니다: " + e.getMessage()); });
            } finally {
                f.delete();
            }
        }).start();
    }

    private void message(String s) {
        Snackbar.make(ui.getRoot(), s, Snackbar.LENGTH_LONG).setAnchorView(ui.save).setTextMaxLines(4).show();
    }
}
