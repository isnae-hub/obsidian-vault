package com.soundcutter;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.appcompat.widget.PopupMenu;

import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.soundcutter.databinding.ActivityMainBinding;
import com.soundcutter.databinding.DialogLinkBinding;
import com.soundcutter.databinding.DialogNameBinding;
import com.soundcutter.databinding.ItemRecordingBinding;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends androidx.appcompat.app.AppCompatActivity {
    private static final int CAPTURE = 1, FOLDER = 2, EDIT = 3;
    static volatile boolean visible;
    private static final Map<String, Long> durations = new ConcurrentHashMap<>();

    private ActivityMainBinding ui;
    private Store store;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Store.Item> items = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final GradientDrawable dot = new GradientDrawable();
    private RecordService.State shown;
    private boolean shownArmed;
    private MediaPlayer player;
    private Uri playing;
    private String link, linkTitle; // 녹음이 시작되면 열 유튜브 주소
    private androidx.appcompat.app.AlertDialog linkDialog;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateRecorder();
            updatePlayback();
            handler.postDelayed(this, 50);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());
        store = new Store(this);
        ui.list.setLayoutManager(new LinearLayoutManager(this));
        ui.list.setAdapter(adapter);
        ui.list.setItemAnimator(null);
        dot.setColor(getColor(R.color.rec));
        ui.recordDot.setBackground(dot);
        ui.record.setOnClickListener(v -> toggleRecording());
        ui.source.check(store.mic() ? R.id.source_mic : R.id.source_phone);
        ui.source.addOnButtonCheckedListener((g, id, checked) -> {
            if (checked) { store.setMic(id == R.id.source_mic); shown = null; }
        });
        ui.link.setOnClickListener(v -> askLink(clipboardLink(), null));
        if (saved != null) {
            link = saved.getString("link");
            linkTitle = saved.getString("linkTitle");
        } else {
            receiveShare(getIntent());
        }
        ui.folderCard.setOnClickListener(v -> chooseFolder());
        ui.settings.setOnClickListener(v -> showSettings());
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        shown = null;
        handler.post(tick);
        refresh();
        if (RecordService.state == RecordService.State.IDLE) io.execute(() -> {
            try {
                int n = store.recover();
                if (n > 0) handler.post(() -> { message("이전 녹음 " + n + "개를 MP3로 옮겼습니다"); refresh(); });
            } catch (IOException e) {
                handler.post(() -> message("이전 녹음을 옮기지 못했습니다: " + e.getMessage()));
            }
        });
    }

    @Override protected void onStop() {
        visible = false;
        handler.removeCallbacks(tick);
        stopPlayback();
        super.onStop();
    }

    @Override protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    // ---- 녹음 ----

    private void updateRecorder() {
        RecordService.State s = RecordService.state;
        if (s == RecordService.State.RECORDING) {
            if (link != null) openLink();
            ui.timer.setText(Mp3.time(RecordService.elapsedMs));
            ui.liveWave.add(RecordService.level.getAndSet(0) / 32768f);
            if (RecordService.autoStopSeconds > 0) ui.status.setText("유튜브 녹음 중\n소리가 " + RecordService.autoStopSeconds + "초 멈추면 자동으로 저장합니다");
            else ui.status.setText(RecordService.silentMs > 3000 
                    ? RecordService.mic ? R.string.record_silent_mic : R.string.record_silent : R.string.record_on);
        }
        if (s == RecordService.State.IDLE && RecordService.armed != shownArmed) shown = null;
        if (s != shown) {
            shownArmed = RecordService.armed;
            boolean rec = s == RecordService.State.RECORDING;
            if (rec) { ui.liveWave.reset(); stopPlayback(); }
            ui.live.setVisibility(rec ? View.VISIBLE : View.GONE);
            if (!rec) ui.status.setText(s == RecordService.State.SAVING ? R.string.saving
                    : store.mic() ? R.string.record_idle_mic : shownArmed ? R.string.record_ready : R.string.record_idle);
            ui.link.setVisibility(rec ? View.GONE : View.VISIBLE);
            ui.source.setVisibility(rec ? View.GONE : View.VISIBLE);
            ui.record.setEnabled(s != RecordService.State.SAVING);
            ui.record.setAlpha(s == RecordService.State.SAVING ? 0.4f : 1);
            ui.record.setContentDescription(getString(rec ? R.string.stop_rec : R.string.start_rec));
            shapeDot(rec, shown != null);
            shown = s;
        }
        String result = RecordService.result;
        if (result != null) {
            RecordService.result = null;
            message(result);
            refresh();
        }
    }

    /** 동그라미(녹음) ↔ 둥근 네모(정지) */
    private void shapeDot(boolean stop, boolean animate) {
        float d = getResources().getDisplayMetrics().density;
        ValueAnimator a = ValueAnimator.ofFloat(stop ? 0 : 1, stop ? 1 : 0).setDuration(animate ? 180 : 0);
        a.addUpdateListener(v -> {
            float t = (float) v.getAnimatedValue();
            dot.setCornerRadius((30 - 18 * t) * d);
            ui.recordDot.setScaleX(1 - 0.45f * t);
            ui.recordDot.setScaleY(1 - 0.45f * t);
        });
        a.start();
    }

    private void toggleRecording() {
        if (RecordService.state == RecordService.State.RECORDING) {
            startService(new Intent(this, RecordService.class).setAction(RecordService.STOP));
        } else {
            link = linkTitle = null;
            begin();
        }
    }

    /** 권한과 동의를 차례로 받고 녹음을 시작한다. link가 있으면 유튜브 녹음이다. */
    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(Build.VERSION.SDK_INT >= 33
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO}, 0);
            return;
        }
        stopPlayback();
        if (link == null && store.mic()) {
            startForegroundService(recordIntent().putExtra("mic", true));
        } else if (RecordService.armed) {
            startService(recordIntent());
        } else {
            MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
            // Android 14부터는 '앱 하나만'이 기본이라 전체 화면으로 고정해야 모든 앱의 소리가 들어온다.
            startActivityForResult(Build.VERSION.SDK_INT >= 34
                    ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : m.createScreenCaptureIntent(), CAPTURE);
        }
    }

    private Intent recordIntent() {
        Intent i = new Intent(this, RecordService.class).setAction(RecordService.START);
        if (link != null) i.putExtra("quiet", store.quietSeconds()).putExtra("title", linkTitle);
        return i;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin();
        else message("휴대폰 설정에서 마이크 권한을 허용해 주세요. 내부 소리 녹음에도 필요합니다");
    }

    // ---- 유튜브 링크 ----

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        receiveShare(i);
    }

    private void receiveShare(Intent i) {
        if (!Intent.ACTION_SEND.equals(i.getAction()) || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        String url = YouTubeLink.find(i.getStringExtra(Intent.EXTRA_TEXT));
        if (url == null) message("유튜브 링크만 받을 수 있습니다");
        else askLink(url, YouTubeLink.title(i.getStringExtra(Intent.EXTRA_SUBJECT)));
    }

    private String clipboardLink() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        return c == null || c.getItemCount() == 0 ? null : YouTubeLink.find(c.getItemAt(0).coerceToText(this));
    }

    private void askLink(String url, String title) {
        if (RecordService.state != RecordService.State.IDLE) { message("녹음을 먼저 정지해 주세요"); return; }
        if (linkDialog != null) linkDialog.dismiss();
        DialogLinkBinding d = DialogLinkBinding.inflate(getLayoutInflater());
        d.link.setText(url);
        int q = store.quietSeconds();
        d.quiet.check(q == 5 ? R.id.quiet_5 : q == 20 ? R.id.quiet_20 : R.id.quiet_10);
        linkDialog = new MaterialAlertDialogBuilder(this).setTitle(title != null ? title : getString(R.string.link_button))
                .setView(d.getRoot())
                .setPositiveButton(R.string.start_rec, null)
                .setNegativeButton(R.string.cancel, null).show();
        // 링크가 틀리면 창을 닫지 않고 알려 준다.
        linkDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String found = YouTubeLink.find(d.link.getText());
            if (found == null) { d.box.setError(getString(R.string.link_bad)); return; }
            int id = d.quiet.getCheckedButtonId();
            store.setQuietSeconds(id == R.id.quiet_5 ? 5 : id == R.id.quiet_20 ? 20 : 10);
            link = found;
            linkTitle = found.equals(url) ? title : null;
            linkDialog.dismiss();
            begin();
        });
    }

    /** 녹음이 실제로 시작된 뒤에 유튜브를 열어야 앞부분이 빠지지 않는다. */
    private void openLink() {
        Uri u = Uri.parse(link);
        link = linkTitle = null;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (android.content.ActivityNotFoundException e) {
            startService(new Intent(this, RecordService.class).setAction(RecordService.STOP));
            message("유튜브를 열 수 없습니다");
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("link", link);
        out.putString("linkTitle", linkTitle);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != Activity.RESULT_OK || data == null) return;
        if (code == CAPTURE) {
            startForegroundService(recordIntent().putExtra("data", data));
        } else if (code == FOLDER) {
            try {
                store.setFolder(data.getData());
                message("이제 이 폴더에 저장합니다");
            } catch (SecurityException e) {
                message("이 폴더는 쓸 수 없습니다. 다른 폴더를 골라 주세요");
            }
            stopPlayback();
            refresh();
        } else if (code == EDIT) {
            message(data.getStringExtra("message"));
        }
    }

    // ---- 저장 설정 ----

    private void chooseFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music"));
        startActivityForResult(i, FOLDER);
    }

    private void showSettings() {
        int[] rates = {128, 192, 320};
        String[] labels = {"보통 (128kbps, 1분에 약 1MB)", "좋음 (192kbps, 1분에 약 1.4MB)", "최고 (320kbps, 1분에 약 2.4MB)"};
        int now = store.kbps() == 128 ? 0 : store.kbps() == 320 ? 2 : 1;
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(this).setTitle(R.string.quality)
                .setSingleChoiceItems(labels, now, (d, which) -> { store.setKbps(rates[which]); d.dismiss(); })
                .setNegativeButton(R.string.cancel, null);
        if (store.isCustomFolder()) b.setNeutralButton("기본 폴더로 되돌리기", (d, w) -> { store.setFolder(null); stopPlayback(); refresh(); });
        b.show();
    }

    // ---- 목록 ----

    private void refresh() {
        ui.folderName.setText(store.folderName());
        io.execute(() -> {
            List<Store.Item> found;
            try {
                found = store.list();
            } catch (IOException e) {
                found = new ArrayList<>();
                handler.post(() -> message("저장 폴더를 열 수 없습니다. 폴더를 다시 골라 주세요"));
            }
            List<Store.Item> list = found;
            handler.post(() -> {
                items.clear();
                items.addAll(list);
                adapter.notifyDataSetChanged();
                ui.empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            });
            for (int n = 0; n < list.size(); n++) {
                Store.Item i = list.get(n);
                if (isDestroyed() || durations.containsKey(key(i))) continue;
                try {
                    MediaMetadataRetriever r = new MediaMetadataRetriever();
                    r.setDataSource(this, i.uri);
                    durations.put(key(i), Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
                    r.release();
                } catch (Exception e) {
                    durations.put(key(i), -1L);
                }
                int row = n;
                handler.post(() -> { if (row < items.size() && items.get(row) == i) adapter.notifyItemChanged(row); });
            }
        });
    }

    private static String key(Store.Item i) { return i.uri + "|" + i.size; }

    private static final class Row extends RecyclerView.ViewHolder {
        final ItemRecordingBinding ui;
        Row(ItemRecordingBinding b) { super(b.getRoot()); ui = b; }
    }

    private final class Adapter extends RecyclerView.Adapter<Row> {
        @Override public int getItemCount() { return items.size(); }

        @Override public Row onCreateViewHolder(ViewGroup parent, int type) {
            Row r = new Row(ItemRecordingBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
            r.ui.seek.addOnChangeListener((s, value, user) -> { if (user && player != null) player.seekTo((int) value); });
            return r;
        }

        @Override public void onBindViewHolder(Row r, int position) {
            Store.Item i = items.get(position);
            Long ms = durations.get(key(i));
            boolean current = i.uri.equals(playing) && player != null;
            r.ui.name.setText(i.title());
            r.ui.meta.setText((ms == null ? "--:--" : ms < 0 ? "읽을 수 없음" : Mp3.shortTime(ms))
                    + String.format(Locale.US, "   %.1fMB   ", i.size / 1048576.0)
                    + new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(new Date(i.modified)));
            boolean on = current && player.isPlaying();
            r.ui.play.setIconResource(on ? R.drawable.ic_pause : R.drawable.ic_play);
            r.ui.play.setContentDescription(getString(on ? R.string.pause : R.string.play));
            r.ui.seek.setVisibility(current ? View.VISIBLE : View.GONE);
            if (current) {
                r.ui.seek.setValue(0);
                r.ui.seek.setValueTo(Math.max(1, player.getDuration()));
                r.ui.seek.setValue(Math.min(player.getCurrentPosition(), r.ui.seek.getValueTo()));
            }
            r.ui.play.setOnClickListener(v -> togglePlay(i));
            r.ui.card.setOnClickListener(v -> edit(i));
            r.ui.more.setOnClickListener(v -> {
                PopupMenu m = new PopupMenu(MainActivity.this, v);
                m.inflate(R.menu.item);
                m.setOnMenuItemClickListener(x -> {
                    int id = x.getItemId();
                    if (id == R.id.m_cut) edit(i);
                    else if (id == R.id.m_share) share(i);
                    else if (id == R.id.m_rename) rename(i);
                    else delete(i);
                    return true;
                });
                m.show();
            });
        }
    }

    private void edit(Store.Item i) {
        if (RecordService.state != RecordService.State.IDLE) { message("녹음을 먼저 정지해 주세요"); return; }
        startActivityForResult(new Intent(this, EditorActivity.class).setData(i.uri).putExtra("title", i.title()), EDIT);
    }

    private void togglePlay(Store.Item i) {
        if (RecordService.state != RecordService.State.IDLE) { message("녹음을 먼저 정지해 주세요"); return; }
        if (player != null && i.uri.equals(playing)) {
            if (player.isPlaying()) player.pause(); else player.start();
        } else {
            stopPlayback();
            try {
                player = new MediaPlayer();
                player.setDataSource(this, i.uri);
                player.prepare();
                player.setOnCompletionListener(p -> stopPlayback());
                player.start();
                playing = i.uri;
            } catch (IOException | RuntimeException e) {
                stopPlayback();
                message("재생할 수 없는 파일입니다");
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void stopPlayback() {
        if (player == null) return;
        player.release();
        player = null;
        playing = null;
        adapter.notifyDataSetChanged();
    }

    private void updatePlayback() {
        if (player == null || !player.isPlaying()) return;
        for (int n = 0; n < items.size(); n++) {
            if (!items.get(n).uri.equals(playing)) continue;
            Row r = (Row) ui.list.findViewHolderForAdapterPosition(n);
            if (r != null && r.ui.seek.getVisibility() == View.VISIBLE && !r.ui.seek.isPressed())
                r.ui.seek.setValue(Math.min(player.getCurrentPosition(), r.ui.seek.getValueTo()));
        }
    }

    private void share(Store.Item i) {
        io.execute(() -> {
            try {
                File f = store.copyToCache(i.uri, "share", i.name);
                Uri u = FileProvider.getUriForFile(this, "com.soundcutter.files", f);
                Intent s = new Intent(Intent.ACTION_SEND).setType("audio/mpeg").putExtra(Intent.EXTRA_STREAM, u)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                handler.post(() -> startActivity(Intent.createChooser(s, null)));
            } catch (IOException e) {
                handler.post(() -> message("공유하지 못했습니다: " + e.getMessage()));
            }
        });
    }

    private void rename(Store.Item i) {
        DialogNameBinding d = DialogNameBinding.inflate(getLayoutInflater());
        d.input.setText(i.title());
        new MaterialAlertDialogBuilder(this).setTitle(R.string.rename).setView(d.getRoot())
                .setPositiveButton(R.string.save, (x, w) -> {
                    String t = String.valueOf(d.input.getText()).trim();
                    if (!t.isEmpty() && !t.equals(i.title())) change(() -> store.rename(i, t), "이름을 바꿨습니다");
                })
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void delete(Store.Item i) {
        new MaterialAlertDialogBuilder(this).setTitle("녹음을 삭제할까요?").setMessage(i.name + "\n삭제하면 되돌릴 수 없습니다.")
                .setPositiveButton(R.string.delete, (x, w) -> change(() -> store.delete(i), "삭제했습니다"))
                .setNegativeButton(R.string.cancel, null).show();
    }

    private interface Change { void run() throws IOException; }

    private void change(Change c, String done) {
        stopPlayback();
        io.execute(() -> {
            String m = done;
            try { c.run(); } catch (IOException e) { m = e.getMessage(); }
            String text = m;
            handler.post(() -> { message(text); refresh(); });
        });
    }

    private void message(String s) {
        Snackbar.make(ui.getRoot(), s, Snackbar.LENGTH_LONG).setAnchorView(ui.panel).setTextMaxLines(4).show();
    }
}
