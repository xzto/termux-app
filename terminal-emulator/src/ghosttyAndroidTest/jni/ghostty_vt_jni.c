#include <jni.h>
#include <limits.h>
#include <stdlib.h>

#include "ghostty_vt_bridge.h"

static GhosttyVt *owner(jlong handle) {
    return (GhosttyVt *)(uintptr_t)handle;
}

JNIEXPORT jlong JNICALL
Java_com_termux_terminal_GhosttyVt_nativeCreate(JNIEnv *env, jclass cls, jint cols, jint rows,
                                              jint cell_width, jint cell_height) {
    (void)env;
    (void)cls;
    return (jlong)(uintptr_t)vt_create_pixels(cols, rows, cell_width, cell_height);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeFeed(JNIEnv *env, jclass cls, jlong handle,
                                            jbyteArray bytes, jint offset, jint length) {
    (void)cls;
    uint8_t *copy = malloc((size_t)length);
    if (!copy) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT input allocation failed");
        return JNI_FALSE;
    }
    (*env)->GetByteArrayRegion(env, bytes, offset, length, (jbyte *)copy);
    bool ok = !(*env)->ExceptionCheck(env) && vt_feed(owner(handle), copy, (size_t)length);
    free(copy);
    return ok;
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeResize(JNIEnv *env, jclass cls, jlong handle,
                                              jint cols, jint rows, jint cell_width, jint cell_height) {
    (void)env;
    (void)cls;
    return vt_resize_pixels(owner(handle), cols, rows, cell_width, cell_height);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeReset(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return vt_reset(owner(handle));
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeMetadata(JNIEnv *env, jclass cls, jlong handle, jint field) {
    (void)cls;
    size_t length;
    uint8_t *copy = vt_copy_metadata(owner(handle), (VtMetadata)field, &length);
    if (!copy) return NULL;
    jbyteArray result = NULL;
    if (length <= INT_MAX) {
        result = (*env)->NewByteArray(env, (jsize)length);
        if (result && length) (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)copy);
    }
    free(copy);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeConsumeMetadataChanged(JNIEnv *env, jclass cls,
                                                               jlong handle, jint field) {
    (void)env;
    (void)cls;
    return vt_take_metadata_changed(owner(handle), (VtMetadata)field) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeColors(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    int32_t colors[VT_COLOR_COUNT];
    if (!vt_copy_colors(owner(handle), colors)) return NULL;
    jintArray result = (*env)->NewIntArray(env, VT_COLOR_COUNT);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, VT_COLOR_COUNT, colors);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeHyperlink(JNIEnv *env, jclass cls, jlong handle,
                                                  jint x, jint y) {
    (void)cls;
    size_t length;
    uint8_t *copy = vt_copy_hyperlink(owner(handle), x, y, &length);
    if (!copy) return NULL;
    jbyteArray result = NULL;
    if (length <= INT_MAX) {
        result = (*env)->NewByteArray(env, (jsize)length);
        if (result && length) (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)copy);
    }
    free(copy);
    return result;
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSnapshot(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    size_t count;
    int32_t *frame = vt_snapshot(owner(handle), &count);
    if (!frame) return NULL;
    jintArray result = (*env)->NewIntArray(env, (jsize)count);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, (jsize)count, frame);
    free(frame);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeDrain(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    uint8_t replies[VT_REPLY_LIMIT];
    jsize count = (jsize)vt_reply_count(owner(handle));
    jbyteArray result = (*env)->NewByteArray(env, count);
    if (!result) return NULL;
    vt_drain(owner(handle), replies);
    if (count) (*env)->SetByteArrayRegion(env, result, 0, count, (jbyte *)replies);
    return result;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeDestroy(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    vt_destroy(owner(handle));
}
