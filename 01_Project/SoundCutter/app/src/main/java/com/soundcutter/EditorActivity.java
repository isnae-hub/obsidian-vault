package com.soundcutter;

import android.content.Intent;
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
    private Player player;
    private boolean resume;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null || !player.isPlaying()) return;
            ui.wave.follow(player.position());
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
            @Override public void onRangeDrag(long ms) {
                stop();
                // 끝 손잡이는 잘리기 직전의 소리를 들려준다.
                player.scrub(ms == ui.wave.endMs ? Math.max(0, ms - 100) : ms);
                showTimes();
            }
            @Override public void onScrub(long ms) {
                if (player.isPlaying()) { stop(); resume = true; }
                player.scrub(ms);
            }
            @Override public void onDrop(boolean range) {
                boolean again = resume;
                stop();
                if (range) rewind();
                else if (again) play();
            }
            @Override public void onSeek(long ms) {
                boolean on = player.isPlaying();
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
            // 전체가 선택된 상태로 지우기를 누르면 남는 게 없으므로 가운데를 제안한다.
            if (ui.wave.deleting && mp3 != null && ui.wave.startMs == 0 && ui.wave.endMs == ui.wave.duration) {
                ui.wave.setRange(ui.wave.duration / 3, ui.wave.endMs);
                ui.wave.setRange(ui.wave.startMs, ui.wave.duration * 2 / 3);
            }
            rewind();
            showTimes();
        });
        ui.startMinus.setOnClickListener(v -> nudge(-100, 0));
        ui.startPlus.setOnClickListener(v -> nudge(100, 0));
        ui.endMinus.setOnClickListener(v -> nudge(0, -100));
        ui.endPlus.setOnClickListener(v -> nudge(0, 100));
        ui.zoomIn.setOnClickListener(v -> ui.wave.zoom(0.5));
        ui.zoomOut.setOnClickListener(v -> ui.wave.zoom(2));
        ui.play.setOnClickListener(v -> { if (player.isPlaying()) pause(); else play(); });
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
            player = new Player(m, () -> { stop(); rewind(); });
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
        ui.wave.setRange(ui.wave.startMs + ds, ui.wave.endMs + de);
        rewind();
        showTimes();
    }

    /** 저장될 구간들 */
    private long[] resultRanges() {
        return ui.wave.deleting ? new long[]{0, ui.wave.startMs, ui.wave.endMs, ui.wave.duration}
                : new long[]{ui.wave.startMs, ui.wave.endMs};
    }

    // ---- 듣기 ----

    /** 재생 막대를 결과를 들어 보기 좋은 자리로 되돌린다. 지우기에서는 이어지는 부분 3초 앞. */
    private void rewind() {
        ui.wave.cursorMs = ui.wave.deleting ? Math.max(0, ui.wave.startMs - 3000) : ui.wave.startMs;
        ui.wave.invalidate();
    }

    /** 막대 위치부터 저장될 구간만 이어 재생한다. 막대가 빠질 구간에 있으면 거기부터 그대로 들려준다. */
    private void play() {
        stop();
        long at = ui.wave.cursorMs;
        if (at >= ui.wave.duration - 50) { rewind(); at = ui.wave.cursorMs; }
        long[] keep = resultRanges();
        long[] r = new long[keep.length + 2];
        long next = ui.wave.duration;
        boolean inside = false;
        for (int i = 0; i < keep.length; i += 2) {
            long s = Math.max(keep[i], at), e = keep[i + 1];
            if (e <= s) continue;
            r[i + 2] = s;
            r[i + 3] = e;
            next = Math.min(next, s);
            if (keep[i] <= at) inside = true;
        }
        if (!inside) { r[0] = at; r[1] = next; }
        // 비어 있는 구간을 빼고 넘긴다.
        long[] list = new long[r.length];
        int n = 0;
        for (int i = 0; i < r.length; i += 2) if (r[i + 1] > r[i]) { list[n++] = r[i]; list[n++] = r[i + 1]; }
        if (n == 0) return;
        try {
            player.play(java.util.Arrays.copyOf(list, n));
        } catch (RuntimeException e) {
            message("재생하지 못했습니다: " + e.getMessage());
            return;
        }
        ui.play.setImageResource(R.drawable.ic_pause);
        ui.play.setContentDescription(getString(R.string.pause));
        handler.post(tick);
    }

    private void pause() {
        if (player == null) return;
        if (player.isPlaying()) ui.wave.follow(player.position());
        stop();
    }

    private void stop() {
        resume = false;
        handler.removeCallbacks(tick);
        if (player == null) return;
        ui.play.setImageResource(R.drawable.ic_play);
        ui.play.setContentDescription(getString(R.string.play));
        player.stop();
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
