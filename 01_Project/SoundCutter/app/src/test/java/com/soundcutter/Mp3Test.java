package com.soundcutter;

import java.io.File;
import java.io.FileOutputStream;

/** PC용 시험: 3초(무음, 큰 소리, 작은 소리)를 인코딩해 자르기 결과를 확인. */
public class Mp3Test {
    static void check(boolean ok, String m) { if (!ok) throw new AssertionError(m); System.out.println("ok  " + m); }

    static float level(Mp3 m, long from, long to) {
        float[][] keep = new float[1][];
        m.peaks((p, n) -> keep[0] = p);
        float max = 0;
        for (int i = (int) (from / 26.122); i < to / 26.122 && i < m.frames; i++) max = Math.max(max, keep[0][i]);
        return max;
    }

    public static void main(String[] a) throws Exception {
        File src = File.createTempFile("src", ".mp3"), dst = File.createTempFile("dst", ".mp3");
        long h = Lame.open(44100, 192);
        byte[] out = new byte[20000];
        try (FileOutputStream o = new FileOutputStream(src)) {
            short[] pcm = new short[2000];
            for (int t = 0; t < 132300; t += 1000) {
                double amp = t < 44100 ? 0 : t < 88200 ? 24000 : 3000;
                for (int i = 0; i < 1000; i++)
                    pcm[2 * i] = pcm[2 * i + 1] = (short) (amp * Math.sin((t + i) * 2 * Math.PI * 440 / 44100));
                o.write(out, 0, Lame.encode(h, pcm, 1000, out));
            }
            o.write(out, 0, Lame.flush(h, out));
        }
        Lame.close(h);
        try (Mp3 m = new Mp3(src)) {
            check(Math.abs(m.durationMs() - 3000) < 90, "길이 " + m.durationMs());
            check(level(m, 0, 900) < 0.01, "앞 1초 무음");
            check(Math.abs(level(m, 1200, 1900) - 0.73) < 0.05, "가운데 큰 소리");
            check(Math.abs(level(m, 2200, 2900) - 0.09) < 0.02, "뒤 작은 소리");
            try (Mp3.Decoder d = m.new Decoder()) {
                short[] pcm = new short[2304];
                int[][] want = {{1500, 24000}, {2500, 3000}, {500, 0}, {1200, 24000}};
                for (int[] w : want) {
                    d.seek(m.frameAt(w[0]));
                    int n = 0, peak = 0;
                    for (int k = 0; k < 4; k++) {
                        int got = d.read(pcm);
                        n += got;
                        for (int i = 0; i < got * 2; i++) peak = Math.max(peak, Math.abs(pcm[i]));
                    }
                    check(n >= 3 * 1152 && Math.abs(peak - w[1]) < 1500, "위치 이동 재생 " + w[0] + "ms: 샘플 " + n + ", 크기 " + peak);
                }
            }
            m.write(dst, 1200, 1900);
            try (Mp3 c = new Mp3(dst)) {
                check(Math.abs(c.durationMs() - 700) < 30, "구간 남기기 길이 " + c.durationMs());
                check(Math.abs(level(c, 100, 700) - 0.73) < 0.05, "구간 남기기 소리");
            }
            m.write(dst, 0, 900, 2200, 9999);
            try (Mp3 c = new Mp3(dst)) {
                check(level(c, 0, 9999) < 0.12, "구간 지우기: 큰 소리 사라짐, 길이 " + c.durationMs());
            }
            try { m.write(dst, 500, 500); check(false, "빈 구간"); } catch (java.io.IOException e) { check(true, "빈 구간 거부"); }
        }
        if (a.length > 0) try (Mp3 m = new Mp3(new File(a[0]))) {
            long t = System.nanoTime();
            m.peaks((p, n) -> { });
            System.out.println(a[0] + " " + m.durationMs() + "ms, 파형 분석 " + (System.nanoTime() - t) / 1000000 + "ms");
        }
    }
}
