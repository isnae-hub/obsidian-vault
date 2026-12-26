package com.soundcutter;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 휴대폰 재생음(내부) 또는 마이크(외부) 소리를 받아 곧바로 MP3로 저장한다.
 * 녹음이 끝나도 캡처 동의를 쥐고 대기해서, 다음 녹음은 동의 창 없이 시작한다.
 */
public class RecordService extends Service {
    enum State { IDLE, RECORDING, SAVING }

    static final String START = "com.soundcutter.START";
    static final String STOP = "com.soundcutter.STOP";
    static final String RELEASE = "com.soundcutter.RELEASE";
    private static final int RATE = 44100;
    private static final long AUTO_WAIT_MS = 90_000, AUTO_LIMIT_MS = 3 * 3600_000L;

    // 화면이 주기적으로 읽어 가는 상태
    static volatile State state = State.IDLE;
    static volatile boolean mic; // 지금 녹음이 마이크인지
    static volatile int autoStopSeconds; // 0이면 직접 정지할 때까지
    static volatile boolean armed; // 동의를 받아 둔 상태
    static volatile long elapsedMs;
    static volatile long silentMs;
    static final AtomicInteger level = new AtomicInteger();
    static volatile String result;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioRecord record;
    private volatile boolean running;
    private String wantedTitle;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? STOP : intent.getAction();
        if (STOP.equals(action) || RELEASE.equals(action)) {
            running = false;
            if (RELEASE.equals(action)) releaseProjection();
            if (state == State.IDLE && projection == null) shutdown();
            return START_NOT_STICKY;
        }
        if (state != State.IDLE) return START_NOT_STICKY;
        try {
            mic = intent.getBooleanExtra("mic", false);
            autoStopSeconds = intent.getIntExtra("quiet", 0);
            wantedTitle = intent.getStringExtra("title");
            Intent consent = intent.getParcelableExtra("data");
            if (consent != null) {
                releaseProjection();
                // Android 14: 캡처 동의 뒤, getMediaProjection 전에 포그라운드 서비스여야 한다.
                startForeground(1, notification(true), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                openProjection(consent);
            }
            foreground(true);
            if (!mic && projection == null) throw new IllegalStateException("녹음 버튼을 다시 눌러 주세요");
            start();
        } catch (Exception e) {
            releaseProjection();
            finish("녹음을 시작하지 못했습니다: " + e.getMessage());
        }
        return START_NOT_STICKY;
    }

    /** 지금 하는 일에 맞는 포그라운드 종류를 신고한다. 틀리면 Android 14가 막는다. */
    private void foreground(boolean recording) {
        int type = projection != null ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0;
        if (recording && mic && Build.VERSION.SDK_INT >= 30) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (type != 0) startForeground(1, notification(recording), type);
        else startForeground(1, notification(recording));
    }

    private Notification notification(boolean recording) {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("rec", "녹음 상태", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent button = PendingIntent.getService(this, 0,
                new Intent(this, RecordService.class).setAction(recording ? STOP : RELEASE), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "rec")
                .setSmallIcon(R.drawable.ic_wave)
                .setColor(getColor(R.color.rec))
                .setContentTitle(recording ? mic ? "외부 소리 녹음 중" : "내부 소리 녹음 중" : "녹음 대기 중")
                .setContentText(recording ? null : "녹음하고 있지 않습니다. 앱에서 누르면 바로 시작합니다")
                .setContentIntent(open)
                .setUsesChronometer(recording)
                .setShowWhen(recording)
                .setWhen(System.currentTimeMillis())
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, recording ? "정지하고 저장" : "대기 끝내기", button).build())
                .build();
    }

    private void openProjection(Intent consent) {
        MediaProjection p = getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK, consent);
        p.registerCallback(new MediaProjection.Callback() {
            // 사용자가 상태 표시줄에서 끄거나 시스템이 회수한 경우
            @Override public void onStop() {
                if (projection != p) return;
                projection = null;
                armed = false;
                if (!mic) running = false;
                if (state == State.IDLE) shutdown();
            }
        }, main);
        projection = p;
        armed = true;
    }

    private void releaseProjection() {
        MediaProjection p = projection;
        projection = null;
        armed = false;
        if (p != null) p.stop();
    }

    private void start() throws Exception {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("마이크 권한이 없습니다");
        int channel = mic ? AudioFormat.CHANNEL_IN_MONO : AudioFormat.CHANNEL_IN_STEREO;
        int min = AudioRecord.getMinBufferSize(RATE, channel, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder b = new AudioRecord.Builder()
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(channel).build())
                .setBufferSizeInBytes(Math.max(min * 4, RATE * 4));
        if (mic) b.setAudioSource(MediaRecorder.AudioSource.MIC);
        else b.setAudioPlaybackCaptureConfig(new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build());
        record = b.build();
        if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("소리 입력을 열 수 없습니다");
        record.startRecording();
        elapsedMs = silentMs = 0;
        level.set(0);
        running = true;
        state = State.RECORDING;
        new Thread(this::run, "recorder").start();
    }

    private void run() {
        String title = (mic ? "외부녹음 " : "내부녹음 ") + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date());
        boolean auto = autoStopSeconds > 0;
        if (auto) title = wantedTitle != null ? Store.safeName(wantedTitle) : title.replace("내부녹음", "유튜브");
        File temp = new File(Store.pendingFolder(this), title + ".mp3");
        Store store = new Store(this);
        String error = null;
        boolean heard = false, limit = false;
        long firstMs = 0;
        long h = Lame.open(RATE, store.kbps());
        try (FileOutputStream out = new FileOutputStream(temp)) {
            short[] pcm = new short[RATE / 20 * 2]; // 0.05초
            byte[] mp3 = new byte[16384];
            long frames = 0, lastSound = 0;
            while (running) {
                int n = record.read(pcm, 0, mic ? pcm.length / 2 : pcm.length);
                if (n < 0) throw new java.io.IOException("소리 입력이 끊겼습니다 (" + n + ")");
                if (mic) { // 마이크는 한 채널이라 양쪽에 똑같이 넣는다.
                    for (int i = n - 1; i >= 0; i--) pcm[2 * i] = pcm[2 * i + 1] = pcm[i];
                    n *= 2;
                }
                int peak = 0;
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(pcm[i]));
                frames += n / 2;
                if (peak > 30) {
                    if (!heard) firstMs = (frames - n / 2) * 1000 / RATE;
                    lastSound = frames;
                    heard = true;
                }
                level.accumulateAndGet(peak, Math::max);
                elapsedMs = frames * 1000 / RATE;
                silentMs = (frames - lastSound) * 1000 / RATE;
                out.write(mp3, 0, Math.max(0, Lame.encode(h, pcm, n / 2, mp3)));
                if (auto) {
                    limit = elapsedMs >= AUTO_LIMIT_MS;
                    if (limit || silentMs >= (heard ? autoStopSeconds * 1000L : AUTO_WAIT_MS)) running = false;
                }
            }
            state = State.SAVING;
            out.write(mp3, 0, Math.max(0, Lame.flush(h, mp3)));
        } catch (Exception e) {
            error = "녹음이 중단됐습니다: " + e.getMessage();
        }
        state = State.SAVING;
        Lame.close(h);
        record.release();
        record = null;

        String message;
        try {
            if (auto && !heard) {
                temp.delete();
                String none = "유튜브 소리가 들어오지 않아 저장하지 않았습니다";
                main.post(() -> finish(none));
                return;
            }
            if (auto) trimSilence(temp, firstMs, elapsedMs - silentMs);
            boolean chosen = store.save(temp, title);
            temp.delete();
            message = error != null ? error + " (그때까지의 소리는 저장했습니다)"
                    : !chosen ? "지정한 폴더를 쓸 수 없어 Music/SoundCutter에 저장했습니다"
                    : limit ? "3시간이 되어 정지하고 저장했습니다: " + title + ".mp3"
                    : !heard && mic ? "저장했지만 소리가 없습니다. 마이크가 막혔거나 다른 앱이 쓰고 있을 수 있습니다"
                    : !heard ? "저장했지만 소리가 없습니다. 재생한 앱이 녹음을 차단했을 수 있습니다"
                    : "저장했습니다: " + title + ".mp3";
        } catch (Exception e) {
            message = "저장하지 못했습니다. 앱을 다시 열면 재시도합니다: " + e.getMessage();
        }
        String m = message;
        main.post(() -> finish(m));
    }

    /** 링크 녹음의 앞뒤 무음을 잘라낸다. 실패하면 원래 녹음을 그대로 쓴다. */
    private void trimSilence(File temp, long from, long to) {
        File cut = new File(getCacheDir(), "trimmed.mp3");
        try (Mp3 m = new Mp3(temp)) {
            m.write(cut, Math.max(0, from - 200), Math.min(m.durationMs(), to + 500));
        } catch (java.io.IOException | RuntimeException e) {
            cut.delete();
            return;
        }
        java.nio.file.Path p = temp.toPath();
        try {
            java.nio.file.Files.move(cut.toPath(), p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            cut.delete();
        }
    }

    private void finish(String message) {
        running = false;
        if (record != null) { record.release(); record = null; }
        state = State.IDLE;
        if (MainActivity.visible) result = message;
        else Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
        if (projection == null) shutdown();
        else foreground(false);
    }

    private void shutdown() {
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        releaseProjection();
        super.onDestroy();
    }
}
