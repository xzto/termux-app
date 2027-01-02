#include "ghostty_vt_bridge.h"
#include "ghostty_vt_graphics.h"
#include "ghostty_vt_internal.h"

#include <ghostty/vt.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

static bool allocation_size(size_t len, uint8_t alignment, size_t *out) {
    if (!len || alignment >= sizeof(size_t) * 8) return false;
    size_t align = (size_t)1 << alignment;
    if (len > SIZE_MAX - sizeof(void *) ||
        align > SIZE_MAX - len - sizeof(void *))
        return false;
    *out = len + align - 1 + sizeof(void *);
    return true;
}

static void *aligned_block(uint8_t *raw, uint8_t alignment) {
    size_t align = (size_t)1 << alignment;
    uintptr_t base = (uintptr_t)raw + sizeof(void *);
    uintptr_t aligned = (base + align - 1) & ~(uintptr_t)(align - 1);
    ((void **)aligned)[-1] = raw;
    return (void *)aligned;
}

static void *budget_alloc(void *ctx, size_t len, uint8_t alignment, uintptr_t ret_addr) {
    (void)ret_addr;
    VtAllocBudget *budget = ctx;
    size_t total;
    if (budget->used > budget->limit || len > budget->limit - budget->used ||
        !allocation_size(len, alignment, &total))
        return NULL;
    uint8_t *raw = malloc(total);
    if (!raw) return NULL;
    budget->used += len;
    return aligned_block(raw, alignment);
}

static bool budget_resize(void *ctx, void *memory, size_t memory_len,
                          uint8_t alignment, size_t new_len, uintptr_t ret_addr) {
    (void)ctx;
    (void)memory;
    (void)memory_len;
    (void)alignment;
    (void)new_len;
    (void)ret_addr;
    return false;
}

static void *budget_remap(void *ctx, void *memory, size_t memory_len,
                          uint8_t alignment, size_t new_len, uintptr_t ret_addr) {
    VtAllocBudget *budget = ctx;
    if (!memory) return budget_alloc(ctx, new_len, alignment, ret_addr);
    if (!new_len || memory_len > budget->used) return NULL;

    // Reuse the existing block so growing near the cap does not count both
    // the old and new sizes against the budget at the same time.
    size_t base_used = budget->used - memory_len;
    if (base_used > budget->limit || new_len > budget->limit - base_used)
        return NULL;
    size_t total;
    if (!allocation_size(new_len, alignment, &total)) return NULL;
    uint8_t *old_raw = ((void **)memory)[-1];
    size_t old_offset = (size_t)((uintptr_t)memory - (uintptr_t)old_raw);
    uint8_t *raw = realloc(old_raw, total);
    if (!raw) return NULL;
    size_t align = (size_t)1 << alignment;
    uintptr_t base = (uintptr_t)raw + sizeof(void *);
    uintptr_t aligned = (base + align - 1) & ~(uintptr_t)(align - 1);
    if (old_offset != (size_t)(aligned - (uintptr_t)raw)) {
        size_t copy = memory_len < new_len ? memory_len : new_len;
        memmove((void *)aligned, raw + old_offset, copy);
    }
    ((void **)aligned)[-1] = raw;
    budget->used = base_used + new_len;
    return (void *)aligned;
}

static void budget_free(void *ctx, void *memory, size_t memory_len,
                        uint8_t alignment, uintptr_t ret_addr) {
    (void)alignment;
    (void)ret_addr;
    if (!memory) return;
    VtAllocBudget *budget = ctx;
    free(((void **)memory)[-1]);
    budget->used = budget->used >= memory_len ? budget->used - memory_len : 0;
}

static const GhosttyAllocatorVtable budget_vtable = {
    .alloc = budget_alloc,
    .resize = budget_resize,
    .remap = budget_remap,
    .free = budget_free,
};

static bool valid_size(int cols, int rows) {
    return cols > 0 && cols <= 512 && rows > 0 && rows <= 512;
}

static bool valid_pixels(int cols, int rows, int width, int height) {
    return valid_size(cols, rows) && width > 0 && height > 0 &&
           width <= INT_MAX / cols && height <= INT_MAX / rows;
}

// Indexed by TerminalKeyEvent.Key.ordinal(); keep in the same order.
static const uint8_t ghostty_keys[] = {
    GHOSTTY_KEY_UNIDENTIFIED, GHOSTTY_KEY_BACKQUOTE, GHOSTTY_KEY_BACKSLASH, GHOSTTY_KEY_BRACKET_LEFT, GHOSTTY_KEY_BRACKET_RIGHT, GHOSTTY_KEY_COMMA,
    GHOSTTY_KEY_DIGIT_0, GHOSTTY_KEY_DIGIT_1, GHOSTTY_KEY_DIGIT_2, GHOSTTY_KEY_DIGIT_3, GHOSTTY_KEY_DIGIT_4, GHOSTTY_KEY_DIGIT_5,
    GHOSTTY_KEY_DIGIT_6, GHOSTTY_KEY_DIGIT_7, GHOSTTY_KEY_DIGIT_8, GHOSTTY_KEY_DIGIT_9, GHOSTTY_KEY_EQUAL, GHOSTTY_KEY_INTL_RO,
    GHOSTTY_KEY_INTL_YEN, GHOSTTY_KEY_A, GHOSTTY_KEY_B, GHOSTTY_KEY_C, GHOSTTY_KEY_D, GHOSTTY_KEY_E,
    GHOSTTY_KEY_F, GHOSTTY_KEY_G, GHOSTTY_KEY_H, GHOSTTY_KEY_I, GHOSTTY_KEY_J, GHOSTTY_KEY_K,
    GHOSTTY_KEY_L, GHOSTTY_KEY_M, GHOSTTY_KEY_N, GHOSTTY_KEY_O, GHOSTTY_KEY_P, GHOSTTY_KEY_Q,
    GHOSTTY_KEY_R, GHOSTTY_KEY_S, GHOSTTY_KEY_T, GHOSTTY_KEY_U, GHOSTTY_KEY_V, GHOSTTY_KEY_W,
    GHOSTTY_KEY_X, GHOSTTY_KEY_Y, GHOSTTY_KEY_Z, GHOSTTY_KEY_MINUS, GHOSTTY_KEY_PERIOD, GHOSTTY_KEY_QUOTE,
    GHOSTTY_KEY_SEMICOLON, GHOSTTY_KEY_SLASH, GHOSTTY_KEY_ALT_LEFT, GHOSTTY_KEY_ALT_RIGHT, GHOSTTY_KEY_BACKSPACE, GHOSTTY_KEY_CAPS_LOCK,
    GHOSTTY_KEY_CONTEXT_MENU, GHOSTTY_KEY_CONTROL_LEFT, GHOSTTY_KEY_CONTROL_RIGHT, GHOSTTY_KEY_ENTER, GHOSTTY_KEY_META_LEFT, GHOSTTY_KEY_META_RIGHT,
    GHOSTTY_KEY_SHIFT_LEFT, GHOSTTY_KEY_SHIFT_RIGHT, GHOSTTY_KEY_SPACE, GHOSTTY_KEY_TAB, GHOSTTY_KEY_CONVERT, GHOSTTY_KEY_KANA_MODE,
    GHOSTTY_KEY_NON_CONVERT, GHOSTTY_KEY_DELETE, GHOSTTY_KEY_END, GHOSTTY_KEY_HELP, GHOSTTY_KEY_HOME, GHOSTTY_KEY_INSERT,
    GHOSTTY_KEY_PAGE_DOWN, GHOSTTY_KEY_PAGE_UP, GHOSTTY_KEY_ARROW_DOWN, GHOSTTY_KEY_ARROW_LEFT, GHOSTTY_KEY_ARROW_RIGHT, GHOSTTY_KEY_ARROW_UP,
    GHOSTTY_KEY_NUM_LOCK, GHOSTTY_KEY_NUMPAD_0, GHOSTTY_KEY_NUMPAD_1, GHOSTTY_KEY_NUMPAD_2, GHOSTTY_KEY_NUMPAD_3, GHOSTTY_KEY_NUMPAD_4,
    GHOSTTY_KEY_NUMPAD_5, GHOSTTY_KEY_NUMPAD_6, GHOSTTY_KEY_NUMPAD_7, GHOSTTY_KEY_NUMPAD_8, GHOSTTY_KEY_NUMPAD_9, GHOSTTY_KEY_NUMPAD_ADD,
    GHOSTTY_KEY_NUMPAD_COMMA, GHOSTTY_KEY_NUMPAD_DECIMAL, GHOSTTY_KEY_NUMPAD_DIVIDE, GHOSTTY_KEY_NUMPAD_ENTER, GHOSTTY_KEY_NUMPAD_EQUAL, GHOSTTY_KEY_NUMPAD_MULTIPLY,
    GHOSTTY_KEY_NUMPAD_PAREN_LEFT, GHOSTTY_KEY_NUMPAD_PAREN_RIGHT, GHOSTTY_KEY_NUMPAD_SUBTRACT, GHOSTTY_KEY_ESCAPE, GHOSTTY_KEY_F1, GHOSTTY_KEY_F2,
    GHOSTTY_KEY_F3, GHOSTTY_KEY_F4, GHOSTTY_KEY_F5, GHOSTTY_KEY_F6, GHOSTTY_KEY_F7, GHOSTTY_KEY_F8,
    GHOSTTY_KEY_F9, GHOSTTY_KEY_F10, GHOSTTY_KEY_F11, GHOSTTY_KEY_F12, GHOSTTY_KEY_FN, GHOSTTY_KEY_PRINT_SCREEN,
    GHOSTTY_KEY_SCROLL_LOCK, GHOSTTY_KEY_PAUSE, GHOSTTY_KEY_EJECT, GHOSTTY_KEY_MEDIA_PLAY_PAUSE, GHOSTTY_KEY_MEDIA_STOP, GHOSTTY_KEY_MEDIA_TRACK_NEXT,
    GHOSTTY_KEY_MEDIA_TRACK_PREVIOUS, GHOSTTY_KEY_AUDIO_VOLUME_DOWN, GHOSTTY_KEY_AUDIO_VOLUME_MUTE, GHOSTTY_KEY_AUDIO_VOLUME_UP, GHOSTTY_KEY_POWER, GHOSTTY_KEY_SLEEP,
    GHOSTTY_KEY_WAKE_UP, GHOSTTY_KEY_COPY, GHOSTTY_KEY_CUT, GHOSTTY_KEY_PASTE,
};

GhosttyKey vt_ghostty_key(uint8_t id) {
    return id < sizeof(ghostty_keys) ? (GhosttyKey)ghostty_keys[id]
                                     : GHOSTTY_KEY_UNIDENTIFIED;
}

static bool valid_text(const uint8_t *text, size_t len) {
    if (!text && len) return false;
    if (len > VT_KEY_TEXT_LIMIT) return false;
    size_t i = 0;
    while (i < len) {
        uint8_t b = text[i++];
        uint32_t cp;
        if (b < 0x80) {
            cp = b;
        } else if ((b & 0xE0) == 0xC0) {
            if (i >= len || (text[i] & 0xC0) != 0x80) return false;
            cp = ((uint32_t)(b & 0x1F) << 6) | (text[i++] & 0x3F);
            if (cp < 0x80) return false;
        } else if ((b & 0xF0) == 0xE0) {
            if (i + 1 >= len || (text[i] & 0xC0) != 0x80 ||
                (text[i + 1] & 0xC0) != 0x80) return false;
            cp = ((uint32_t)(b & 0x0F) << 12) |
                 ((uint32_t)(text[i] & 0x3F) << 6) | (text[i + 1] & 0x3F);
            i += 2;
            if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
        } else if ((b & 0xF8) == 0xF0) {
            if (i + 2 >= len || (text[i] & 0xC0) != 0x80 ||
                (text[i + 1] & 0xC0) != 0x80 ||
                (text[i + 2] & 0xC0) != 0x80) return false;
            cp = ((uint32_t)(b & 0x07) << 18) |
                 ((uint32_t)(text[i] & 0x3F) << 12) |
                 ((uint32_t)(text[i + 1] & 0x3F) << 6) | (text[i + 2] & 0x3F);
            i += 3;
            if (cp < 0x10000 || cp > 0x10FFFF) return false;
        } else {
            return false;
        }
        if (cp <= 0x1F || (cp >= 0x7F && cp <= 0x9F)) return false;
    }
    return true;
}

static bool valid_codepoint(uint32_t cp) {
    return cp == 0 || (cp <= 0x10FFFF && (cp < 0xD800 || cp > 0xDFFF));
}

// XTWINOPS and enabling mode 2048 query the embedder, not the last resize.
static bool report_size(GhosttyTerminal terminal, void *userdata, GhosttySizeReportSize *out) {
    (void)terminal;
    const GhosttyVt *vt = userdata;
    *out = vt->size;
    return true;
}

static void capture(GhosttyTerminal terminal, void *userdata, const uint8_t *data, size_t len) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (vt->stream_mode) {
        if (!vt->stream_replies || vt->stream_fatal) {
            vt->stream_fatal = true;
            return;
        }
        if (len > VT_STREAM_REPLY_LIMIT - vt->stream_used) {
            vt->stream_fatal = true;
            return;
        }
        if (!len) return;
        size_t tail = (vt->stream_head + vt->stream_used) % VT_STREAM_REPLY_LIMIT;
        size_t first = len < VT_STREAM_REPLY_LIMIT - tail ? len : VT_STREAM_REPLY_LIMIT - tail;
        memcpy(vt->stream_replies + tail, data, first);
        if (first < len) memcpy(vt->stream_replies, data + first, len - first);
        vt->stream_used += len;
        return;
    }
    if (len > sizeof(vt->replies) - vt->used) vt->overflow = true;
    if (vt->overflow || !len) return;
    memcpy(vt->replies + vt->used, data, len);
    vt->used += len;
}

static void title_changed(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    ((GhosttyVt *)userdata)->metadata_changed[VT_METADATA_TITLE] = true;
}

static void pwd_changed(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    ((GhosttyVt *)userdata)->metadata_changed[VT_METADATA_PWD] = true;
}

enum {
    OSC99_SCAN_GROUND = 0,
    OSC99_SCAN_ESCAPE,
    OSC99_SCAN_SKIP_CONTROL,
    OSC99_SCAN_SKIP_CONTROL_ESCAPE,
    OSC99_SCAN_SKIP_OSC,
    OSC99_SCAN_SKIP_OSC_ESCAPE,
    OSC99_SCAN_NUMBER,
    OSC99_SCAN_CAPTURE,
    OSC99_SCAN_CAPTURE_ESCAPE,
};

static void clear_osc99_capture_state(GhosttyVt *vt) {
    vt->osc99_scan_state = OSC99_SCAN_GROUND;
    vt->osc99_number_length = 0;
    vt->osc99_capture_overflow = false;
    vt->osc99_capture_length = 0;
}

static void clear_osc99_state(GhosttyVt *vt) {
    vt->osc99_count = 0;
    clear_osc99_capture_state(vt);
}

static void osc99_emit(GhosttyVt *vt) {
    if (!vt->osc99_capture_overflow && vt->osc99_capture_length &&
        vt->osc99_count < VT_NOTIFICATION_OSC99_MAX) {
        size_t index = vt->osc99_count++;
        memcpy(vt->osc99[index].data, vt->osc99_capture, vt->osc99_capture_length);
        vt->osc99[index].length = vt->osc99_capture_length;
    }
    vt->osc99_capture_length = 0;
    vt->osc99_capture_overflow = false;
}

static void osc99_discard_capture(GhosttyVt *vt) {
    vt->osc99_capture_length = 0;
    vt->osc99_capture_overflow = false;
}

static void osc99_append(GhosttyVt *vt, uint8_t byte) {
    if (vt->osc99_capture_overflow) return;
    if (vt->osc99_capture_length >= VT_NOTIFICATION_OSC99_MAX_BYTES) {
        vt->osc99_capture_overflow = true;
        vt->osc99_capture_length = 0;
        return;
    }
    vt->osc99_capture[vt->osc99_capture_length++] = byte;
}

static void osc99_ris(GhosttyVt *vt) {
    vt->osc99_count = 0;
    clear_osc99_capture_state(vt);
    vt->notification_reset = true;
}

static void osc99_escape_byte(GhosttyVt *vt, uint8_t byte) {
    if (byte == ']') {
        vt->osc99_number_length = 0;
        vt->osc99_scan_state = OSC99_SCAN_NUMBER;
    } else if (byte == 'P' || byte == 'X' || byte == '^' || byte == '_') {
        vt->osc99_scan_state = OSC99_SCAN_SKIP_CONTROL;
    } else if (byte == 'c') {
        osc99_ris(vt);
    } else if (byte != 0x1b) {
        vt->osc99_scan_state = OSC99_SCAN_GROUND;
    }
}

// Bounded scanner for OSC 99 only. Pinned libghostty-vt recognizes OSC 99 but
// routes it to its unimplemented branch, so capture the raw sequence here
// without mirroring terminal state. Strings of every kind are skipped so an
// embedded ESC ] does not create false notifications.
static void scan_osc99(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    for (size_t i = 0; i < len; i++) {
        uint8_t byte = bytes[i];
        switch (vt->osc99_scan_state) {
            case OSC99_SCAN_GROUND:
                if (byte == 0x1b) vt->osc99_scan_state = OSC99_SCAN_ESCAPE;
                break;
            case OSC99_SCAN_ESCAPE:
                osc99_escape_byte(vt, byte);
                break;
            case OSC99_SCAN_SKIP_CONTROL:
                if (byte == 0x1b) vt->osc99_scan_state = OSC99_SCAN_SKIP_CONTROL_ESCAPE;
                else if (byte == 0x18 || byte == 0x1a) vt->osc99_scan_state = OSC99_SCAN_GROUND;
                break;
            case OSC99_SCAN_SKIP_CONTROL_ESCAPE:
                if (byte == '\\') vt->osc99_scan_state = OSC99_SCAN_GROUND;
                else if (byte == 'c') osc99_ris(vt);
                else if (byte == 0x18 || byte == 0x1a) vt->osc99_scan_state = OSC99_SCAN_GROUND;
                else if (byte != 0x1b) vt->osc99_scan_state = OSC99_SCAN_SKIP_CONTROL;
                break;
            case OSC99_SCAN_SKIP_OSC:
                if (byte == 0x1b) vt->osc99_scan_state = OSC99_SCAN_SKIP_OSC_ESCAPE;
                else if (byte == '\x07' || byte == 0x18 || byte == 0x1a)
                    vt->osc99_scan_state = OSC99_SCAN_GROUND;
                break;
            case OSC99_SCAN_SKIP_OSC_ESCAPE:
                if (byte == '\\') vt->osc99_scan_state = OSC99_SCAN_GROUND;
                else if (byte == 'c') osc99_ris(vt);
                else if (byte == 0x18 || byte == 0x1a) vt->osc99_scan_state = OSC99_SCAN_GROUND;
                else if (byte != 0x1b) vt->osc99_scan_state = OSC99_SCAN_SKIP_OSC;
                break;
            case OSC99_SCAN_NUMBER:
                if (byte == ';') {
                    if (vt->osc99_number_length == 2 && vt->osc99_number[0] == '9' &&
                        vt->osc99_number[1] == '9') {
                        osc99_discard_capture(vt);
                        osc99_append(vt, '9');
                        osc99_append(vt, '9');
                        osc99_append(vt, ';');
                        vt->osc99_scan_state = OSC99_SCAN_CAPTURE;
                    } else {
                        vt->osc99_scan_state = OSC99_SCAN_SKIP_OSC;
                    }
                } else if (byte >= '0' && byte <= '9') {
                    if (vt->osc99_number_length < sizeof(vt->osc99_number))
                        vt->osc99_number[vt->osc99_number_length++] = byte;
                    else
                        vt->osc99_scan_state = OSC99_SCAN_SKIP_OSC;
                } else if (byte == '\x1b') {
                    vt->osc99_scan_state = OSC99_SCAN_ESCAPE;
                } else if (byte == '\x07' || byte == '\x18' || byte == '\x1a') {
                    vt->osc99_scan_state = OSC99_SCAN_GROUND;
                } else if (byte >= 0x20) {
                    vt->osc99_scan_state = OSC99_SCAN_SKIP_OSC;
                }
                break;
            case OSC99_SCAN_CAPTURE:
                if (byte == '\x07') {
                    osc99_emit(vt);
                    vt->osc99_scan_state = OSC99_SCAN_GROUND;
                } else if (byte == '\x1b') {
                    vt->osc99_scan_state = OSC99_SCAN_CAPTURE_ESCAPE;
                } else if (byte == '\x18' || byte == '\x1a') {
                    osc99_discard_capture(vt);
                    vt->osc99_scan_state = OSC99_SCAN_GROUND;
                } else if (byte >= 0x20) {
                    osc99_append(vt, byte);
                }
                break;
            case OSC99_SCAN_CAPTURE_ESCAPE:
                if (byte == '\\') {
                    osc99_emit(vt);
                    vt->osc99_scan_state = OSC99_SCAN_GROUND;
                } else {
                    osc99_discard_capture(vt);
                    vt->osc99_scan_state = OSC99_SCAN_ESCAPE;
                    osc99_escape_byte(vt, byte);
                }
                break;
            default:
                clear_osc99_capture_state(vt);
                break;
        }
    }
}

enum {
    OSC52_SCAN_GROUND = 0,
    OSC52_SCAN_ESCAPE,
    OSC52_SCAN_SKIP_CONTROL,
    OSC52_SCAN_SKIP_CONTROL_ESCAPE,
    OSC52_SCAN_SKIP_OSC,
    OSC52_SCAN_SKIP_OSC_ESCAPE,
    OSC52_SCAN_NUMBER,
    OSC52_SCAN_SELECTION,
    OSC52_SCAN_CAPTURE,
    OSC52_SCAN_CAPTURE_ESCAPE,
};

static void clear_osc52_capture(GhosttyVt *vt) {
    vt->osc52_selection_length = 0;
    vt->osc52_capture_overflow = false;
    vt->osc52_capture_length = 0;
}

static void clear_osc52_state(GhosttyVt *vt) {
    vt->clipboard_request_count = 0;
    vt->osc52_scan_state = OSC52_SCAN_GROUND;
    vt->osc52_number_length = 0;
    vt->osc52_number_overflow = false;
    clear_osc52_capture(vt);
}

static void osc52_reset_number(GhosttyVt *vt) {
    vt->osc52_number_length = 0;
    vt->osc52_number_overflow = false;
}

static void osc52_append(GhosttyVt *vt, uint8_t byte) {
    if (vt->osc52_capture_overflow) return;
    if (vt->osc52_capture_length >= VT_CLIPBOARD_OSC52_MAX_BYTES) {
        vt->osc52_capture_overflow = true;
        vt->osc52_capture_length = 0;
        return;
    }
    vt->osc52_capture[vt->osc52_capture_length++] = byte;
}

static void osc52_emit(GhosttyVt *vt, bool bel) {
    if (!vt->osc52_capture_overflow && vt->osc52_capture_length &&
        vt->clipboard_request_count < VT_CLIPBOARD_OSC52_MAX) {
        size_t index = vt->clipboard_request_count++;
        memcpy(vt->clipboard_requests[index].data, vt->osc52_capture,
               vt->osc52_capture_length);
        vt->clipboard_requests[index].length = vt->osc52_capture_length;
        vt->clipboard_requests[index].bel = bel;
        vt->osc52_emitted = true;
    }
    clear_osc52_capture(vt);
}

static void osc52_ris(GhosttyVt *vt) {
    clear_osc52_state(vt);
    vt->clipboard_reset = true;
}

static void osc52_escape_byte(GhosttyVt *vt, uint8_t byte) {
    if (byte == ']') {
        osc52_reset_number(vt);
        vt->osc52_scan_state = OSC52_SCAN_NUMBER;
    } else if (byte == 'P' || byte == 'X' || byte == '^' || byte == '_') {
        vt->osc52_scan_state = OSC52_SCAN_SKIP_CONTROL;
    } else if (byte == 'c') {
        osc52_ris(vt);
    } else if (byte != 0x1b) {
        vt->osc52_scan_state = OSC52_SCAN_GROUND;
    }
}

// Bounded raw OSC 52 capture at the parser input boundary. Only the default
// selection (`c` or empty) is captured; other selections and malformed input
// are skipped until their terminator. Other control strings are ignored so an
// embedded ESC ] 52 does not create false requests.
static void scan_osc52(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    // With a clipboard host installed Ghostty's own parser owns OSC 52/5522.
    if (vt->clipboard_host_set) return;
    for (size_t i = 0; i < len; i++) {
        uint8_t byte = bytes[i];
        switch (vt->osc52_scan_state) {
            case OSC52_SCAN_GROUND:
                if (byte == 0x1b) vt->osc52_scan_state = OSC52_SCAN_ESCAPE;
                break;
            case OSC52_SCAN_ESCAPE:
                osc52_escape_byte(vt, byte);
                break;
            case OSC52_SCAN_SKIP_CONTROL:
                if (byte == 0x1b) vt->osc52_scan_state = OSC52_SCAN_SKIP_CONTROL_ESCAPE;
                else if (byte == 0x18 || byte == 0x1a) vt->osc52_scan_state = OSC52_SCAN_GROUND;
                break;
            case OSC52_SCAN_SKIP_CONTROL_ESCAPE:
                if (byte == '\\') vt->osc52_scan_state = OSC52_SCAN_GROUND;
                else if (byte == 'c') osc52_ris(vt);
                else if (byte == 0x18 || byte == 0x1a) vt->osc52_scan_state = OSC52_SCAN_GROUND;
                else if (byte != 0x1b) vt->osc52_scan_state = OSC52_SCAN_SKIP_CONTROL;
                break;
            case OSC52_SCAN_SKIP_OSC:
                if (byte == 0x07 || byte == 0x18 || byte == 0x1a)
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                else if (byte == 0x1b) vt->osc52_scan_state = OSC52_SCAN_SKIP_OSC_ESCAPE;
                break;
            case OSC52_SCAN_SKIP_OSC_ESCAPE:
                if (byte == '\\' || byte == 0x18 || byte == 0x1a)
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                else if (byte == 'c') osc52_ris(vt);
                else if (byte != 0x1b) vt->osc52_scan_state = OSC52_SCAN_SKIP_OSC;
                break;
            case OSC52_SCAN_NUMBER:
                if (byte == ';') {
                    bool target = !vt->osc52_number_overflow &&
                                  vt->osc52_number_length == 2 &&
                                  vt->osc52_number[0] == '5' &&
                                  vt->osc52_number[1] == '2';
                    osc52_reset_number(vt);
                    if (target) {
                        clear_osc52_capture(vt);
                        vt->osc52_scan_state = OSC52_SCAN_SELECTION;
                    } else {
                        vt->osc52_scan_state = OSC52_SCAN_SKIP_OSC;
                    }
                } else if (byte >= '0' && byte <= '9') {
                    if (vt->osc52_number_length < sizeof(vt->osc52_number))
                        vt->osc52_number[vt->osc52_number_length++] = byte;
                    else
                        vt->osc52_number_overflow = true;
                } else if (byte == 0x1b) {
                    vt->osc52_scan_state = OSC52_SCAN_CAPTURE_ESCAPE;
                    clear_osc52_capture(vt);
                } else if (byte == '\x07' || byte == 0x18 || byte == 0x1a) {
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                } else if (byte >= 0x20) {
                    vt->osc52_scan_state = OSC52_SCAN_SKIP_OSC;
                }
                break;
            case OSC52_SCAN_SELECTION:
                if (byte == ';') {
                    uint8_t selection_length = vt->osc52_selection_length;
                    uint8_t selection = selection_length ? vt->osc52_selection[0] : 0;
                    vt->osc52_capture_overflow = false;
                    vt->osc52_capture_length = 0;
                    osc52_append(vt, '5');
                    osc52_append(vt, '2');
                    osc52_append(vt, ';');
                    if (selection_length) osc52_append(vt, selection);
                    osc52_append(vt, ';');
                    vt->osc52_scan_state = OSC52_SCAN_CAPTURE;
                } else if (byte == 'c' && vt->osc52_selection_length == 0) {
                    vt->osc52_selection[0] = byte;
                    vt->osc52_selection_length = 1;
                } else if (byte == '\x07' || byte == 0x18 || byte == 0x1a) {
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                } else if (byte == 0x1b) {
                    clear_osc52_capture(vt);
                    vt->osc52_scan_state = OSC52_SCAN_CAPTURE_ESCAPE;
                } else {
                    vt->osc52_scan_state = OSC52_SCAN_SKIP_OSC;
                }
                break;
            case OSC52_SCAN_CAPTURE:
                if (byte == '\x07') {
                    osc52_emit(vt, true);
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                } else if (byte == 0x1b) {
                    vt->osc52_scan_state = OSC52_SCAN_CAPTURE_ESCAPE;
                } else if (byte == 0x18 || byte == 0x1a) {
                    clear_osc52_capture(vt);
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                } else {
                    osc52_append(vt, byte);
                }
                break;
            case OSC52_SCAN_CAPTURE_ESCAPE:
                if (byte == '\\') {
                    bool bel = false;
                    osc52_emit(vt, bel);
                    vt->osc52_scan_state = OSC52_SCAN_GROUND;
                } else {
                    clear_osc52_capture(vt);
                    vt->osc52_scan_state = OSC52_SCAN_ESCAPE;
                    osc52_escape_byte(vt, byte);
                }
                break;
            default:
                clear_osc52_state(vt);
                break;
        }
    }
}

static uint8_t *copy_bounded_string(const uint8_t *source, size_t length) {
    uint8_t *copy = malloc(length + 1);
    if (!copy) return NULL;
    if (length) memcpy(copy, source, length);
    copy[length] = 0;
    return copy;
}

static bool valid_program_status_name(const uint8_t *value, size_t length) {
    if (!value || !length) return false;
    for (size_t i = 0; i < length; i++) {
        uint8_t c = value[i];
        bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                  (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '+' || c == '-';
        if (!ok) return false;
    }
    return true;
}

static bool valid_program_status_id(const uint8_t *value, size_t length) {
    if (length == 0) return true;
    if (!value || length > VT_PROGRAM_STATUS_ID_LIMIT) return false;
    size_t segments = 1;
    size_t segment_length = 0;
    for (size_t i = 0; i < length; i++) {
        uint8_t c = value[i];
        if (c == '/') {
            if (segment_length == 0) return false;
            segments++;
            if (segments > 8) return false;
            segment_length = 0;
        } else if (c >= 'A' && c <= 'Z') {
            segment_length++;
        } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
                   c == '_' || c == '.' || c == '+' || c == '-') {
            segment_length++;
        } else {
            return false;
        }
        if (segment_length > 32) return false;
    }
    return segment_length > 0;
}

static VtProgramStatusRecord *find_program_status(GhosttyVt *vt,
                                                  const uint8_t *id, size_t length) {
    for (size_t i = 0; i < vt->program_status_count; i++) {
        VtProgramStatusRecord *record = &vt->program_status[i];
        if (record->id_length == length &&
            (length == 0 || memcmp(record->id, id, length) == 0))
            return record;
    }
    return NULL;
}

static const VtProgramStatusRecord *find_program_status_const(const GhosttyVt *vt,
                                                              const uint8_t *id,
                                                              size_t length) {
    for (size_t i = 0; i < vt->program_status_count; i++) {
        const VtProgramStatusRecord *record = &vt->program_status[i];
        if (record->id_length == length &&
            (length == 0 || memcmp(record->id, id, length) == 0))
            return record;
    }
    return NULL;
}

static bool clear_all_program_status(GhosttyVt *vt) {
    if (!vt->program_status_count) return false;
    vt->program_status_count = 0;
    vt->program_status_generation++;
    return true;
}

static bool program_status_in_subtree(const VtProgramStatusRecord *record,
                                      const uint8_t *id, size_t length) {
    if (length == 0) return true;
    if (record->id_length < length || memcmp(record->id, id, length) != 0) return false;
    return record->id_length == length || record->id[length] == '/';
}

static bool remove_program_status_subtree(GhosttyVt *vt, const uint8_t *id, size_t length) {
    size_t write = 0;
    bool removed = false;
    for (size_t i = 0; i < vt->program_status_count; i++) {
        if (program_status_in_subtree(&vt->program_status[i], id, length)) {
            removed = true;
            continue;
        }
        if (write != i) vt->program_status[write] = vt->program_status[i];
        write++;
    }
    vt->program_status_count = write;
    if (removed) vt->program_status_generation++;
    return removed;
}

static bool remove_program_status_states(GhosttyVt *vt, int32_t first, int32_t second) {
    size_t write = 0;
    bool removed = false;
    for (size_t i = 0; i < vt->program_status_count; i++) {
        int32_t state = vt->program_status[i].state;
        if (state == first || state == second) {
            removed = true;
            continue;
        }
        if (write != i) vt->program_status[write] = vt->program_status[i];
        write++;
    }
    vt->program_status_count = write;
    if (removed) vt->program_status_generation++;
    return removed;
}

static void apply_program_status_report(GhosttyVt *vt,
                                        const GhosttyTerminalProgramStatus *report) {
    int32_t state = (int32_t)report->state;
    if (state < GHOSTTY_PROGRAM_STATUS_STATE_IDLE ||
        state > GHOSTTY_PROGRAM_STATUS_STATE_CLEAR) return;
    GhosttyString id = report->id;
    GhosttyString app = report->app;
    GhosttyString title = report->title;
    GhosttyString message = report->message;
    if ((!id.ptr && id.len) || (!app.ptr && app.len) ||
        (!title.ptr && title.len) || (!message.ptr && message.len)) return;
    if (!valid_program_status_id(id.ptr, id.len)) return;
    if (app.len > VT_PROGRAM_STATUS_APP_LIMIT ||
        title.len > VT_PROGRAM_STATUS_TITLE_LIMIT ||
        message.len > VT_PROGRAM_STATUS_MESSAGE_LIMIT) return;
    if (app.len && !valid_program_status_name(app.ptr, app.len)) app = (GhosttyString){0};
    if (state == GHOSTTY_PROGRAM_STATUS_STATE_CLEAR) {
        if (id.len == 0) clear_all_program_status(vt);
        else remove_program_status_subtree(vt, id.ptr, id.len);
        return;
    }
    int32_t kind = (int32_t)report->kind;
    if (state != GHOSTTY_PROGRAM_STATUS_STATE_BLOCKED ||
        kind < GHOSTTY_PROGRAM_STATUS_KIND_NONE || kind > GHOSTTY_PROGRAM_STATUS_KIND_AUTH)
        kind = GHOSTTY_PROGRAM_STATUS_KIND_NONE;
    int32_t progress = (int32_t)report->progress;
    if ((state != GHOSTTY_PROGRAM_STATUS_STATE_WORKING &&
         state != GHOSTTY_PROGRAM_STATUS_STATE_BLOCKED) || progress < 0 || progress > 100)
        progress = -1;
    VtProgramStatusRecord *record = find_program_status(vt, id.ptr, id.len);
    if (!record) {
        if (vt->program_status_count < VT_PROGRAM_STATUS_MAX) {
            record = &vt->program_status[vt->program_status_count++];
        } else {
            size_t oldest = 0;
            for (size_t i = 1; i < vt->program_status_count; i++) {
                if (vt->program_status[i].updated < vt->program_status[oldest].updated)
                    oldest = i;
            }
            record = &vt->program_status[oldest];
        }
    }
    record->id_length = id.len;
    if (id.len) memcpy(record->id, id.ptr, id.len);
    record->app_length = app.len;
    if (app.len) memcpy(record->app, app.ptr, app.len);
    record->title_length = title.len;
    if (title.len) memcpy(record->title, title.ptr, title.len);
    record->message_length = message.len;
    if (message.len) memcpy(record->message, message.ptr, message.len);
    record->state = state;
    record->kind = kind;
    record->progress = progress;
    record->updated = ++vt->program_status_sequence;
    vt->program_status_generation++;
}

static size_t effective_program_status_app(const GhosttyVt *vt,
                                           const VtProgramStatusRecord *record,
                                           const uint8_t **out) {
    *out = NULL;
    if (record->app_length) {
        *out = record->app;
        return record->app_length;
    }
    size_t length = record->id_length;
    while (length > 0) {
        size_t slash = length;
        while (slash > 0 && record->id[slash - 1] != '/') slash--;
        if (slash == 0) break;
        length = slash - 1;
        const VtProgramStatusRecord *ancestor = find_program_status_const(vt, record->id, length);
        if (ancestor && ancestor->app_length) {
            *out = ancestor->app;
            return ancestor->app_length;
        }
    }
    if (record->id_length > 0) {
        const VtProgramStatusRecord *root = find_program_status_const(vt, NULL, 0);
        if (root && root->app_length) {
            *out = root->app;
            return root->app_length;
        }
    }
    return 0;
}

static void program_status_callback(GhosttyTerminal terminal, void *userdata,
                                    const GhosttyTerminalProgramStatus *report) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!vt || !report) return;
    apply_program_status_report(vt, report);
}

static void semantic_prompt_callback(GhosttyTerminal terminal, void *userdata,
                                     const GhosttyTerminalSemanticPrompt *event) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!vt || !event) return;
    int32_t kind = (int32_t)event->kind;
    if (kind < VT_SEMANTIC_PROMPT_PROMPT_START || kind > VT_SEMANTIC_PROMPT_COMMAND_END) return;
    if (kind == VT_SEMANTIC_PROMPT_PROMPT_START)
        remove_program_status_states(vt, GHOSTTY_PROGRAM_STATUS_STATE_WORKING,
                                     GHOSTTY_PROGRAM_STATUS_STATE_BLOCKED);
    if (vt->semantic_prompt_count >= VT_SEMANTIC_PROMPT_MAX) return;
    GhosttyString command = event->command;
    GhosttyString error = event->error;
    if ((!command.ptr && command.len) || (!error.ptr && error.len)) return;
    int32_t prompt_kind = (int32_t)event->prompt_kind;
    if (kind != VT_SEMANTIC_PROMPT_PROMPT_START ||
        prompt_kind < VT_SEMANTIC_PROMPT_PROMPT_PRIMARY ||
        prompt_kind > VT_SEMANTIC_PROMPT_PROMPT_SECONDARY)
        prompt_kind = VT_SEMANTIC_PROMPT_PROMPT_PRIMARY;
    bool has_exit_code = kind == VT_SEMANTIC_PROMPT_COMMAND_END && event->has_exit_code;
    int32_t exit_code = has_exit_code ? event->exit_code : 0;
    VtSemanticPromptEvent *slot = &vt->semantic_prompts[vt->semantic_prompt_count++];
    slot->kind = kind;
    slot->prompt_kind = prompt_kind;
    slot->has_exit_code = has_exit_code;
    slot->exit_code = exit_code;
    slot->command_length = kind == VT_SEMANTIC_PROMPT_OUTPUT_START
        ? (command.len > VT_SEMANTIC_PROMPT_TEXT_LIMIT ? VT_SEMANTIC_PROMPT_TEXT_LIMIT : command.len)
        : 0;
    slot->error_length = kind == VT_SEMANTIC_PROMPT_COMMAND_END
        ? (error.len > VT_SEMANTIC_PROMPT_TEXT_LIMIT ? VT_SEMANTIC_PROMPT_TEXT_LIMIT : error.len)
        : 0;
    if (slot->command_length) memcpy(slot->command, command.ptr, slot->command_length);
    if (slot->error_length) memcpy(slot->error, error.ptr, slot->error_length);
}

static void clear_transient_state(GhosttyVt *vt) {
    vt->notification_count = 0;
    vt->semantic_prompt_count = 0;
    (void)clear_all_program_status(vt);
    vt->progress_state = GHOSTTY_TERMINAL_PROGRESS_STATE_REMOVE;
    vt->progress_percent = -1;
    vt->progress_valid = false;
    vt->render_held = false;
    // An applied resize already changed the grid; keep the pending request so
    // the host still syncs its PTY/transport after RIS or explicit reset.
}

static void reset_callback(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    // RIS clears title and pwd without firing their changed callbacks.
    vt->metadata_changed[VT_METADATA_TITLE] = true;
    vt->metadata_changed[VT_METADATA_PWD] = true;
    clear_transient_state(vt);
    clear_osc52_state(vt);
    vt->notification_reset = true;
    vt->clipboard_reset = true;
    vt->semantic_prompt_reset = true;
}

static void bell_callback(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    vt->events |= VT_EVENT_BELL;
}

static GhosttyString xtversion_callback(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    // A zero-length XTVERSION reply falls back to libghostty's branded string.
    static const char fallback[] = "Termux";
    if (!vt || !vt->xtversion_length)
        return (GhosttyString){ .ptr = (const uint8_t *)fallback, .len = sizeof(fallback) - 1 };
    return (GhosttyString){ .ptr = vt->xtversion, .len = vt->xtversion_length };
}

static GhosttyString enquiry_callback(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    (void)userdata;
    static const char answerback[] = "Termux";
    return (GhosttyString){ .ptr = (const uint8_t *)answerback, .len = sizeof(answerback) - 1 };
}

static void desktop_notification_callback(
    GhosttyTerminal terminal, void *userdata,
    const GhosttyTerminalDesktopNotification *notification) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!notification || vt->notification_count >= VT_NOTIFICATION_MAX) return;
    GhosttyString title = notification->title;
    GhosttyString body = notification->body;
    if ((!title.ptr && title.len) || (!body.ptr && body.len)) return;
    size_t title_length = title.len > VT_NOTIFICATION_TEXT_LIMIT
        ? VT_NOTIFICATION_TEXT_LIMIT : title.len;
    size_t body_length = body.len > VT_NOTIFICATION_TEXT_LIMIT
        ? VT_NOTIFICATION_TEXT_LIMIT : body.len;
    size_t index = vt->notification_count++;
    if (title_length) memcpy(vt->notifications[index].title, title.ptr, title_length);
    if (body_length) memcpy(vt->notifications[index].body, body.ptr, body_length);
    vt->notifications[index].title_length = title_length;
    vt->notifications[index].body_length = body_length;
}

static void progress_report_callback(GhosttyTerminal terminal, void *userdata,
                                     const GhosttyTerminalProgressReport *report) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!report) return;
    vt->progress_state = (int32_t)report->state;
    vt->progress_percent = (int32_t)report->progress;
    vt->progress_valid = report->state != GHOSTTY_TERMINAL_PROGRESS_STATE_REMOVE;
    if (!vt->progress_valid) {
        vt->progress_state = GHOSTTY_TERMINAL_PROGRESS_STATE_REMOVE;
        vt->progress_percent = -1;
    }
}

static void render_hold_callback(GhosttyTerminal terminal, void *userdata, bool held) {
    (void)terminal;
    ((GhosttyVt *)userdata)->render_held = held;
}

static bool color_scheme_callback(GhosttyTerminal terminal, void *userdata,
                                  GhosttyColorScheme *out_scheme) {
    (void)terminal;
    const GhosttyVt *vt = userdata;
    if (!out_scheme || !vt->color_scheme_valid) return false;
    *out_scheme = vt->color_scheme_dark ? GHOSTTY_COLOR_SCHEME_DARK
                                        : GHOSTTY_COLOR_SCHEME_LIGHT;
    return true;
}

static void resize_window_callback(GhosttyTerminal terminal, void *userdata,
                                   const GhosttyTerminalResizeWindow *request) {
    GhosttyVt *vt = userdata;
    if (!vt->resize_window_enabled || !request || vt->resize_window_applying ||
        request->tag != GHOSTTY_TERMINAL_RESIZE_WINDOW_GRID) return;
    int cols = request->value.grid.columns;
    int rows = request->value.grid.rows;
    if (cols == 0) cols = vt->size.columns;
    if (rows == 0) rows = vt->size.rows;
    if (cols < 1) cols = 1;
    else if (cols > 512) cols = 512;
    if (rows < 1) rows = 1;
    else if (rows > 512) rows = 512;
    // ghostty_terminal_resize writes through the stream handler, which can
    // callback again or emit reports; guard recursion before mutating size.
    GhosttySizeReportSize previous = vt->size;
    vt->size = (GhosttySizeReportSize){ .columns = cols, .rows = rows,
                                        .cell_width = previous.cell_width,
                                        .cell_height = previous.cell_height };
    vt->resize_window_applying = true;
    GhosttyResult result;
    if (previous.cell_width > 0 && previous.cell_height > 0)
        result = ghostty_terminal_resize(terminal, cols, rows, previous.cell_width, previous.cell_height);
    else
        result = GHOSTTY_INVALID_VALUE;
    vt->resize_window_applying = false;
    if (result != GHOSTTY_SUCCESS) {
        vt->size = previous;
        return;
    }
    vt->resize_rows = (uint16_t)rows;
    vt->resize_columns = (uint16_t)cols;
    vt->resize_request_valid = true;
}

static GhosttyClipboardWriteResult write_result_from_host(VtClipboardResult result) {
    switch (result) {
    case VT_CLIPBOARD_RESULT_SUCCESS: return GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
    case VT_CLIPBOARD_RESULT_DENIED: return GHOSTTY_CLIPBOARD_WRITE_RESULT_DENIED;
    case VT_CLIPBOARD_RESULT_UNSUPPORTED: return GHOSTTY_CLIPBOARD_WRITE_RESULT_UNSUPPORTED;
    case VT_CLIPBOARD_RESULT_BUSY: return GHOSTTY_CLIPBOARD_WRITE_RESULT_BUSY;
    case VT_CLIPBOARD_RESULT_INVALID_DATA: return GHOSTTY_CLIPBOARD_WRITE_RESULT_INVALID_DATA;
    default: return GHOSTTY_CLIPBOARD_WRITE_RESULT_IO_ERROR;
    }
}

static GhosttyClipboardReadResult read_result_from_host(VtClipboardResult result) {
    switch (result) {
    case VT_CLIPBOARD_RESULT_SUCCESS: return GHOSTTY_CLIPBOARD_READ_RESULT_SUCCESS;
    case VT_CLIPBOARD_RESULT_DENIED: return GHOSTTY_CLIPBOARD_READ_RESULT_DENIED;
    case VT_CLIPBOARD_RESULT_UNSUPPORTED: return GHOSTTY_CLIPBOARD_READ_RESULT_UNSUPPORTED;
    case VT_CLIPBOARD_RESULT_BUSY: return GHOSTTY_CLIPBOARD_READ_RESULT_BUSY;
    default: return GHOSTTY_CLIPBOARD_READ_RESULT_IO_ERROR;
    }
}

VtClipboardResult vt_copy_clipboard_contents(const GhosttyClipboardContent *source,
                                             size_t count,
                                             VtClipboardContent *stack,
                                             size_t stack_capacity,
                                             VtClipboardContent **out) {
    if (!out) return VT_CLIPBOARD_RESULT_IO_ERROR;
    *out = NULL;
    if (count && !source) return VT_CLIPBOARD_RESULT_IO_ERROR;
    if (count > SIZE_MAX / sizeof(VtClipboardContent)) return VT_CLIPBOARD_RESULT_IO_ERROR;
    if (count > VT_CLIPBOARD_WRITE_MAX_CONTENTS) return VT_CLIPBOARD_RESULT_UNSUPPORTED;
    VtClipboardContent *contents = stack;
    if (count > stack_capacity) {
        contents = malloc(count * sizeof(*contents));
        if (!contents) return VT_CLIPBOARD_RESULT_IO_ERROR;
    }
    for (size_t i = 0; i < count; i++) {
        contents[i].mime = source[i].mime.ptr;
        contents[i].mime_length = source[i].mime.len;
        contents[i].data = source[i].data.ptr;
        contents[i].data_length = source[i].data.len;
    }
    *out = contents;
    return VT_CLIPBOARD_RESULT_SUCCESS;
}

static void clipboard_write_callback(GhosttyTerminal terminal, void *userdata,
                                     const GhosttyClipboardWrite *write) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!write || !write->reply) return;
    GhosttyClipboardWriteReply response = GHOSTTY_INIT_SIZED(GhosttyClipboardWriteReply);
    response.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_DENIED;
    if (!vt || !vt->clipboard_host_set || !vt->clipboard_host.write) {
        write->reply(write, &response);
        return;
    }
    VtClipboardContent stack_contents[8];
    VtClipboardContent *contents = NULL;
    VtClipboardResult prepared = vt_copy_clipboard_contents(
        write->contents, write->contents_len, stack_contents,
        sizeof(stack_contents) / sizeof(stack_contents[0]), &contents);
    if (prepared != VT_CLIPBOARD_RESULT_SUCCESS) {
        response.result = write_result_from_host(prepared);
        write->reply(write, &response);
        return;
    }
    bool remember = false;
    VtClipboardResult result = vt->clipboard_host.write(
        vt->clipboard_host.userdata, (VtClipboardLocation)write->location,
        contents, write->contents_len, (const char *)write->name.ptr,
        write->name.len, write->granted, write->can_remember, &remember);
    if (contents != stack_contents) free(contents);
    response.result = write_result_from_host(result);
    response.remember = response.result == GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS &&
                        write->can_remember && remember;
    write->reply(write, &response);
}

// Mirrors TerminalKittyClipboard.isTextMime so requested text aliases can be
// echoed back verbatim; upstream only serves exact requested MIME matches.
static bool is_text_mime(const uint8_t *mime, size_t len) {
    if (!mime) return false;
    size_t start = 0, end = len;
    while (start < end && mime[start] <= 0x20) start++;
    while (end > start && mime[end - 1] <= 0x20) end--;
    const uint8_t *value = mime + start;
    size_t value_len = end - start;
    if ((value_len == 11 && memcmp(value, "UTF8_STRING", 11) == 0) ||
        (value_len == 4 && memcmp(value, "TEXT", 4) == 0) ||
        (value_len == 6 && memcmp(value, "STRING", 6) == 0))
        return true;
    size_t base_len = value_len;
    for (size_t i = 0; i < value_len; i++) {
        if (value[i] == ';') {
            base_len = i;
            break;
        }
    }
    while (base_len && value[base_len - 1] <= 0x20) base_len--;
    if (base_len != 10) return false;
    static const char text_plain[] = "text/plain";
    for (size_t i = 0; i < 10; i++) {
        uint8_t c = value[i];
        if (c >= 'A' && c <= 'Z') c = (uint8_t)(c - 'A' + 'a');
        if (c != (uint8_t)text_plain[i]) return false;
    }
    return true;
}

// Mirrors TerminalKittyClipboard.isImageMime. Kitty requires exact MIME matches;
// trim surrounding ASCII whitespace and compare image/png case-insensitively.
static bool is_image_mime(const uint8_t *mime, size_t len) {
    if (!mime) return false;
    size_t start = 0, end = len;
    while (start < end && mime[start] <= 0x20) start++;
    while (end > start && mime[end - 1] <= 0x20) end--;
    const uint8_t *value = mime + start;
    size_t value_len = end - start;
    if (value_len != 9) return false;
    static const char image_png[] = "image/png";
    for (size_t i = 0; i < 9; i++) {
        uint8_t c = value[i];
        if (c >= 'A' && c <= 'Z') c = (uint8_t)(c - 'A' + 'a');
        if (c != (uint8_t)image_png[i]) return false;
    }
    return true;
}

static void clipboard_read_callback(GhosttyTerminal terminal, void *userdata,
                                    const GhosttyClipboardRead *read) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    if (!read || !read->reply) return;
    GhosttyClipboardReadReply response = GHOSTTY_INIT_SIZED(GhosttyClipboardReadReply);
    response.result = GHOSTTY_CLIPBOARD_READ_RESULT_DENIED;
    static const char text_mime[] = "text/plain";
    static const char image_mime[] = "image/png";
    GhosttyClipboardContent contents[8];
    size_t contents_len = 0;
    GhosttyString available_mimes[2];
    size_t available_len = 0;
    size_t text_length = 0;
    size_t image_length = 0;
    bool text_available = false;
    bool image_available = false;
    bool remember = false;
    if (vt && vt->clipboard_host_set && vt->clipboard_host.read) {
        const char *mimes[8];
        size_t mime_lengths[8];
        size_t mimes_len = read->mimes_len;
        if (mimes_len > 8) mimes_len = 8;
        for (size_t i = 0; i < mimes_len; i++) {
            mimes[i] = (const char *)read->mimes[i].ptr;
            mime_lengths[i] = read->mimes[i].len;
        }
        VtClipboardResult result = vt->clipboard_host.read(
            vt->clipboard_host.userdata, (VtClipboardLocation)read->location,
            mimes, mime_lengths, mimes_len, read->list,
            (const char *)read->name.ptr, read->name.len, read->granted,
            read->can_remember, vt->clipboard_read_text, VT_CLIPBOARD_TEXT_LIMIT,
            &text_length, &text_available, vt->clipboard_read_image,
            VT_CLIPBOARD_IMAGE_LIMIT, &image_length, &image_available, &remember);
        if (text_length > VT_CLIPBOARD_TEXT_LIMIT ||
            image_length > VT_CLIPBOARD_IMAGE_LIMIT)
            result = VT_CLIPBOARD_RESULT_IO_ERROR;
        response.result = read_result_from_host(result);
        if (response.result == GHOSTTY_CLIPBOARD_READ_RESULT_SUCCESS) {
            bool image_requested = false;
            for (size_t i = 0; i < mimes_len; i++) {
                const uint8_t *mime = read->mimes[i].ptr;
                size_t mime_len = read->mimes[i].len;
                bool text = is_text_mime(mime, mime_len);
                bool image = !text && is_image_mime(mime, mime_len);
                if (!text && !image) continue;
                if (image) image_requested = true;
                if (image && image_length == 0) continue;
                bool duplicate = false;
                for (size_t j = 0; j < contents_len; j++) {
                    if (contents[j].mime.len == mime_len &&
                        memcmp(contents[j].mime.ptr, mime, mime_len) == 0) {
                        duplicate = true;
                        break;
                    }
                }
                if (duplicate) continue;
                contents[contents_len++] = (GhosttyClipboardContent){
                    .mime = { .ptr = mime, .len = mime_len },
                    .data = image
                        ? (GhosttyString){ .ptr = vt->clipboard_read_image, .len = image_length }
                        : (GhosttyString){ .ptr = vt->clipboard_read_text, .len = text_length },
                };
            }
            // Preserve the legacy text fallback for requests without image MIME;
            // image-only requests must not leak unrequested text data.
            if (!image_requested && contents_len == 0 && (text_length > 0 || text_available)) {
                contents[contents_len++] = (GhosttyClipboardContent){
                    .mime = { .ptr = (const uint8_t *)text_mime, .len = sizeof(text_mime) - 1 },
                    .data = { .ptr = vt->clipboard_read_text, .len = text_length },
                };
            }
            if (contents_len > 0) {
                response.contents = contents;
                response.contents_len = contents_len;
            }
            if (read->list) {
                if (text_available) {
                    available_mimes[available_len++] = (GhosttyString){
                        .ptr = (const uint8_t *)text_mime, .len = sizeof(text_mime) - 1,
                    };
                }
                if (image_available || image_length > 0) {
                    available_mimes[available_len++] = (GhosttyString){
                        .ptr = (const uint8_t *)image_mime, .len = sizeof(image_mime) - 1,
                    };
                }
                if (available_len > 0) {
                    response.available = available_mimes;
                    response.available_len = available_len;
                }
            }
            response.remember = read->can_remember && remember;
        }
    }
    read->reply(read, &response);
}

static bool apply_clipboard_options(GhosttyTerminal terminal, GhosttyVt *vt) {
    size_t max_bytes = VT_CLIPBOARD_WRITE_MAX_BYTES;
    if (ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE_MAX_BYTES,
                             &max_bytes) != GHOSTTY_SUCCESS)
        return false;
    if (!vt->clipboard_host_set) {
        return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE, NULL) == GHOSTTY_SUCCESS &&
               ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_READ, NULL) == GHOSTTY_SUCCESS;
    }
    return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE,
                                clipboard_write_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_READ,
                                clipboard_read_callback) == GHOSTTY_SUCCESS;
}

static bool apply_terminfo_name(GhosttyTerminal terminal, const GhosttyVt *vt) {
    if (!vt->terminfo_name_length)
        return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_TERMINFO_NAME, NULL) == GHOSTTY_SUCCESS;
    GhosttyString name = { .ptr = vt->terminfo_name, .len = vt->terminfo_name_length };
    return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_TERMINFO_NAME, &name) == GHOSTTY_SUCCESS;
}

static bool apply_cursor_defaults(GhosttyTerminal terminal, const GhosttyVt *vt) {
    GhosttyCursorStyle style = vt->cursor_style == VT_CURSOR_STYLE_UNDERLINE
        ? GHOSTTY_CURSOR_STYLE_UNDERLINE
        : vt->cursor_style == VT_CURSOR_STYLE_BAR
            ? GHOSTTY_CURSOR_STYLE_BAR : GHOSTTY_CURSOR_STYLE_BLOCK;
    bool blink = vt->cursor_blink;
    return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_STYLE,
                                &style) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_BLINK,
                                &blink) == GHOSTTY_SUCCESS;
}

static bool apply_default_modes(GhosttyTerminal terminal) {
    // Match Ghostty's unicode grapheme-width default so emoji sequences cluster.
    GhosttyTerminalModeConfig grapheme = { .mode = GHOSTTY_MODE_GRAPHEME_CLUSTER, .value = true };
    return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_MODE_DEFAULT, &grapheme) == GHOSTTY_SUCCESS;
}

static bool configure_terminal(GhosttyTerminal terminal, GhosttyVt *vt) {
    uint64_t image_limit = VT_KITTY_IMAGE_STORAGE_LIMIT;
    size_t apc_limit = VT_KITTY_APC_MAX_BYTES;
    size_t scrollback_bytes = VT_SCROLLBACK_MAX_BYTES;
    size_t scrollback_lines = VT_SCROLLBACK_MAX_LINES;
    return ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_USERDATA, vt) == GHOSTTY_SUCCESS &&
           apply_default_modes(terminal) &&
           apply_terminfo_name(terminal, vt) &&
           apply_cursor_defaults(terminal, vt) &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_XTVERSION, xtversion_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_ENQUIRY, enquiry_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_WRITE_PTY, capture) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_SIZE, report_size) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_BELL, bell_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES,
                                &scrollback_bytes) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES,
                                &scrollback_lines) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_TITLE_CHANGED, title_changed) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_PWD_CHANGED, pwd_changed) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_RESET, reset_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_DESKTOP_NOTIFICATION,
                                desktop_notification_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_PROGRESS_REPORT,
                                progress_report_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_RENDER_HOLD,
                                render_hold_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_COLOR_SCHEME,
                                color_scheme_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_RESIZE_WINDOW,
                                resize_window_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_SEMANTIC_PROMPT,
                                semantic_prompt_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_PROGRAM_STATUS,
                                program_status_callback) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT,
                                &image_limit) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_APC_MAX_BYTES_KITTY,
                                &apc_limit) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_FILE,
                                NULL) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_TEMP_FILE,
                                NULL) == GHOSTTY_SUCCESS &&
           ghostty_terminal_set(terminal, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_SHARED_MEM,
                                NULL) == GHOSTTY_SUCCESS &&
           apply_clipboard_options(terminal, vt);
}

static bool finish_batch(GhosttyVt *vt) {
    if (vt->stream_mode && vt->stream_fatal) return false;
    if (!vt->overflow) return true;
    vt->used = 0;
    vt->overflow = false;
    return false;
}

static int32_t rgb_to_argb(GhosttyColorRgb rgb) {
    return (int32_t)(0xff000000u | ((uint32_t)rgb.r << 16) |
                     ((uint32_t)rgb.g << 8) | (uint32_t)rgb.b);
}

static bool rgb_from_argb(int32_t argb, GhosttyColorRgb *out) {
    if (!out) return false;
    out->r = (uint8_t)((uint32_t)argb >> 16);
    out->g = (uint8_t)((uint32_t)argb >> 8);
    out->b = (uint8_t)argb;
    return true;
}

enum {
    PROBE_FOREGROUND = 1u << 0,
    PROBE_BACKGROUND = 1u << 1,
    PROBE_CURSOR = 1u << 2,
    PROBE_PALETTE = 1u << 3,
    PROBE_HISTORY = 1u << 4,
    PROBE_CURSOR_STYLE = 1u << 5,
    PROBE_CURSOR_VISIBLE = 1u << 6,
    PROBE_CURSOR_BLINKING = 1u << 7,
};

static bool read_mode(GhosttyTerminal terminal, GhosttyMode mode, bool *out) {
    GhosttyTerminalModeConfig config = { .mode = mode, .value = false };
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_MODE, &config) != GHOSTTY_SUCCESS)
        return false;
    *out = config.value;
    return true;
}

static void probe_events(GhosttyVt *vt, VtEventProbe *probe) {
    memset(probe, 0, sizeof(*probe));
    GhosttyTerminal terminal = vt->terminal;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND,
                             &probe->foreground) == GHOSTTY_SUCCESS)
        probe->flags |= PROBE_FOREGROUND;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND,
                             &probe->background) == GHOSTTY_SUCCESS)
        probe->flags |= PROBE_BACKGROUND;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR,
                             &probe->cursor) == GHOSTTY_SUCCESS)
        probe->flags |= PROBE_CURSOR;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_PALETTE,
                             probe->palette) == GHOSTTY_SUCCESS)
        probe->flags |= PROBE_PALETTE;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS,
                             &probe->history_rows) == GHOSTTY_SUCCESS)
        probe->flags |= PROBE_HISTORY;
    bool visible;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE,
                             &visible) == GHOSTTY_SUCCESS) {
        probe->cursor_visible = visible;
        probe->flags |= PROBE_CURSOR_VISIBLE;
    }
    bool blinking;
    if (read_mode(terminal, GHOSTTY_MODE_CURSOR_BLINKING, &blinking)) {
        probe->cursor_blinking = blinking;
        probe->flags |= PROBE_CURSOR_BLINKING;
    }
    if (ghostty_render_state_update(vt->render_state, terminal) == GHOSTTY_SUCCESS) {
        GhosttyCursorStyle style;
        if (ghostty_render_state_get(vt->render_state,
                                     GHOSTTY_RENDER_STATE_DATA_CURSOR_VISUAL_STYLE,
                                     &style) == GHOSTTY_SUCCESS) {
            probe->cursor_style = style;
            probe->flags |= PROBE_CURSOR_STYLE;
        }
    }
}

static bool probe_color_changed(const VtEventProbe *a, const VtEventProbe *b) {
    static const uint32_t color_bits = PROBE_FOREGROUND | PROBE_BACKGROUND | PROBE_CURSOR;
    if ((a->flags & color_bits) != (b->flags & color_bits)) return true;
    if (memcmp(&a->foreground, &b->foreground, sizeof(a->foreground)) != 0 &&
        (a->flags & PROBE_FOREGROUND)) return true;
    if (memcmp(&a->background, &b->background, sizeof(a->background)) != 0 &&
        (a->flags & PROBE_BACKGROUND)) return true;
    if (memcmp(&a->cursor, &b->cursor, sizeof(a->cursor)) != 0 &&
        (a->flags & PROBE_CURSOR)) return true;
    if ((a->flags & PROBE_PALETTE) != (b->flags & PROBE_PALETTE)) return true;
    if ((a->flags & PROBE_PALETTE) && memcmp(a->palette, b->palette, sizeof(a->palette)) != 0)
        return true;
    return false;
}

static bool probe_cursor_changed(const VtEventProbe *a, const VtEventProbe *b) {
    static const uint32_t cursor_bits = PROBE_CURSOR_STYLE | PROBE_CURSOR_VISIBLE |
                                        PROBE_CURSOR_BLINKING;
    if ((a->flags & cursor_bits) != (b->flags & cursor_bits)) return true;
    if ((a->flags & PROBE_CURSOR_STYLE) && a->cursor_style != b->cursor_style) return true;
    if ((a->flags & PROBE_CURSOR_VISIBLE) && a->cursor_visible != b->cursor_visible) return true;
    if ((a->flags & PROBE_CURSOR_BLINKING) && a->cursor_blinking != b->cursor_blinking) return true;
    return false;
}

static void finish_events(GhosttyVt *vt) {
    VtEventProbe next;
    probe_events(vt, &next);
    if (probe_color_changed(&vt->probe, &next)) vt->events |= VT_EVENT_COLORS;
    if (probe_cursor_changed(&vt->probe, &next)) vt->events |= VT_EVENT_CURSOR;
    if ((next.flags & PROBE_HISTORY) && (vt->probe.flags & PROBE_HISTORY) &&
        next.history_rows > vt->probe.history_rows) {
        size_t delta = next.history_rows - vt->probe.history_rows;
        int64_t total = (int64_t)vt->scroll_counter + (int64_t)delta;
        vt->scroll_counter = total > INT32_MAX ? INT32_MAX : (int32_t)total;
    }
    vt->probe = next;
}

GhosttyVt *vt_create(int cols, int rows) {
    return vt_create_pixels(cols, rows, 8, 16);
}

GhosttyVt *vt_create_pixels(int cols, int rows, int cell_width, int cell_height) {
    if (!valid_pixels(cols, rows, cell_width, cell_height)) return NULL;
    GhosttyVt *vt = calloc(1, sizeof(*vt));
    if (!vt) return NULL;
    vt->budget.limit = VT_KITTY_ALLOC_LIMIT;
    vt->allocator.ctx = &vt->budget;
    vt->allocator.vtable = &budget_vtable;
    vt->size = (GhosttySizeReportSize){ .columns = cols, .rows = rows,
                                        .cell_width = cell_width, .cell_height = cell_height };
    if (!vt_reset(vt)) {
        free(vt);
        return NULL;
    }
    GhosttyResult encoder = ghostty_key_encoder_new(&vt->allocator, &vt->key_encoder);
    GhosttyResult event = encoder == GHOSTTY_SUCCESS
        ? ghostty_key_event_new(&vt->allocator, &vt->key_event)
        : GHOSTTY_UNSUPPORTED;
    if (encoder != GHOSTTY_SUCCESS && encoder != GHOSTTY_UNSUPPORTED) {
        ghostty_terminal_free(vt->terminal);
        ghostty_render_state_image_iterator_free(vt->image_iterator);
        ghostty_render_state_free(vt->render_state);
        free(vt);
        return NULL;
    }
    if (encoder == GHOSTTY_SUCCESS && event != GHOSTTY_SUCCESS) {
        ghostty_key_encoder_free(vt->key_encoder);
        vt->key_encoder = NULL;
        if (event != GHOSTTY_UNSUPPORTED) {
            ghostty_terminal_free(vt->terminal);
            ghostty_render_state_image_iterator_free(vt->image_iterator);
            ghostty_render_state_free(vt->render_state);
            free(vt);
            return NULL;
        }
    }
    GhosttyResult mouse_encoder = ghostty_mouse_encoder_new(&vt->allocator, &vt->mouse_encoder);
    if (mouse_encoder != GHOSTTY_SUCCESS && mouse_encoder != GHOSTTY_UNSUPPORTED) {
        ghostty_key_event_free(vt->key_event);
        ghostty_key_encoder_free(vt->key_encoder);
        ghostty_terminal_free(vt->terminal);
        ghostty_render_state_image_iterator_free(vt->image_iterator);
        ghostty_render_state_free(vt->render_state);
        free(vt);
        return NULL;
    }
    if (mouse_encoder == GHOSTTY_SUCCESS) {
        GhosttyResult mouse_event = ghostty_mouse_event_new(&vt->allocator, &vt->mouse_event);
        if (mouse_event != GHOSTTY_SUCCESS) {
            ghostty_mouse_encoder_free(vt->mouse_encoder);
            vt->mouse_encoder = NULL;
            if (mouse_event != GHOSTTY_UNSUPPORTED) {
                ghostty_key_event_free(vt->key_event);
                ghostty_key_encoder_free(vt->key_encoder);
                ghostty_terminal_free(vt->terminal);
                ghostty_render_state_image_iterator_free(vt->image_iterator);
                ghostty_render_state_free(vt->render_state);
                free(vt);
                return NULL;
            }
        }
    }
    return vt;
}

static bool ensure_stream_mode(GhosttyVt *vt);

void vt_destroy(GhosttyVt *vt) {
    if (!vt) return;
    ghostty_mouse_event_free(vt->mouse_event);
    ghostty_mouse_encoder_free(vt->mouse_encoder);
    ghostty_key_event_free(vt->key_event);
    ghostty_key_encoder_free(vt->key_encoder);
    // Free userdata only after the terminal so any teardown callback still sees it.
    ghostty_terminal_free(vt->terminal);
    ghostty_render_state_image_iterator_free(vt->image_iterator);
    ghostty_render_state_free(vt->render_state);
    if (vt->clipboard_host_set && vt->clipboard_host.free_userdata)
        vt->clipboard_host.free_userdata(vt->clipboard_host.userdata);
    free(vt->stream_replies);
    free(vt);
}

bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    if (!vt || (!bytes && len)) return false;
    if (vt->clipboard_host_set) {
        if (!ensure_stream_mode(vt) || vt->stream_fatal) return false;
        if (VT_STREAM_REPLY_LIMIT - vt->stream_used < VT_STREAM_REPLY_RESERVE)
            return false;
    }
    if (len) ghostty_terminal_vt_write(vt->terminal, bytes, len);
    if (len) scan_osc99(vt, bytes, len);
    if (len) scan_osc52(vt, bytes, len);
    finish_events(vt);
    return finish_batch(vt);
}

static bool ensure_stream_mode(GhosttyVt *vt) {
    if (vt->stream_mode) return true;
    if (!vt->stream_replies) {
        vt->stream_replies = malloc(VT_STREAM_REPLY_LIMIT);
        if (!vt->stream_replies) {
            vt->stream_fatal = true;
            return false;
        }
    }
    vt->stream_mode = true;
    if (vt->used) {
        if (vt->used > VT_STREAM_REPLY_LIMIT) {
            vt->stream_fatal = true;
            return false;
        }
        memcpy(vt->stream_replies, vt->replies, vt->used);
        vt->stream_used = vt->used;
    }
    vt->used = 0;
    vt->overflow = false;
    return true;
}

size_t vt_stream_reply_count(const GhosttyVt *vt) {
    return vt && vt->stream_mode ? vt->stream_used : 0;
}

size_t vt_stream_drain(GhosttyVt *vt, uint8_t *out, size_t max_len) {
    if (!vt || !vt->stream_mode || (!out && max_len)) return 0;
    size_t len = vt->stream_used < max_len ? vt->stream_used : max_len;
    if (!len) return 0;
    size_t tail = VT_STREAM_REPLY_LIMIT - vt->stream_head;
    size_t first = len < tail ? len : tail;
    memcpy(out, vt->stream_replies + vt->stream_head, first);
    if (first < len) memcpy(out + first, vt->stream_replies, len - first);
    vt->stream_head = (vt->stream_head + len) % VT_STREAM_REPLY_LIMIT;
    vt->stream_used -= len;
    return len;
}

VtFeedStatus vt_feed_chunked(GhosttyVt *vt, const uint8_t *bytes, size_t len,
                             size_t *consumed) {
    if (!vt || !consumed || (!bytes && len)) return VT_FEED_STATUS_FATAL;
    *consumed = 0;
    if (!len) return VT_FEED_STATUS_OK;
    if (!ensure_stream_mode(vt) || vt->stream_fatal) return VT_FEED_STATUS_FATAL;

    vt->osc52_emitted = false;
    size_t written = 0;
    while (written < len) {
        if (VT_STREAM_REPLY_LIMIT - vt->stream_used < VT_STREAM_REPLY_RESERVE)
            break;
        size_t chunk = len - written;
        if (chunk > VT_FEED_CHUNK_LIMIT) chunk = VT_FEED_CHUNK_LIMIT;
        // ST stops on its ESC; feed the following backslash alone so an OSC 52
        // reply drains before input after the terminator.
        if (vt->osc52_scan_state == OSC52_SCAN_CAPTURE_ESCAPE && chunk > 1) chunk = 1;
        GhosttyTerminalWriteStop stop = GHOSTTY_INIT_SIZED(GhosttyTerminalWriteStop);
        GhosttyResult result = ghostty_terminal_vt_write_until(
            vt->terminal, bytes + written, chunk,
            GHOSTTY_TERMINAL_BOUNDARY_APC_END | GHOSTTY_TERMINAL_BOUNDARY_OSC_END |
                GHOSTTY_TERMINAL_BOUNDARY_DCS_END,
            &stop);
        if (result != GHOSTTY_SUCCESS && result != GHOSTTY_NO_VALUE) {
            vt->stream_fatal = true;
            break;
        }
        if (!stop.consumed || stop.consumed > chunk) {
            vt->stream_fatal = true;
            break;
        }
        scan_osc99(vt, bytes + written, stop.consumed);
        scan_osc52(vt, bytes + written, stop.consumed);
        written += stop.consumed;
        if (vt->stream_fatal) break;
        // Pause after each queued OSC 52 request so host replies interleave in order.
        if (vt->osc52_emitted) {
            vt->osc52_emitted = false;
            break;
        }
    }
    finish_events(vt);
    *consumed = written;
    if (vt->stream_fatal) return VT_FEED_STATUS_FATAL;
    return written == len ? VT_FEED_STATUS_OK : VT_FEED_STATUS_PAUSED;
}

bool vt_set_clipboard_host(GhosttyVt *vt, const VtClipboardHost *host) {
    if (!vt) {
        if (host && host->free_userdata) host->free_userdata(host->userdata);
        return false;
    }
    if (vt->clipboard_host_set && vt->clipboard_host.free_userdata)
        vt->clipboard_host.free_userdata(vt->clipboard_host.userdata);
    memset(&vt->clipboard_host, 0, sizeof(vt->clipboard_host));
    vt->clipboard_host_set = host != NULL;
    if (host) vt->clipboard_host = *host;
    if (!apply_clipboard_options(vt->terminal, vt)) {
        if (vt->clipboard_host.free_userdata)
            vt->clipboard_host.free_userdata(vt->clipboard_host.userdata);
        memset(&vt->clipboard_host, 0, sizeof(vt->clipboard_host));
        vt->clipboard_host_set = false;
        (void)apply_clipboard_options(vt->terminal, vt);
        return false;
    }
    return true;
}

struct PasteSource {
    const uint8_t *data;
    size_t length;
    const char *mime;
    size_t mime_length;
};

static bool paste_source_read(void *userdata, GhosttyString mime, GhosttyWriter writer) {
    struct PasteSource *source = userdata;
    if (!source || !writer.write) return false;
    if (mime.len != source->mime_length ||
        memcmp(mime.ptr, source->mime, source->mime_length) != 0)
        return false;
    return writer.write(writer.userdata, source->data, source->length);
}

static int paste_contents(GhosttyVt *vt, const uint8_t *payload, size_t length,
                          const char *mime, size_t mime_length, bool *pasted) {
    GhosttyString mimes[1] = {{
        .ptr = (const uint8_t *)mime,
        .len = mime_length,
    }};
    struct PasteSource source = {
        .data = payload,
        .length = length,
        .mime = mime,
        .mime_length = mime_length,
    };
    GhosttyPaste request = GHOSTTY_INIT_SIZED(GhosttyPaste);
    request.location = GHOSTTY_CLIPBOARD_LOCATION_STANDARD;
    request.source = GHOSTTY_PASTE_SOURCE_CLIPBOARD;
    request.mimes = mimes;
    request.mimes_len = 1;
    request.reader.read = paste_source_read;
    request.reader.userdata = &source;
    request.allow_unsafe = true;
    bool wrote = false;
    GhosttyResult result = ghostty_terminal_paste(vt->terminal, &request, &wrote);
    if (vt->stream_fatal) return -1;
    if (pasted) *pasted = wrote;
    switch (result) {
    case GHOSTTY_SUCCESS: return 0;
    case GHOSTTY_REJECTED: return 2;
    case GHOSTTY_OUT_OF_MEMORY:
    case GHOSTTY_IO_ERROR: return -1;
    default: return -1;
    }
}

static bool paste_is_unsafe(const uint8_t *text, size_t len, bool bracketed) {
    if (!bracketed) {
        for (size_t i = 0; i < len; i++) {
            if (text[i] == '\n' || text[i] == '\r') return true;
        }
    }
    for (size_t i = 0; i + 5 < len; i++) {
        if (text[i] == 0x1b && text[i + 1] == '[' && text[i + 2] == '2' &&
            text[i + 3] == '0' && text[i + 4] == '1' && text[i + 5] == '~')
            return true;
    }
    return false;
}

static size_t sanitize_paste_text(const uint8_t *src, size_t len, uint8_t *dst) {
    size_t out = 0;
    for (size_t i = 0; i < len; i++) {
        uint8_t b = src[i];
        // Valid UTF-8 C1 controls are the two-byte sequences C2 80..9F.
        if (b == 0xc2 && i + 1 < len && src[i + 1] >= 0x80 && src[i + 1] <= 0x9f) {
            dst[out++] = ' ';
            i++;
            continue;
        }
        if ((b < 0x20 && b != '\n' && b != '\r' && b != '\t') || b == 0x7f)
            dst[out++] = ' ';
        else
            dst[out++] = b;
    }
    return out;
}

int vt_paste_text(GhosttyVt *vt, const uint8_t *text, size_t len, bool allow_unsafe,
                  bool *pasted) {
    if (pasted) *pasted = false;
    if (!vt || (!text && len) || len > VT_PASTE_TEXT_LIMIT) return -1;
    static const uint8_t empty_text[] = {0};
    if (!text) text = empty_text;
    if (!ensure_stream_mode(vt) || vt->stream_fatal) return -1;
    // Reserve enough stream space for pasted text plus framing/event overhead.
    if (vt->stream_used > VT_STREAM_REPLY_LIMIT - 1024 ||
        len > VT_STREAM_REPLY_LIMIT - vt->stream_used - 1024)
        return -1;

    bool bracketed = false;
    bool kitty_events = false;
    if (!read_mode(vt->terminal, GHOSTTY_MODE_BRACKETED_PASTE, &bracketed) ||
        !read_mode(vt->terminal, GHOSTTY_MODE_KITTY_PASTE_EVENTS, &kitty_events))
        return -1;
    bool paste_event = kitty_events && vt->clipboard_host_set;
    // Keep Ghostty's raw unsafe-paste decision before sanitizing control bytes.
    if (!allow_unsafe && !paste_event && paste_is_unsafe(text, len, bracketed)) return 2;

    uint8_t *clean = NULL;
    const uint8_t *payload = text;
    size_t payload_len = len;
    if (len) {
        clean = malloc(len);
        if (!clean) return -1;
        payload_len = sanitize_paste_text(text, len, clean);
        payload = clean;
    }

    static const char text_mime[] = "text/plain";
    int result = paste_contents(vt, payload, payload_len, text_mime,
                                sizeof(text_mime) - 1, pasted);
    free(clean);
    return result;
}

int vt_paste_image(GhosttyVt *vt, const uint8_t *image, size_t len, bool *pasted) {
    if (pasted) *pasted = false;
    if (!vt || !image || len == 0 || len > VT_CLIPBOARD_IMAGE_LIMIT) return -1;
    if (!ensure_stream_mode(vt) || vt->stream_fatal) return -1;
    // A mode 5522 paste event is bounded well under this; image data is only
    // read on the program's follow-up clipboard read.
    if (vt->stream_used > VT_STREAM_REPLY_LIMIT - 1024) return -1;
    static const char image_mime[] = "image/png";
    return paste_contents(vt, image, len, image_mime, sizeof(image_mime) - 1, pasted);
}

bool vt_resize(GhosttyVt *vt, int cols, int rows) {
    return vt_resize_pixels(vt, cols, rows, 8, 16);
}

bool vt_resize_pixels(GhosttyVt *vt, int cols, int rows, int cell_width, int cell_height) {
    if (!vt || !valid_pixels(cols, rows, cell_width, cell_height)) return false;
    GhosttyResult result = ghostty_terminal_resize(vt->terminal, cols, rows, cell_width, cell_height);
    // A successful resize takes effect even if its reply overflows the batch.
    if (result == GHOSTTY_SUCCESS)
        vt->size = (GhosttySizeReportSize){ .columns = cols, .rows = rows,
                                            .cell_width = cell_width, .cell_height = cell_height };
    finish_events(vt);
    return finish_batch(vt) && result == GHOSTTY_SUCCESS;
}

bool vt_scroll_viewport(GhosttyVt *vt, int32_t delta_rows) {
    if (!vt) return false;
    GhosttyTerminalScrollViewport behavior = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA,
        .value = { .delta = (intptr_t)delta_rows },
    };
    return ghostty_terminal_scroll_viewport(vt->terminal, behavior) == GHOSTTY_SUCCESS;
}

bool vt_set_viewport_row(GhosttyVt *vt, uint32_t row) {
    if (!vt) return false;
    GhosttyTerminalScrollViewport behavior = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
        .value = { .row = (size_t)row },
    };
    return ghostty_terminal_scroll_viewport(vt->terminal, behavior) == GHOSTTY_SUCCESS;
}

bool vt_reset(GhosttyVt *vt) {
    if (!vt) return false;
    // The pinned ghostty_terminal_reset resets the grid but not the stream
    // decoder. Build a fresh parser before releasing the old one. Both use
    // the stable owner as userdata, so queued replies survive the swap.
    GhosttySizeReportSize size = vt->size;
    GhosttyRenderState next_state = vt->render_state;
    GhosttyRenderStateImageIterator next_images = vt->image_iterator;
    bool created_state = false, created_images = false;
    if (!next_state) {
        if (ghostty_render_state_new(&vt->allocator, &next_state) != GHOSTTY_SUCCESS)
            return false;
        created_state = true;
    }
    if (!next_images) {
        if (ghostty_render_state_image_iterator_new(&vt->allocator, &next_images) != GHOSTTY_SUCCESS) {
            if (created_state) ghostty_render_state_free(next_state);
            return false;
        }
        created_images = true;
    }
    bool dirty_title = vt->metadata_changed[VT_METADATA_TITLE];
    bool dirty_pwd = vt->metadata_changed[VT_METADATA_PWD];
    GhosttyString old_title = {0}, old_pwd = {0};
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_TITLE, &old_title) != GHOSTTY_SUCCESS)
        old_title.len = 0;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_PWD, &old_pwd) != GHOSTTY_SUCCESS)
        old_pwd.len = 0;
    GhosttyTerminal next;
    size_t pending = vt->used;
    if (ghostty_terminal_new(&vt->allocator, &next, size.columns, size.rows) != GHOSTTY_SUCCESS) {
        if (created_images) ghostty_render_state_image_iterator_free(next_images);
        if (created_state) ghostty_render_state_free(next_state);
        return false;
    }
    if (!configure_terminal(next, vt) ||
        ghostty_terminal_resize(next, size.columns, size.rows, size.cell_width,
                                size.cell_height) != GHOSTTY_SUCCESS || vt->overflow) {
        ghostty_terminal_free(next);
        if (created_images) ghostty_render_state_image_iterator_free(next_images);
        if (created_state) ghostty_render_state_free(next_state);
        vt->used = pending;
        vt->overflow = false;
        vt->metadata_changed[VT_METADATA_TITLE] = dirty_title;
        vt->metadata_changed[VT_METADATA_PWD] = dirty_pwd;
        return false;
    }
    bool had_terminal = vt->terminal != NULL;
    ghostty_terminal_free(vt->terminal);
    vt->terminal = next;
    vt->render_state = next_state;
    vt->image_iterator = next_images;
    vt->scroll_counter = 0;
    clear_transient_state(vt);
    clear_osc99_state(vt);
    clear_osc52_state(vt);
    if (had_terminal)
        finish_events(vt);
    else
        probe_events(vt, &vt->probe);
    vt->metadata_changed[VT_METADATA_TITLE] = dirty_title || old_title.len > 0;
    vt->metadata_changed[VT_METADATA_PWD] = dirty_pwd || old_pwd.len > 0;
    return true;
}

uint8_t *vt_copy_metadata(GhosttyVt *vt, VtMetadata field, size_t *length) {
    if (!vt || !length || (field != VT_METADATA_TITLE && field != VT_METADATA_PWD)) return NULL;
    *length = 0;
    GhosttyString value;
    GhosttyTerminalData key = field == VT_METADATA_TITLE ? GHOSTTY_TERMINAL_DATA_TITLE : GHOSTTY_TERMINAL_DATA_PWD;
    // Match the pinned stream handler's OSC byte limits before allocating.
    size_t limit = field == VT_METADATA_TITLE ? 1024 : 4096;
    if (ghostty_terminal_get(vt->terminal, key, &value) != GHOSTTY_SUCCESS ||
        value.len > limit || (value.len && !value.ptr)) return NULL;
    uint8_t *copy = malloc(value.len + 1);
    if (!copy) return NULL;
    if (value.len) memcpy(copy, value.ptr, value.len);
    copy[value.len] = 0;
    *length = value.len;
    return copy;
}

bool vt_take_metadata_changed(GhosttyVt *vt, VtMetadata field) {
    if (!vt || (field != VT_METADATA_TITLE && field != VT_METADATA_PWD)) return false;
    bool changed = vt->metadata_changed[field];
    vt->metadata_changed[field] = false;
    return changed;
}

size_t vt_notification_count(const GhosttyVt *vt) {
    return vt ? vt->notification_count : 0;
}

bool vt_copy_notification(const GhosttyVt *vt, size_t index,
                          uint8_t **title, size_t *title_length,
                          uint8_t **body, size_t *body_length) {
    if (!vt || !title || !title_length || !body || !body_length) return false;
    *title = NULL;
    *title_length = 0;
    *body = NULL;
    *body_length = 0;
    if (index >= vt->notification_count) return false;
    const size_t title_len = vt->notifications[index].title_length;
    const size_t body_len = vt->notifications[index].body_length;
    uint8_t *title_copy = copy_bounded_string(vt->notifications[index].title, title_len);
    uint8_t *body_copy = copy_bounded_string(vt->notifications[index].body, body_len);
    if (!title_copy || !body_copy) {
        free(title_copy);
        free(body_copy);
        return false;
    }
    *title = title_copy;
    *title_length = title_len;
    *body = body_copy;
    *body_length = body_len;
    return true;
}

void vt_clear_notifications(GhosttyVt *vt) {
    if (vt) vt->notification_count = 0;
}

size_t vt_osc99_notification_count(const GhosttyVt *vt) {
    return vt ? vt->osc99_count : 0;
}

bool vt_copy_osc99_notification(const GhosttyVt *vt, size_t index,
                                uint8_t **content, size_t *content_length) {
    if (!vt || !content || !content_length) return false;
    *content = NULL;
    *content_length = 0;
    if (index >= vt->osc99_count) return false;
    size_t length = vt->osc99[index].length;
    uint8_t *copy = copy_bounded_string(vt->osc99[index].data, length);
    if (!copy) return false;
    *content = copy;
    *content_length = length;
    return true;
}

void vt_clear_osc99_notifications(GhosttyVt *vt) {
    if (vt) vt->osc99_count = 0;
}

bool vt_take_notification_reset(GhosttyVt *vt) {
    if (!vt) return false;
    bool reset = vt->notification_reset;
    vt->notification_reset = false;
    return reset;
}

size_t vt_clipboard_request_count(const GhosttyVt *vt) {
    return vt ? vt->clipboard_request_count : 0;
}

bool vt_copy_clipboard_request(const GhosttyVt *vt, size_t index,
                               uint8_t **content, size_t *content_length, bool *bel) {
    if (!vt || !content || !content_length || !bel) return false;
    *content = NULL;
    *content_length = 0;
    *bel = false;
    if (index >= vt->clipboard_request_count) return false;
    size_t length = vt->clipboard_requests[index].length;
    uint8_t *copy = copy_bounded_string(vt->clipboard_requests[index].data, length);
    if (!copy) return false;
    *content = copy;
    *content_length = length;
    *bel = vt->clipboard_requests[index].bel;
    return true;
}

bool vt_clipboard_request_bel(const GhosttyVt *vt, size_t index, bool *bel) {
    if (!vt || !bel || index >= vt->clipboard_request_count) return false;
    *bel = vt->clipboard_requests[index].bel;
    return true;
}

void vt_clear_clipboard_requests(GhosttyVt *vt) {
    if (vt) vt->clipboard_request_count = 0;
}

bool vt_take_clipboard_reset(GhosttyVt *vt) {
    if (!vt) return false;
    bool reset = vt->clipboard_reset;
    vt->clipboard_reset = false;
    return reset;
}

bool vt_get_progress(const GhosttyVt *vt, int32_t *state, int32_t *percent, bool *valid) {
    if (!vt || !state || !percent || !valid) return false;
    *valid = vt->progress_valid;
    *state = vt->progress_valid ? vt->progress_state : GHOSTTY_TERMINAL_PROGRESS_STATE_REMOVE;
    *percent = vt->progress_valid ? vt->progress_percent : -1;
    return true;
}

size_t vt_semantic_prompt_count(const GhosttyVt *vt) {
    return vt ? vt->semantic_prompt_count : 0;
}

bool vt_copy_semantic_prompt(const GhosttyVt *vt, size_t index,
                             int32_t *kind, int32_t *prompt_kind,
                             bool *has_exit_code, int32_t *exit_code,
                             uint8_t **command, size_t *command_length,
                             uint8_t **error, size_t *error_length) {
    if (!vt || !kind || !prompt_kind || !has_exit_code || !exit_code ||
        !command || !command_length || !error || !error_length) return false;
    *kind = 0;
    *prompt_kind = 0;
    *has_exit_code = false;
    *exit_code = 0;
    *command = NULL;
    *command_length = 0;
    *error = NULL;
    *error_length = 0;
    if (index >= vt->semantic_prompt_count) return false;
    const VtSemanticPromptEvent *event = &vt->semantic_prompts[index];
    uint8_t *command_copy = copy_bounded_string(event->command, event->command_length);
    uint8_t *error_copy = copy_bounded_string(event->error, event->error_length);
    if (!command_copy || !error_copy) {
        free(command_copy);
        free(error_copy);
        return false;
    }
    *kind = event->kind;
    *prompt_kind = event->prompt_kind;
    *has_exit_code = event->has_exit_code;
    *exit_code = event->exit_code;
    *command = command_copy;
    *command_length = event->command_length;
    *error = error_copy;
    *error_length = event->error_length;
    return true;
}

void vt_clear_semantic_prompts(GhosttyVt *vt) {
    if (vt) vt->semantic_prompt_count = 0;
}

bool vt_take_semantic_prompt_reset(GhosttyVt *vt) {
    if (!vt) return false;
    bool reset = vt->semantic_prompt_reset;
    vt->semantic_prompt_reset = false;
    return reset;
}

uint64_t vt_program_status_generation(const GhosttyVt *vt) {
    return vt ? vt->program_status_generation : 0;
}

size_t vt_program_status_count(const GhosttyVt *vt) {
    return vt ? vt->program_status_count : 0;
}

bool vt_copy_program_status(const GhosttyVt *vt, size_t index, VtProgramStatusCopy *out) {
    if (!vt || !out || index >= vt->program_status_count) return false;
    memset(out, 0, sizeof(*out));
    const VtProgramStatusRecord *record = &vt->program_status[index];
    const uint8_t *app = NULL;
    size_t app_length = effective_program_status_app(vt, record, &app);
    out->id = copy_bounded_string(record->id, record->id_length);
    out->app = copy_bounded_string(app, app_length);
    out->title = copy_bounded_string(record->title, record->title_length);
    out->message = copy_bounded_string(record->message, record->message_length);
    if (!out->id || !out->app || !out->title || !out->message) {
        vt_free_program_status_copy(out);
        return false;
    }
    out->state = record->state;
    out->kind = record->kind;
    out->progress = record->progress;
    out->id_length = record->id_length;
    out->app_length = app_length;
    out->title_length = record->title_length;
    out->message_length = record->message_length;
    return true;
}

void vt_free_program_status_copy(VtProgramStatusCopy *copy) {
    if (!copy) return;
    free(copy->id);
    free(copy->app);
    free(copy->title);
    free(copy->message);
    memset(copy, 0, sizeof(*copy));
}

static bool add_size(size_t *total, size_t amount) {
    if (*total > SIZE_MAX - amount) return false;
    *total += amount;
    return true;
}

static void write_u32_be(uint8_t **out, uint32_t value) {
    (*out)[0] = (uint8_t)(value >> 24);
    (*out)[1] = (uint8_t)(value >> 16);
    (*out)[2] = (uint8_t)(value >> 8);
    (*out)[3] = (uint8_t)value;
    *out += 4;
}

uint8_t *vt_copy_program_status_snapshot(const GhosttyVt *vt, size_t *length) {
    if (!vt || !length) return NULL;
    *length = 0;
    size_t total = 4;
    for (size_t i = 0; i < vt->program_status_count; i++) {
        const VtProgramStatusRecord *record = &vt->program_status[i];
        const uint8_t *app = NULL;
        size_t app_length = effective_program_status_app(vt, record, &app);
        size_t record_size = 28;
        if (!add_size(&record_size, record->id_length) ||
            !add_size(&record_size, app_length) ||
            !add_size(&record_size, record->title_length) ||
            !add_size(&record_size, record->message_length) ||
            !add_size(&total, record_size)) return NULL;
    }
    uint8_t *buffer = malloc(total);
    if (!buffer) return NULL;
    uint8_t *out = buffer;
    write_u32_be(&out, (uint32_t)vt->program_status_count);
    for (size_t i = 0; i < vt->program_status_count; i++) {
        const VtProgramStatusRecord *record = &vt->program_status[i];
        const uint8_t *app = NULL;
        size_t app_length = effective_program_status_app(vt, record, &app);
        write_u32_be(&out, (uint32_t)record->state);
        write_u32_be(&out, (uint32_t)record->kind);
        write_u32_be(&out, (uint32_t)record->progress);
        write_u32_be(&out, (uint32_t)record->id_length);
        write_u32_be(&out, (uint32_t)app_length);
        write_u32_be(&out, (uint32_t)record->title_length);
        write_u32_be(&out, (uint32_t)record->message_length);
        if (record->id_length) {
            memcpy(out, record->id, record->id_length);
            out += record->id_length;
        }
        if (app_length) {
            memcpy(out, app, app_length);
            out += app_length;
        }
        if (record->title_length) {
            memcpy(out, record->title, record->title_length);
            out += record->title_length;
        }
        if (record->message_length) {
            memcpy(out, record->message, record->message_length);
            out += record->message_length;
        }
    }
    *length = (size_t)(out - buffer);
    return buffer;
}

bool vt_set_terminfo_name(GhosttyVt *vt, const uint8_t *name, size_t len) {
    if (!vt || (!name && len) || len > VT_TERMINFO_NAME_LIMIT) return false;
    uint8_t previous[VT_TERMINFO_NAME_LIMIT];
    size_t previous_length = vt->terminfo_name_length;
    if (previous_length) memcpy(previous, vt->terminfo_name, previous_length);
    if (len) memcpy(vt->terminfo_name, name, len);
    vt->terminfo_name_length = len;
    if (!apply_terminfo_name(vt->terminal, vt)) {
        if (previous_length) memcpy(vt->terminfo_name, previous, previous_length);
        vt->terminfo_name_length = previous_length;
        return false;
    }
    return true;
}

bool vt_set_xtversion(GhosttyVt *vt, const uint8_t *identity, size_t len) {
    if (!vt || (!identity && len) || len > VT_XTVERSION_LIMIT) return false;
    for (size_t i = 0; i < len; i++) {
        if (identity[i] < 0x20 || identity[i] > 0x7e) return false;
    }
    vt->xtversion_length = len;
    if (len) memcpy(vt->xtversion, identity, len);
    return true;
}

bool vt_set_cursor_defaults(GhosttyVt *vt, int32_t style, bool blink) {
    if (!vt || style < VT_CURSOR_STYLE_BLOCK || style > VT_CURSOR_STYLE_BAR)
        return false;
    int32_t previous_style = vt->cursor_style;
    bool previous_blink = vt->cursor_blink;
    vt->cursor_style = style;
    vt->cursor_blink = blink;
    if (!apply_cursor_defaults(vt->terminal, vt)) {
        vt->cursor_style = previous_style;
        vt->cursor_blink = previous_blink;
        return false;
    }
    return true;
}

bool vt_render_held(const GhosttyVt *vt) {
    return vt && vt->render_held;
}

bool vt_mode(const GhosttyVt *vt, uint16_t mode, bool *out) {
    if (!vt || !out || mode > 0x7fffu) return false;
    *out = false;
    return read_mode(vt->terminal, ghostty_mode_new(mode, false), out);
}

bool vt_set_color_scheme(GhosttyVt *vt, bool valid, bool dark) {
    if (!vt) return false;
    vt->color_scheme_valid = valid;
    vt->color_scheme_dark = dark;
    return true;
}

bool vt_encode_focus(const GhosttyVt *vt, bool gained,
                     uint8_t out[VT_FOCUS_OUTPUT_LIMIT], size_t *length) {
    if (!vt || !out || !length) return false;
    *length = 0;
    bool enabled = false;
    if (!read_mode(vt->terminal, GHOSTTY_MODE_FOCUS_EVENT, &enabled) || !enabled)
        return false;
    size_t written = 0;
    GhosttyResult result = ghostty_focus_encode(
        gained ? GHOSTTY_FOCUS_GAINED : GHOSTTY_FOCUS_LOST,
        out, VT_FOCUS_OUTPUT_LIMIT, &written);
    if (result != GHOSTTY_SUCCESS || written > VT_FOCUS_OUTPUT_LIMIT) return false;
    *length = written;
    return true;
}

bool vt_encode_color_scheme(const GhosttyVt *vt,
                            uint8_t out[VT_COLOR_SCHEME_OUTPUT_LIMIT], size_t *length) {
    if (!vt || !out || !length) return false;
    *length = 0;
    bool enabled = false;
    if (!vt->color_scheme_valid ||
        !read_mode(vt->terminal, GHOSTTY_MODE_REPORT_COLOR_SCHEME, &enabled) || !enabled)
        return false;
    size_t written = 0;
    GhosttyResult result = ghostty_color_scheme_report_encode(
        vt->color_scheme_dark ? GHOSTTY_COLOR_SCHEME_DARK : GHOSTTY_COLOR_SCHEME_LIGHT,
        out, VT_COLOR_SCHEME_OUTPUT_LIMIT, &written);
    if (result != GHOSTTY_SUCCESS || written > VT_COLOR_SCHEME_OUTPUT_LIMIT) return false;
    *length = written;
    return true;
}

bool vt_set_resize_window_enabled(GhosttyVt *vt, bool enabled) {
    if (!vt) return false;
    vt->resize_window_enabled = enabled;
    if (!enabled) {
        vt->resize_request_valid = false;
        vt->resize_rows = 0;
        vt->resize_columns = 0;
    }
    return true;
}

bool vt_take_resize_request(GhosttyVt *vt, int32_t *rows, int32_t *columns) {
    if (!vt || !rows || !columns) return false;
    *rows = 0;
    *columns = 0;
    if (!vt->resize_request_valid) return false;
    *rows = vt->resize_rows;
    *columns = vt->resize_columns;
    vt->resize_request_valid = false;
    vt->resize_rows = 0;
    vt->resize_columns = 0;
    return true;
}

static int32_t rgb(GhosttyColorRgb value) {
    return (value.r << 16) | (value.g << 8) | value.b;
}

bool vt_copy_colors(const GhosttyVt *vt, int32_t out[VT_COLOR_COUNT]) {
    if (!vt || !out) return false;
    for (size_t i = 0; i < VT_COLOR_COUNT; i++) out[i] = -1;
    GhosttyTerminal terminal = vt->terminal;
    GhosttyColorRgb color;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND, &color) == GHOSTTY_SUCCESS)
        out[0] = rgb(color);
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND, &color) == GHOSTTY_SUCCESS)
        out[1] = rgb(color);
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR, &color) == GHOSTTY_SUCCESS)
        out[2] = rgb(color);
    GhosttyColorRgb palette[256];
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLOR_PALETTE, palette) != GHOSTTY_SUCCESS)
        return false;
    for (size_t i = 0; i < 256; i++) out[3 + i] = rgb(palette[i]);
    return true;
}

uint8_t *vt_copy_hyperlink(GhosttyVt *vt, int x, int y, size_t *length) {
    if (!vt || !length || x < 0 || y < 0) return NULL;
    *length = 0;
    uint16_t cols, rows;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows) != GHOSTTY_SUCCESS ||
        x >= cols || y >= rows) return NULL;
    GhosttyPoint point = {
        .tag = GHOSTTY_POINT_TAG_VIEWPORT,
        .value.coordinate = { .x = (uint16_t)x, .y = (uint16_t)y },
    };
    GhosttyGridRef ref = {0};
    size_t needed = 0;
    if (ghostty_terminal_grid_ref(vt->terminal, point, &ref) != GHOSTTY_SUCCESS) return NULL;
    GhosttyResult result = ghostty_grid_ref_hyperlink_uri(&ref, NULL, 0, &needed);
    if (result == GHOSTTY_SUCCESS) {
        // Valid cell without a hyperlink.
        uint8_t *copy = malloc(1);
        if (!copy) return NULL;
        copy[0] = 0;
        return copy;
    }
    if (result != GHOSTTY_OUT_OF_SPACE || needed > VT_HYPERLINK_LIMIT) return NULL;
    uint8_t *copy = malloc(needed + 1);
    if (!copy) return NULL;
    size_t written = 0;
    if (ghostty_grid_ref_hyperlink_uri(&ref, copy, needed, &written) != GHOSTTY_SUCCESS ||
        written != needed) {
        free(copy);
        return NULL;
    }
    copy[needed] = 0;
    *length = needed;
    return copy;
}

size_t vt_reply_count(const GhosttyVt *vt) {
    if (!vt) return 0;
    return vt->stream_mode ? vt->stream_used : vt->used;
}

size_t vt_drain(GhosttyVt *vt, uint8_t out[VT_REPLY_LIMIT]) {
    if (!vt || !out) return 0;
    if (vt->stream_mode) return vt_stream_drain(vt, out, VT_REPLY_LIMIT);
    size_t len = vt->used;
    memcpy(out, vt->replies, len);
    vt->used = 0;
    return len;
}

static int32_t color(GhosttyStyleColor value) {
    if (value.tag == GHOSTTY_STYLE_COLOR_PALETTE) return 0x01000000 | value.value.palette;
    if (value.tag != GHOSTTY_STYLE_COLOR_RGB) return -1;
    GhosttyColorRgb rgb = value.value.rgb;
    return (rgb.r << 16) | (rgb.g << 8) | rgb.b;
}

enum { HEADER = 5, CELL = 6 };

static bool copy_cell(GhosttyTerminal terminal, uint16_t x, uint16_t y,
                      int32_t *cell, int32_t *frame, size_t capacity, size_t *used) {
    GhosttyPoint point = {
        .tag = GHOSTTY_POINT_TAG_ACTIVE,
        .value.coordinate = { .x = x, .y = y },
    };
    GhosttyGridRef ref = {0};
    GhosttyCell raw;
    GhosttyStyle style;
    GhosttyCellWide wide;
    GhosttyCellContentTag tag;
    size_t count;
    if (ghostty_terminal_grid_ref(terminal, point, &ref) != GHOSTTY_SUCCESS ||
        ghostty_grid_ref_cell(&ref, &raw) != GHOSTTY_SUCCESS ||
        ghostty_grid_ref_style(&ref, &style) != GHOSTTY_SUCCESS ||
        ghostty_cell_get(raw, GHOSTTY_CELL_DATA_WIDE, &wide) != GHOSTTY_SUCCESS ||
        ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CONTENT_TAG, &tag) != GHOSTTY_SUCCESS ||
        ghostty_grid_ref_graphemes(&ref, (uint32_t *)(frame + *used), capacity - *used,
                                   &count) != GHOSTTY_SUCCESS) return false;

    // Erased cells can store the background inline instead of in a style.
    if (tag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE) {
        style.bg_color.tag = GHOSTTY_STYLE_COLOR_PALETTE;
        if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_COLOR_PALETTE,
                             &style.bg_color.value.palette) != GHOSTTY_SUCCESS) return false;
    } else if (tag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
        style.bg_color.tag = GHOSTTY_STYLE_COLOR_RGB;
        if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_COLOR_RGB,
                             &style.bg_color.value.rgb) != GHOSTTY_SUCCESS) return false;
    }
    cell[0] = (int32_t)*used;
    cell[1] = (int32_t)count;
    cell[2] = wide == GHOSTTY_CELL_WIDE_NARROW ? 1 : wide == GHOSTTY_CELL_WIDE_WIDE ? 2 : 0;
    cell[3] = style.flags;
    cell[4] = color(style.fg_color);
    cell[5] = color(style.bg_color);
    *used += count;
    return true;
}

int32_t *vt_snapshot(GhosttyVt *vt, size_t *word_count) {
    if (!vt || !word_count) return NULL;
    *word_count = 0;
    GhosttyTerminal terminal = vt->terminal;
    uint16_t cols, rows, x, y;
    bool visible;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_X, &x) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &y) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE, &visible) != GHOSTTY_SUCCESS ||
        !valid_size(cols, rows)) return NULL;

    size_t cells = (size_t)cols * rows;
    size_t used = HEADER + cells * CELL;
    // Bound aggregate combining text; never split a cluster or publish a partial frame.
    size_t capacity = used + cells * 4 + 256;
    int32_t *frame = malloc(capacity * sizeof(*frame));
    if (!frame) return NULL;
    frame[0] = cols;
    frame[1] = rows;
    frame[2] = x;
    frame[3] = y;
    frame[4] = visible;
    for (size_t i = 0; i < cells; i++) {
        if (!copy_cell(terminal, i % cols, i / cols, frame + HEADER + i * CELL,
                       frame, capacity, &used)) {
            free(frame);
            return NULL;
        }
    }
    *word_count = used;
    return frame;
}

static int32_t effective_color(GhosttyTerminal terminal, GhosttyTerminalData key,
                               uint32_t *flags, uint32_t flag) {
    GhosttyColorRgb rgb;
    if (ghostty_terminal_get(terminal, key, &rgb) != GHOSTTY_SUCCESS) return -1;
    *flags |= flag;
    return rgb_to_argb(rgb);
}

bool vt_get_mouse_state(const GhosttyVt *vt, int32_t *pointer_shape, int32_t *shift_capture) {
    if (!vt || !pointer_shape || !shift_capture) return false;
    *pointer_shape = VT_MOUSE_SHAPE_DEFAULT;
    *shift_capture = VT_MOUSE_SHIFT_CAPTURE_UNSET;
    GhosttyMouseShape shape;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_MOUSE_SHAPE, &shape) == GHOSTTY_SUCCESS &&
        (int)shape >= GHOSTTY_MOUSE_SHAPE_DEFAULT && (int)shape <= VT_MOUSE_SHAPE_MAX)
        *pointer_shape = (int32_t)shape;
    bool capture;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_MOUSE_SHIFT_CAPTURE, &capture) == GHOSTTY_SUCCESS)
        *shift_capture = capture ? VT_MOUSE_SHIFT_CAPTURE_TRUE : VT_MOUSE_SHIFT_CAPTURE_FALSE;
    return true;
}

bool vt_get_state(GhosttyVt *vt, VtState *out) {
    if (!vt || !out) return false;
    memset(out, 0, sizeof(*out));
    GhosttyTerminal terminal = vt->terminal;
    uint16_t cols, rows, cursor_x, cursor_y;
    size_t history;
    bool cursor_visible, mouse_tracking;
    GhosttyTerminalScrollbar bar;
    GhosttyTerminalScreen screen;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_X, &cursor_x) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &cursor_y) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE, &cursor_visible) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &history) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse_tracking) != GHOSTTY_SUCCESS ||
        !valid_size(cols, rows) || history > INT32_MAX || cursor_x >= cols || cursor_y >= rows)
        return false;
    if (ghostty_render_state_update(vt->render_state, terminal) != GHOSTTY_SUCCESS)
        return false;
    GhosttyCursorStyle cursor_style;
    if (ghostty_render_state_get(vt->render_state, GHOSTTY_RENDER_STATE_DATA_CURSOR_VISUAL_STYLE,
                                 &cursor_style) != GHOSTTY_SUCCESS)
        return false;
    bool reverse = false, cursor_keys = false, keypad = false, bracketed = false, blinking = false;
    if (!read_mode(terminal, GHOSTTY_MODE_REVERSE_COLORS, &reverse) ||
        !read_mode(terminal, GHOSTTY_MODE_CURSOR_KEYS, &cursor_keys) ||
        !read_mode(terminal, GHOSTTY_MODE_KEYPAD_KEYS, &keypad) ||
        !read_mode(terminal, GHOSTTY_MODE_BRACKETED_PASTE, &bracketed) ||
        !read_mode(terminal, GHOSTTY_MODE_CURSOR_BLINKING, &blinking))
        return false;

    int64_t top = (int64_t)bar.offset - (int64_t)history;
    if (top > 0) top = 0;
    if (top < -(int64_t)history) top = -(int64_t)history;
    out->columns = cols;
    out->rows = rows;
    out->history_rows = (int32_t)history;
    out->viewport_top_row = (int32_t)top;
    out->cursor_col = cursor_x;
    out->cursor_row = cursor_y;
    out->cursor_style = cursor_style == GHOSTTY_CURSOR_STYLE_BAR ? VT_CURSOR_STYLE_BAR
                     : cursor_style == GHOSTTY_CURSOR_STYLE_UNDERLINE ? VT_CURSOR_STYLE_UNDERLINE
                     : VT_CURSOR_STYLE_BLOCK;
    out->scroll_counter = vt->scroll_counter;
    out->foreground = effective_color(terminal, GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND,
                                      &out->flags, VT_STATE_FOREGROUND_SET);
    out->background = effective_color(terminal, GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND,
                                      &out->flags, VT_STATE_BACKGROUND_SET);
    out->cursor_color = effective_color(terminal, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR,
                                        &out->flags, VT_STATE_CURSOR_COLOR_SET);
    if (cursor_visible) out->flags |= VT_STATE_CURSOR_VISIBLE;
    if (screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) out->flags |= VT_STATE_ALTERNATE_SCREEN;
    if (reverse) out->flags |= VT_STATE_REVERSE_VIDEO;
    if (mouse_tracking) out->flags |= VT_STATE_MOUSE_TRACKING;
    if (cursor_keys) out->flags |= VT_STATE_CURSOR_KEYS_APP;
    if (keypad) out->flags |= VT_STATE_KEYPAD_APP;
    if (bracketed) out->flags |= VT_STATE_BRACKETED_PASTE;
    if (blinking) out->flags |= VT_STATE_CURSOR_BLINKING;
    if (top == 0) out->flags |= VT_STATE_VIEWPORT_ACTIVE;
    return true;
}

enum { ROW_CELL_MAX_CODEPOINTS = 64 };

static bool ensure_words(int32_t **frame, size_t *capacity, size_t needed, size_t max) {
    if (needed > max) return false;
    if (needed <= *capacity) return true;
    size_t next_capacity = *capacity ? *capacity : 64;
    while (next_capacity < needed) {
        if (next_capacity > SIZE_MAX / 2) return false;
        next_capacity *= 2;
    }
    if (next_capacity > max) next_capacity = max;
    int32_t *next = realloc(*frame, next_capacity * sizeof(*next));
    if (!next) return false;
    *frame = next;
    *capacity = next_capacity;
    return true;
}

static size_t encode_utf16(uint32_t codepoint, uint16_t out[2]) {
    if (codepoint <= 0xffff) {
        if (codepoint >= 0xd800 && codepoint <= 0xdfff) codepoint = 0xfffd;
        out[0] = (uint16_t)codepoint;
        return 1;
    }
    if (codepoint > 0x10ffff) {
        out[0] = 0xfffd;
        return 1;
    }
    codepoint -= 0x10000;
    out[0] = (uint16_t)(0xd800 | (codepoint >> 10));
    out[1] = (uint16_t)(0xdc00 | (codepoint & 0x3ff));
    return 2;
}

static int32_t style_color(GhosttyStyleColor value, int32_t fallback) {
    if (value.tag == GHOSTTY_STYLE_COLOR_PALETTE) return value.value.palette;
    if (value.tag == GHOSTTY_STYLE_COLOR_RGB) return rgb_to_argb(value.value.rgb);
    return fallback;
}

static uint64_t encode_style(const GhosttyStyle *style, bool protected_cell) {
    uint32_t effect = protected_cell ? (1u << 7) : 0;
    GhosttyStyleFlags flags = style->flags;
    if (flags & GHOSTTY_STYLE_FLAG_BOLD) effect |= 1u;
    if (flags & GHOSTTY_STYLE_FLAG_ITALIC) effect |= 1u << 1;
    if (flags & GHOSTTY_STYLE_FLAG_FAINT) effect |= 1u << 8;
    if (flags & GHOSTTY_STYLE_FLAG_BLINK) effect |= 1u << 3;
    if (flags & GHOSTTY_STYLE_FLAG_INVERSE) effect |= 1u << 4;
    if (flags & GHOSTTY_STYLE_FLAG_INVISIBLE) effect |= 1u << 5;
    if (flags & GHOSTTY_STYLE_FLAG_STRIKETHROUGH) effect |= 1u << 6;
    if (GHOSTTY_STYLE_UNDERLINE(*style) != GHOSTTY_SGR_UNDERLINE_NONE) effect |= 1u << 2;

    int32_t fg = style_color(style->fg_color, 256);
    int32_t bg = style_color(style->bg_color, 257);
    uint64_t result = effect & 0x1ffu;
    if (((uint32_t)fg & 0xff000000u) == 0xff000000u)
        result |= (UINT64_C(1) << 9) | ((uint64_t)((uint32_t)fg & 0xffffffu) << 40);
    else
        result |= ((uint64_t)((uint32_t)fg & 0x1ffu)) << 40;
    if (((uint32_t)bg & 0xff000000u) == 0xff000000u)
        result |= (UINT64_C(1) << 10) | ((uint64_t)((uint32_t)bg & 0xffffffu) << 16);
    else
        result |= ((uint64_t)((uint32_t)bg & 0x1ffu)) << 16;
    return result;
}

static bool row_point(GhosttyTerminal terminal, int32_t external_row, uint16_t rows,
                      size_t history, GhosttyPoint *out) {
    (void)terminal;
    if (external_row < 0) {
        uint64_t back = (uint64_t)(-(int64_t)external_row);
        if (back > history) return false;
        uint64_t y = (uint64_t)history - back;
        if (y > UINT32_MAX) return false;
        out->tag = GHOSTTY_POINT_TAG_HISTORY;
        out->value.coordinate.x = 0;
        out->value.coordinate.y = (uint32_t)y;
    } else {
        if ((uint32_t)external_row >= rows) return false;
        out->tag = GHOSTTY_POINT_TAG_ACTIVE;
        out->value.coordinate.x = 0;
        out->value.coordinate.y = (uint32_t)external_row;
    }
    return true;
}

int32_t *vt_copy_row(GhosttyVt *vt, int32_t external_row, size_t *word_count) {
    if (!vt || !word_count) return NULL;
    *word_count = 0;
    GhosttyTerminal terminal = vt->terminal;
    uint16_t cols, rows;
    size_t history;
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows) != GHOSTTY_SUCCESS ||
        ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &history) != GHOSTTY_SUCCESS ||
        !valid_size(cols, rows) || history > INT32_MAX)
        return NULL;
    GhosttyPoint point;
    if (!row_point(terminal, external_row, rows, history, &point)) return NULL;

    size_t base = VT_ROW_HEADER + (size_t)cols * VT_ROW_CELL;
    size_t max_text = (size_t)cols * VT_CELL_MAX_UTF16;
    if (base > SIZE_MAX - max_text) return NULL;
    size_t max_words = base + max_text;
    size_t capacity = base + (size_t)cols * 2 + 32;
    if (capacity > max_words) capacity = max_words;
    int32_t *frame = malloc(capacity * sizeof(*frame));
    if (!frame) return NULL;
    frame[0] = external_row;
    frame[1] = cols;
    frame[2] = 0;
    frame[3] = 0;
    frame[4] = 0;
    frame[5] = 0;

    bool wrapped = false;
    GhosttyGridRef first_ref = {0};
    if (ghostty_terminal_grid_ref(terminal, point, &first_ref) == GHOSTTY_SUCCESS) {
        GhosttyRow row;
        bool is_wrapped = false;
        if (ghostty_grid_ref_row(&first_ref, &row) == GHOSTTY_SUCCESS &&
            ghostty_row_get(row, GHOSTTY_ROW_DATA_WRAP, &is_wrapped) == GHOSTTY_SUCCESS)
            wrapped = is_wrapped;
    }
    frame[2] = wrapped ? 1 : 0;

    size_t text_len = 0;
    int32_t *frame_ref = frame;
    for (size_t x = 0; x < cols; x++) {
        point.value.coordinate.x = (uint16_t)x;
        GhosttyGridRef ref = {0};
        GhosttyCell raw;
        GhosttyStyle style;
        GhosttyCellWide wide;
        GhosttyCellContentTag tag;
        bool protected_cell = false;
        uint32_t codepoints[ROW_CELL_MAX_CODEPOINTS];
        size_t count = 0;
        if (ghostty_terminal_grid_ref(terminal, point, &ref) != GHOSTTY_SUCCESS ||
            ghostty_grid_ref_cell(&ref, &raw) != GHOSTTY_SUCCESS ||
            ghostty_grid_ref_style(&ref, &style) != GHOSTTY_SUCCESS ||
            ghostty_cell_get(raw, GHOSTTY_CELL_DATA_WIDE, &wide) != GHOSTTY_SUCCESS ||
            ghostty_cell_get(raw, GHOSTTY_CELL_DATA_CONTENT_TAG, &tag) != GHOSTTY_SUCCESS ||
            ghostty_grid_ref_graphemes(&ref, codepoints, ROW_CELL_MAX_CODEPOINTS, &count) != GHOSTTY_SUCCESS ||
            count > ROW_CELL_MAX_CODEPOINTS)
            goto fail;
        if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_PROTECTED, &protected_cell) != GHOSTTY_SUCCESS)
            protected_cell = false;
        if (tag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE) {
            style.bg_color.tag = GHOSTTY_STYLE_COLOR_PALETTE;
            if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_COLOR_PALETTE,
                                 &style.bg_color.value.palette) != GHOSTTY_SUCCESS)
                goto fail;
        } else if (tag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
            style.bg_color.tag = GHOSTTY_STYLE_COLOR_RGB;
            if (ghostty_cell_get(raw, GHOSTTY_CELL_DATA_COLOR_RGB,
                                 &style.bg_color.value.rgb) != GHOSTTY_SUCCESS)
                goto fail;
        }

        uint16_t units[VT_CELL_MAX_UTF16];
        size_t cell_units = 0;
        uint8_t width = 1;
        if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL) {
            width = 0;
        } else if (wide == GHOSTTY_CELL_WIDE_WIDE) {
            width = 2;
        }
        if (width != 0) {
            if (count == 0) {
                units[cell_units++] = ' ';
            } else {
                for (size_t i = 0; i < count; i++) {
                    uint16_t encoded[2];
                    size_t n = encode_utf16(codepoints[i], encoded);
                    if (cell_units + n > VT_CELL_MAX_UTF16) goto fail;
                    memcpy(units + cell_units, encoded, n * sizeof(uint16_t));
                    cell_units += n;
                }
            }
        }

        if (text_len > max_text - cell_units) goto fail;
        if (!ensure_words(&frame_ref, &capacity, base + text_len + cell_units, max_words))
            goto fail;
        for (size_t i = 0; i < cell_units; i++)
            frame_ref[base + text_len + i] = units[i];

        uint64_t encoded_style = encode_style(&style, protected_cell);
        int32_t *cell = frame_ref + VT_ROW_HEADER + x * VT_ROW_CELL;
        cell[0] = (int32_t)text_len;
        cell[1] = (int32_t)cell_units;
        cell[2] = width;
        cell[3] = (int32_t)(uint32_t)encoded_style;
        cell[4] = (int32_t)(uint32_t)(encoded_style >> 32);
        text_len += cell_units;
    }

    frame_ref[3] = (int32_t)text_len;
    frame_ref[4] = (int32_t)(base + text_len);
    *word_count = base + text_len;
    return frame_ref;

fail:
    free(frame_ref);
    return NULL;
}

bool vt_copy_palette(GhosttyVt *vt, int32_t out[VT_PALETTE_SIZE]) {
    if (!vt || !out) return false;
    GhosttyColorRgb palette[VT_PALETTE_SIZE];
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_COLOR_PALETTE,
                             palette) != GHOSTTY_SUCCESS)
        return false;
    for (size_t i = 0; i < VT_PALETTE_SIZE; i++) out[i] = rgb_to_argb(palette[i]);
    return true;
}

bool vt_set_palette(GhosttyVt *vt, const int32_t palette[VT_PALETTE_SIZE]) {
    if (!vt || !palette) return false;
    GhosttyColorRgb rgb[VT_PALETTE_SIZE];
    for (size_t i = 0; i < VT_PALETTE_SIZE; i++)
        if (!rgb_from_argb(palette[i], &rgb[i])) return false;
    if (ghostty_terminal_set(vt->terminal, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE,
                             rgb) != GHOSTTY_SUCCESS)
        return false;
    finish_events(vt);
    return true;
}

bool vt_reset_palette(GhosttyVt *vt) {
    if (!vt) return false;
    if (ghostty_terminal_set(vt->terminal, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE,
                             NULL) != GHOSTTY_SUCCESS)
        return false;
    finish_events(vt);
    return true;
}

static GhosttyTerminalOption color_option(VtColorSlot slot) {
    switch (slot) {
    case VT_COLOR_FOREGROUND: return GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND;
    case VT_COLOR_BACKGROUND: return GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND;
    case VT_COLOR_CURSOR: return GHOSTTY_TERMINAL_OPT_COLOR_CURSOR;
    };
    return GHOSTTY_TERMINAL_OPT_INVALID;
}

bool vt_set_color(GhosttyVt *vt, VtColorSlot slot, int32_t argb) {
    if (!vt) return false;
    GhosttyTerminalOption option = color_option(slot);
    GhosttyColorRgb rgb;
    if (option == GHOSTTY_TERMINAL_OPT_INVALID || !rgb_from_argb(argb, &rgb)) return false;
    if (ghostty_terminal_set(vt->terminal, option, &rgb) != GHOSTTY_SUCCESS) return false;
    finish_events(vt);
    return true;
}

bool vt_reset_color(GhosttyVt *vt, VtColorSlot slot) {
    if (!vt) return false;
    GhosttyTerminalOption option = color_option(slot);
    if (option == GHOSTTY_TERMINAL_OPT_INVALID) return false;
    if (ghostty_terminal_set(vt->terminal, option, NULL) != GHOSTTY_SUCCESS) return false;
    finish_events(vt);
    return true;
}

int32_t vt_scroll_counter(const GhosttyVt *vt) {
    return vt ? vt->scroll_counter : 0;
}

void vt_clear_scroll_counter(GhosttyVt *vt) {
    if (vt) vt->scroll_counter = 0;
}

uint32_t vt_take_events(GhosttyVt *vt) {
    if (!vt) return 0;
    uint32_t events = vt->events;
    vt->events = 0;
    return events;
}

bool vt_keyboard_supported(const GhosttyVt *vt) {
    return vt && vt->key_encoder && vt->key_event;
}

int vt_encode_key(GhosttyVt *vt, const VtKeyInput *in, uint8_t **out, size_t *len) {
    if (out) *out = NULL;
    if (len) *len = 0;
    if (!vt || !in || !out || !len) return -2;
    if (!vt_keyboard_supported(vt)) return -1;
    if (in->key >= sizeof(ghostty_keys) || in->action > VT_KEY_ACTION_REPEAT ||
        (in->mods & ~((1u << 10) - 1)) || (in->consumed_mods & ~((1u << 10) - 1)) ||
        !valid_codepoint(in->unshifted_codepoint) ||
        !valid_text(in->utf8, in->utf8_len)) return -2;
    // IME text has no physical key identity; retain Termux's legacy Ctrl mapping.
    if (in->key == 0 && (in->mods & 2) && !(in->mods & ~7u) &&
        !in->composing && in->utf8_len &&
        ((in->utf8_len == 1 && in->utf8[0] < 0x80) ||
         (in->utf8_len == 2 && in->utf8[0] >= 0xc2 && in->utf8[0] <= 0xdf) ||
         (in->utf8_len == 3 && in->utf8[0] >= 0xe0 && in->utf8[0] <= 0xef) ||
         (in->utf8_len == 4 && in->utf8[0] >= 0xf0 && in->utf8[0] <= 0xf4))) {
        GhosttyKittyKeyFlags flags = 0;
        bool modify_other = false;
        if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &flags) != GHOSTTY_SUCCESS ||
            ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_MODIFY_OTHER_KEYS_STATE_2, &modify_other) != GHOSTTY_SUCCESS)
            return -2;
        if (!flags && !modify_other) {
            uint8_t c = in->utf8[0];
            int control = -1;
            if (in->utf8_len > 1) control = -1;
            else if (c >= 'a' && c <= 'z') control = c - 'a' + 1;
            else if (c >= 'A' && c <= 'Z') control = c - 'A' + 1;
            else if (c == ' ' || c == '2') control = 0;
            else if (c == '[' || c == '3') control = 27;
            else if (c == '\\' || c == '4') control = 28;
            else if (c == ']' || c == '5') control = 29;
            else if (c == '^' || c == '6') control = 30;
            else if (c == '_' || c == '7' || c == '/') control = 31;
            else if (c == '8') control = 127;
            if (in->action == VT_KEY_ACTION_RELEASE) return 0;
            size_t prefix = (in->mods & 4) ? 1 : 0;
            size_t text_len = control >= 0 ? 1 : in->utf8_len;
            *len = prefix + text_len;
            *out = malloc(*len);
            if (!*out) { *len = 0; return -2; }
            if (prefix) (*out)[0] = 27;
            if (control >= 0) (*out)[prefix] = (uint8_t)control;
            else memcpy(*out + prefix, in->utf8, text_len);
            return 0;
        }
    }
    if (ghostty_key_encoder_set_from_terminal(vt->key_encoder, vt->terminal) != GHOSTTY_SUCCESS)
        return -2;

    GhosttyKeyEvent event = vt->key_event;
    GhosttyString utf8 = { .ptr = in->utf8, .len = in->utf8_len };
    int result = -2;
    if (ghostty_key_event_set_action(event, (GhosttyKeyAction)in->action) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_key(event, vt_ghostty_key(in->key)) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_mods(event, in->mods) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_consumed_mods(event, in->consumed_mods) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_composing(event, in->composing) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_unshifted_codepoint(event, in->unshifted_codepoint) == GHOSTTY_SUCCESS &&
        ghostty_key_event_set_utf8(event, utf8) == GHOSTTY_SUCCESS) {
        size_t required = 0;
        GhosttyResult status = ghostty_key_encoder_encode(
            vt->key_encoder, event, NULL, 0, &required);
        if (status == GHOSTTY_SUCCESS) {
            if (required == 0) result = 0;
        } else if (status == GHOSTTY_OUT_OF_SPACE && required > 0 &&
                   required <= VT_KEY_OUTPUT_LIMIT) {
            uint8_t *bytes = malloc(required);
            if (bytes) {
                size_t written = 0;
                status = ghostty_key_encoder_encode(
                    vt->key_encoder, event, bytes, required, &written);
                if (status == GHOSTTY_SUCCESS && written == required) {
                    *out = bytes;
                    *len = written;
                    result = 0;
                } else {
                    free(bytes);
                }
            }
        }
    }
    // The event does not copy text; clear the pointer before returning.
    ghostty_key_event_set_utf8(event, (GhosttyString){0});
    return result;
}

static bool mouse_action(int32_t value, GhosttyMouseAction *out) {
    switch (value) {
    case VT_MOUSE_ACTION_PRESS: *out = GHOSTTY_MOUSE_ACTION_PRESS; return true;
    case VT_MOUSE_ACTION_RELEASE: *out = GHOSTTY_MOUSE_ACTION_RELEASE; return true;
    case VT_MOUSE_ACTION_MOTION: *out = GHOSTTY_MOUSE_ACTION_MOTION; return true;
    default: return false;
    }
}

static bool mouse_button(int32_t value, GhosttyMouseButton *out) {
    switch (value) {
    case VT_MOUSE_BUTTON_UNKNOWN: *out = GHOSTTY_MOUSE_BUTTON_UNKNOWN; return true;
    case VT_MOUSE_BUTTON_LEFT: *out = GHOSTTY_MOUSE_BUTTON_LEFT; return true;
    case VT_MOUSE_BUTTON_RIGHT: *out = GHOSTTY_MOUSE_BUTTON_RIGHT; return true;
    case VT_MOUSE_BUTTON_MIDDLE: *out = GHOSTTY_MOUSE_BUTTON_MIDDLE; return true;
    case VT_MOUSE_BUTTON_FOUR: *out = GHOSTTY_MOUSE_BUTTON_FOUR; return true;
    case VT_MOUSE_BUTTON_FIVE: *out = GHOSTTY_MOUSE_BUTTON_FIVE; return true;
    case VT_MOUSE_BUTTON_SIX: *out = GHOSTTY_MOUSE_BUTTON_SIX; return true;
    case VT_MOUSE_BUTTON_SEVEN: *out = GHOSTTY_MOUSE_BUTTON_SEVEN; return true;
    case VT_MOUSE_BUTTON_EIGHT: *out = GHOSTTY_MOUSE_BUTTON_EIGHT; return true;
    case VT_MOUSE_BUTTON_NINE: *out = GHOSTTY_MOUSE_BUTTON_NINE; return true;
    case VT_MOUSE_BUTTON_TEN: *out = GHOSTTY_MOUSE_BUTTON_TEN; return true;
    case VT_MOUSE_BUTTON_ELEVEN: *out = GHOSTTY_MOUSE_BUTTON_ELEVEN; return true;
    default: return false;
    }
}

int vt_encode_mouse(GhosttyVt *vt, const VtMouseInput *in,
                    uint8_t out[VT_MOUSE_OUTPUT_LIMIT], size_t *length) {
    if (length) *length = 0;
    if (!vt || !in || !out || !length) return -2;
    if (!vt->mouse_encoder || !vt->mouse_event) return -1;
    GhosttyMouseAction action;
    GhosttyMouseButton button;
    if (!mouse_action(in->action, &action) || !mouse_button(in->button, &button) ||
        (in->mods & ~((1 << 10) - 1)))
        return -2;
    if (ghostty_mouse_encoder_set_from_terminal(vt->mouse_encoder, vt->terminal) != GHOSTTY_SUCCESS)
        return -2;

    int32_t columns = vt->size.columns;
    int32_t rows = vt->size.rows;
    int32_t column = in->column < 1 ? 1 : in->column > columns ? columns : in->column;
    int32_t row = in->row < 1 ? 1 : in->row > rows ? rows : in->row;
    uint32_t cell_width = vt->size.cell_width;
    uint32_t cell_height = vt->size.cell_height;
    GhosttyMouseEncoderSize size = GHOSTTY_INIT_SIZED(GhosttyMouseEncoderSize);
    size.screen_width = (uint32_t)columns * cell_width;
    size.screen_height = (uint32_t)rows * cell_height;
    size.cell_width = cell_width;
    size.cell_height = cell_height;
    if (ghostty_mouse_encoder_set(vt->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_SIZE, &size) != GHOSTTY_SUCCESS)
        return -2;
    bool pressed = action == GHOSTTY_MOUSE_ACTION_PRESS ||
        (action == GHOSTTY_MOUSE_ACTION_MOTION && button != GHOSTTY_MOUSE_BUTTON_UNKNOWN);
    if (ghostty_mouse_encoder_set(vt->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_ANY_BUTTON_PRESSED, &pressed) != GHOSTTY_SUCCESS)
        return -2;
    bool track_last_cell = true;
    if (ghostty_mouse_encoder_set(vt->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_TRACK_LAST_CELL, &track_last_cell) != GHOSTTY_SUCCESS)
        return -2;

    GhosttyMouseEvent event = vt->mouse_event;
    GhosttyMousePosition position = {
        .x = ((float)column - 0.5f) * (float)cell_width,
        .y = ((float)row - 0.5f) * (float)cell_height,
    };
    if (ghostty_mouse_event_set_action(event, action) != GHOSTTY_SUCCESS ||
        ghostty_mouse_event_set_mods(event, (GhosttyMods)in->mods) != GHOSTTY_SUCCESS ||
        ghostty_mouse_event_set_position(event, position) != GHOSTTY_SUCCESS)
        return -2;
    GhosttyResult button_result = button == GHOSTTY_MOUSE_BUTTON_UNKNOWN
        ? ghostty_mouse_event_clear_button(event)
        : ghostty_mouse_event_set_button(event, button);
    if (button_result != GHOSTTY_SUCCESS) return -2;

    uint8_t buffer[VT_MOUSE_OUTPUT_LIMIT];
    size_t written = 0;
    GhosttyResult status = ghostty_mouse_encoder_encode(
        vt->mouse_encoder, event, buffer, sizeof(buffer), &written);
    if (status != GHOSTTY_SUCCESS || written > sizeof(buffer)) return -2;
    if (written) memcpy(out, buffer, written);
    *length = written;
    return 0;
}
