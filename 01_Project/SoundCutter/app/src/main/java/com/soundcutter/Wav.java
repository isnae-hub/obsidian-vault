package com.soundcutter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 이 앱이 만드는 16bit PCM WAV(헤더 44바이트) 전용 처리. */
final class Wav {
    static final int RATE = 44100;
    static final int CHANNELS = 2;
    static final int FRAME = CHANNELS * 2;
    static final int HEADER = 44;

    static byte[] header(long dataLength) {
        ByteBuffer b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt((int) (36 + dataLength)).put("WAVE".getBytes());
        b.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) CHANNELS);
        b.putInt(RATE).putInt(RATE * FRAME).putShort((short) FRAME).putShort((short) 16);
        b.put("data".getBytes()).putInt((int) dataLength);
        return b.array();
    }

    /** 녹음 중 앱이 강제 종료돼도 파일 길이로 계산하므로 소리는 살아남는다. */
    static long dataLength(File f) {
        long n = Math.max(0, f.length() - HEADER);
        return n - n % FRAME;
    }

    static long durationMs(File f) {
        return dataLength(f) / FRAME * 1000 / RATE;
    }

    static void finish(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            r.write(header(dataLength(f)));
        }
    }

    private static long offset(long ms, long dataLength) {
        long bytes = ms * RATE / 1000 * FRAME;
        return Math.max(0, Math.min(bytes, dataLength));
    }

    /** [startMs, endMs) 구간을 새 파일로 저장. 재인코딩이 없어 음질 손실이 없다. 원본은 그대로 둔다. */
    static void trim(File src, File dst, long startMs, long endMs) throws IOException {
        long total = dataLength(src);
        long from = offset(startMs, total);
        long to = offset(endMs, total);
        if (to <= from) throw new IOException("선택 구간이 비어 있습니다");
        try (RandomAccessFile in = new RandomAccessFile(src, "r");
             FileOutputStream out = new FileOutputStream(dst)) {
            out.write(header(to - from));
            in.seek(HEADER + from);
            byte[] buf = new byte[65536];
            long left = to - from;
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new IOException("파일이 중간에 끝났습니다");
                out.write(buf, 0, n);
                left -= n;
            }
        }
    }

    /** 파형 표시용: 파일을 bars개 구간으로 나눠 각 구간의 최대 진폭(0~1)을 구한다. */
    static float[] peaks(File f, int bars) throws IOException {
        float[] p = new float[bars];
        long total = dataLength(f);
        if (total == 0) return p;
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            in.seek(HEADER);
            byte[] buf = new byte[65536];
            long pos = 0;
            while (pos < total) {
                int n = (int) Math.min(buf.length, total - pos);
                in.readFully(buf, 0, n);
                for (int i = 0; i + 1 < n; i += 2) {
                    int s = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                    int bar = (int) ((pos + i) * bars / total);
                    p[bar] = Math.max(p[bar], Math.abs(s) / 32768f);
                }
                pos += n;
            }
        }
        return p;
    }

    static String time(long ms) {
        return String.format(java.util.Locale.US, "%d:%02d.%d", ms / 60000, ms / 1000 % 60, ms / 100 % 10);
    }
}
