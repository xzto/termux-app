#include <jni.h>
#include <limits.h>
#include <stdlib.h>

#include <ghostty/vt.h>

#include "ghostty_vt_bridge.h"
#include "ghostty_vt_graphics.h"

static JavaVM *g_png_vm;
static jclass g_png_class;
static jmethodID g_png_decode;

static bool jni_decode_png(void *userdata, const GhosttyAllocator *allocator,
                           const uint8_t *data, size_t data_len,
                           GhosttySysImage *out) {
    (void)userdata;
    if (!allocator || !data || !out) return false;
    uint32_t width = 0, height = 0;
    if (!vt_png_validate(data, data_len, &width, &height)) return false;
    uint64_t expected = (uint64_t)width * (uint64_t)height * 4u;
    if (!expected || expected > VT_KITTY_MAX_IMAGE_BYTES) return false;

    JavaVM *vm = g_png_vm;
    jclass decoder = g_png_class;
    jmethodID decode = g_png_decode;
    if (!vm || !decoder || !decode) return false;

    JNIEnv *env = NULL;
    bool attached = false;
    jint status = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (status == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK || !env) return false;
        attached = true;
    } else if (status != JNI_OK || !env) {
        return false;
    }

    jbyteArray png = NULL;
    jbyteArray rgba = NULL;
    uint8_t *pixels = NULL;
    bool ok = false;

    png = (*env)->NewByteArray(env, (jsize)data_len);
    if (!png || (*env)->ExceptionCheck(env)) goto done;
    (*env)->SetByteArrayRegion(env, png, 0, (jsize)data_len, (const jbyte *)data);
    if ((*env)->ExceptionCheck(env)) goto done;

    {
        jobject result = (*env)->CallStaticObjectMethod(env, decoder, decode, png);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            if (result) (*env)->DeleteLocalRef(env, result);
            goto done;
        }
        if (!result) goto done;
        rgba = (jbyteArray)result;
    }

    {
        jsize length = (*env)->GetArrayLength(env, rgba);
        if (length < 0 || (uint64_t)(uint32_t)length != expected) goto done;
    }

    pixels = ghostty_alloc(allocator, (size_t)expected);
    if (!pixels) goto done;
    (*env)->GetByteArrayRegion(env, rgba, 0, (jsize)expected, (jbyte *)pixels);
    if ((*env)->ExceptionCheck(env)) goto done;

    out->width = width;
    out->height = height;
    out->data = pixels;
    out->data_len = (size_t)expected;
    pixels = NULL;
    ok = true;

done:
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (png) (*env)->DeleteLocalRef(env, png);
    if (rgba) (*env)->DeleteLocalRef(env, rgba);
    if (pixels) ghostty_free(allocator, pixels, (size_t)expected);
    if (attached) (*vm)->DetachCurrentThread(vm);
    return ok;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if (!vm || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env)
        return JNI_ERR;

    jclass local = (*env)->FindClass(env, "com/termux/terminal/GhosttyPngDecoder");
    if (!local || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        if (local) (*env)->DeleteLocalRef(env, local);
        return JNI_VERSION_1_6;
    }
    jclass global = (jclass)(*env)->NewGlobalRef(env, local);
    (*env)->DeleteLocalRef(env, local);
    if (!global || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        if (global) (*env)->DeleteGlobalRef(env, global);
        return JNI_VERSION_1_6;
    }

    jmethodID method = (*env)->GetStaticMethodID(env, global, "decode", "([B)[B");
    if (!method || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteGlobalRef(env, global);
        return JNI_VERSION_1_6;
    }

    g_png_vm = vm;
    g_png_class = global;
    g_png_decode = method;
    if (ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, (const void *)jni_decode_png) !=
        GHOSTTY_SUCCESS) {
        (void)ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, NULL);
        (*env)->DeleteGlobalRef(env, global);
        g_png_vm = NULL;
        g_png_class = NULL;
        g_png_decode = NULL;
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void)reserved;
    // Unregister before dropping the class ref so no callback can observe a
    // stale global reference after the library leaves memory.
    if (g_png_decode) (void)ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, NULL);
    jclass decoder = g_png_class;
    g_png_vm = NULL;
    g_png_class = NULL;
    g_png_decode = NULL;
    if (!vm || !decoder) return;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env)
        return;
    (*env)->DeleteGlobalRef(env, decoder);
}

static GhosttyVt *owner(jlong handle) {
    return (GhosttyVt *)(uintptr_t)handle;
}

static jintArray copy_int_array(JNIEnv *env, const int32_t *words, size_t count) {
    if (count > INT_MAX) return NULL;
    jintArray result = (*env)->NewIntArray(env, (jsize)count);
    if (result && count)
        (*env)->SetIntArrayRegion(env, result, 0, (jsize)count, (const jint *)words);
    return result;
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

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeFeedChunked(JNIEnv *env, jclass cls, jlong handle,
                                                   jbyteArray bytes, jint offset, jint length) {
    (void)cls;
    if (!bytes || length < 0 || offset < 0) return NULL;
    uint8_t *copy = length ? malloc((size_t)length) : NULL;
    if (length && !copy) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT input allocation failed");
        return NULL;
    }
    if (length) (*env)->GetByteArrayRegion(env, bytes, offset, length, (jbyte *)copy);
    if ((*env)->ExceptionCheck(env)) {
        free(copy);
        return NULL;
    }
    size_t consumed = 0;
    VtFeedStatus status = vt_feed_chunked(owner(handle), copy, (size_t)length, &consumed);
    free(copy);
    if (consumed > INT_MAX) return NULL;
    jint words[2] = { (jint)consumed, (jint)status };
    return copy_int_array(env, words, 2);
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

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeDrainStream(JNIEnv *env, jclass cls, jlong handle,
                                                   jint max_length) {
    (void)cls;
    if (max_length < 0) return NULL;
    size_t pending = vt_stream_reply_count(owner(handle));
    size_t count = pending < (size_t)max_length ? pending : (size_t)max_length;
    if (count > INT_MAX) return NULL;
    uint8_t *copy = count ? malloc(count) : NULL;
    if (count && !copy) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT reply allocation failed");
        return NULL;
    }
    size_t drained = copy ? vt_stream_drain(owner(handle), copy, count) : 0;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)drained);
    if (result && drained) (*env)->SetByteArrayRegion(env, result, 0, (jsize)drained, (jbyte *)copy);
    free(copy);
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

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeEncodeMouse(
    JNIEnv *env, jclass cls, jlong handle, jint action, jint button, jint mods,
    jint column, jint row) {
    (void)cls;
    if (action < VT_MOUSE_ACTION_PRESS || action > VT_MOUSE_ACTION_MOTION ||
        button < VT_MOUSE_BUTTON_UNKNOWN || button > VT_MOUSE_BUTTON_ELEVEN ||
        mods < 0 || mods > ((1 << 10) - 1))
        return NULL;
    VtMouseInput input = {
        .action = action,
        .button = button,
        .mods = mods,
        .column = column,
        .row = row,
    };
    uint8_t output[VT_MOUSE_OUTPUT_LIMIT];
    size_t length = 0;
    if (vt_encode_mouse(owner(handle), &input, output, &length) != 0) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)length);
    if (result && length)
        (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)output);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeNotificationCount(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jint)vt_notification_count(owner(handle));
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeNotification(JNIEnv *env, jclass cls, jlong handle,
                                                     jint index, jint field) {
    (void)cls;
    if (index < 0 || (field != 0 && field != 1)) return NULL;
    uint8_t *title = NULL, *body = NULL;
    size_t title_length = 0, body_length = 0;
    if (!vt_copy_notification(owner(handle), (size_t)index, &title, &title_length,
                              &body, &body_length)) return NULL;
    const uint8_t *copy = field == 0 ? title : body;
    size_t length = field == 0 ? title_length : body_length;
    jbyteArray result = NULL;
    if (length <= INT_MAX) {
        result = (*env)->NewByteArray(env, (jsize)length);
        if (result && length)
            (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)copy);
    }
    free(title);
    free(body);
    return result;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClearNotifications(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    vt_clear_notifications(owner(handle));
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeOsc99Count(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jint)vt_osc99_notification_count(owner(handle));
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeOsc99Notification(JNIEnv *env, jclass cls, jlong handle,
                                                         jint index) {
    (void)cls;
    if (index < 0) return NULL;
    uint8_t *content = NULL;
    size_t length = 0;
    if (!vt_copy_osc99_notification(owner(handle), (size_t)index, &content, &length))
        return NULL;
    jbyteArray result = NULL;
    if (length <= INT_MAX) {
        result = (*env)->NewByteArray(env, (jsize)length);
        if (result && length)
            (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)content);
    }
    free(content);
    return result;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClearOsc99Notifications(JNIEnv *env, jclass cls,
                                                                 jlong handle) {
    (void)env;
    (void)cls;
    vt_clear_osc99_notifications(owner(handle));
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeConsumeNotificationReset(JNIEnv *env, jclass cls,
                                                                 jlong handle) {
    (void)env;
    (void)cls;
    return vt_take_notification_reset(owner(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClipboardRequestCount(JNIEnv *env, jclass cls,
                                                              jlong handle) {
    (void)env;
    (void)cls;
    return (jint)vt_clipboard_request_count(owner(handle));
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClipboardRequest(JNIEnv *env, jclass cls, jlong handle,
                                                        jint index) {
    (void)cls;
    if (index < 0) return NULL;
    uint8_t *content = NULL;
    size_t length = 0;
    bool bel = false;
    if (!vt_copy_clipboard_request(owner(handle), (size_t)index, &content, &length, &bel))
        return NULL;
    jbyteArray result = NULL;
    if (length <= INT_MAX) {
        result = (*env)->NewByteArray(env, (jsize)length);
        if (result && length)
            (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)content);
    }
    free(content);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClipboardRequestBel(JNIEnv *env, jclass cls,
                                                           jlong handle, jint index) {
    (void)env;
    (void)cls;
    if (index < 0) return -1;
    bool bel = false;
    if (!vt_clipboard_request_bel(owner(handle), (size_t)index, &bel)) return -1;
    return bel ? 1 : 0;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClearClipboardRequests(JNIEnv *env, jclass cls,
                                                               jlong handle) {
    (void)env;
    (void)cls;
    vt_clear_clipboard_requests(owner(handle));
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeConsumeClipboardReset(JNIEnv *env, jclass cls,
                                                              jlong handle) {
    (void)env;
    (void)cls;
    return vt_take_clipboard_reset(owner(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeProgress(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    int32_t state, percent;
    bool valid;
    if (!vt_get_progress(owner(handle), &state, &percent, &valid)) return NULL;
    int32_t words[3] = {state, percent, valid ? 1 : 0};
    return copy_int_array(env, words, 3);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeRenderHeld(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return vt_render_held(owner(handle)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeMode(JNIEnv *env, jclass cls, jlong handle, jint mode) {
    (void)env;
    (void)cls;
    if (mode < 0 || mode > 0x7fff) return -1;
    bool enabled;
    if (!vt_mode(owner(handle), (uint16_t)mode, &enabled)) return -1;
    return enabled ? 1 : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSetColorScheme(JNIEnv *env, jclass cls, jlong handle,
                                                       jboolean valid, jboolean dark) {
    (void)env;
    (void)cls;
    return vt_set_color_scheme(owner(handle), valid == JNI_TRUE, dark == JNI_TRUE)
        ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeEncodeFocus(JNIEnv *env, jclass cls, jlong handle,
                                                    jboolean gained) {
    (void)cls;
    uint8_t output[VT_FOCUS_OUTPUT_LIMIT];
    size_t length = 0;
    if (!vt_encode_focus(owner(handle), gained == JNI_TRUE, output, &length)) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)length);
    if (result && length)
        (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)output);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeEncodeColorScheme(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    uint8_t output[VT_COLOR_SCHEME_OUTPUT_LIMIT];
    size_t length = 0;
    if (!vt_encode_color_scheme(owner(handle), output, &length)) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)length);
    if (result && length)
        (*env)->SetByteArrayRegion(env, result, 0, (jsize)length, (jbyte *)output);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSetResizeWindowEnabled(JNIEnv *env, jclass cls,
                                                               jlong handle, jboolean enabled) {
    (void)env;
    (void)cls;
    return vt_set_resize_window_enabled(owner(handle), enabled == JNI_TRUE)
        ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeTakeResizeRequest(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    int32_t rows, columns;
    if (!vt_take_resize_request(owner(handle), &rows, &columns)) return NULL;
    int32_t words[2] = {rows, columns};
    return copy_int_array(env, words, 2);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeDestroy(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    vt_destroy(owner(handle));
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeState(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    VtState state;
    if (!vt_get_state(owner(handle), &state)) return NULL;
    int32_t words[12] = {
        state.columns, state.rows, state.history_rows, state.viewport_top_row,
        state.cursor_col, state.cursor_row, state.cursor_style, state.scroll_counter,
        state.foreground, state.background, state.cursor_color, (int32_t)state.flags,
    };
    return copy_int_array(env, words, 12);
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeCopyRow(JNIEnv *env, jclass cls, jlong handle,
                                              jint external_row) {
    (void)cls;
    size_t count;
    int32_t *row = vt_copy_row(owner(handle), external_row, &count);
    if (!row) return NULL;
    jintArray result = copy_int_array(env, row, count);
    free(row);
    return result;
}

JNIEXPORT jintArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeCopyPalette(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    int32_t palette[VT_PALETTE_SIZE];
    if (!vt_copy_palette(owner(handle), palette)) return NULL;
    return copy_int_array(env, palette, VT_PALETTE_SIZE);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSetPalette(JNIEnv *env, jclass cls, jlong handle,
                                                 jintArray palette) {
    (void)cls;
    if (!palette || (*env)->GetArrayLength(env, palette) != VT_PALETTE_SIZE) return JNI_FALSE;
    int32_t values[VT_PALETTE_SIZE];
    (*env)->GetIntArrayRegion(env, palette, 0, VT_PALETTE_SIZE, (jint *)values);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    return vt_set_palette(owner(handle), values);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeResetPalette(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return vt_reset_palette(owner(handle));
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSetColor(JNIEnv *env, jclass cls, jlong handle,
                                               jint slot, jint argb) {
    (void)env;
    (void)cls;
    if (slot < VT_COLOR_FOREGROUND || slot > VT_COLOR_CURSOR) return JNI_FALSE;
    return vt_set_color(owner(handle), (VtColorSlot)slot, argb);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeResetColor(JNIEnv *env, jclass cls, jlong handle,
                                                 jint slot) {
    (void)env;
    (void)cls;
    if (slot < VT_COLOR_FOREGROUND || slot > VT_COLOR_CURSOR) return JNI_FALSE;
    return vt_reset_color(owner(handle), (VtColorSlot)slot);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeScrollViewport(JNIEnv *env, jclass cls, jlong handle,
                                                     jint delta_rows) {
    (void)env;
    (void)cls;
    return vt_scroll_viewport(owner(handle), delta_rows);
}

JNIEXPORT jboolean JNICALL
Java_com_termux_terminal_GhosttyVt_nativeSetViewportRow(JNIEnv *env, jclass cls, jlong handle,
                                                     jint row) {
    (void)env;
    (void)cls;
    if (row < 0) return JNI_FALSE;
    return vt_set_viewport_row(owner(handle), (uint32_t)row);
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeClearScrollCounter(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    vt_clear_scroll_counter(owner(handle));
}

JNIEXPORT jint JNICALL
Java_com_termux_terminal_GhosttyVt_nativeTakeEvents(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jint)vt_take_events(owner(handle));
}

JNIEXPORT jlong JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsPrepare(JNIEnv *env, jclass cls, jlong handle,
                                                       jlong now_ms) {
    (void)cls;
    GhosttyVt *vt = owner(handle);
    if (!vt) return 0;
    VtGraphicsFrame *frame = malloc(sizeof(*frame));
    if (!frame) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT graphics frame allocation failed");
        return 0;
    }
    uint64_t now = now_ms < 0 ? 0 : (uint64_t)now_ms;
    if (!vt_graphics_prepare(vt, now, frame)) {
        vt_graphics_frame_free(frame);
        free(frame);
        return 0;
    }
    return (jlong)(uintptr_t)frame;
}

JNIEXPORT jlongArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsFrameCopy(JNIEnv *env, jclass cls,
                                                         jlong frame_handle) {
    (void)cls;
    VtGraphicsFrame *frame = (VtGraphicsFrame *)(uintptr_t)frame_handle;
    if (!frame || frame->placement_count > VT_KITTY_MAX_PLACEMENTS) return NULL;
    if (frame->placement_count && !frame->placements) return NULL;
    const size_t fields = 19;
    if (frame->placement_count > (SIZE_MAX - 4) / fields) return NULL;
    size_t total = 4 + frame->placement_count * fields;
    if (total > INT_MAX) return NULL;
    jlong *words = malloc(total * sizeof(*words));
    if (!words) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT graphics frame copy allocation failed");
        return NULL;
    }
    words[0] = (jlong)frame->placements_generation;
    words[1] = (jlong)frame->storage_generation;
    words[2] = (jlong)frame->next_animation_ms;
    words[3] = (jlong)frame->placement_count;
    for (size_t i = 0; i < frame->placement_count; i++) {
        const VtImagePlacement *p = &frame->placements[i];
        jlong *dst = words + 4 + i * fields;
        dst[0] = (jlong)p->protocol;
        dst[1] = (jlong)p->image_id;
        dst[2] = (jlong)p->image_generation;
        dst[3] = (jlong)p->layer;
        dst[4] = (jlong)p->z;
        dst[5] = (jlong)p->viewport_col;
        dst[6] = (jlong)p->viewport_row;
        dst[7] = (jlong)p->grid_cols;
        dst[8] = (jlong)p->grid_rows;
        dst[9] = (jlong)p->cell_offset_x;
        dst[10] = (jlong)p->cell_offset_y;
        dst[11] = (jlong)p->pixel_width;
        dst[12] = (jlong)p->pixel_height;
        dst[13] = (jlong)p->source_x;
        dst[14] = (jlong)p->source_y;
        dst[15] = (jlong)p->source_width;
        dst[16] = (jlong)p->source_height;
        dst[17] = (jlong)p->kitty_placement_id;
        dst[18] = (jlong)p->kitty_kind;
    }
    jlongArray result = (*env)->NewLongArray(env, (jsize)total);
    if (result)
        (*env)->SetLongArrayRegion(env, result, 0, (jsize)total, words);
    free(words);
    return result;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsFrameFree(JNIEnv *env, jclass cls,
                                                         jlong frame_handle) {
    (void)env;
    (void)cls;
    VtGraphicsFrame *frame = (VtGraphicsFrame *)(uintptr_t)frame_handle;
    if (!frame) return;
    vt_graphics_frame_free(frame);
    free(frame);
}

JNIEXPORT jlong JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsFetchImage(JNIEnv *env, jclass cls, jlong handle,
                                                          jlong image_id, jlong generation,
                                                          jint max_bytes) {
    (void)cls;
    GhosttyVt *vt = owner(handle);
    if (!vt || image_id < 0 || image_id > UINT32_MAX || max_bytes < 0) return 0;
    VtImagePixels *pixels = malloc(sizeof(*pixels));
    if (!pixels) {
        jclass error = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (error) (*env)->ThrowNew(env, error, "VT graphics pixels allocation failed");
        return 0;
    }
    if (!vt_graphics_fetch_image(vt, (uint32_t)image_id, (uint64_t)generation,
                                 (uint32_t)max_bytes, pixels)) {
        free(pixels);
        return 0;
    }
    return (jlong)(uintptr_t)pixels;
}

JNIEXPORT jlongArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsPixelsInfo(JNIEnv *env, jclass cls,
                                                          jlong pixels_handle) {
    (void)cls;
    VtImagePixels *pixels = (VtImagePixels *)(uintptr_t)pixels_handle;
    if (!pixels) return NULL;
    jlong info[5] = {
        (jlong)pixels->width,
        (jlong)pixels->height,
        (jlong)pixels->format,
        (jlong)pixels->generation,
        (jlong)pixels->length,
    };
    jlongArray result = (*env)->NewLongArray(env, 5);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, 5, info);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsPixelsCopy(JNIEnv *env, jclass cls,
                                                          jlong pixels_handle) {
    (void)cls;
    VtImagePixels *pixels = (VtImagePixels *)(uintptr_t)pixels_handle;
    if (!pixels || pixels->length > INT_MAX || (pixels->length && !pixels->pixels)) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)pixels->length);
    if (result && pixels->length)
        (*env)->SetByteArrayRegion(env, result, 0, (jsize)pixels->length, (jbyte *)pixels->pixels);
    return result;
}

JNIEXPORT void JNICALL
Java_com_termux_terminal_GhosttyVt_nativeGraphicsPixelsFree(JNIEnv *env, jclass cls,
                                                          jlong pixels_handle) {
    (void)env;
    (void)cls;
    VtImagePixels *pixels = (VtImagePixels *)(uintptr_t)pixels_handle;
    if (!pixels) return;
    vt_graphics_pixels_free(pixels);
    free(pixels);
}
