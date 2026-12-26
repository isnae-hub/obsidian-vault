package com.soundcutter;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

/** 편집 화면용 재생기. 구간을 이어 재생하고, 막대를 끄는 동안 그 위치의 소리를 짧게 들려준다. */
final class Player {
    private static final int SNIPPET = 4; // 약 0.1초

    private final Mp3 mp3;
    private final Runnable onEnd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;

    Player(Mp3 mp3, Runnable onEnd) { this.mp3 = mp3; this.onEnd = onEnd; }

    boolean isPlaying() { return session != null && !session.scrub; }

    void play(long[] ranges) {
        stop();
        session = new Session(ranges, false);
        session.start();
    }

    /** 위치가 바뀔 때마다 그 자리의 소리를 낸다. 손가락이 멈추면 조용해진다. */
    void scrub(long ms) {
        if (session == null || !session.scrub) {
            stop();
            session = new Session(null, true);
            session.target = mp3.frameAt(ms);
            session.start();
        } else {
            session.target = mp3.frameAt(ms);
        }
    }

    long position() { return session.position(); }

    void stop() {
        if (session == null) return;
        session.cancel();
        session = null;
    }

    private final class Session extends Thread {
        final long[] ranges;
        final boolean scrub;
        volatile int target;
        private volatile boolean cancelled;
        private final AudioTrack track;
        private final short[] pcm = new short[1152 * 2];
        // 스피커로 나간 양과 원본 위치를 맞추기 위한 기록
        private long written, partFrom, partWritten, previousEnd;

        Session(long[] ranges, boolean scrub) {
            this.ranges = ranges;
            this.scrub = scrub;
            if (ranges != null) partFrom = previousEnd = ranges[0];
            int min = AudioTrack.getMinBufferSize(mp3.sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(mp3.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(Math.max(min, mp3.sampleRate / 10 * 4))
                    .build();
        }

        @Override public void run() {
            try (Mp3.Decoder d = mp3.new Decoder()) {
                track.play();
                if (scrub) scrubLoop(d); else playLoop(d);
            } finally {
                synchronized (this) {
                    cancelled = true;
                    track.release();
                }
            }
        }

        private void playLoop(Mp3.Decoder d) {
            for (int r = 0; r < ranges.length && !cancelled; r += 2) {
                int from = mp3.frameAt(ranges[r]), to = mp3.frameAt(ranges[r + 1]);
                if (to <= from) continue;
                synchronized (this) {
                    previousEnd = partFrom + (written - partWritten) * 1000 / mp3.sampleRate;
                    partFrom = ranges[r];
                    partWritten = written;
                }
                d.seek(from);
                for (int f = from; f < to && !cancelled; f++) write(d.read(pcm));
            }
            // 버퍼에 남은 소리까지 다 나간 뒤 끝낸다.
            long limit = System.currentTimeMillis() + 1000;
            if (!cancelled) track.stop();
            while (!cancelled && head() < written && System.currentTimeMillis() < limit) pause(10);
            if (!cancelled) main.post(() -> {
                if (session != this) return;
                session = null;
                onEnd.run();
            });
        }

        private void scrubLoop(Mp3.Decoder d) {
            int played = -1;
            while (!cancelled) {
                int f = Math.min(target, mp3.frames - 1);
                if (f == played) { pause(8); continue; }
                played = f;
                d.seek(f);
                for (int k = 0; k < SNIPPET && !cancelled; k++) {
                    int n = d.read(pcm);
                    if (k == 0) fade(n, true);
                    if (k == SNIPPET - 1 || f + k == mp3.frames - 1) fade(n, false);
                    write(n);
                }
            }
        }

        /** 짧은 조각을 이을 때 '틱' 소리가 나지 않게 한다. */
        private void fade(int samples, boolean in) {
            int len = Math.min(300, samples);
            for (int i = 0; i < len; i++) {
                int at = in ? i : samples - 1 - i;
                pcm[2 * at] = (short) (pcm[2 * at] * i / len);
                pcm[2 * at + 1] = (short) (pcm[2 * at + 1] * i / len);
            }
        }

        private void write(int samples) {
            for (int off = 0; off < samples * 2 && !cancelled; ) {
                int n = track.write(pcm, off, samples * 2 - off);
                if (n < 0) { cancelled = true; return; }
                off += n;
            }
            synchronized (this) { written += Math.max(0, samples); }
        }

        private long head() { return track.getPlaybackHeadPosition() & 0xffffffffL; }

        synchronized long position() {
            if (cancelled) return partFrom;
            long h = head();
            return h >= partWritten ? partFrom + (h - partWritten) * 1000 / mp3.sampleRate
                    : previousEnd - (partWritten - h) * 1000 / mp3.sampleRate;
        }

        private void pause(int ms) {
            try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
        }

        void cancel() {
            synchronized (this) {
                if (!cancelled) {
                    cancelled = true;
                    // 막혀 있는 write를 풀어 스레드가 바로 끝나게 한다.
                    track.pause();
                    track.flush();
                }
            }
            try { join(500); } catch (InterruptedException ignored) { }
        }
    }
}
