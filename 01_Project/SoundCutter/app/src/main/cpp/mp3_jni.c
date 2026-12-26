#include <jni.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdlib.h>
#include "lame.h"

#define FN(name) JNIEXPORT JNICALL Java_com_soundcutter_Lame_##name

static void quiet(const char *f, va_list ap) { (void) f; (void) ap; }

jlong FN(open)(JNIEnv *e, jclass c, jint rate, jint kbps) {
    lame_t g = lame_init();
    if (!g) return 0;
    lame_set_errorf(g, quiet);
    lame_set_num_channels(g, 2);
    lame_set_in_samplerate(g, rate);
    lame_set_out_samplerate(g, rate);
    lame_set_brate(g, kbps);
    lame_set_quality(g, 5);
    /* 프레임이 서로 의존하지 않게 해서, 프레임 단위로 잘라도 음이 깨지지 않게 한다. */
    lame_set_disable_reservoir(g, 1);
    lame_set_bWriteVbrTag(g, 0);
    lame_set_write_id3tag_automatic(g, 0);
    if (lame_init_params(g) < 0) { lame_close(g); return 0; }
    return (jlong) (intptr_t) g;
}

jint FN(encode)(JNIEnv *e, jclass c, jlong h, jshortArray pcm, jint frames, jbyteArray out) {
    jshort *in = (*e)->GetShortArrayElements(e, pcm, 0);
    jbyte *o = (*e)->GetByteArrayElements(e, out, 0);
    int n = lame_encode_buffer_interleaved((lame_t) (intptr_t) h, in, frames,
                                           (unsigned char *) o, (*e)->GetArrayLength(e, out));
    (*e)->ReleaseShortArrayElements(e, pcm, in, JNI_ABORT);
    (*e)->ReleaseByteArrayElements(e, out, o, 0);
    return n;
}

jint FN(flush)(JNIEnv *e, jclass c, jlong h, jbyteArray out) {
    jbyte *o = (*e)->GetByteArrayElements(e, out, 0);
    int n = lame_encode_flush((lame_t) (intptr_t) h, (unsigned char *) o, (*e)->GetArrayLength(e, out));
    (*e)->ReleaseByteArrayElements(e, out, o, 0);
    return n;
}

void FN(close)(JNIEnv *e, jclass c, jlong h) { lame_close((lame_t) (intptr_t) h); }

jlong FN(decoderOpen)(JNIEnv *e, jclass c) {
    hip_t h = hip_decode_init();
    if (h) { hip_set_errorf(h, quiet); hip_set_debugf(h, quiet); hip_set_msgf(h, quiet); }
    return (jlong) (intptr_t) h;
}

/* 프레임 하나를 풀어 최대 진폭(0~32768)을 돌려준다. */
jint FN(decodePeak)(JNIEnv *e, jclass c, jlong h, jbyteArray data, jint len) {
    short l[4608], r[4608];
    int peak = 0, n, i;
    mp3data_struct info = {0};
    jbyte *d = (*e)->GetByteArrayElements(e, data, 0);
    n = hip_decode1_headers((hip_t) (intptr_t) h, (unsigned char *) d, len, l, r, &info);
    (*e)->ReleaseByteArrayElements(e, data, d, JNI_ABORT);
    for (i = 0; i < n; i++) {
        int a = abs(l[i]), b = info.stereo == 2 ? abs(r[i]) : 0;
        if (a > peak) peak = a;
        if (b > peak) peak = b;
    }
    return peak;
}

/* 프레임 하나를 스테레오 PCM으로 푼다. 채널당 샘플 수를 돌려준다. */
jint FN(decode)(JNIEnv *e, jclass c, jlong h, jbyteArray data, jint len, jshortArray out) {
    short l[4608], r[4608];
    int n, i, room = (*e)->GetArrayLength(e, out) / 2;
    mp3data_struct info = {0};
    jbyte *d = (*e)->GetByteArrayElements(e, data, 0);
    n = hip_decode1_headers((hip_t) (intptr_t) h, (unsigned char *) d, len, l, r, &info);
    (*e)->ReleaseByteArrayElements(e, data, d, JNI_ABORT);
    if (n <= 0) return 0;
    if (n > room) n = room;
    jshort *o = (*e)->GetShortArrayElements(e, out, 0);
    for (i = 0; i < n; i++) {
        o[2 * i] = l[i];
        o[2 * i + 1] = info.stereo == 2 ? r[i] : l[i];
    }
    (*e)->ReleaseShortArrayElements(e, out, o, 0);
    return n;
}

void FN(decoderClose)(JNIEnv *e, jclass c, jlong h) { hip_decode_exit((hip_t) (intptr_t) h); }
