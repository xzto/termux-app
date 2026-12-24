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

static void bell_callback(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    GhosttyVt *vt = userdata;
    vt->events |= VT_EVENT_BELL;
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
    return vt;
}

void vt_destroy(GhosttyVt *vt) {
    if (!vt) return;
    ghostty_terminal_free(vt->terminal);
    ghostty_render_state_image_iterator_free(vt->image_iterator);
    ghostty_render_state_free(vt->render_state);
    free(vt);
}

bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    if (!vt || (!bytes && len)) return false;
    if (len) ghostty_terminal_vt_write(vt->terminal, bytes, len);
    finish_events(vt);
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
    GhosttyTerminal next;
    size_t pending = vt->used;
    uint64_t image_limit = VT_KITTY_IMAGE_STORAGE_LIMIT;
    size_t apc_limit = VT_KITTY_APC_MAX_BYTES;
    size_t scrollback_bytes = VT_SCROLLBACK_MAX_BYTES;
    size_t scrollback_lines = VT_SCROLLBACK_MAX_LINES;
    if (ghostty_terminal_new(&vt->allocator, &next, size.columns, size.rows) != GHOSTTY_SUCCESS) {
        if (created_images) ghostty_render_state_image_iterator_free(next_images);
        if (created_state) ghostty_render_state_free(next_state);
        return false;
    }
    if (ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_USERDATA, vt) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_WRITE_PTY, capture) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_SIZE, report_size) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_BELL, bell_callback) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES,
                             &scrollback_bytes) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES,
                             &scrollback_lines) != GHOSTTY_SUCCESS ||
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
    vt->scroll_counter = 0;
    probe_events(vt, &vt->probe);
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

static int32_t effective_color(GhosttyTerminal terminal, GhosttyTerminalData key,
                               uint32_t *flags, uint32_t flag) {
    GhosttyColorRgb rgb;
    if (ghostty_terminal_get(terminal, key, &rgb) != GHOSTTY_SUCCESS) return -1;
    *flags |= flag;
    return rgb_to_argb(rgb);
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
