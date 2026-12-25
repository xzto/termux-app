#define _POSIX_C_SOURCE 200809L

#include "ghostty_vt_bridge.h"
#include "ghostty_vt_graphics.h"

#include <ghostty/vt.h>

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#ifndef VT_FUZZ_FIXTURE_DIR
#define VT_FUZZ_FIXTURE_DIR "terminal-emulator/src/test/native/fixtures"
#endif

enum {
    FZ_FEED = 0,
    FZ_FEED_SPLIT,
    FZ_FEED_CHUNKED,
    FZ_REPEAT_FEED,
    FZ_RIS,
    FZ_RESET,
    FZ_RESIZE,
    FZ_PASTE,
    FZ_INPUT_ENCODE,
    FZ_SNAPSHOT,
    FZ_SCANNERS,
    FZ_GRAPHICS,
    FZ_CLIPBOARD_HOST,
    FZ_POLICY,
    FZ_CLEAR,
    FZ_RECREATE,
    FZ_OP_COUNT
};

#define FZ_MAX_REPEAT_BYTES (160u * 1024u)
#define FZ_MAX_CORPUS_FILE (2u * 1024u * 1024u)

typedef struct {
    const uint8_t *data;
    size_t len;
    size_t pos;
    uint32_t rng;
    size_t repeat_budget;
} FzInput;

typedef struct {
    GhosttyVt *vt;
    bool clipboard_host;
    int cell_width;
    int cell_height;
} FzSession;

static void fz_fail(const char *what) {
    fprintf(stderr, "fuzz harness check failed: %s\n", what);
    abort();
}

static uint32_t fz_rng_next(FzInput *in) {
    uint32_t x = in->rng ? in->rng : 0x9e3779b9u;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    in->rng = x;
    return x;
}

static uint8_t fz_u8(FzInput *in) {
    return in->pos < in->len ? in->data[in->pos++] : 0;
}

static uint16_t fz_u16(FzInput *in) {
    uint16_t lo = fz_u8(in);
    uint16_t hi = fz_u8(in);
    return (uint16_t)(lo | (hi << 8));
}

static const uint8_t *fz_slice(FzInput *in, size_t *len_out) {
    size_t len = fz_u8(in);
    if (len == 255) len = (size_t)fz_u8(in) | ((size_t)fz_u8(in) << 8);
    size_t avail = in->len - in->pos;
    if (len > avail) len = avail;
    const uint8_t *data = in->data + in->pos;
    in->pos += len;
    *len_out = len;
    return data;
}

static void fz_drain(GhosttyVt *vt) {
    uint8_t buf[VT_REPLY_LIMIT];
    for (int i = 0; i < 64; i++) {
        size_t total = vt_drain(vt, buf);
        total += vt_stream_drain(vt, buf, sizeof(buf));
        if (total == 0) break;
    }
}

static void fz_feed(GhosttyVt *vt, const uint8_t *data, size_t len) {
    if (len) {
        (void)vt_feed(vt, data, len);
        fz_drain(vt);
    }
}

static void fz_recreate(FzSession *s, int cols, int rows, int cw, int ch) {
    if (s->vt) vt_destroy(s->vt);
    s->clipboard_host = false;
    s->cell_width = cw;
    s->cell_height = ch;
    s->vt = vt_create_pixels(cols, rows, cw, ch);
}

static void fz_destroy_session(FzSession *s) {
    if (s->vt) vt_destroy(s->vt);
    s->vt = NULL;
    s->clipboard_host = false;
}

/* ---------- clipboard host callbacks ---------- */

typedef struct {
    uint8_t mode;
} FuzzClipUser;

static void fuzz_clip_free(void *userdata) {
    free(userdata);
}

static VtClipboardResult fuzz_clip_read(void *userdata, VtClipboardLocation location,
                                        const char *const *mimes, const size_t *mime_lengths,
                                        size_t mimes_len, bool list, const char *name,
                                        size_t name_length, bool granted, bool can_remember,
                                        uint8_t *text_out, size_t text_capacity,
                                        size_t *text_length, bool *text_available,
                                        uint8_t *image_out, size_t image_capacity,
                                        size_t *image_length, bool *image_available,
                                        bool *remember) {
    (void)location; (void)mimes; (void)mime_lengths; (void)mimes_len;
    (void)name; (void)name_length; (void)granted; (void)can_remember;
    if (!userdata || !text_length || !text_available || !image_length ||
        !image_available || !remember)
        return VT_CLIPBOARD_RESULT_DENIED;
    const FuzzClipUser *u = userdata;
    *text_length = 0;
    *text_available = false;
    *image_length = 0;
    *image_available = false;
    *remember = (u->mode & 2) != 0;
    if (list) return (u->mode % 7 == 0) ? VT_CLIPBOARD_RESULT_BUSY
                                        : VT_CLIPBOARD_RESULT_SUCCESS;
    // Bit 0 gates host installation; shift it out so odd modes cover all results.
    switch ((u->mode >> 1) % 6) {
    case 0: {
        static const uint8_t text[] = "fuzz";
        static const uint8_t image[] = {0x89, 'P', 'N', 'G'};
        size_t n = sizeof(text) - 1;
        if (n > text_capacity) n = text_capacity;
        if (text_out && n) memcpy(text_out, text, n);
        *text_length = n;
        *text_available = true;
        size_t image_n = (u->mode & 4) ? sizeof(image) : 0;
        if (image_n > image_capacity) image_n = image_capacity;
        if (image_out && image_n) memcpy(image_out, image, image_n);
        *image_length = image_n;
        *image_available = image_n > 0;
        return VT_CLIPBOARD_RESULT_SUCCESS;
    }
    case 1: return VT_CLIPBOARD_RESULT_DENIED;
    case 2: return VT_CLIPBOARD_RESULT_UNSUPPORTED;
    case 3: return VT_CLIPBOARD_RESULT_BUSY;
    case 4: return VT_CLIPBOARD_RESULT_INVALID_DATA;
    default: return VT_CLIPBOARD_RESULT_IO_ERROR;
    }
}

static VtClipboardResult fuzz_clip_write(void *userdata, VtClipboardLocation location,
                                         const VtClipboardContent *contents, size_t contents_len,
                                         const char *name, size_t name_length, bool granted,
                                         bool can_remember, bool *remember) {
    (void)location; (void)contents; (void)contents_len; (void)name; (void)name_length;
    (void)granted; (void)can_remember;
    if (!userdata || !remember) return VT_CLIPBOARD_RESULT_DENIED;
    const FuzzClipUser *u = userdata;
    *remember = (u->mode & 2) != 0;
    switch ((u->mode >> 1) % 6) {
    case 0: return VT_CLIPBOARD_RESULT_SUCCESS;
    case 1: return VT_CLIPBOARD_RESULT_DENIED;
    case 2: return VT_CLIPBOARD_RESULT_UNSUPPORTED;
    case 3: return VT_CLIPBOARD_RESULT_BUSY;
    case 4: return VT_CLIPBOARD_RESULT_INVALID_DATA;
    default: return VT_CLIPBOARD_RESULT_IO_ERROR;
    }
}

/* ---------- PNG decoder ---------- */

static uint8_t g_png_mode = 0;

static bool fuzz_decode_png(void *userdata, const GhosttyAllocator *allocator,
                            const uint8_t *data, size_t data_len, GhosttySysImage *out) {
    (void)userdata;
    if (!allocator || !data || !out) return false;
    uint32_t width = 0, height = 0;
    if (!vt_png_validate(data, data_len, &width, &height)) return false;
    switch (g_png_mode & 3u) {
    case 0: break;
    case 1: return false;
    case 2: {
        size_t request = 64u * 1024u * 1024u;
        uint8_t *pixels = ghostty_alloc(allocator, request);
        if (pixels) ghostty_free(allocator, pixels, request);
        return false;
    }
    default: {
        uint8_t *pixels = ghostty_alloc(allocator, 4);
        if (!pixels) return false;
        memset(pixels, 0, 4);
        out->width = 2;
        out->height = 2;
        out->data = pixels;
        out->data_len = 4;
        return true;
    }
    }
    if (width > 512 || height > 512) return false;
    size_t bytes = (size_t)width * (size_t)height * 4u;
    uint8_t *pixels = ghostty_alloc(allocator, bytes);
    if (!pixels) return false;
    memset(pixels, 0x5a, bytes);
    out->width = width;
    out->height = height;
    out->data = pixels;
    out->data_len = bytes;
    return true;
}

static void fuzz_sys_init(void) {
    static bool initialized;
    if (initialized) return;
    static uint8_t sys_userdata;
    (void)ghostty_sys_set(GHOSTTY_SYS_OPT_USERDATA, &sys_userdata);
    (void)ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, (const void *)fuzz_decode_png);
    initialized = true;
}

/* ---------- operation handlers ---------- */

static const int fz_dim_table[] = {1, 2, 3, 5, 8, 13, 24, 40, 80};

static void fz_op_feed_split(FzInput *in, GhosttyVt *vt, const uint8_t *p, size_t n) {
    size_t off = 0;
    while (off < n) {
        size_t step = 1 + (fz_rng_next(in) % 7);
        if (step > n - off) step = n - off;
        (void)vt_feed(vt, p + off, step);
        fz_drain(vt);
        off += step;
    }
}

static void fz_op_feed_chunked(FzSession *s, const uint8_t *p, size_t n) {
    GhosttyVt *vt = s->vt;
    size_t off = 0;
    while (off < n) {
        size_t consumed = 0;
        VtFeedStatus st = vt_feed_chunked(vt, p + off, n - off, &consumed);
        if (consumed > n - off) fz_fail("vt_feed_chunked consumed past input");
        off += consumed;
        fz_drain(vt);
        if (st == VT_FEED_STATUS_FATAL) {
            fz_recreate(s, 40, 12, s->cell_width, s->cell_height);
            return;
        }
        if (consumed == 0) break;
    }
}

static void fz_op_repeat_feed(GhosttyVt *vt, const uint8_t *unit, size_t unit_len,
                              size_t total) {
    if (unit_len == 0) return;
    uint8_t buf[2048];
    size_t filled = 0;
    while (total > 0) {
        size_t take = sizeof(buf) - filled;
        if (take > total) take = (size_t)total;
        size_t src = 0;
        if (filled == 0 && unit_len >= take) {
            memcpy(buf, unit, take);
            filled = take;
        } else {
            while (filled < take) {
                size_t piece = take - filled;
                if (piece > unit_len) piece = unit_len;
                if (piece > unit_len - src) piece = unit_len - src;
                memcpy(buf + filled, unit + src, piece);
                filled += piece;
                src += piece;
                if (src == unit_len) src = 0;
            }
        }
        total -= take;
        (void)vt_feed(vt, buf, filled);
        fz_drain(vt);
        filled = 0;
    }
}

static void fz_op_paste(FzInput *in, GhosttyVt *vt, const uint8_t *p, size_t n) {
    bool allow_unsafe = (fz_u8(in) & 1) != 0;
    bool pasted = false;
    (void)vt_paste_text(vt, p, n, allow_unsafe, &pasted);
    fz_drain(vt);
}

static void fz_op_input_encode(FzInput *in, GhosttyVt *vt, const uint8_t *utf8, size_t utf8_len) {
    VtMouseInput mouse = {
        .action = (int32_t)(fz_u8(in) % 3),
        .button = (int32_t)(fz_u8(in) % 12),
        .mods = (int32_t)fz_u16(in),
        .column = (int32_t)(int8_t)fz_u8(in) * 8,
        .row = (int32_t)(int8_t)fz_u8(in) * 8,
    };
    uint8_t out[VT_MOUSE_OUTPUT_LIMIT];
    size_t out_len = 0;
    (void)vt_encode_mouse(vt, &mouse, out, &out_len);

    VtKeyInput key = {
        .key = fz_u8(in),
        .action = fz_u8(in) % 3,
        .mods = fz_u16(in),
        .consumed_mods = fz_u16(in),
        .utf8 = utf8,
        .utf8_len = utf8_len,
        .unshifted_codepoint = fz_rng_next(in),
        .composing = (fz_u8(in) & 1) != 0,
    };
    (void)vt_keyboard_supported(vt);
    uint8_t *encoded = NULL;
    size_t encoded_len = 0;
    int rc = vt_encode_key(vt, &key, &encoded, &encoded_len);
    if (rc == 0 && encoded) free(encoded);
}

static void fz_op_snapshot(FzInput *in, GhosttyVt *vt) {
    VtState state;
    bool have_state = vt_get_state(vt, &state);
    int cols = have_state ? state.columns : 0;
    int rows = have_state ? state.rows : 0;
    if (have_state && cols > 0 && rows > 0 &&
        (uint64_t)cols * (uint64_t)rows <= 65536u) {
        size_t words = 0;
        int32_t *frame = vt_snapshot(vt, &words);
        if (frame) {
            if (words < 5) fz_fail("snapshot shorter than header");
            int fcols = frame[0], frows = frame[1];
            if (fcols <= 0 || frows <= 0 ||
                words < 5u + (size_t)fcols * (size_t)frows * 6u)
                fz_fail("snapshot header inconsistent");
            free(frame);
        }
    }
    int32_t colors[VT_COLOR_COUNT];
    (void)vt_copy_colors(vt, colors);
    int32_t shape = 0, shift = 0;
    (void)vt_get_mouse_state(vt, &shape, &shift);
    (void)vt_render_held(vt);
    static const uint16_t modes[] = {1004, 2026, 2031, 2048, 2004, 1};
    bool mode_value = false;
    (void)vt_mode(vt, modes[fz_u8(in) % (sizeof(modes) / sizeof(modes[0]))], &mode_value);
    int32_t pstate = 0, percent = 0;
    bool pvalid = false;
    (void)vt_get_progress(vt, &pstate, &percent, &pvalid);

    int32_t row = (int32_t)(int8_t)fz_u8(in);
    if (rows > 0 && cols > 0) row = (int32_t)(fz_u8(in) % (unsigned)(rows + 2)) - 1;
    size_t row_words = 0;
    int32_t *copied = vt_copy_row(vt, row, &row_words);
    if (copied) {
        if (row_words < 6) fz_fail("row copy shorter than header");
        free(copied);
    }
    int x = (int)(int8_t)fz_u8(in);
    int y = (int)(int8_t)fz_u8(in);
    size_t uri_len = 0;
    uint8_t *uri = vt_copy_hyperlink(vt, x, y, &uri_len);
    if (uri) free(uri);

    (void)vt_take_events(vt);
    (void)vt_scroll_counter(vt);
}

static void fz_op_scanners(FzInput *in, GhosttyVt *vt) {
    size_t count = vt_notification_count(vt);
    if (count > 16) count = 16;
    for (size_t i = 0; i < count; i++) {
        uint8_t *title = NULL, *body = NULL;
        size_t title_len = 0, body_len = 0;
        if (vt_copy_notification(vt, i, &title, &title_len, &body, &body_len)) {
            free(title);
            free(body);
        }
    }
    (void)vt_take_notification_reset(vt);

    count = vt_osc99_notification_count(vt);
    if (count > 16) count = 16;
    for (size_t i = 0; i < count; i++) {
        uint8_t *content = NULL;
        size_t content_len = 0;
        if (vt_copy_osc99_notification(vt, i, &content, &content_len)) free(content);
    }

    count = vt_clipboard_request_count(vt);
    if (count > 16) count = 16;
    for (size_t i = 0; i < count; i++) {
        uint8_t *content = NULL;
        size_t content_len = 0;
        bool bel = false;
        if (vt_copy_clipboard_request(vt, i, &content, &content_len, &bel)) free(content);
        (void)vt_clipboard_request_bel(vt, i, &bel);
    }
    (void)vt_take_clipboard_reset(vt);

    count = vt_semantic_prompt_count(vt);
    if (count > 16) count = 16;
    for (size_t i = 0; i < count; i++) {
        int32_t kind = 0, prompt_kind = 0, exit_code = 0;
        bool has_exit = false;
        uint8_t *command = NULL, *error = NULL;
        size_t command_len = 0, error_len = 0;
        if (vt_copy_semantic_prompt(vt, i, &kind, &prompt_kind, &has_exit, &exit_code,
                                    &command, &command_len, &error, &error_len)) {
            free(command);
            free(error);
        }
    }
    (void)vt_take_semantic_prompt_reset(vt);

    count = vt_program_status_count(vt);
    if (count > 16) count = 16;
    for (size_t i = 0; i < count; i++) {
        VtProgramStatusCopy copy;
        memset(&copy, 0, sizeof(copy));
        if (vt_copy_program_status(vt, i, &copy)) vt_free_program_status_copy(&copy);
    }
    size_t snapshot_len = 0;
    uint8_t *snapshot = vt_copy_program_status_snapshot(vt, &snapshot_len);
    if (snapshot) free(snapshot);
    (void)vt_program_status_generation(vt);

    size_t metadata_len = 0;
    uint8_t *metadata = vt_copy_metadata(vt, VT_METADATA_TITLE, &metadata_len);
    if (metadata) free(metadata);
    metadata = vt_copy_metadata(vt, VT_METADATA_PWD, &metadata_len);
    if (metadata) free(metadata);
    (void)vt_take_metadata_changed(vt, VT_METADATA_TITLE);
    (void)vt_take_metadata_changed(vt, VT_METADATA_PWD);

    (void)in;
}

static void fz_op_graphics(FzInput *in, GhosttyVt *vt, const uint8_t *png_data, size_t png_len) {
    g_png_mode = fz_u8(in);
    uint32_t width = 0, height = 0;
    (void)vt_png_validate(png_data, png_len, &width, &height);

    uint64_t now_ms = 0;
    for (int i = 0; i < 4; i++) now_ms |= (uint64_t)fz_u8(in) << (i * 8);

    VtGraphicsFrame frame;
    bool prepared = vt_graphics_prepare(vt, now_ms, &frame);
    if (!prepared) {
        vt_graphics_frame_free(&frame);
        return;
    }
    for (size_t i = 0; i < frame.placement_count && i < 4; i++) {
        VtImagePlacement *p = &frame.placements[i];
        uint32_t max_bytes = fz_u8(in) * 1024u;
        VtImagePixels pixels;
        if (vt_graphics_fetch_image(vt, p->image_id, p->image_generation,
                                    max_bytes, &pixels)) {
            vt_graphics_pixels_free(&pixels);
        }
    }
    if (frame.placement_count) {
        VtImagePixels pixels;
        if (vt_graphics_fetch_image(vt, frame.placements[0].image_id,
                                    frame.placements[0].image_generation + 1,
                                    0, &pixels))
            vt_graphics_pixels_free(&pixels);
    }
    vt_graphics_frame_free(&frame);
}

static void fz_op_clipboard_host(FzInput *in, FzSession *s) {
    uint8_t mode = fz_u8(in);
    bool install = (mode & 1) != 0;
    if (!install) {
        if (vt_set_clipboard_host(s->vt, NULL)) s->clipboard_host = false;
        return;
    }
    FuzzClipUser *user = malloc(sizeof(*user));
    if (!user) return;
    user->mode = mode;
    VtClipboardHost host = {
        .userdata = user,
        .free_userdata = fuzz_clip_free,
        .read = fuzz_clip_read,
        .write = fuzz_clip_write,
    };
    if (vt_set_clipboard_host(s->vt, &host)) s->clipboard_host = true;
}

static void fz_op_policy(FzInput *in, GhosttyVt *vt, const uint8_t *p, size_t n) {
    bool valid = (fz_u8(in) & 1) != 0;
    bool dark = (fz_u8(in) & 1) != 0;
    (void)vt_set_color_scheme(vt, valid, dark);

    uint8_t focused[VT_FOCUS_OUTPUT_LIMIT];
    size_t out_len = 0;
    (void)vt_encode_focus(vt, (fz_u8(in) & 1) != 0, focused, &out_len);
    uint8_t scheme[VT_COLOR_SCHEME_OUTPUT_LIMIT];
    out_len = 0;
    (void)vt_encode_color_scheme(vt, scheme, &out_len);

    // Resize-window requests can reach 512x512; keep fuzz geometry bounded.
    (void)fz_u8(in);
    (void)vt_set_resize_window_enabled(vt, false);
    int32_t rows = 0, cols = 0;
    (void)vt_take_resize_request(vt, &rows, &cols);

    (void)vt_set_terminfo_name(vt, p, n);
    (void)vt_set_xtversion(vt, p, n);
    (void)vt_set_cursor_defaults(vt, (int32_t)(fz_u8(in) % 5) - 1, (fz_u8(in) & 1) != 0);

    int32_t palette[VT_PALETTE_SIZE];
    for (size_t i = 0; i < VT_PALETTE_SIZE; i++)
        palette[i] = (int32_t)((uint32_t)i * 0x010203u ^ fz_rng_next(in));
    (void)vt_copy_palette(vt, palette);
    (void)vt_set_palette(vt, palette);
    (void)vt_reset_palette(vt);
    int32_t argb = (int32_t)fz_rng_next(in);
    (void)vt_set_color(vt, (VtColorSlot)(fz_u8(in) % 3), argb);
    (void)vt_reset_color(vt, (VtColorSlot)(fz_u8(in) % 3));
}

static void fz_op_clear(FzInput *in, GhosttyVt *vt) {
    vt_clear_notifications(vt);
    vt_clear_osc99_notifications(vt);
    vt_clear_clipboard_requests(vt);
    vt_clear_semantic_prompts(vt);
    (void)vt_reset_palette(vt);
    for (int i = 0; i < 3; i++) (void)vt_reset_color(vt, (VtColorSlot)i);
    vt_clear_scroll_counter(vt);
    uint32_t row = fz_u16(in);
    (void)vt_set_viewport_row(vt, row);
    (void)vt_scroll_viewport(vt, (int32_t)(int8_t)fz_u8(in));
    (void)vt_take_events(vt);
}

static void fz_run_raw(const uint8_t *data, size_t len) {
    FzSession s = {0};
    fz_recreate(&s, 40, 12, 8, 16);
    FzInput in = {
        .data = data,
        .len = len,
        .pos = 0,
        .rng = 0xc2b2ae35u,
    };
    for (size_t i = 0; i < len; i++) in.rng = (in.rng ^ data[i]) * 16777619u;
    if (fz_rng_next(&in) & 1) {
        fz_op_feed_split(&in, s.vt, data, len);
    } else {
        fz_op_feed_chunked(&s, data, len);
    }
    FzInput meta = { .data = (const uint8_t *)"\0\0\0\0\0\0\0\0", .len = 8,
                     .rng = in.rng };
    fz_op_snapshot(&meta, s.vt);
    fz_op_scanners(&meta, s.vt);
    fz_op_graphics(&meta, s.vt, NULL, 0);
    fz_destroy_session(&s);
}

static void fz_run_input(const uint8_t *data, size_t len) {
    fuzz_sys_init();
    g_png_mode = 0;
    if (len && data[0] == 0xff) {
        fz_run_raw(data + 1, len - 1);
        return;
    }

    FzInput in = {
        .data = data,
        .len = len,
        .pos = 0,
        .rng = 0x811c9dc5u,
        .repeat_budget = FZ_MAX_REPEAT_BYTES,
    };
    for (size_t i = 0; i < len; i++) in.rng = (in.rng ^ data[i]) * 16777619u;

    FzSession s = {0};
    fz_recreate(&s, 40, 12, 8, 16);

    unsigned steps = 0;
    while (in.pos < in.len && s.vt != NULL && steps++ < 128) {
        uint8_t op = fz_u8(&in) % FZ_OP_COUNT;
        switch (op) {
        case FZ_FEED: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_feed(s.vt, p, n);
            break;
        }
        case FZ_FEED_SPLIT: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_feed_split(&in, s.vt, p, n);
            break;
        }
        case FZ_FEED_CHUNKED: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_feed_chunked(&s, p, n);
            break;
        }
        case FZ_REPEAT_FEED: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            uint16_t count = fz_u16(&in);
            uint64_t total = (uint64_t)n * count;
            if (total > in.repeat_budget) total = in.repeat_budget;
            in.repeat_budget -= (size_t)total;
            fz_op_repeat_feed(s.vt, p, n, (size_t)total);
            break;
        }
        case FZ_RIS:
            fz_feed(s.vt, (const uint8_t *)"\033c", 2);
            break;
        case FZ_RESET:
            (void)vt_reset(s.vt);
            fz_drain(s.vt);
            break;
        case FZ_RESIZE: {
            uint8_t config = fz_u8(&in);
            int cols = fz_dim_table[fz_u8(&in) % (sizeof(fz_dim_table) / sizeof(fz_dim_table[0]))];
            int rows = fz_dim_table[fz_u8(&in) % (sizeof(fz_dim_table) / sizeof(fz_dim_table[0]))];
            if (config & 0x80) {
                (void)vt_resize_pixels(s.vt, cols, rows,
                                       1 + (fz_u8(&in) % 32), 1 + (fz_u8(&in) % 32));
            } else if (config & 0x40) {
                GhosttyVt *bad = vt_create_pixels((config & 1) ? 0 : cols, rows, 0, 0);
                if (bad) vt_destroy(bad);
            } else {
                (void)vt_resize(s.vt, cols, rows);
            }
            fz_drain(s.vt);
            break;
        }
        case FZ_PASTE: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_paste(&in, s.vt, p, n);
            break;
        }
        case FZ_INPUT_ENCODE: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_input_encode(&in, s.vt, p, n);
            break;
        }
        case FZ_SNAPSHOT:
            fz_op_snapshot(&in, s.vt);
            break;
        case FZ_SCANNERS:
            fz_op_scanners(&in, s.vt);
            break;
        case FZ_GRAPHICS: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_graphics(&in, s.vt, p, n);
            break;
        }
        case FZ_CLIPBOARD_HOST:
            fz_op_clipboard_host(&in, &s);
            break;
        case FZ_POLICY: {
            size_t n = 0;
            const uint8_t *p = fz_slice(&in, &n);
            fz_op_policy(&in, s.vt, p, n);
            break;
        }
        case FZ_CLEAR:
            fz_op_clear(&in, s.vt);
            break;
        case FZ_RECREATE: {
            uint8_t config = fz_u8(&in);
            int cols = fz_dim_table[fz_u8(&in) % (sizeof(fz_dim_table) / sizeof(fz_dim_table[0]))];
            int rows = fz_dim_table[fz_u8(&in) % (sizeof(fz_dim_table) / sizeof(fz_dim_table[0]))];
            int cw = 1 + (fz_u8(&in) % 32);
            int ch = 1 + (fz_u8(&in) % 32);
            if ((config & 0x80) && s.vt) {
                (void)vt_resize_pixels(s.vt, 0, 0, 0, 0);
            }
            fz_recreate(&s, cols, rows, cw, ch);
            break;
        }
        default:
            break;
        }
        if (s.vt) fz_drain(s.vt);
    }
    fz_destroy_session(&s);
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    fz_run_input(data, size);
    return 0;
}

#ifndef FUZZ_LIBFUZZER

/* ---------- standalone corpus + deterministic mutation runner ---------- */

typedef struct {
    uint8_t *data;
    size_t len;
} Seed;

typedef struct {
    Seed *items;
    size_t count;
    size_t cap;
} SeedList;

typedef struct {
    uint8_t *p;
    size_t n;
    size_t cap;
} SeedBuf;

static void sb_put(SeedBuf *sb, const void *p, size_t n) {
    if (sb->n + n > sb->cap) {
        size_t cap = sb->cap ? sb->cap * 2 : 256;
        while (cap < sb->n + n) cap *= 2;
        uint8_t *next = realloc(sb->p, cap);
        if (!next) {
            fprintf(stderr, "out of memory generating seeds\n");
            exit(1);
        }
        sb->p = next;
        sb->cap = cap;
    }
    if (n) memcpy(sb->p + sb->n, p, n);
    sb->n += n;
}

static void sb_u8(SeedBuf *sb, uint8_t b) { sb_put(sb, &b, 1); }

static void sb_slice(SeedBuf *sb, const uint8_t *p, size_t n) {
    if (n < 255) {
        sb_u8(sb, (uint8_t)n);
    } else {
        sb_u8(sb, 255);
        sb_u8(sb, (uint8_t)(n & 0xff));
        sb_u8(sb, (uint8_t)((n >> 8) & 0xff));
    }
    sb_put(sb, p, n);
}

static void sb_feed_op(SeedBuf *sb, uint8_t op, const char *s) {
    size_t n = strlen(s);
    sb_u8(sb, op);
    sb_slice(sb, (const uint8_t *)s, n);
}

static void sb_repeat_op(SeedBuf *sb, const char *unit, uint16_t count) {
    size_t n = strlen(unit);
    sb_u8(sb, FZ_REPEAT_FEED);
    sb_slice(sb, (const uint8_t *)unit, n);
    sb_u8(sb, (uint8_t)(count & 0xff));
    sb_u8(sb, (uint8_t)(count >> 8));
}

static void sb_zero(SeedBuf *sb, size_t n) {
    for (size_t i = 0; i < n; i++) sb_u8(sb, 0);
}

static void sb_op_snapshot(SeedBuf *sb) {
    sb_u8(sb, FZ_SNAPSHOT);
    sb_zero(sb, 5);
}

static void sb_op_scanners(SeedBuf *sb) { sb_u8(sb, FZ_SCANNERS); }

static void sb_op_graphics_empty(SeedBuf *sb) {
    sb_u8(sb, FZ_GRAPHICS);
    sb_slice(sb, (const uint8_t *)"", 0);
    sb_u8(sb, 0);
    sb_zero(sb, 4);
}

static void sb_op_policy(SeedBuf *sb, const uint8_t *name, size_t n,
                         bool valid, bool dark) {
    sb_u8(sb, FZ_POLICY);
    sb_slice(sb, name, n);
    sb_u8(sb, valid ? 1 : 0);
    sb_u8(sb, dark ? 1 : 0);
    sb_zero(sb, 6);
}

static void sb_op_input_encode(SeedBuf *sb, const char *text) {
    sb_u8(sb, FZ_INPUT_ENCODE);
    sb_slice(sb, (const uint8_t *)text, strlen(text));
    sb_zero(sb, 13);
}

static void sb_op_paste(SeedBuf *sb, const char *text) {
    sb_u8(sb, FZ_PASTE);
    sb_slice(sb, (const uint8_t *)text, strlen(text));
    sb_u8(sb, 0);
}

static void sb_op_clear(SeedBuf *sb) {
    sb_u8(sb, FZ_CLEAR);
    sb_zero(sb, 3);
}

static void sb_op_clipboard_host(SeedBuf *sb, uint8_t mode) {
    sb_u8(sb, FZ_CLIPBOARD_HOST);
    sb_u8(sb, mode);
}

static void sb_op_resize(SeedBuf *sb, uint8_t config, uint8_t cols_index,
                         uint8_t rows_index) {
    sb_u8(sb, FZ_RESIZE);
    sb_u8(sb, config);
    sb_u8(sb, cols_index);
    sb_u8(sb, rows_index);
    if (config & 0x80) sb_zero(sb, 2);
}

static void sb_op_recreate(SeedBuf *sb, uint8_t config, uint8_t cols_index,
                           uint8_t rows_index, uint8_t cell_width, uint8_t cell_height) {
    sb_u8(sb, FZ_RECREATE);
    sb_u8(sb, config);
    sb_u8(sb, cols_index);
    sb_u8(sb, rows_index);
    sb_u8(sb, cell_width);
    sb_u8(sb, cell_height);
}

static void sb_write_seed(const char *dir, const char *name, const SeedBuf *sb) {
    char path[4096];
    int written = snprintf(path, sizeof(path), "%s/%s", dir, name);
    if (written <= 0 || (size_t)written >= sizeof(path)) {
        fprintf(stderr, "seed path too long\n");
        exit(1);
    }
    FILE *f = fopen(path, "wb");
    if (!f) {
        fprintf(stderr, "cannot write %s: %s\n", path, strerror(errno));
        exit(1);
    }
    if (sb->n && fwrite(sb->p, 1, sb->n, f) != sb->n) {
        fprintf(stderr, "cannot write seed %s\n", path);
        fclose(f);
        exit(1);
    }
    fclose(f);
}

static void sb_finish(SeedBuf *sb, const char *dir, const char *name) {
    sb_write_seed(dir, name, sb);
    free(sb->p);
    memset(sb, 0, sizeof(*sb));
}

static uint8_t *read_whole_file(const char *path, size_t *len_out, size_t limit) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        return NULL;
    }
    long size = ftell(f);
    if (size < 0 || (size_t)size > limit) {
        fclose(f);
        return NULL;
    }
    rewind(f);
    uint8_t *data = malloc((size_t)size + 1);
    if (!data) {
        fclose(f);
        return NULL;
    }
    if (size && fread(data, 1, (size_t)size, f) != (size_t)size) {
        free(data);
        fclose(f);
        return NULL;
    }
    fclose(f);
    *len_out = (size_t)size;
    return data;
}

static void seed_list_add(SeedList *list, const uint8_t *data, size_t len) {
    if (list->count == list->cap) {
        size_t cap = list->cap ? list->cap * 2 : 16;
        Seed *next = realloc(list->items, cap * sizeof(*next));
        if (!next) {
            fprintf(stderr, "out of memory\n");
            exit(1);
        }
        list->items = next;
        list->cap = cap;
    }
    uint8_t *copy = malloc(len ? len : 1);
    if (!copy) {
        fprintf(stderr, "out of memory\n");
        exit(1);
    }
    if (len) memcpy(copy, data, len);
    list->items[list->count].data = copy;
    list->items[list->count].len = len;
    list->count++;
}

static void seed_list_load_path(SeedList *list, const char *path) {
    struct stat st;
    if (stat(path, &st) != 0) return;
    if (S_ISDIR(st.st_mode)) {
        DIR *dir = opendir(path);
        if (!dir) return;
        struct dirent *entry;
        while ((entry = readdir(dir)) != NULL) {
            if (entry->d_name[0] == '.') continue;
            char child[4096];
            int n = snprintf(child, sizeof(child), "%s/%s", path, entry->d_name);
            if (n <= 0 || (size_t)n >= sizeof(child)) continue;
            seed_list_load_path(list, child);
        }
        closedir(dir);
        return;
    }
    if (!S_ISREG(st.st_mode)) return;
    size_t len = 0;
    uint8_t *data = read_whole_file(path, &len, FZ_MAX_CORPUS_FILE);
    if (!data) return;
    seed_list_add(list, data, len);
    free(data);
}

static void make_raw_seed(const char *dir, const char *name, const char *text) {
    SeedBuf sb = {0};
    sb_u8(&sb, 0xff);
    sb_put(&sb, text, strlen(text));
    sb_finish(&sb, dir, name);
}

static void make_raw_oversized_seed(const char *dir, const char *name, size_t len) {
    uint8_t *payload = malloc(len);
    if (!payload) {
        fprintf(stderr, "out of memory generating raw seed\n");
        exit(1);
    }
    memset(payload, 'A', len);
    payload[0] = '\033';
    payload[1] = '[';
    payload[2] = '6';
    payload[3] = 'n';
    SeedBuf sb = {0};
    sb_u8(&sb, 0xff);
    sb_put(&sb, payload, len);
    sb_finish(&sb, dir, name);
    free(payload);
}

static void make_fixture_seed(const char *dir, const char *name, const char *file) {
    char path[4096];
    int n = snprintf(path, sizeof(path), "%s/%s", VT_FUZZ_FIXTURE_DIR, file);
    if (n <= 0 || (size_t)n >= sizeof(path)) return;
    size_t len = 0;
    uint8_t *data = read_whole_file(path, &len, FZ_MAX_CORPUS_FILE);
    if (!data) return;
    SeedBuf sb = {0};
    sb_u8(&sb, 0xff);
    sb_put(&sb, data, len);
    sb_finish(&sb, dir, name);
    free(data);
}

static void make_seeds(const char *dir) {
    if (mkdir(dir, 0755) != 0 && errno != EEXIST) {
        fprintf(stderr, "cannot create %s: %s\n", dir, strerror(errno));
        exit(1);
    }
    SeedBuf sb = {0};

    sb_feed_op(&sb, FZ_FEED,
               "hello\xe4\xb8\xad\xcc\x81\033[1;31mred\033[0m\033[6n"
               "\033]8;;https://example.com/a?b=c\033\\link\033]8;;\033\\");
    sb_op_snapshot(&sb);
    sb_op_scanners(&sb);
    sb_op_graphics_empty(&sb);
    sb_op_policy(&sb, (const uint8_t *)"xterm-termux-ghostty", 20, true, false);
    sb_op_clear(&sb);
    sb_finish(&sb, dir, "seed_basic");

    sb_feed_op(&sb, FZ_FEED_SPLIT,
               "\xe4\xb8\xad\033[1;38;5;123;48;2;12;34;56mZ\033]8;;\033\\"
               "\xff\xfe\xf0\x9f\x92");
    sb_feed_op(&sb, FZ_FEED_CHUNKED, "A\033]99;i=1:d=0;title\033\\\033cB");
    sb_finish(&sb, dir, "seed_split");

    sb_feed_op(&sb, FZ_FEED, "\033c");
    sb_u8(&sb, FZ_RESET);
    sb_feed_op(&sb, FZ_FEED, "\033]9;title;body\007\033]777;notify;t;b\033\\");
    sb_op_scanners(&sb);
    sb_finish(&sb, dir, "seed_ris_reset");

    sb_feed_op(&sb, FZ_FEED, "\033]8;;");
    sb_repeat_op(&sb, "A", 3000);
    sb_feed_op(&sb, FZ_FEED, "\033\\hyperlink\033]8;;\033\\");
    sb_finish(&sb, dir, "seed_osc8_oversized");

    sb_feed_op(&sb, FZ_FEED, "\033]9;");
    sb_repeat_op(&sb, "N", 1500);
    sb_feed_op(&sb, FZ_FEED, ";\033]777;notify;title;body\033\\\033]9;2;3\007");
    sb_finish(&sb, dir, "seed_osc9_oversized");

    sb_feed_op(&sb, FZ_FEED, "\033]99;i=1:d=0;p=title;hello\033");
    sb_feed_op(&sb, FZ_FEED, "\\\033]99;i=1:d=1;p=body;world\007");
    sb_feed_op(&sb, FZ_FEED, "\033]99;o=always;p=body;");
    sb_repeat_op(&sb, "B", 6000);
    sb_feed_op(&sb, FZ_FEED, "\033\\");
    sb_finish(&sb, dir, "seed_osc99");

    sb_feed_op(&sb, FZ_FEED, "\033]52;c;?\033\\\033]52;c;SGVsbG8=\007");
    sb_feed_op(&sb, FZ_FEED, "\033]52;c;!!!notbase64!!!\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]52;c;");
    sb_repeat_op(&sb, "A", 65535);
    sb_repeat_op(&sb, "A", 65535);
    sb_feed_op(&sb, FZ_FEED, "\033\\");
    sb_op_scanners(&sb);
    sb_finish(&sb, dir, "seed_osc52_oversized");

    sb_feed_op(&sb, FZ_FEED, "\033]133;A\007\033]133;B\033\\\033]133;C\007");
    sb_feed_op(&sb, FZ_FEED, "\033]133;D;7;");
    sb_repeat_op(&sb, "E", 2500);
    sb_feed_op(&sb, FZ_FEED, "\033\\");
    sb_op_scanners(&sb);
    sb_finish(&sb, dir, "seed_osc133");

    sb_op_clipboard_host(&sb, 1);
    sb_feed_op(&sb, FZ_FEED, "\033]52;c;SGVsbG8=\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]5522;type=write:id=42\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;R2hvc3Q=\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]5522;type=write:id=big\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;");
    sb_repeat_op(&sb, "A", 65535);
    sb_feed_op(&sb, FZ_FEED, "\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033]5522;type=read:id=r1;dGV4dC9wbGFpbg==\033\\");
    sb_finish(&sb, dir, "seed_osc5522");

    sb_feed_op(&sb, FZ_FEED, "\033[?1000h\033[?1003h\033[?1006h\033[?1004h"
               "\033[?2031h\033[?2026h\033[?2048h\033[?2004h");
    sb_op_paste(&sb, "");
    sb_finish(&sb, dir, "seed_mouse_modes");

    // Kitty direct RGB and partial image chunks.
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=T,f=24,i=1,s=2,v=2,q=2;////AAAA////\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=t,f=24,i=2,s=1,v=1;////\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=a,i=1,a=p,i=1,p=1,x=0,y=0,c=2,r=1,q=1\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=d,d=I,i=1\033\\");
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_kitty_direct");

    sb_feed_op(&sb, FZ_FEED, "\033_Ga=T,f=32,i=3,s=1,v=1,q=2;/wAA/w==\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=f,f=32,i=3,s=1,v=1,z=40,q=2;AAD//w==\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=a,i=3,r=1,z=30,q=2\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=a,i=3,s=3,q=2\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033_Ga=T,f=24,i=4,s=2,v=2;");
    sb_repeat_op(&sb, "A", 65535);
    sb_feed_op(&sb, FZ_FEED, "\033\\");
    sb_op_graphics_empty(&sb);
    sb_finish(&sb, dir, "seed_kitty_animation_oversized");

    sb_feed_op(&sb, FZ_FEED, "\033[?1000h\033[?1003h\033[?1006h\033[?1004h"
               "\033[?2031h\033[?2026h\033[?2048h\033[?2004h");
    sb_op_input_encode(&sb, "abc");
    sb_op_paste(&sb, "hello\033[201~world");
    sb_op_policy(&sb, (const uint8_t *)"term", 4, true, false);
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_input_policy");

    sb_feed_op(&sb, FZ_FEED, "\033[?2026h\033[?1004h\033[?2031h\033[?1000h");
    sb_op_clipboard_host(&sb, 3);
    sb_feed_op(&sb, FZ_FEED, "\033]52;c;?\007\033]52;c;SGVsbG8=\033\\");
    sb_feed_op(&sb, FZ_FEED, "\033[8;20;40t\033[?2048h\033[?2026l");
    static const uint8_t bad_name[] = {0xff, 0x01, 'b', 'a', 'd'};
    sb_op_policy(&sb, bad_name, sizeof(bad_name), true, false);
    sb_op_resize(&sb, 0, 7, 5);
    sb_finish(&sb, dir, "seed_policy_host");

    sb_feed_op(&sb, FZ_FEED,
               "\033]22;pointer\007\033]22;wait\033\\\033]22;crosshair\007"
               "\033[>1s\033]22;zoom-out\007\033]22;\007");
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_osc22_shape");

    sb_feed_op(&sb, FZ_FEED,
               "\033]7501;state=working:app=cargo:progress=40\007"
               "\033]7501;state=blocked:kind=permission:progress=42:id=build/test\033\\"
               "\033]7501;state=done:id=build:app=deploy\007\033]7501;?\007");
    sb_op_scanners(&sb);
    sb_feed_op(&sb, FZ_FEED, "\033]7501;state=clear:id=build\007");
    sb_op_scanners(&sb);
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_osc7501");

    sb_feed_op(&sb, FZ_FEED, "\033[>q\033P+q544E\033\\\033P+q436F\033\\");
    sb_op_policy(&sb, (const uint8_t *)"xterm-termux-ghostty", 20, true, false);
    sb_feed_op(&sb, FZ_FEED, "\033[>q\033P+q544E\033\\");
    sb_finish(&sb, dir, "seed_xtversion_xtgettcap");

    sb_feed_op(&sb, FZ_FEED, "\033[2 q\033[0 q\033[5 q\033[6 q\033[?12h\033[?12l");
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_decscusr");

    sb_feed_op(&sb, FZ_FEED, "\033[?2031h\033[?996n\033[?2031l\033[?996n");
    sb_op_policy(&sb, (const uint8_t *)"xterm-termux-ghostty", 20, true, true);
    sb_feed_op(&sb, FZ_FEED, "\033[?996n\033[?2031h\033[?996n");
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_color_scheme_996");

    sb_op_recreate(&sb, 0, 6, 4, 8, 16);
    sb_feed_op(&sb, FZ_FEED, "hello\033[6n\033]0;title\007");
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_recreate");

    sb_feed_op(&sb, FZ_FEED, "hello");
    sb_op_resize(&sb, 0, 7, 5);
    sb_feed_op(&sb, FZ_FEED, "\033[8;20;40t\033[6n");
    sb_op_resize(&sb, 0x80, 4, 3);
    sb_op_snapshot(&sb);
    sb_finish(&sb, dir, "seed_resize_valid");

    static const uint8_t host_modes[] = {1, 3, 5, 7, 9, 11};
    for (size_t i = 0; i < sizeof(host_modes) / sizeof(host_modes[0]); i++) {
        sb_op_clipboard_host(&sb, host_modes[i]);
        sb_feed_op(&sb, FZ_FEED,
                   "\033]52;c;?\007\033]52;c;SGVsbG8=\033\\"
                   "\033]5522;type=read:id=r1;dGV4dC9wbGFpbg==\033\\"
                   "\033]5522;type=read:id=list;Lg==\033\\"
                   "\033]5522;type=write:id=w1\033\\"
                   "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;R2hvc3Q=\033\\");
    }
    sb_op_clipboard_host(&sb, 0);
    sb_feed_op(&sb, FZ_FEED, "\033]52;c;?\007");
    sb_finish(&sb, dir, "seed_clipboard_host_paths");

    make_raw_seed(dir, "seed_raw_basic",
                   "hello\xe4\xb8\xad\033[1;31mred\033[6n"
                   "\033]8;;https://example.com/a?b=c\033\\link\033]8;;\033\\");
    make_raw_seed(dir, "seed_raw_osc99",
                   "\033]99;i=1:d=0;p=title;hello\033\\"
                   "\033]99;i=1:d=1;p=body;world\007\033c");
    make_raw_seed(dir, "seed_raw_osc52",
                   "\033]52;c;?\033\\\033]52;c;SGVsbG8=\007;"
                   "\033]133;A\007\033]133;D;7;cmd\033\\");
    make_raw_seed(dir, "seed_raw_kitty_clipboard",
                   "\033]5522;type=write:id=1\033\\"
                   "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;R2hvc3Q=\033\\"
                   "\033]5522;type=read:id=r1;dGV4dC9wbGFpbg==\033\\");
    make_raw_seed(dir, "seed_raw_kitty_direct",
                   "\033_Ga=T,f=24,i=1,s=2,v=2,q=2;////AAAA////\033\\"
                   "\033_Ga=a,i=1,a=p,i=1,p=1,x=0,y=0,c=2,r=1,q=1\033\\"
                   "\033_Ga=d,d=I,i=1\033\\");
    make_raw_oversized_seed(dir, "seed_raw_oversized", 70000);

    // Fixtures cover PNG header/zlib bounds and storage eviction.
    static const struct { const char *out; const char *fixture; } fixtures[] = {
        {"seed_fixture_png.apc", "kitty_png_1x1.apc"},
        {"seed_fixture_png_zlib.apc", "kitty_png_1x1_zlib.apc"},
        {"seed_fixture_png_chunked.apc", "kitty_png_1x1_chunked.apc"},
        {"seed_fixture_png_oversized.apc", "kitty_png_oversized_header.apc"},
        {"seed_fixture_png_zbomb.apc", "kitty_png_zlib_bomb.apc"},
        {"seed_fixture_rgb.apc", "kitty_rgb_2x2.apc"},
        {"seed_fixture_rgb_zlib.apc", "kitty_rgb_2x2_zlib.apc"},
        {"seed_fixture_rgba1200.apc", "kitty_rgba_1200x1200_zlib.apc"},
        {"seed_fixture_rgba1200b.apc", "kitty_rgba_1200x1200_zlib_2.apc"},
    };
    for (size_t i = 0; i < sizeof(fixtures) / sizeof(fixtures[0]); i++)
        make_fixture_seed(dir, fixtures[i].out, fixtures[i].fixture);
}

static bool seed_is_raw(const uint8_t *data, size_t len) {
    return len && data[0] == 0xff;
}

static bool read_byte(const uint8_t *data, size_t len, size_t *pos, uint8_t *out) {
    if (*pos >= len) return false;
    *out = data[(*pos)++];
    return true;
}

static bool skip_bytes(const uint8_t *data, size_t len, size_t *pos, size_t n) {
    (void)data;
    if (n > len - *pos) return false;
    *pos += n;
    return true;
}

static bool read_slice(const uint8_t *data, size_t len, size_t *pos) {
    uint8_t first = 0;
    if (!read_byte(data, len, pos, &first)) return false;
    size_t n = first;
    if (first == 255) {
        uint8_t lo = 0, hi = 0;
        if (!read_byte(data, len, pos, &lo) || !read_byte(data, len, pos, &hi))
            return false;
        n = (size_t)lo | ((size_t)hi << 8);
    }
    return skip_bytes(data, len, pos, n);
}

static bool decode_seed_ops(const uint8_t *data, size_t len, uint8_t *ops,
                            size_t max_ops, size_t *ops_len) {
    size_t pos = 0, count = 0;
    while (pos < len) {
        uint8_t op = data[pos++];
        if (op >= FZ_OP_COUNT) return false;
        if (count < max_ops) ops[count] = op;
        count++;
        switch (op) {
        case FZ_FEED:
        case FZ_FEED_SPLIT:
        case FZ_FEED_CHUNKED:
            if (!read_slice(data, len, &pos)) return false;
            break;
        case FZ_REPEAT_FEED:
            if (!read_slice(data, len, &pos) || !skip_bytes(data, len, &pos, 2))
                return false;
            break;
        case FZ_RIS:
        case FZ_RESET:
        case FZ_SCANNERS:
            break;
        case FZ_RESIZE: {
            uint8_t config = 0;
            if (!read_byte(data, len, &pos, &config) || !skip_bytes(data, len, &pos, 2))
                return false;
            if ((config & 0x80) && !skip_bytes(data, len, &pos, 2)) return false;
            break;
        }
        case FZ_PASTE:
            if (!read_slice(data, len, &pos) || !skip_bytes(data, len, &pos, 1))
                return false;
            break;
        case FZ_INPUT_ENCODE:
            if (!read_slice(data, len, &pos) || !skip_bytes(data, len, &pos, 13))
                return false;
            break;
        case FZ_SNAPSHOT:
            if (!skip_bytes(data, len, &pos, 5)) return false;
            break;
        case FZ_GRAPHICS:
            if (!read_slice(data, len, &pos) || !skip_bytes(data, len, &pos, 5))
                return false;
            break;
        case FZ_CLIPBOARD_HOST:
            if (!skip_bytes(data, len, &pos, 1)) return false;
            break;
        case FZ_POLICY:
            if (!read_slice(data, len, &pos) || !skip_bytes(data, len, &pos, 8))
                return false;
            break;
        case FZ_CLEAR:
            if (!skip_bytes(data, len, &pos, 3)) return false;
            break;
        case FZ_RECREATE:
            if (!skip_bytes(data, len, &pos, 5)) return false;
            break;
        default:
            return false;
        }
    }
    *ops_len = count;
    return count <= max_ops;
}

static void self_check_fail(const char *what) {
    fprintf(stderr, "fuzz self-check failed: %s\n", what);
    exit(1);
}

static void self_check_expect(const char *dir, const char *name,
                              const uint8_t *expected, size_t expected_len) {
    char path[4096];
    int n = snprintf(path, sizeof(path), "%s/%s", dir, name);
    if (n <= 0 || (size_t)n >= sizeof(path)) self_check_fail("seed path too long");
    size_t len = 0;
    uint8_t *data = read_whole_file(path, &len, FZ_MAX_CORPUS_FILE);
    if (!data) self_check_fail(name);
    uint8_t ops[256];
    size_t ops_len = 0;
    char msg[256];
    if (seed_is_raw(data, len) ||
        !decode_seed_ops(data, len, ops, sizeof(ops), &ops_len) ||
        ops_len != expected_len ||
        (expected_len && memcmp(ops, expected, expected_len) != 0)) {
        snprintf(msg, sizeof(msg), "unexpected op stream in %s", name);
        self_check_fail(msg);
    }
    free(data);
}

static void self_check_all_seed_files(const char *dir) {
    DIR *d = opendir(dir);
    if (!d) self_check_fail("cannot open seed directory");
    struct dirent *entry;
    while ((entry = readdir(d)) != NULL) {
        if (entry->d_name[0] == '.') continue;
        char path[4096];
        int n = snprintf(path, sizeof(path), "%s/%s", dir, entry->d_name);
        if (n <= 0 || (size_t)n >= sizeof(path)) self_check_fail("seed path too long");
        size_t len = 0;
        uint8_t *data = read_whole_file(path, &len, FZ_MAX_CORPUS_FILE);
        if (!data) continue;
        if (seed_is_raw(data, len)) {
            if (len < 2) self_check_fail("empty raw seed");
        } else {
            uint8_t ops[256];
            size_t ops_len = 0;
            char msg[256];
            if (!decode_seed_ops(data, len, ops, sizeof(ops), &ops_len) || ops_len == 0) {
                snprintf(msg, sizeof(msg), "undecodable seed %s", entry->d_name);
                self_check_fail(msg);
            }
        }
        free(data);
    }
    closedir(d);
}

static void self_check_raw_oversized(void) {
    size_t len = 70000;
    uint8_t *buf = malloc(len);
    if (!buf) self_check_fail("out of memory for raw regression");
    memset(buf, 'A', len);
    buf[0] = '\033';
    buf[1] = '[';
    buf[2] = '6';
    buf[3] = 'n';
    FzInput in = { .data = buf, .len = len, .pos = 0, .rng = 0x243f6a88u };
    GhosttyVt *vt = vt_create_pixels(40, 12, 8, 16);
    if (!vt) self_check_fail("cannot create raw regression terminal");
    alarm(20);
    fz_op_feed_split(&in, vt, buf, len);
    alarm(0);
    vt_destroy(vt);
    free(buf);
}

static void self_check_seeds(const char *dir) {
    self_check_all_seed_files(dir);
    self_check_raw_oversized();
    static const uint8_t exp_basic[] = {
        FZ_FEED, FZ_SNAPSHOT, FZ_SCANNERS, FZ_GRAPHICS, FZ_POLICY, FZ_CLEAR,
    };
    self_check_expect(dir, "seed_basic", exp_basic, sizeof(exp_basic));
    static const uint8_t exp_split[] = { FZ_FEED_SPLIT, FZ_FEED_CHUNKED };
    self_check_expect(dir, "seed_split", exp_split, sizeof(exp_split));
    static const uint8_t exp_input_policy[] = {
        FZ_FEED, FZ_INPUT_ENCODE, FZ_PASTE, FZ_POLICY, FZ_SNAPSHOT,
    };
    self_check_expect(dir, "seed_input_policy", exp_input_policy,
                      sizeof(exp_input_policy));
    static const uint8_t exp_policy_host[] = {
        FZ_FEED, FZ_CLIPBOARD_HOST, FZ_FEED, FZ_FEED, FZ_POLICY, FZ_RESIZE,
    };
    self_check_expect(dir, "seed_policy_host", exp_policy_host,
                      sizeof(exp_policy_host));
    static const uint8_t exp_resize[] = {
        FZ_FEED, FZ_RESIZE, FZ_FEED, FZ_RESIZE, FZ_SNAPSHOT,
    };
    self_check_expect(dir, "seed_resize_valid", exp_resize, sizeof(exp_resize));
    static const uint8_t exp_recreate[] = { FZ_RECREATE, FZ_FEED, FZ_SNAPSHOT };
    self_check_expect(dir, "seed_recreate", exp_recreate, sizeof(exp_recreate));
    static const uint8_t exp_osc7501[] = {
        FZ_FEED, FZ_SCANNERS, FZ_FEED, FZ_SCANNERS, FZ_SNAPSHOT,
    };
    self_check_expect(dir, "seed_osc7501", exp_osc7501, sizeof(exp_osc7501));
    static const uint8_t exp_osc22[] = { FZ_FEED, FZ_SNAPSHOT };
    self_check_expect(dir, "seed_osc22_shape", exp_osc22, sizeof(exp_osc22));
    static const uint8_t exp_xtversion[] = { FZ_FEED, FZ_POLICY, FZ_FEED };
    self_check_expect(dir, "seed_xtversion_xtgettcap", exp_xtversion,
                      sizeof(exp_xtversion));
    static const uint8_t exp_decscusr[] = { FZ_FEED, FZ_SNAPSHOT };
    self_check_expect(dir, "seed_decscusr", exp_decscusr, sizeof(exp_decscusr));
    static const uint8_t exp_scheme[] = {
        FZ_FEED, FZ_POLICY, FZ_FEED, FZ_SNAPSHOT,
    };
    self_check_expect(dir, "seed_color_scheme_996", exp_scheme, sizeof(exp_scheme));
    static const uint8_t exp_host_paths[] = {
        FZ_CLIPBOARD_HOST, FZ_FEED, FZ_CLIPBOARD_HOST, FZ_FEED,
        FZ_CLIPBOARD_HOST, FZ_FEED, FZ_CLIPBOARD_HOST, FZ_FEED,
        FZ_CLIPBOARD_HOST, FZ_FEED, FZ_CLIPBOARD_HOST, FZ_FEED,
        FZ_CLIPBOARD_HOST, FZ_FEED,
    };
    self_check_expect(dir, "seed_clipboard_host_paths", exp_host_paths,
                      sizeof(exp_host_paths));
    static const uint8_t exp_osc5522[] = {
        FZ_CLIPBOARD_HOST, FZ_FEED, FZ_FEED, FZ_FEED, FZ_FEED,
        FZ_FEED, FZ_REPEAT_FEED, FZ_FEED, FZ_FEED,
    };
    self_check_expect(dir, "seed_osc5522", exp_osc5522, sizeof(exp_osc5522));
}

static int seed_compare(const void *a, const void *b) {
    const Seed *sa = a, *sb = b;
    size_t n = sa->len < sb->len ? sa->len : sb->len;
    int cmp = n ? memcmp(sa->data, sb->data, n) : 0;
    if (cmp) return cmp;
    if (sa->len < sb->len) return -1;
    if (sa->len > sb->len) return 1;
    return 0;
}

static const char *g_artifact_dir = "build/ghostty-vt/fuzz/artifacts";
static const uint8_t *g_active_input = NULL;
static size_t g_active_input_len = 0;
static unsigned long g_active_iteration = 0;
static uint32_t g_active_seed = 0;
static char g_corpus_path[4096] = "";

static void add_corpus_path(const char *path) {
    size_t used = strlen(g_corpus_path);
    size_t add = strlen(path);
    if (used + (used ? 1 : 0) + add >= sizeof(g_corpus_path)) return;
    if (used) g_corpus_path[used++] = ':';
    memcpy(g_corpus_path + used, path, add + 1);
}

static void write_artifact_file(const char *path, const uint8_t *data, size_t len) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) return;
    size_t off = 0;
    while (off < len) {
        ssize_t wrote = write(fd, data + off, len - off);
        if (wrote <= 0) break;
        off += (size_t)wrote;
    }
    close(fd);
}

static void report_standalone_failure(int sig) {
    static int reporting = 0;
    if (reporting) return;
    reporting = 1;
    char input_path[4096];
    char info_path[4096];
    int n = snprintf(input_path, sizeof(input_path),
                     "%s/standalone-crash-input.bin", g_artifact_dir);
    if (n <= 0 || (size_t)n >= sizeof(input_path)) input_path[0] = '\0';
    if (input_path[0] && g_active_input && g_active_input_len)
        write_artifact_file(input_path, g_active_input, g_active_input_len);
    n = snprintf(info_path, sizeof(info_path),
                 "%s/standalone-crash-info.txt", g_artifact_dir);
    if (n <= 0 || (size_t)n >= sizeof(info_path)) info_path[0] = '\0';
    char info[1024];
    int m = snprintf(info, sizeof(info),
                     "standalone fuzz failure: signal=%d seed=%u iteration=%lu len=%zu corpus=%s input=%s\n",
                     sig, g_active_seed, g_active_iteration, g_active_input_len,
                     g_corpus_path[0] ? g_corpus_path : "(generated)",
                     input_path[0] ? input_path : "(unwritten)");
    size_t info_len = m > 0
        ? ((size_t)m < sizeof(info) ? (size_t)m : sizeof(info) - 1) : 0;
    if (info_len) {
        (void)write(2, info, info_len);
        if (info_path[0]) write_artifact_file(info_path, (const uint8_t *)info, info_len);
    }
}

static void standalone_signal_handler(int sig) {
    report_standalone_failure(sig);
    _exit(128 + sig);
}

#ifdef __SANITIZE_ADDRESS__
void __sanitizer_set_death_callback(void (*callback)(void));
static void standalone_sanitizer_death(void) { report_standalone_failure(0); }
#endif

static void install_standalone_failure_reporting(void) {
    signal(SIGABRT, standalone_signal_handler);
    signal(SIGSEGV, standalone_signal_handler);
    signal(SIGBUS, standalone_signal_handler);
    signal(SIGILL, standalone_signal_handler);
    signal(SIGFPE, standalone_signal_handler);
#ifdef __SANITIZE_ADDRESS__
    __sanitizer_set_death_callback(standalone_sanitizer_death);
#endif
}

static uint32_t mutation_rng = 1;

static uint32_t mrng(void) {
    uint32_t x = mutation_rng;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    mutation_rng = x;
    return x;
}

static void mutate_buffer(uint8_t *buf, size_t *len, size_t max_len) {
    unsigned edits = 1 + (mrng() % 8);
    for (unsigned e = 0; e < edits; e++) {
        unsigned kind = mrng() % 5;
        if (*len == 0) {
            buf[0] = (uint8_t)mrng();
            *len = 1;
            continue;
        }
        size_t pos = mrng() % *len;
        switch (kind) {
        case 0: buf[pos] ^= (uint8_t)(1u << (mrng() % 8)); break;
        case 1: buf[pos] = (uint8_t)mrng(); break;
        case 2: buf[pos] = (uint8_t)"\033\\\007\x00\xff"[mrng() % 6]; break;
        case 3:
            if (*len < max_len) {
                memmove(buf + pos + 1, buf + pos, *len - pos);
                buf[pos] = (uint8_t)mrng();
                (*len)++;
            }
            break;
        default:
            if (*len > 1) {
                memmove(buf + pos, buf + pos + 1, *len - pos - 1);
                (*len)--;
            }
            break;
        }
    }
}

static double now_seconds(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

int main(int argc, char **argv) {
    const char *make_dir = NULL;
    const char *check_dir = NULL;
    unsigned long iterations = 2000;
    double seconds = 30.0;
    uint32_t seed = 1;
    SeedList corpus = {0};

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--make-seeds") == 0 && i + 1 < argc) {
            make_dir = argv[++i];
        } else if (strcmp(argv[i], "--self-check") == 0 && i + 1 < argc) {
            check_dir = argv[++i];
        } else if (strcmp(argv[i], "--artifact-dir") == 0 && i + 1 < argc) {
            g_artifact_dir = argv[++i];
        } else if (strcmp(argv[i], "--iterations") == 0 && i + 1 < argc) {
            iterations = strtoul(argv[++i], NULL, 10);
        } else if (strcmp(argv[i], "--seconds") == 0 && i + 1 < argc) {
            seconds = strtod(argv[++i], NULL);
        } else if (strcmp(argv[i], "--seed") == 0 && i + 1 < argc) {
            seed = (uint32_t)strtoul(argv[++i], NULL, 10);
        } else if (argv[i][0] == '-') {
            fprintf(stderr, "unknown option: %s\n", argv[i]);
            return 2;
        } else {
            add_corpus_path(argv[i]);
            seed_list_load_path(&corpus, argv[i]);
        }
    }

    if (make_dir) {
        make_seeds(make_dir);
        fprintf(stderr, "wrote seeds to %s\n", make_dir);
        return 0;
    }

    if (check_dir) {
        self_check_seeds(check_dir);
        fprintf(stderr, "fuzz self-check ok (%s)\n", check_dir);
        return 0;
    }

    if (corpus.count > 1)
        qsort(corpus.items, corpus.count, sizeof(*corpus.items), seed_compare);
    (void)mkdir(g_artifact_dir, 0755);
    install_standalone_failure_reporting();

    mutation_rng = seed ? seed : 1;
    g_active_seed = mutation_rng;
    double start = now_seconds();
    unsigned long ran = 0;

    for (size_t i = 0; i < corpus.count; i++) {
        g_active_input = corpus.items[i].data;
        g_active_input_len = corpus.items[i].len;
        g_active_iteration = ran;
        LLVMFuzzerTestOneInput(corpus.items[i].data, corpus.items[i].len);
        ran++;
    }

    size_t max_len = 131072;
    uint8_t *buf = malloc(max_len);
    if (!buf) return 1;
    while (ran < iterations && (seconds <= 0.0 || now_seconds() - start < seconds)) {
        size_t len;
        if (corpus.count && (mrng() % 8) != 0) {
            const Seed *s = &corpus.items[mrng() % corpus.count];
            len = s->len < max_len ? s->len : max_len;
            if (len) memcpy(buf, s->data, len);
            mutate_buffer(buf, &len, max_len);
        } else {
            len = mrng() % 1024;
            for (size_t i = 0; i < len; i++) buf[i] = (uint8_t)mrng();
        }
        g_active_input = buf;
        g_active_input_len = len;
        g_active_iteration = ran;
        LLVMFuzzerTestOneInput(buf, len);
        ran++;
    }
    g_active_input = NULL;
    g_active_input_len = 0;
    free(buf);

    double elapsed = now_seconds() - start;
    fprintf(stderr, "standalone fuzz: %lu inputs (%zu seeds) seed=%u seconds=%.1f in %.2fs\n",
            ran, corpus.count, seed ? seed : 1, seconds, elapsed);
    for (size_t i = 0; i < corpus.count; i++) free(corpus.items[i].data);
    free(corpus.items);
    return 0;
}

#endif
