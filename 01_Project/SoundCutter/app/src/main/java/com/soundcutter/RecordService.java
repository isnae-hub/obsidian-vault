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
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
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

/** 휴대폰 재생음을 받아 곧바로 MP3로 저장한다. */
public class RecordService extends Service {
    enum State { IDLE, RECORDING, SAVING }

    static final String STOP = "com.soundcutter.STOP";
    private static final int RATE = 44100;

    // 화면이 주기적으로 읽어 가는 상태
    static volatile State state = State.IDLE;
    static volatile long elapsedMs;
    static volatile long silentMs;
    static final AtomicInteger level = new AtomicInteger();
    static volatile String result;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private AudioRecord record;
    private volatile boolean running;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            running = false;
            if (state == State.IDLE) stopSelf();
            return START_NOT_STICKY;
        }
        if (state != State.IDLE) return START_NOT_STICKY;
        try {
            // Android 14: 캡처 동의 뒤, getMediaProjection 전에 포그라운드 서비스여야 한다.
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            start(intent.getParcelableExtra("data"));
        } catch (Exception e) {
            finish("녹음을 시작하지 못했습니다: " + e.getMessage());
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("rec", "녹음 상태", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, RecordService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "rec")
                .setSmallIcon(R.drawable.ic_wave)
                .setColor(getColor(R.color.rec))
                .setContentTitle("내부 소리 녹음 중")
                .setContentIntent(open)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis())
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "정지하고 저장", stop).build())
                .build();
    }

    private void start(Intent data) throws Exception {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("마이크 권한이 없습니다");
        projection = getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { running = false; }
        }, main);
        AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build();
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        record = new AudioRecord.Builder()
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build())
                .setBufferSizeInBytes(Math.max(min * 4, RATE * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build();
        record.startRecording();
        elapsedMs = silentMs = 0;
        level.set(0);
        running = true;
        state = State.RECORDING;
        new Thread(this::run, "recorder").start();
    }

    private void run() {
        String title = "녹음 " + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date());
        File temp = new File(Store.pendingFolder(this), title + ".mp3");
        Store store = new Store(this);
        String error = null;
        boolean heard = false;
        long h = Lame.open(RATE, store.kbps());
        try (FileOutputStream out = new FileOutputStream(temp)) {
            short[] pcm = new short[RATE / 20 * 2]; // 0.05초
            byte[] mp3 = new byte[16384];
            long frames = 0, lastSound = 0;
            while (running) {
                int n = record.read(pcm, 0, pcm.length);
                if (n < 0) throw new java.io.IOException("소리 입력이 끊겼습니다 (" + n + ")");
                int peak = 0;
                for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(pcm[i]));
                frames += n / 2;
                if (peak > 30) { lastSound = frames; heard = true; }
                level.accumulateAndGet(peak, Math::max);
                elapsedMs = frames * 1000 / RATE;
                silentMs = (frames - lastSound) * 1000 / RATE;
                out.write(mp3, 0, Math.max(0, Lame.encode(h, pcm, n / 2, mp3)));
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
            boolean chosen = store.save(temp, title);
            temp.delete();
            message = error != null ? error + " (그때까지의 소리는 저장했습니다)"
                    : !chosen ? "지정한 폴더를 쓸 수 없어 Music/SoundCutter에 저장했습니다"
                    : !heard ? "저장했지만 소리가 없습니다. 재생한 앱이 녹음을 차단했을 수 있습니다"
                    : "저장했습니다: " + title + ".mp3";
        } catch (Exception e) {
            message = "저장하지 못했습니다. 앱을 다시 열면 재시도합니다: " + e.getMessage();
        }
        String m = message;
        main.post(() -> finish(m));
    }

    private void finish(String message) {
        running = false;
        if (record != null) { record.release(); record = null; }
        if (projection != null) { projection.stop(); projection = null; }
        state = State.IDLE;
        if (MainActivity.visible) result = message;
        else Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
