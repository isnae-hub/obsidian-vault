package com.soundcutter;

/** LAME 3.100 (LGPL) 네이티브 연결. */
final class Lame {
    static { System.loadLibrary("mp3"); }

    static native long open(int sampleRate, int kbps);
    static native int encode(long h, short[] interleaved, int frames, byte[] out);
    static native int flush(long h, byte[] out);
    static native void close(long h);

    static native long decoderOpen();
    static native int decodePeak(long h, byte[] frame, int length);
    static native int decode(long h, byte[] frame, int length, short[] stereoOut);
    static native void decoderClose(long h);
}
