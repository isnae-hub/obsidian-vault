package com.soundcutter;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class RecordService extends Service {
    static final String STOP = "com.soundcutter.STOP";
    static final String CHANGED = "com.soundcutter.CHANGED";
    static volatile boolean recording;

    private MediaProjection projection;
    private AudioRecord record;
    private Thread writer;
    private final Handler main = new Handler(Looper.getMainLooper());

    static File folder(android.content.Context c) {
        File d = c.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        if (d == null) d = c.getFilesDir();
        return d;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopRecording();
            return START_NOT_STICKY;
        }
        if (recording) return START_NOT_STICKY;
        try {
            // Android 14: 캡처 동의 뒤, getMediaProjection 전에 포그라운드 서비스를 시작해야 한다.
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            start(intent.getParcelableExtra("data"));
        } catch (Exception e) {
            toast("녹음을 시작하지 못했습니다: " + e.getMessage());
            stopRecording();
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("rec", "녹음", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, RecordService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "rec")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("내부 소리 녹음 중")
                .setContentText("눌러서 정지")
                .setContentIntent(stop)
                .setOngoing(true)
                .build();
    }

    private void start(Intent data) throws Exception {
        projection = getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopRecording(); }
        }, main);

        AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build();
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(Wav.RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
        int min = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        final int size = Math.max(min * 4, 65536);
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("마이크 권한이 없습니다");
        record = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(size)
                .setAudioPlaybackCaptureConfig(config)
                .build();

        final File file = new File(folder(this),
                "REC_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".wav");
        final FileOutputStream out = new FileOutputStream(file);
        out.write(Wav.header(0));
        record.startRecording();
        recording = true;

        final AudioRecord source = record;
        writer = new Thread(() -> {
            byte[] buf = new byte[size / 2];
            try (FileOutputStream o = out) {
                while (recording) {
                    int n = source.read(buf, 0, buf.length);
                    if (n < 0) break;
                    o.write(buf, 0, n);
                }
            } catch (Exception e) {
                toast("저장 오류(저장공간 확인): " + e.getMessage());
            }
            try { Wav.finish(file); } catch (Exception e) { toast("파일 마무리 실패: " + e.getMessage()); }
            if (recording) main.post(this::stopRecording);
        });
        writer.start();
        changed();
    }

    private void stopRecording() {
        recording = false;
        if (record != null) {
            try { record.stop(); } catch (IllegalStateException ignored) { }
            if (writer != null) {
                try { writer.join(3000); } catch (InterruptedException ignored) { }
                writer = null;
            }
            record.release();
            record = null;
        }
        if (projection != null) {
            MediaProjection p = projection;
            projection = null;
            p.stop();
        }
        stopForeground(true);
        stopSelf();
        changed();
    }

    @Override public void onDestroy() {
        if (record != null) stopRecording();
        super.onDestroy();
    }

    private void changed() {
        sendBroadcast(new Intent(CHANGED).setPackage(getPackageName()));
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show());
    }
}
