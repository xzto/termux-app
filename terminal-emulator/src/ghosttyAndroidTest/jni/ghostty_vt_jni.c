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

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeKeyboardSupported(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return vt_keyboard_supported(owner(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeEncodeKey(
    JNIEnv *env, jclass cls, jlong handle, jint key, jint action, jint mods,
    jint consumed_mods, jbyteArray utf8, jint unshifted_codepoint, jboolean composing) {
    (void)cls;
    if (key < 0 || key > UINT8_MAX || action < 0 || action > VT_KEY_ACTION_REPEAT ||
        mods < 0 || mods > UINT16_MAX || consumed_mods < 0 || consumed_mods > UINT16_MAX)
        return NULL;
    jsize utf8_len = utf8 ? (*env)->GetArrayLength(env, utf8) : 0;
    if (utf8_len < 0 || utf8_len > VT_KEY_TEXT_LIMIT) return NULL;
    uint8_t *copy = utf8_len ? malloc((size_t)utf8_len) : NULL;
    if (utf8_len && !copy) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT key text allocation failed");
        return NULL;
    }
    if (utf8_len) {
        (*env)->GetByteArrayRegion(env, utf8, 0, utf8_len, (jbyte *)copy);
        if ((*env)->ExceptionCheck(env)) {
            free(copy);
            return NULL;
        }
    }
    VtKeyInput input = {
        .key = (uint8_t)key,
        .action = (uint8_t)action,
        .mods = (uint16_t)mods,
        .consumed_mods = (uint16_t)consumed_mods,
        .utf8 = copy,
        .utf8_len = (size_t)utf8_len,
        .unshifted_codepoint = (uint32_t)unshifted_codepoint,
        .composing = composing == JNI_TRUE,
    };
    uint8_t *encoded = NULL;
    size_t encoded_len = 0;
    int result = vt_encode_key(owner(handle), &input, &encoded, &encoded_len);
    free(copy);
    if (result != 0) return NULL;
    jbyteArray output = (*env)->NewByteArray(env, (jsize)encoded_len);
    if (output && encoded_len)
        (*env)->SetByteArrayRegion(env, output, 0, (jsize)encoded_len, (jbyte *)encoded);
    free(encoded);
    return output;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeDestroy(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    vt_destroy(owner(handle));
}
