package com.soundcutter;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/** MP3를 프레임(약 26ms) 단위로 색인해 재인코딩 없이 잘라 붙인다. 다른 앱이 만든 MP3도 지원. */
final class Mp3 implements Closeable {
    private static final int[] V1 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0};
    private static final int[] V2 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0};
    private static final int[] RATES = {44100, 48000, 32000};

    interface PeakListener { void onPeaks(float[] peaks, int ready); }

    private final RandomAccessFile file;
    private final ByteBuffer data;
    private int[] offsets = new int[4096];
    private int[] sizes = new int[4096];
    int frames;
    int sampleRate;
    private double frameMs;
    volatile boolean closed;

    Mp3(File f) throws IOException {
        file = new RandomAccessFile(f, "r");
        try {
            data = file.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, file.length());
            index();
            if (frames == 0) throw new IOException("MP3 형식이 아닙니다");
        } catch (IOException | RuntimeException e) {
            file.close();
            throw e;
        }
    }

    @Override public void close() throws IOException { closed = true; file.close(); }

    private int u(int i) { return data.get(i) & 0xff; }

    /** pos의 프레임 길이. 유효한 Layer III 헤더가 아니면 0. */
    private int frameSize(int pos) {
        if (pos + 4 > data.limit() || u(pos) != 0xff || (u(pos + 1) & 0xe0) != 0xe0) return 0;
        int version = u(pos + 1) >> 3 & 3, layer = u(pos + 1) >> 1 & 3;
        int bitrate = u(pos + 2) >> 4, rate = u(pos + 2) >> 2 & 3, pad = u(pos + 2) >> 1 & 1;
        if (version == 1 || layer != 1 || bitrate == 0 || bitrate == 15 || rate == 3) return 0;
        boolean v1 = version == 3;
        int hz = RATES[rate] >> (v1 ? 0 : version == 2 ? 1 : 2);
        return (v1 ? 144 : 72) * (v1 ? V1 : V2)[bitrate] * 1000 / hz + pad;
    }

    private void index() {
        int pos = 0, end = data.limit();
        if (end > 10 && u(0) == 'I' && u(1) == 'D' && u(2) == '3')
            pos = 10 + (u(6) << 21 | u(7) << 14 | u(8) << 7 | u(9));
        boolean synced = false;
        while (pos >= 0 && pos + 4 <= end) {
            int size = frameSize(pos);
            // 처음 맞출 때는 다음 프레임까지 확인해 우연한 일치를 걸러낸다.
            if (size == 0 || pos + size > end
                    || !synced && pos + size + 4 <= end && frameSize(pos + size) == 0) {
                synced = false;
                pos++;
                continue;
            }
            synced = true;
            if (frames == 0) {
                if (isInfoFrame(pos, size)) { pos += size; continue; }
                boolean v1 = (u(pos + 1) >> 3 & 3) == 3;
                int hz = RATES[u(pos + 2) >> 2 & 3] >> (v1 ? 0 : (u(pos + 1) >> 3 & 3) == 2 ? 1 : 2);
                sampleRate = hz;
                frameMs = (v1 ? 1152 : 576) * 1000.0 / hz;
            }
            if (frames == offsets.length) {
                offsets = Arrays.copyOf(offsets, frames * 2);
                sizes = Arrays.copyOf(sizes, frames * 2);
            }
            offsets[frames] = pos;
            sizes[frames++] = size;
            pos += size;
        }
    }

    /** 소리가 아니라 길이 정보만 담은 첫 프레임. 자른 파일에 남으면 길이가 틀리게 표시된다. */
    private boolean isInfoFrame(int pos, int size) {
        for (int i = pos + 4; i < pos + Math.min(size - 4, 44); i++) {
            if (u(i) == 'X' && u(i + 1) == 'i' && u(i + 2) == 'n' && u(i + 3) == 'g') return true;
            if (u(i) == 'I' && u(i + 1) == 'n' && u(i + 2) == 'f' && u(i + 3) == 'o') return true;
        }
        return false;
    }

    long durationMs() { return Math.round(frames * frameMs); }

    int frameAt(long ms) {
        return (int) Math.max(0, Math.min(frames, Math.round(ms / frameMs)));
    }

    /** ranges = {시작, 끝, 시작, 끝, ...} (ms). 해당 구간들을 이어 붙여 저장한다. */
    void write(File dst, long... ranges) throws IOException {
        int written = 0;
        try (OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(dst), 1 << 16)) {
            byte[] buf = new byte[2048];
            ByteBuffer d = data.duplicate();
            for (int r = 0; r < ranges.length; r += 2) {
                for (int i = frameAt(ranges[r]), to = frameAt(ranges[r + 1]); i < to; i++, written++) {
                    d.position(offsets[i]);
                    d.get(buf, 0, sizes[i]);
                    out.write(buf, 0, sizes[i]);
                }
            }
        }
        if (written == 0) throw new IOException("남는 소리가 없습니다");
    }

    /** 원하는 프레임부터 PCM으로 풀어 준다. */
    final class Decoder implements Closeable {
        private long h = Lame.decoderOpen();
        private int next;
        private final ByteBuffer d = data.duplicate();
        private final byte[] buf = new byte[2048];
        private final short[] skip = new short[1152 * 2];

        void seek(int frame) {
            Lame.decoderClose(h);
            h = Lame.decoderOpen();
            // 앞 프레임의 데이터를 빌려 쓰는 MP3도 있어, 조금 앞에서부터 풀어 버린다.
            next = Math.max(0, frame - 10);
            while (next < frame) read(skip);
        }

        /** 채널당 샘플 수. 끝이면 0. */
        int read(short[] stereo) {
            if (next >= frames) return 0;
            d.position(offsets[next]);
            d.get(buf, 0, sizes[next]);
            return Lame.decode(h, buf, sizes[next++], stereo);
        }

        @Override public void close() { Lame.decoderClose(h); }
    }

    /** 프레임마다 최대 진폭(0~1). 긴 파일은 중간중간 알려 준다. */
    void peaks(PeakListener listener) {
        float[] p = new float[frames];
        long h = Lame.decoderOpen();
        try {
            byte[] buf = new byte[2048];
            ByteBuffer d = data.duplicate();
            for (int i = 0; i < frames && !closed; i++) {
                d.position(offsets[i]);
                d.get(buf, 0, sizes[i]);
                p[i] = Lame.decodePeak(h, buf, sizes[i]) / 32768f;
                if (i % 2000 == 1999) listener.onPeaks(p, i + 1);
            }
        } finally {
            Lame.decoderClose(h);
        }
        if (!closed) listener.onPeaks(p, frames);
    }

    static String time(long ms) {
        long h = ms / 3600000;
        String s = String.format(java.util.Locale.US, "%02d:%02d.%d", ms / 60000 % 60, ms / 1000 % 60, ms / 100 % 10);
        return h > 0 ? h + ":" + s : s;
    }

    static String shortTime(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }
}
