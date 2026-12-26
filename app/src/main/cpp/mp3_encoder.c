#include <jni.h>
#include <stdint.h>

#include "lame.h"

#define LAME(handle) ((lame_global_flags *) (intptr_t) (handle))
#define NATIVE(type, name) \
    JNIEXPORT type JNICALL Java_com_seda_recorder_files_Mp3Encoder_##name

NATIVE(jlong, nativeOpen)(JNIEnv *env, jclass cls, jint inRate, jint outRate, jint channels,
                          jint kbps) {
    lame_global_flags *gf = lame_init();
    if (!gf) return 0;
    lame_set_in_samplerate(gf, inRate);
    lame_set_out_samplerate(gf, outRate);
    lame_set_num_channels(gf, channels);
    lame_set_mode(gf, channels == 1 ? MONO : JOINT_STEREO);
    lame_set_VBR(gf, vbr_off);
    lame_set_brate(gf, kbps);
    lame_set_quality(gf, 3);
    lame_set_bWriteVbrTag(gf, 1);
    lame_set_write_id3tag_automatic(gf, 0);
    if (lame_init_params(gf) < 0) {
        lame_close(gf);
        return 0;
    }
    return (jlong) (intptr_t) gf;
}

/* Returns the number of MP3 bytes written to out, or a negative LAME error code. */
NATIVE(jint, nativeEncode)(JNIEnv *env, jclass cls, jlong handle, jshortArray pcm, jint frames,
                           jbyteArray out) {
    lame_global_flags *gf = LAME(handle);
    jsize outSize = (*env)->GetArrayLength(env, out);
    jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!in) return -2;
    jbyte *mp3 = (*env)->GetByteArrayElements(env, out, NULL);
    if (!mp3) {
        (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
        return -2;
    }
    int written = lame_get_num_channels(gf) == 1
            ? lame_encode_buffer(gf, in, in, frames, (unsigned char *) mp3, outSize)
            : lame_encode_buffer_interleaved(gf, in, frames, (unsigned char *) mp3, outSize);
    (*env)->ReleaseByteArrayElements(env, out, mp3, 0);
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    return written;
}

NATIVE(jint, nativeFlush)(JNIEnv *env, jclass cls, jlong handle, jbyteArray out) {
    jsize outSize = (*env)->GetArrayLength(env, out);
    jbyte *mp3 = (*env)->GetByteArrayElements(env, out, NULL);
    if (!mp3) return -2;
    int written = lame_encode_flush(LAME(handle), (unsigned char *) mp3, outSize);
    (*env)->ReleaseByteArrayElements(env, out, mp3, 0);
    return written;
}

/* The finished first frame, which tells players the exact length of the file. */
NATIVE(jint, nativeInfoFrame)(JNIEnv *env, jclass cls, jlong handle, jbyteArray out) {
    jsize outSize = (*env)->GetArrayLength(env, out);
    jbyte *mp3 = (*env)->GetByteArrayElements(env, out, NULL);
    if (!mp3) return 0;
    size_t size = lame_get_lametag_frame(LAME(handle), (unsigned char *) mp3, (size_t) outSize);
    (*env)->ReleaseByteArrayElements(env, out, mp3, 0);
    return size <= (size_t) outSize ? (jint) size : 0;
}

NATIVE(void, nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    lame_close(LAME(handle));
}
