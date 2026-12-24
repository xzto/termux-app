#include "ghostty_vt_bridge.h"

#include <ghostty/vt.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

struct GhosttyVt {
    GhosttyTerminal terminal;
    GhosttySizeReportSize size;
    uint8_t replies[VT_REPLY_LIMIT];
    size_t used;
    bool overflow;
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

GhosttyVt *vt_create(int cols, int rows) {
    return vt_create_pixels(cols, rows, 8, 16);
}

GhosttyVt *vt_create_pixels(int cols, int rows, int cell_width, int cell_height) {
    if (!valid_pixels(cols, rows, cell_width, cell_height)) return NULL;
    GhosttyVt *vt = calloc(1, sizeof(*vt));
    if (!vt) return NULL;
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

bool vt_reset(GhosttyVt *vt) {
    if (!vt) return false;
    // The pinned ghostty_terminal_reset resets the grid but not the stream
    // decoder. Build a fresh parser before releasing the old one. Both use
    // the stable owner as userdata, so queued replies survive the swap.
    GhosttySizeReportSize size = vt->size;
    GhosttyTerminal next;
    if (ghostty_terminal_new(NULL, &next, size.columns, size.rows) != GHOSTTY_SUCCESS) return false;
    size_t pending = vt->used;
    uint64_t image_limit = 0;
    if (ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_USERDATA, vt) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_WRITE_PTY, capture) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_SIZE, report_size) != GHOSTTY_SUCCESS ||
        ghostty_terminal_set(next, GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT,
                             &image_limit) != GHOSTTY_SUCCESS ||
        ghostty_terminal_resize(next, size.columns, size.rows, size.cell_width,
                                size.cell_height) != GHOSTTY_SUCCESS || vt->overflow) {
        ghostty_terminal_free(next);
        vt->used = pending;
        vt->overflow = false;
        return false;
    }
    ghostty_terminal_free(vt->terminal);
    vt->terminal = next;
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
