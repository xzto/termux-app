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
    if (len > sizeof(vt->replies) - vt->used) vt->overflow = true;
    if (vt->overflow || !len) return;
    memcpy(vt->replies + vt->used, data, len);
    vt->used += len;
}

static bool finish_batch(GhosttyVt *vt) {
    if (!vt->overflow) return true;
    vt->used = 0;
    vt->overflow = false;
    return false;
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
    return vt;
}

void vt_destroy(GhosttyVt *vt) {
    if (!vt) return;
    ghostty_key_event_free(vt->key_event);
    ghostty_key_encoder_free(vt->key_encoder);
    ghostty_terminal_free(vt->terminal);
    ghostty_render_state_image_iterator_free(vt->image_iterator);
    ghostty_render_state_free(vt->render_state);
    free(vt);
}

bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    if (!vt || (!bytes && len)) return false;
    if (len) ghostty_terminal_vt_write(vt->terminal, bytes, len);
    return finish_batch(vt);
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
    GhosttyTerminal next;
    size_t pending = vt->used;
    uint64_t image_limit = VT_KITTY_IMAGE_STORAGE_LIMIT;
    size_t apc_limit = VT_KITTY_APC_MAX_BYTES;
    if (ghostty_terminal_new(&vt->allocator, &next, size.columns, size.rows) != GHOSTTY_SUCCESS) {
        if (created_images) ghostty_render_state_image_iterator_free(next_images);
        if (created_state) ghostty_render_state_free(next_state);
        return false;
    }
    if (ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_USERDATA, vt) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_WRITE_PTY, capture) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_SIZE, report_size) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT,
                             &image_limit) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_APC_MAX_BYTES_KITTY,
                             &apc_limit) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_FILE,
                             NULL) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_TEMP_FILE,
                             NULL) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_MEDIUM_SHARED_MEM,
                             NULL) != GHOSTTY_SUCCESS ||
        ghostty_terminal_resize(next, size.columns, size.rows, size.cell_width,
                                size.cell_height) != GHOSTTY_SUCCESS || vt->overflow) {
        ghostty_terminal_free(next);
        if (created_images) ghostty_render_state_image_iterator_free(next_images);
        if (created_state) ghostty_render_state_free(next_state);
        vt->used = pending;
        vt->overflow = false;
        return false;
    }
    ghostty_terminal_free(vt->terminal);
    vt->terminal = next;
    vt->render_state = next_state;
    vt->image_iterator = next_images;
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

size_t vt_reply_count(const GhosttyVt *vt) {
    return vt ? vt->used : 0;
}

size_t vt_drain(GhosttyVt *vt, uint8_t out[VT_REPLY_LIMIT]) {
    if (!vt || !out) return 0;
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
