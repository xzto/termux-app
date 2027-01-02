#include "ghostty_vt_bridge.h"
#include "ghostty_vt_graphics.h"
#include "ghostty_vt_internal.h"

#include <ghostty/vt.h>

#include <assert.h>
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void feed(GhosttyVt *vt, const char *s) {
    assert(vt_feed(vt, (const uint8_t *)s, strlen(s)));
}

static int32_t *snapshot(GhosttyVt *vt, size_t *count) {
    int32_t *frame = vt_snapshot(vt, count);
    assert(frame != NULL);
    assert(*count >= 5);
    assert(frame[0] > 0 && frame[1] > 0);
    assert(*count >= 5 + (size_t)frame[0] * (size_t)frame[1] * 6);
    return frame;
}

static const int32_t *cell(const int32_t *frame, int x, int y) {
    return frame + 5 + ((size_t)y * (size_t)frame[0] + (size_t)x) * 6;
}

static void text(const int32_t *frame, size_t count, int x, int y,
                 const int32_t *points, size_t length) {
    const int32_t *c = cell(frame, x, y);
    assert(c[0] >= 0 && c[1] >= 0);
    assert((size_t)c[1] == length);
    if (length > 0) assert((size_t)c[0] >= 5 + (size_t)frame[0] * (size_t)frame[1] * 6);
    assert((size_t)c[0] <= count && length <= count - (size_t)c[0]);
    for (size_t i = 0; i < length; i++) assert(frame[(size_t)c[0] + i] == points[i]);
}

static void test_content_and_snapshot(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    const uint8_t first[] = {0xe4, 0xb8};
    const uint8_t second[] = {0xad, 'A', 0xcc};
    const uint8_t third[] = {0x81};
    assert(vt_feed(vt, first, sizeof(first)));
    assert(vt_feed(vt, second, sizeof(second)));
    assert(vt_feed(vt, third, sizeof(third)));
    feed(vt, "\033[2;");
    feed(vt, "3H\033[1;38;5;123;48;2;12;34;56mZ");
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    const int32_t wide[] = {0x4e2d}, combined[] = {'A', 0x301}, z[] = {'Z'};
    text(frame, count, 0, 0, wide, 1);
    assert(cell(frame, 0, 0)[2] == 2 && cell(frame, 1, 0)[2] == 0);
    text(frame, count, 2, 0, combined, 2);
    assert(cell(frame, 2, 0)[2] == 1 && (cell(frame, 2, 0)[3] & 1) == 0);
    text(frame, count, 2, 1, z, 1);
    assert((cell(frame, 2, 1)[3] & 1) != 0);
    assert(cell(frame, 2, 1)[4] == (0x01000000 | 123));
    assert(cell(frame, 2, 1)[5] == 0x0c2238);
    assert(frame[2] == 3 && frame[3] == 1 && frame[4] == 1);
    feed(vt, "\033[?25l");
    size_t hidden_count;
    int32_t *hidden = snapshot(vt, &hidden_count);
    assert(hidden[4] == 0);
    free(hidden);
    feed(vt, "\033[?25h");
    assert(vt_resize(vt, 12, 5));
    size_t resized_count;
    int32_t *resized = snapshot(vt, &resized_count);
    assert(resized[0] == 12 && resized[1] == 5 && resized[4] == 1);
    free(resized);
    vt_destroy(vt);
    text(frame, count, 2, 1, z, 1);
    assert(frame[0] == 10 && frame[1] == 4 && frame[4] == 1);
    free(frame);
}

static void test_replies_and_instances(void) {
    GhosttyVt *a = vt_create(10, 4), *b = vt_create(10, 4);
    assert(a != NULL && b != NULL);
    feed(a, "X\033[6n");
    uint8_t out[4096];
    size_t n = vt_drain(a, out);
    assert(n == sizeof("\033[1;2R") - 1);
    assert(memcmp(out, "\033[1;2R", n) == 0);
    assert(vt_drain(a, out) == 0 && vt_drain(b, out) == 0);
    feed(b, "Y");
    size_t ac, bc;
    int32_t *af = snapshot(a, &ac), *bf = snapshot(b, &bc);
    const int32_t x[] = {'X'}, y[] = {'Y'};
    text(af, ac, 0, 0, x, 1);
    assert(cell(af, 0, 0)[4] == -1 && cell(af, 0, 0)[5] == -1);
    text(bf, bc, 0, 0, y, 1);
    free(af);
    free(bf);
    char requests[4 * 700 + 1];
    for (size_t i = 0; i < 700; i++) memcpy(requests + i * 4, "\033[6n", 4);
    for (int i = 0; i < 2; i++) assert(vt_feed(a, (const uint8_t *)requests, 341 * 4));
    n = vt_drain(a, out);
    assert(n == 4092);
    for (size_t i = 0; i < 682; i++) assert(memcmp(out + i * 6, "\033[1;2R", 6) == 0);
    assert(vt_drain(a, out) == 0);
    for (int i = 0; i < 2; i++) assert(vt_feed(a, (const uint8_t *)requests, 341 * 4));
    assert(!vt_feed(a, (const uint8_t *)requests, 4));
    assert(vt_drain(a, out) == 0);
    feed(a, "\033[6n");
    n = vt_drain(a, out);
    assert(n == 6 && memcmp(out, "\033[1;2R", 6) == 0);
    assert(vt_drain(a, out) == 0);
    requests[sizeof(requests) - 1] = 'Y';
    assert(!vt_feed(a, (const uint8_t *)requests, sizeof(requests)));
    assert(vt_drain(a, out) == 0);
    af = snapshot(a, &ac);
    text(af, ac, 1, 0, y, 1);
    assert(af[2] == 2);
    free(af);
    vt_destroy(a);
    vt_destroy(b);
    vt_destroy(NULL);
}

static void feed_chunked_expect(GhosttyVt *vt, const uint8_t *bytes, size_t len) {
    size_t consumed = 0;
    VtFeedStatus status = vt_feed_chunked(vt, bytes, len, &consumed);
    assert(status == VT_FEED_STATUS_OK);
    assert(consumed == len);
}

static void test_chunked_feed_split_and_abort(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    const char title[] = "\033]2;SPLIT\033\\Z";
    for (size_t i = 0; i < sizeof(title) - 1; i++) {
        size_t consumed = 0;
        VtFeedStatus status = vt_feed_chunked(vt, (const uint8_t *)&title[i], 1, &consumed);
        assert(status == VT_FEED_STATUS_OK && consumed == 1);
    }
    size_t length = 0;
    uint8_t *value = vt_copy_metadata(vt, VT_METADATA_TITLE, &length);
    assert(value && length == 5 && memcmp(value, "SPLIT", 5) == 0);
    free(value);

    // A DCS split at its ESC/ST terminator must consume every byte.
    const char dcs[] = "\033P1$r0m\033\\D";
    for (size_t i = 0; i < sizeof(dcs) - 1; i++) {
        size_t consumed = 0;
        VtFeedStatus status = vt_feed_chunked(vt, (const uint8_t *)&dcs[i], 1, &consumed);
        assert(status == VT_FEED_STATUS_OK && consumed == 1);
    }

    // CAN aborts an in-progress OSC without applying the title and keeps
    // consuming following input.
    const char aborted[] = "\033]2;ABORT\030Q";
    feed_chunked_expect(vt, (const uint8_t *)aborted, sizeof(aborted) - 1);
    value = vt_copy_metadata(vt, VT_METADATA_TITLE, &length);
    assert(value && length == 5 && memcmp(value, "SPLIT", 5) == 0);
    free(value);
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    const int32_t q[] = {'Q'};
    text(frame, count, 2, 0, q, 1);
    free(frame);

    // Input larger than the per-call chunk limit consumes cleanly in order.
    uint8_t big[10000];
    memset(big, 'A', sizeof(big));
    size_t used = 0;
    VtFeedStatus broad = vt_feed_chunked(vt, big, sizeof(big), &used);
    assert(broad == VT_FEED_STATUS_OK && used == sizeof(big));
    vt_destroy(vt);
}

static void test_chunked_feed_backpressure_and_reset(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    const char query[] = "\033[6n";
    feed_chunked_expect(vt, (const uint8_t *)query, 4);
    assert(vt_stream_reply_count(vt) == 6);
    uint8_t part[3];
    assert(vt_stream_drain(vt, part, sizeof(part)) == 3);
    assert(vt_stream_reply_count(vt) == 3);
    assert(vt_stream_drain(vt, part, sizeof(part)) == 3);
    assert(vt_stream_reply_count(vt) == 0);

    // Reset retains already queued stream replies.
    feed_chunked_expect(vt, (const uint8_t *)query, 4);
    assert(vt_stream_reply_count(vt) == 6);
    assert(vt_reset(vt));
    uint8_t out[4096];
    assert(vt_stream_drain(vt, out, sizeof(out)) == 6);
    assert(memcmp(out, "\033[1;1R", 6) == 0);

    const size_t queries = 60000;
    const size_t total = queries * 4;
    const size_t expected = queries * 6;
    uint8_t *input = malloc(total);
    uint8_t *replies = malloc(expected);
    assert(input && replies);
    for (size_t i = 0; i < queries; i++) memcpy(input + i * 4, query, 4);
    size_t offset = 0, drained = 0;
    int pauses = 0;
    while (offset < total) {
        size_t consumed = 0;
        VtFeedStatus status = vt_feed_chunked(vt, input + offset, total - offset, &consumed);
        assert(status != VT_FEED_STATUS_FATAL);
        assert(consumed > 0);
        offset += consumed;
        if (status == VT_FEED_STATUS_PAUSED) {
            pauses++;
            size_t n;
            while ((n = vt_stream_drain(vt, replies + drained, expected - drained)) > 0)
                drained += n;
            assert(vt_stream_reply_count(vt) == 0);
        }
    }
    size_t n;
    while ((n = vt_stream_drain(vt, replies + drained, expected - drained)) > 0)
        drained += n;
    assert(pauses > 0);
    assert(drained == expected);
    for (size_t i = 0; i < queries; i++)
        assert(memcmp(replies + i * 6, "\033[1;1R", 6) == 0);
    free(input);
    free(replies);
    vt_destroy(vt);
}

static void test_alternate_screen(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    feed(vt, "P\033[?1049h\033[HA");
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    const int32_t a[] = {'A'}, p[] = {'P'};
    text(frame, count, 0, 0, a, 1);
    free(frame);
    feed(vt, "\033[?1049l");
    frame = snapshot(vt, &count);
    text(frame, count, 0, 0, p, 1);
    free(frame);
    vt_destroy(vt);
}

static void expect_reply(GhosttyVt *vt, const char *expected) {
    uint8_t out[VT_REPLY_LIMIT];
    size_t length = vt_drain(vt, out);
    assert(length == strlen(expected));
    assert(memcmp(out, expected, length) == 0);
}

static void test_session_operations(void) {
    GhosttyVt *a = vt_create_pixels(10, 4, 9, 18);
    GhosttyVt *b = vt_create_pixels(10, 4, 7, 13);
    assert(a && b);
    expect_reply(a, "");
    feed(a, "\033[?2048h");
    expect_reply(a, "\033[48;4;10;72;90t");
    assert(vt_resize_pixels(a, 12, 5, 11, 19));
    expect_reply(a, "\033[48;5;12;95;132t");
    expect_reply(b, "");
    assert(vt_resize_pixels(b, 10, 4, 7, 15));
    expect_reply(b, "");
    feed(b, "\033[14t");
    expect_reply(b, "\033[4;60;70t");
    char queries[682 * 4];
    for (size_t i = 0; i < 682; i++) memcpy(queries + i * 4, "\033[6n", 4);
    assert(vt_feed(a, (const uint8_t *)queries, sizeof(queries)));
    assert(!vt_resize_pixels(a, 13, 6, 10, 20));
    expect_reply(a, "");
    feed(a, "\033[14t\033[16t\033[18t");
    expect_reply(a, "\033[4;120;130t\033[6;20;10t\033[8;6;13t");
    assert(vt_resize_pixels(a, 12, 5, 11, 19));
    expect_reply(a, "\033[48;5;12;95;132t");
    const char expected_title[] = "hello\xf0\x9f\x9a\x80";
    feed(a, "\033]2;hello\xf0\x9f");
    feed(a, "\x9a\x80\033\\\033]7;file://host/tmp\033\\X");
    size_t length;
    uint8_t *title = vt_copy_metadata(a, VT_METADATA_TITLE, &length);
    assert(title && length == sizeof(expected_title) - 1);
    assert(memcmp(title, expected_title, sizeof(expected_title)) == 0);
    uint8_t *pwd = vt_copy_metadata(a, VT_METADATA_PWD, &length);
    assert(pwd && length == strlen("file://host/tmp") && memcmp(pwd, "file://host/tmp", length) == 0);
    uint8_t *other = vt_copy_metadata(b, VT_METADATA_TITLE, &length);
    assert(other && length == 0 && other[0] == 0);
    free(other);
    feed(a, "\033[6n\033]2;unfinished");
    assert(vt_reset(a));
    expect_reply(a, "\033[1;2R");
    feed(a, "\033[14t\033[16t");
    expect_reply(a, "\033[4;95;132t\033[6;19;11t");
    other = vt_copy_metadata(a, VT_METADATA_TITLE, &length);
    assert(other && length == 0);
    free(other);
    other = vt_copy_metadata(a, VT_METADATA_PWD, &length);
    assert(other && length == 0);
    free(other);
    size_t count;
    int32_t *frame = snapshot(a, &count);
    assert(frame[0] == 12 && frame[1] == 5 && frame[2] == 0 && frame[3] == 0);
    text(frame, count, 0, 0, NULL, 0);
    free(frame);
    feed(a, "\xe4\xb8");
    assert(vt_reset(a));
    feed(a, "Z");
    frame = snapshot(a, &count);
    const int32_t z[] = {'Z'};
    text(frame, count, 0, 0, z, 1);
    free(frame);
    vt_destroy(a);
    assert(memcmp(title, expected_title, sizeof(expected_title)) == 0);
    assert(memcmp(pwd, "file://host/tmp", sizeof("file://host/tmp")) == 0);
    free(title);
    free(pwd);
    vt_destroy(b);
}

static void test_title_byte_limit(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    uint8_t prefix[1023];
    memset(prefix, 'x', sizeof(prefix));
    feed(vt, "\033]2;");
    assert(vt_feed(vt, prefix, sizeof(prefix)));
    feed(vt, "\xc3\xa9\033\\");
    size_t length;
    uint8_t *title = vt_copy_metadata(vt, VT_METADATA_TITLE, &length);
    assert(title && length == 1024 && title[1023] == 0xc3 && title[1024] == 0);
    free(title);
    vt_destroy(vt);
}

static void test_invalid_dimensions(void) {
    assert(vt_create(0, 4) == NULL);
    assert(vt_create(10, 0) == NULL);
    assert(vt_create(-1, 4) == NULL);
    assert(vt_create(10, -1) == NULL);
    assert(vt_create_pixels(10, 4, 0, 16) == NULL);
    assert(vt_create_pixels(10, 4, 2147483647, 16) == NULL);
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    assert(!vt_resize(vt, 0, 4));
    assert(!vt_resize(vt, 10, 0));
    assert(!vt_resize(vt, -1, 4));
    assert(!vt_resize(vt, 10, -1));
    assert(!vt_resize_pixels(vt, 10, 4, 8, 0));
    assert(!vt_resize_pixels(vt, 10, 4, 8, 2147483647));
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    assert(frame[0] == 10 && frame[1] == 4);
    free(frame);
    vt_destroy(vt);
}

static void feed_bytes(GhosttyVt *vt, const void *data, size_t len) {
    assert(vt_feed(vt, data, len));
}

static void feed_fixture(GhosttyVt *vt, const char *name) {
    char path[1024];
    int written = snprintf(path, sizeof(path), "%s/%s", VT_KITTY_FIXTURE_DIR, name);
    assert(written > 0 && (size_t)written < sizeof(path));
    FILE *file = fopen(path, "rb");
    assert(file != NULL);
    uint8_t data[65536];
    size_t len = fread(data, 1, sizeof(data), file);
    assert(!ferror(file) && len > 0 && len < sizeof(data));
    fclose(file);
    feed_bytes(vt, data, len);
}

static const char PNG_1X1_BASE64[] =
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4z8DwHwAFAAH/VscvDQAAAABJRU5ErkJggg==";

static void png_set_dimensions(uint8_t header[33], uint32_t width, uint32_t height) {
    header[16] = (uint8_t)(width >> 24);
    header[17] = (uint8_t)(width >> 16);
    header[18] = (uint8_t)(width >> 8);
    header[19] = (uint8_t)width;
    header[20] = (uint8_t)(height >> 24);
    header[21] = (uint8_t)(height >> 16);
    header[22] = (uint8_t)(height >> 8);
    header[23] = (uint8_t)height;
}

static void test_kitty_png_header_validation(void) {
    uint8_t header[33] = {
        0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a,
        0, 0, 0, 13, 'I', 'H', 'D', 'R',
        0, 0, 0, 1, 0, 0, 0, 1,
        8, 6, 0, 0, 0,
        0, 0, 0, 0,
    };
    uint32_t width = 0, height = 0;
    assert(vt_png_validate(header, sizeof(header), &width, &height));
    assert(width == 1 && height == 1);
    assert(!vt_png_validate(NULL, sizeof(header), &width, &height));
    assert(!vt_png_validate(header, 0, &width, &height));
    assert(!vt_png_validate(header, 32, &width, &height));
    assert(!vt_png_validate(header, sizeof(header), NULL, &height));
    assert(!vt_png_validate(header, VT_KITTY_MAX_ENCODED_PNG_BYTES + 1, &width, &height));

    uint8_t bad[33];
    memcpy(bad, header, sizeof(bad));
    bad[0] = 0;
    assert(!vt_png_validate(bad, sizeof(bad), &width, &height));
    memcpy(bad, header, sizeof(bad));
    bad[11] = 12;
    assert(!vt_png_validate(bad, sizeof(bad), &width, &height));
    memcpy(bad, header, sizeof(bad));
    bad[12] = 'J';
    assert(!vt_png_validate(bad, sizeof(bad), &width, &height));

    png_set_dimensions(header, 0, 1);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
    png_set_dimensions(header, 1, 0);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
    png_set_dimensions(header, VT_KITTY_MAX_DIMENSION + 1, 1);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
    png_set_dimensions(header, 1, VT_KITTY_MAX_DIMENSION + 1);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
    png_set_dimensions(header, VT_KITTY_MAX_DIMENSION, 512);
    assert(vt_png_validate(header, sizeof(header), &width, &height));
    assert(width == 4096 && height == 512);
    png_set_dimensions(header, 4096, 513);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
    png_set_dimensions(header, UINT32_MAX, UINT32_MAX);
    assert(!vt_png_validate(header, sizeof(header), &width, &height));
}

enum { PNG_STUB_OK = 0, PNG_STUB_FAIL, PNG_STUB_OOM, PNG_STUB_BAD_LENGTH };

typedef struct {
    int calls;
    int mode;
    size_t encoded_length;
    bool saw_png_signature;
    bool saw_oom;
} PngStub;

static bool stub_decode_png(void *userdata, const GhosttyAllocator *allocator,
                            const uint8_t *data, size_t data_len,
                            GhosttySysImage *out) {
    PngStub *stub = userdata;
    if (!stub || !allocator || !data || !out) return false;
    stub->calls++;
    stub->encoded_length = data_len;
    static const uint8_t signature[8] = {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    stub->saw_png_signature = data_len >= sizeof(signature) &&
                              memcmp(data, signature, sizeof(signature)) == 0;
    uint32_t width = 0, height = 0;
    if (!vt_png_validate(data, data_len, &width, &height)) return false;
    if (stub->mode == PNG_STUB_FAIL) return false;
    if (stub->mode == PNG_STUB_OOM) {
        size_t request = 64u * 1024u * 1024u;
        uint8_t *pixels = ghostty_alloc(allocator, request);
        stub->saw_oom = pixels == NULL;
        if (pixels) ghostty_free(allocator, pixels, request);
        return false;
    }
    if (stub->mode == PNG_STUB_BAD_LENGTH) {
        uint8_t *pixels = ghostty_alloc(allocator, 4);
        if (!pixels) return false;
        memset(pixels, 0, 4);
        out->width = 2;
        out->height = 2;
        out->data = pixels;
        out->data_len = 4;
        return true;
    }
    if (width != 1 || height != 1) return false;
    uint8_t *pixels = ghostty_alloc(allocator, 4);
    if (!pixels) return false;
    pixels[0] = 0;
    pixels[1] = 255;
    pixels[2] = 0;
    pixels[3] = 255;
    out->width = width;
    out->height = height;
    out->data = pixels;
    out->data_len = 4;
    return true;
}

static void expect_png_error_reply(GhosttyVt *vt) {
    uint8_t reply[VT_REPLY_LIMIT];
    size_t length = vt_drain(vt, reply);
    assert(length >= 4 && reply[0] == 0x1b && reply[1] == '_' && reply[2] == 'G');
}

static void feed_png_image(GhosttyVt *vt, int image_id, int quiet) {
    char sequence[256];
    int written = snprintf(sequence, sizeof(sequence),
                           "\033_Ga=T,f=100,i=%d,q=%d;%s\033\\",
                           image_id, quiet, PNG_1X1_BASE64);
    assert(written > 0 && (size_t)written < sizeof(sequence));
    feed_bytes(vt, sequence, (size_t)written);
}

static void test_kitty_png_decoder_paths(void) {
    VtGraphicsFrame frame;
    VtImagePixels pixels;
    PngStub stub;
    memset(&stub, 0, sizeof(stub));

    // PNG is rejected when no decoder is registered.
    assert(ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, NULL) == GHOSTTY_SUCCESS);
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed_fixture(vt, "kitty_png_1x1.apc");
    expect_png_error_reply(vt);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);

    // Register a stub before creating terminals, mirroring startup registration.
    assert(ghostty_sys_set(GHOSTTY_SYS_OPT_USERDATA, &stub) == GHOSTTY_SUCCESS);
    assert(ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG,
                           (const void *)stub_decode_png) == GHOSTTY_SUCCESS);
    vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);

    feed_fixture(vt, "kitty_png_1x1.apc");
    assert(stub.calls == 1 && stub.saw_png_signature);
    assert(stub.encoded_length == 70);
    assert(vt_reply_count(vt) == 0);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 9);
    assert(frame.placements[0].source_width == 1 && frame.placements[0].source_height == 1);
    uint64_t generation = frame.placements[0].image_generation;
    vt_graphics_frame_free(&frame);
    assert(vt_graphics_fetch_image(vt, 9, generation, 0, &pixels));
    assert(pixels.width == 1 && pixels.height == 1 && pixels.length == 4);
    assert(pixels.format == GHOSTTY_KITTY_IMAGE_FORMAT_RGBA);
    assert(memcmp(pixels.pixels, (uint8_t[]){0, 255, 0, 255}, 4) == 0);
    vt_graphics_pixels_free(&pixels);

    // Chunked and zlib-compressed PNG share the same callback path.
    feed_fixture(vt, "kitty_png_1x1_zlib.apc");
    feed_fixture(vt, "kitty_png_1x1_chunked.apc");
    assert(stub.calls == 3);
    assert(vt_reply_count(vt) == 0);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 3);
    bool saw10 = false, saw11 = false;
    for (size_t i = 0; i < frame.placement_count; i++) {
        if (frame.placements[i].image_id == 10) saw10 = true;
        if (frame.placements[i].image_id == 11) saw11 = true;
    }
    assert(saw10 && saw11);
    vt_graphics_frame_free(&frame);

    // Malformed input is rejected before the callback.
    int calls = stub.calls;
    feed(vt, "\033_Ga=T,f=100,i=12,q=1;AAAA\033\\");
    expect_png_error_reply(vt);
    assert(stub.calls == calls);

    // Oversized IHDR passes Ghostty's header precheck but fails our caps.
    feed_fixture(vt, "kitty_png_oversized_header.apc");
    expect_png_error_reply(vt);
    assert(stub.calls == calls + 1);

    // A zlib bomb is rejected by the decompression limit before PNG decoding.
    calls = stub.calls;
    feed_fixture(vt, "kitty_png_zlib_bomb.apc");
    expect_png_error_reply(vt);
    assert(stub.calls == calls);

    // Decoder failure, allocator OOM, and a wrong returned length all reject.
    stub.mode = PNG_STUB_FAIL;
    feed_png_image(vt, 15, 1);
    expect_png_error_reply(vt);
    stub.mode = PNG_STUB_OOM;
    feed_png_image(vt, 16, 1);
    expect_png_error_reply(vt);
    assert(stub.saw_oom);
    stub.mode = PNG_STUB_BAD_LENGTH;
    feed_png_image(vt, 17, 1);
    expect_png_error_reply(vt);
    stub.mode = PNG_STUB_OK;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 3);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);

    // Clearing the decoder restores PNG rejection without affecting direct RGB.
    assert(ghostty_sys_set(GHOSTTY_SYS_OPT_DECODE_PNG, NULL) == GHOSTTY_SUCCESS);
    assert(ghostty_sys_set(GHOSTTY_SYS_OPT_USERDATA, NULL) == GHOSTTY_SUCCESS);
    vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed(vt, "\033_Ga=T,f=24,i=1,s=1,v=1,q=2;/wAA\033\\");
    feed_fixture(vt, "kitty_png_1x1.apc");
    expect_png_error_reply(vt);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 1);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_direct_and_fetch(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed_fixture(vt, "kitty_rgb_2x2.apc");

    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    assert(frame.placements_generation != 0 && frame.storage_generation != 0);
    assert(frame.next_animation_ms == -1);

    VtImagePlacement *p = &frame.placements[0];
    assert(p->protocol == GHOSTTY_IMAGE_PROTOCOL_KITTY);
    assert(p->image_id == 1 && p->kitty_placement_id == 7);
    assert(p->kitty_kind == GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_FIXED);
    assert(p->layer == GHOSTTY_IMAGE_LAYER_ABOVE_TEXT && p->z == 5);
    assert(p->grid_cols == 2 && p->grid_rows == 1);
    assert(p->pixel_width == 16 && p->pixel_height == 16);
    assert(p->source_x == 0 && p->source_y == 0 && p->source_width == 2 && p->source_height == 2);
    uint64_t generation = p->image_generation;
    assert(generation != 0);

    const uint8_t expected_rgb[] = {255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255};
    VtImagePixels pixels;
    assert(vt_graphics_fetch_image(vt, 1, generation, 0, &pixels));
    assert(pixels.width == 2 && pixels.height == 2 && pixels.length == sizeof(expected_rgb));
    assert(pixels.format == GHOSTTY_KITTY_IMAGE_FORMAT_RGB);
    assert(pixels.generation == generation);
    assert(memcmp(pixels.pixels, expected_rgb, sizeof(expected_rgb)) == 0);
    vt_graphics_pixels_free(&pixels);
    assert(vt_graphics_fetch_image(vt, 1, generation, sizeof(expected_rgb), &pixels));
    vt_graphics_pixels_free(&pixels);
    assert(!vt_graphics_fetch_image(vt, 1, generation + 1, 0, &pixels));
    assert(!vt_graphics_fetch_image(vt, 1, generation, sizeof(expected_rgb) - 1, &pixels));
    assert(!vt_graphics_fetch_image(vt, 2, generation, 0, &pixels));

    uint64_t placements_generation = frame.placements_generation;
    vt_graphics_frame_free(&frame);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements_generation == placements_generation);
    vt_graphics_frame_free(&frame);

    feed(vt, "\033_Ga=d,d=I,i=1,q=2\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0 && frame.placements_generation != placements_generation);
    vt_graphics_frame_free(&frame);
    assert(!vt_graphics_fetch_image(vt, 1, generation, 0, &pixels));

    // Replacement under the same ID changes the generation.
    feed(vt, "\033_Ga=T,f=32,i=4,s=1,v=1,q=2;/wAA/w==\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 4);
    uint64_t replacement_generation = frame.placements[0].image_generation;
    assert(vt_graphics_fetch_image(vt, 4, replacement_generation, 0, &pixels));
    assert(pixels.format == GHOSTTY_KITTY_IMAGE_FORMAT_RGBA && pixels.length == 4);
    assert(memcmp(pixels.pixels, (uint8_t[]){255, 0, 0, 255}, 4) == 0);
    vt_graphics_pixels_free(&pixels);
    vt_graphics_frame_free(&frame);

    feed(vt, "\033_Ga=T,f=32,i=4,s=1,v=1,q=2;AAD//w==\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    uint64_t replaced = frame.placements[0].image_generation;
    assert(replaced != replacement_generation);
    assert(vt_graphics_fetch_image(vt, 4, replaced, 0, &pixels));
    assert(memcmp(pixels.pixels, (uint8_t[]){0, 0, 255, 255}, 4) == 0);
    vt_graphics_pixels_free(&pixels);
    vt_graphics_frame_free(&frame);

    feed(vt, "\033_Ga=d,d=A,q=2\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);
    assert(!vt_graphics_fetch_image(vt, 4, replaced, 0, &pixels));
    vt_destroy(vt);
}

static void test_kitty_storage_formats_and_caps(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed_fixture(vt, "kitty_rgb_2x2_zlib.apc");
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 2);
    VtImagePixels pixels;
    assert(vt_graphics_fetch_image(vt, 2, frame.placements[0].image_generation, 0, &pixels));
    const uint8_t expected_rgb[] = {255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255};
    assert(pixels.length == sizeof(expected_rgb));
    assert(memcmp(pixels.pixels, expected_rgb, sizeof(expected_rgb)) == 0);
    vt_graphics_pixels_free(&pixels);
    vt_graphics_frame_free(&frame);

    // Chunked direct RGBA.
    feed(vt, "\033_Ga=T,f=32,i=4,s=1,v=1,m=1,q=2;/wAA\033\\");
    feed(vt, "\033_Gm=0,i=4,q=2;/w==\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 2);
    size_t found = 0;
    for (size_t i = 0; i < frame.placement_count; i++) {
        if (frame.placements[i].image_id != 4) continue;
        found++;
        assert(vt_graphics_fetch_image(vt, 4, frame.placements[i].image_generation, 0, &pixels));
        assert(pixels.format == GHOSTTY_KITTY_IMAGE_FORMAT_RGBA && pixels.length == 4);
        assert(memcmp(pixels.pixels, (uint8_t[]){255, 0, 0, 255}, 4) == 0);
        vt_graphics_pixels_free(&pixels);
    }
    assert(found == 1);
    vt_graphics_frame_free(&frame);

    // PNG is disabled by default: the image is rejected with an error reply.
    feed_fixture(vt, "kitty_png_1x1.apc");
    assert(vt_reply_count(vt) > 0);
    uint8_t reply[VT_REPLY_LIMIT];
    size_t reply_len = vt_drain(vt, reply);
    assert(reply_len >= 4 && reply[0] == 0x1b && reply[1] == '_' && reply[2] == 'G');
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 2);
    for (size_t i = 0; i < frame.placement_count; i++)
        assert(frame.placements[i].image_id != 9);
    vt_graphics_frame_free(&frame);

    // A 4097 pixel wide direct image is stored but rejected by the read cap.
    char wide[16384 + 64];
    int prefix = snprintf(wide, sizeof(wide), "\033_Ga=T,f=24,i=10,s=4097,v=1,q=2;");
    assert(prefix > 0);
    memset(wide + prefix, 'A', 4097u * 4u);
    memcpy(wide + prefix + 4097u * 4u, "\033\\", 2);
    size_t wide_len = (size_t)prefix + 4097u * 4u + 2;
    feed_bytes(vt, wide, wide_len);
    assert(vt_graphics_prepare(vt, 0, &frame));
    bool saw_wide = false;
    for (size_t i = 0; i < frame.placement_count; i++) {
        if (frame.placements[i].image_id != 10) continue;
        saw_wide = true;
        assert(!vt_graphics_fetch_image(vt, 10, frame.placements[i].image_generation, 0, &pixels));
    }
    assert(saw_wide);
    vt_graphics_frame_free(&frame);

    // Oversized APC is discarded; the stored images stay intact.
    size_t apc_len = (size_t)prefix + 70000u + 2;
    char *huge = malloc(apc_len);
    assert(huge != NULL);
    memcpy(huge, wide, (size_t)prefix);
    memset(huge + prefix, 'A', 70000u);
    memcpy(huge + prefix + 70000u, "\033\\", 2);
    feed_bytes(vt, huge, apc_len);
    free(huge);
    feed(vt, "\033_Ga=T,f=24,i=11,s=1,v=1,q=2;/wAA\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    bool saw_recovered = false;
    for (size_t i = 0; i < frame.placement_count; i++) {
        assert(frame.placements[i].image_id == 2 || frame.placements[i].image_id == 4 ||
               frame.placements[i].image_id == 10 || frame.placements[i].image_id == 11);
        if (frame.placements[i].image_id != 11) continue;
        saw_recovered = true;
        assert(vt_graphics_fetch_image(vt, 11, frame.placements[i].image_generation, 0, &pixels));
        assert(pixels.length == 3);
        vt_graphics_pixels_free(&pixels);
    }
    assert(saw_recovered);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);

    // Chunked loading is capped by the per-screen storage limit. Each 45 KiB
    // chunk is valid, but the load never completes: pending data is abandoned
    // cleanly once it would pass the 8 MiB limit, and the parser recovers.
    vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    size_t raw = 44 * 1024;
    size_t b64 = ((raw + 2) / 3) * 4;
    char *chunk = malloc(b64 + 128);
    assert(chunk != NULL);
    int chunk_prefix = snprintf(chunk, 128,
                                "\033_Ga=T,f=32,i=50,s=1024,v=11,m=1,q=2;");
    assert(chunk_prefix > 0);
    memset(chunk + chunk_prefix, 'A', b64);
    memcpy(chunk + chunk_prefix + b64, "\033\\", 2);
    for (int i = 0; i < 190; i++)
        feed_bytes(vt, chunk, (size_t)chunk_prefix + b64 + 2);
    free(chunk);
    assert(vt->budget.used <= VT_KITTY_ALLOC_LIMIT);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);
    assert(!vt_graphics_fetch_image(vt, 50, 1, 0, &pixels));
    feed(vt, "\033_Ga=d,d=A,q=2\033\\");
    feed(vt, "\033_Ga=T,f=24,i=51,s=1,v=1,q=2;/wAA\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 51);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_allocator_budget(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    assert(vt->budget.used > 0 && vt->budget.used <= VT_KITTY_ALLOC_LIMIT);
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    vt_graphics_frame_free(&frame);
    feed(vt, "\033_Ga=T,f=24,i=1,s=1,v=1,q=2;/wAA\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    uint64_t generation = frame.placements[0].image_generation;
    vt_graphics_frame_free(&frame);

    // With no budget headroom, allocations fail cleanly and the previous
    // terminal state remains usable.
    size_t limit = vt->budget.limit;
    size_t used = vt->budget.used;
    vt->budget.limit = used;
    feed(vt, "\033_Ga=T,f=32,i=2,s=1,v=1,q=2;AAD//w==\033\\");
    assert(vt->budget.used <= used);
    assert(!vt_reset(vt));
    assert(vt->budget.used <= used);
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    VtImagePixels pixels;
    assert(vt_graphics_fetch_image(vt, 1, generation, 0, &pixels));
    vt_graphics_pixels_free(&pixels);
    vt_graphics_frame_free(&frame);

    vt->budget.limit = limit;
    feed(vt, "\033_Ga=T,f=32,i=2,s=1,v=1,q=2;AAD//w==\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 2);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_media_and_queries(void) {
    GhosttyVt *vt = vt_create_pixels(10, 4, 8, 16);
    assert(vt != NULL);
    feed(vt, "\033_Ga=T,f=24,i=1,s=1,v=1,q=0;/wAA\033\\");
    expect_reply(vt, "\033_Gi=1;OK\033\\");
    feed(vt, "\033_Ga=q,f=24,i=1,s=1,v=1,q=0;/wAA\033\\");
    expect_reply(vt, "\033_Gi=1;OK\033\\");
    feed(vt, "\033_Ga=T,f=24,i=2,s=1,v=1,q=1,t=f;/etc/passwd\033\\");
    expect_reply(vt, "\033_Gi=2;EINVAL: unsupported medium\033\\");
    feed(vt, "\033_Ga=T,f=24,i=3,s=1,v=1,q=1,t=s;/nonexistent\033\\");
    expect_reply(vt, "\033_Gi=3;EINVAL: unsupported medium\033\\");
    feed(vt, "\033_Ga=T,f=24,i=4,s=1,v=1,q=1,t=t;/tmp/nonexistent\033\\");
    expect_reply(vt, "\033_Gi=4;EINVAL: unsupported medium\033\\");
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 1);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_geometry_validation(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    VtGraphicsFrame frame;
    feed(vt, "\033_Ga=T,f=24,i=1,s=2,v=2,c=4294967295,r=4294967295,q=2;/wAAAP8AAAD/////\033\\");
    assert(!vt_graphics_prepare(vt, 0, &frame));
    feed(vt, "\033_Ga=d,d=I,i=1,q=2\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);

    // A saturated row count is also rejected rather than truncated.
    feed(vt, "\033_Ga=T,f=24,i=2,s=1,v=1,c=1,r=4294967295,q=2;/wAA\033\\");
    assert(!vt_graphics_prepare(vt, 0, &frame));
    feed(vt, "\033_Ga=d,d=I,i=2,q=2\033\\");
    feed(vt, "\033_Ga=T,f=24,i=3,s=1,v=1,q=2;/wAA\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 3);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_placement_cap(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    char sequence[128];
    VtGraphicsFrame frame;
    for (int i = 1; i <= 2048; i++) {
        int n = snprintf(sequence, sizeof(sequence),
                         "\033[1;1H\033_Ga=T,f=32,i=%d,s=1,v=1,q=2;/wAA/w==\033\\", i);
        assert(n > 0 && (size_t)n < sizeof(sequence));
        feed_bytes(vt, sequence, (size_t)n);
    }
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 2048);
    vt_graphics_frame_free(&frame);

    int n = snprintf(sequence, sizeof(sequence),
                     "\033[1;1H\033_Ga=T,f=32,i=2049,s=1,v=1,q=2;/wAA/w==\033\\");
    assert(n > 0 && (size_t)n < sizeof(sequence));
    feed_bytes(vt, sequence, (size_t)n);
    assert(!vt_graphics_prepare(vt, 0, &frame));
    feed(vt, "\033_Ga=d,d=I,i=1,q=2\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 2048);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_storage_eviction(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed_fixture(vt, "kitty_rgba_1200x1200_zlib.apc");
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 20);
    VtImagePlacement first = frame.placements[0];
    vt_graphics_frame_free(&frame);
    VtImagePixels pixels;
    assert(vt_graphics_fetch_image(vt, 20, first.image_generation, 0, &pixels));
    assert(pixels.width == 1200 && pixels.height == 1200);
    assert(pixels.length == 1200u * 1200u * 4u);
    assert(pixels.pixels[0] == 0 && pixels.pixels[pixels.length - 1] == 0);
    vt_graphics_pixels_free(&pixels);

    feed_fixture(vt, "kitty_rgba_1200x1200_zlib_2.apc");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 21);
    VtImagePlacement second = frame.placements[0];
    vt_graphics_frame_free(&frame);
    assert(!vt_graphics_fetch_image(vt, 20, first.image_generation, 0, &pixels));
    assert(vt_graphics_fetch_image(vt, 21, second.image_generation, 0, &pixels));
    assert(pixels.length == 1200u * 1200u * 4u);
    vt_graphics_pixels_free(&pixels);
    vt_destroy(vt);
}

static void test_kitty_screens_scroll_resize_and_reset(void) {
    GhosttyVt *vt = vt_create_pixels(10, 4, 8, 16);
    assert(vt != NULL);
    feed(vt, "\033[2;1H");
    feed(vt, "\033_Ga=T,f=24,i=1,s=2,v=2,c=1,r=2,q=2;/wAAAP8AAAD/////\033\\");
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    assert(frame.placements[0].viewport_col == 0 && frame.placements[0].viewport_row == 1);
    uint64_t generation = frame.placements[0].image_generation;
    vt_graphics_frame_free(&frame);

    // Two scrolls move the two-row placement to viewport row -1.
    feed(vt, "\033[4;1H\n\n");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].viewport_row == -1);
    vt_graphics_frame_free(&frame);

    // Native viewport scrolling changes placement rows without touching storage.
    assert(vt_scroll_viewport(vt, -1));
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].viewport_row == 0);
    assert(frame.placements[0].image_generation == generation);
    vt_graphics_frame_free(&frame);

    // Cell metric resize updates placement pixel dimensions.
    assert(vt_resize_pixels(vt, 10, 4, 10, 20));
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1);
    assert(frame.placements[0].pixel_width == 10 && frame.placements[0].pixel_height == 40);
    vt_graphics_frame_free(&frame);

    // Alternate screen has its own storage and does not see the primary image.
    feed(vt, "\033[?1049h");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);
    VtImagePixels pixels;
    assert(!vt_graphics_fetch_image(vt, 1, generation, 0, &pixels));
    feed(vt, "\033_Ga=T,f=32,i=2,s=1,v=1,q=2;AP8A/w==\033\\");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 2);
    vt_graphics_frame_free(&frame);
    feed(vt, "\033[?1049l");
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.placements[0].image_id == 1);
    vt_graphics_frame_free(&frame);

    // Explicit reset clears storage and cached render state.
    assert(vt_reset(vt));
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 0);
    vt_graphics_frame_free(&frame);
    assert(!vt_graphics_fetch_image(vt, 1, generation, 0, &pixels));
    vt_destroy(vt);
}

static void test_kitty_animation(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    feed(vt, "\033_Ga=T,f=32,i=3,s=1,v=1,q=2;/wAA/w==\033\\");
    feed(vt, "\033_Ga=f,f=32,i=3,s=1,v=1,z=40,q=2;AAD//w==\033\\");
    feed(vt, "\033_Ga=a,i=3,r=1,z=30,q=2\033\\");
    feed(vt, "\033_Ga=a,i=3,s=3,q=2\033\\");

    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 1 && frame.next_animation_ms == 30);
    uint64_t generation = frame.placements[0].image_generation;
    vt_graphics_frame_free(&frame);

    assert(vt_graphics_prepare(vt, 30, &frame));
    assert(frame.placement_count == 1 && frame.next_animation_ms == 70);
    assert(frame.placements[0].image_generation != generation);
    uint64_t next_generation = frame.placements[0].image_generation;
    vt_graphics_frame_free(&frame);

    VtImagePixels pixels;
    assert(vt_graphics_fetch_image(vt, 3, next_generation, 0, &pixels));
    assert(pixels.length == 4);
    assert(memcmp(pixels.pixels, (uint8_t[]){0, 0, 255, 255}, 4) == 0);
    vt_graphics_pixels_free(&pixels);

    feed(vt, "\033_Ga=a,i=3,s=1,q=2\033\\");
    assert(vt_graphics_prepare(vt, 70, &frame));
    assert(frame.next_animation_ms == -1);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_kitty_placements_kinds(void) {
    GhosttyVt *vt = vt_create_pixels(20, 10, 8, 16);
    assert(vt != NULL);
    // Fixed placement p=7, then a relative placement whose parent is p=7 of image 1.
    feed(vt, "\033_Ga=T,f=32,i=1,s=1,v=1,p=7,c=1,r=1,q=2;/wAA/w==\033\\");
    feed(vt, "\033_Ga=t,f=32,i=2,s=1,v=1,q=2;AAD//w==\033\\");
    feed(vt, "\033_Ga=p,i=2,p=8,P=1,Q=7,c=1,r=1,q=2\033\\");
    feed(vt, "\033_Ga=p,i=2,p=9,P=2,Q=8,c=1,r=1,q=2\033\\");
    VtGraphicsFrame frame;
    assert(vt_graphics_prepare(vt, 0, &frame));
    assert(frame.placement_count == 3);
    bool saw_fixed = false, saw_relative = false, saw_chain = false;
    for (size_t i = 0; i < frame.placement_count; i++) {
        VtImagePlacement *p = &frame.placements[i];
        if (p->image_id == 1 && p->kitty_placement_id == 7 &&
            p->kitty_kind == GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_FIXED)
            saw_fixed = true;
        if (p->image_id == 2 && p->kitty_placement_id == 8 &&
            p->kitty_kind == GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_RELATIVE)
            saw_relative = true;
        if (p->image_id == 2 && p->kitty_placement_id == 9 &&
            p->kitty_kind == GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_RELATIVE)
            saw_chain = true;
    }
    assert(saw_fixed && saw_relative && saw_chain);
    vt_graphics_frame_free(&frame);

    // Virtual placement with placeholder cells in the next row.
    feed(vt, "\033_Ga=T,U=1,f=32,i=3,s=1,v=1,c=2,r=1,q=2;AP8A/w==\033\\");
    feed(vt, "\r\n\033[38;5;3m\xf4\x8e\xbb\xae\xcc\x85\xcc\x85\xf4\x8e\xbb\xae\xcc\x85\xcc\x8d\033[39m");
    assert(vt_graphics_prepare(vt, 0, &frame));
    bool saw_virtual = false;
    for (size_t i = 0; i < frame.placement_count; i++) {
        VtImagePlacement *p = &frame.placements[i];
        if (p->image_id == 3 && p->kitty_kind == GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_VIRTUAL)
            saw_virtual = true;
    }
    assert(saw_virtual);
    vt_graphics_frame_free(&frame);
    vt_destroy(vt);
}

static void test_viewport_state_modes_and_events(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    VtState state;
    assert(vt_get_state(vt, &state));
    assert(state.columns == 10 && state.rows == 4);
    assert(state.history_rows == 0 && state.viewport_top_row == 0);
    assert(state.cursor_col == 0 && state.cursor_row == 0);
    assert(state.cursor_style == VT_CURSOR_STYLE_BLOCK);
    assert((state.flags & VT_STATE_CURSOR_VISIBLE) != 0);
    assert((state.flags & VT_STATE_VIEWPORT_ACTIVE) != 0);
    assert((state.flags & (VT_STATE_ALTERNATE_SCREEN | VT_STATE_REVERSE_VIDEO |
                           VT_STATE_MOUSE_TRACKING | VT_STATE_CURSOR_KEYS_APP |
                           VT_STATE_KEYPAD_APP | VT_STATE_BRACKETED_PASTE |
                           VT_STATE_CURSOR_BLINKING)) == 0);
    assert(vt_take_events(vt) == 0);

    feed(vt, "\033[?1049h\033[?5h\033[?1000h\033[?1h\033[?66h\033[?2004h\033[?12h\033[3;4H\033[3 q");
    assert(vt_get_state(vt, &state));
    assert((state.flags & VT_STATE_ALTERNATE_SCREEN) != 0);
    assert((state.flags & VT_STATE_REVERSE_VIDEO) != 0);
    assert((state.flags & VT_STATE_MOUSE_TRACKING) != 0);
    assert((state.flags & VT_STATE_CURSOR_KEYS_APP) != 0);
    assert((state.flags & VT_STATE_KEYPAD_APP) != 0);
    assert((state.flags & VT_STATE_BRACKETED_PASTE) != 0);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) != 0);
    assert(state.cursor_col == 3 && state.cursor_row == 2);
    assert(state.cursor_style == VT_CURSOR_STYLE_UNDERLINE);
    assert(vt_take_events(vt) & VT_EVENT_CURSOR);

    feed(vt, "\033[6 q");
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BAR);
    feed(vt, "\033[?25l");
    assert(vt_get_state(vt, &state));
    assert((state.flags & VT_STATE_CURSOR_VISIBLE) == 0);
    assert(vt_take_events(vt) & VT_EVENT_CURSOR);
    feed(vt, "\033[?25h");
    assert(vt_take_events(vt) & VT_EVENT_CURSOR);

    feed(vt, "\a");
    assert((vt_take_events(vt) & VT_EVENT_BELL) != 0);
    assert(vt_take_events(vt) == 0);

    assert(vt_set_color(vt, VT_COLOR_FOREGROUND, 0xff112233));
    assert(vt_get_state(vt, &state));
    assert(state.foreground == (int32_t)0xff112233u);
    assert((state.flags & VT_STATE_FOREGROUND_SET) != 0);
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);
    assert(vt_reset_color(vt, VT_COLOR_FOREGROUND));
    assert(vt_get_state(vt, &state));
    assert(state.foreground == -1);
    assert((state.flags & VT_STATE_FOREGROUND_SET) == 0);
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);

    // Explicit reset reports color and cursor state changes.
    feed(vt, "\033[?25l\033[6 q\033[?12h\033]4;1;#010203\033\\");
    uint32_t changed = vt_take_events(vt);
    assert((changed & VT_EVENT_CURSOR) != 0);
    assert((changed & VT_EVENT_COLORS) != 0);
    assert(vt_reset(vt));
    changed = vt_take_events(vt);
    assert((changed & VT_EVENT_CURSOR) != 0);
    assert((changed & VT_EVENT_COLORS) != 0);
    assert(vt_take_events(vt) == 0);
    vt_destroy(vt);
}

static void test_scrollback_and_viewport_scroll(void) {
    GhosttyVt *vt = vt_create(10, 3);
    assert(vt != NULL);
    char line[32];
    for (int i = 0; i < 8; i++) {
        int length = snprintf(line, sizeof(line), "L%d\r\n", i);
        assert(vt_feed(vt, (const uint8_t *)line, (size_t)length));
    }
    VtState state;
    assert(vt_get_state(vt, &state));
    assert(state.history_rows > 0);
    assert(state.viewport_top_row == 0);
    assert((state.flags & VT_STATE_VIEWPORT_ACTIVE) != 0);
    assert(vt_scroll_counter(vt) > 0);
    vt_clear_scroll_counter(vt);
    assert(vt_scroll_counter(vt) == 0);
    assert(vt_get_state(vt, &state));
    assert(state.scroll_counter == 0);

    assert(vt_scroll_viewport(vt, -1));
    assert(vt_get_state(vt, &state));
    assert(state.viewport_top_row == -1);
    assert((state.flags & VT_STATE_VIEWPORT_ACTIVE) == 0);
    assert(vt_set_viewport_row(vt, 0));
    assert(vt_get_state(vt, &state));
    assert(state.viewport_top_row == -state.history_rows);
    assert(vt_set_viewport_row(vt, (uint32_t)state.history_rows));
    assert(vt_get_state(vt, &state));
    assert(state.viewport_top_row == 0);
    assert((state.flags & VT_STATE_VIEWPORT_ACTIVE) != 0);

    // The oldest history row is addressable with a negative external row.
    size_t count;
    int32_t *row = vt_copy_row(vt, -state.history_rows, &count);
    assert(row != NULL && count >= (size_t)VT_ROW_HEADER);
    assert(row[0] == -state.history_rows && row[1] == 10);
    free(row);

    // Scrollback stays under the configured line limit even with a long run.
    size_t batch = 4096;
    uint8_t *newlines = malloc(batch);
    assert(newlines != NULL);
    memset(newlines, '\n', batch);
    for (int i = 0; i < 5; i++) assert(vt_feed(vt, newlines, batch));
    free(newlines);
    assert(vt_get_state(vt, &state));
    assert(state.history_rows >= 2000);
    assert(state.history_rows <= 6000);
    vt_destroy(vt);
}

static void test_row_copy_utf16_styles_and_history(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    feed(vt, "\033[1;1H\xe4\xb8\xad");            // Wide CJK at column 0.
    feed(vt, "\033[1;3HA\xcc\x81");              // Combining acute at column 2.
    feed(vt, "\033[1;5H\033[1;2;3;4;5;7;8;9;38;5;123;48;2;12;34;56mZ");
    size_t count;
    int32_t *row = vt_copy_row(vt, 0, &count);
    assert(row != NULL);
    assert(row[0] == 0 && row[1] == 10);
    assert(row[2] == 0);
    size_t base = (size_t)VT_ROW_HEADER + (size_t)row[1] * VT_ROW_CELL;
    assert(row[3] > 0);
    assert(row[4] == (int32_t)(base + (size_t)row[3]));
    assert(count == base + (size_t)row[3]);
    assert((size_t)row[4] == count);

    // Wide cell text/width followed by a spacer tail with no text.
    int32_t *wide = row + VT_ROW_HEADER;
    assert(wide[0] == 0 && wide[1] == 1 && wide[2] == 2);
    assert(row[base] == 0x4e2d);
    int32_t *spacer = row + VT_ROW_HEADER + VT_ROW_CELL;
    assert(spacer[1] == 0 && spacer[2] == 0);
    int32_t *combined = row + VT_ROW_HEADER + 2 * VT_ROW_CELL;
    assert(combined[1] == 2 && combined[2] == 1);
    assert(row[base + combined[0]] == 'A');
    assert(row[base + combined[0] + 1] == 0x0301);

    int32_t *styled = row + VT_ROW_HEADER + 4 * VT_ROW_CELL;
    assert(styled[1] == 1 && styled[2] == 1);
    assert(row[base + styled[0]] == 'Z');
    uint64_t style = ((uint64_t)(uint32_t)styled[4] << 32) | (uint32_t)styled[3];
    assert((style & 0x1ffu) == (1u | 2u | 4u | 8u | 16u | 32u | 64u | 256u));
    assert(((style >> 40) & 0x1ffu) == 123);
    assert((style & (UINT64_C(1) << 10)) != 0);
    assert(((style >> 16) & 0xffffffu) == 0x0c2238u);

    // A blank cell emits a space so the row covers every column.
    int32_t *blank = row + VT_ROW_HEADER + 3 * VT_ROW_CELL;
    assert(blank[1] == 1 && blank[2] == 1);
    assert(row[base + blank[0]] == ' ');
    free(row);

    // Soft wrap flag and wrapped active row content.
    feed(vt, "\033[2;1H0123456789X");
    row = vt_copy_row(vt, 1, &count);
    assert(row != NULL);
    assert(row[0] == 1 && row[2] == 1);
    free(row);
    row = vt_copy_row(vt, 2, &count);
    assert(row != NULL && row[0] == 2);
    assert(row[VT_ROW_HEADER + 0] == 0);
    free(row);

    // History row copy with negative external coordinate.
    feed(vt, "\033[4;1H\r\nA\r\nB\r\nC");
    VtState state;
    assert(vt_get_state(vt, &state));
    assert(state.history_rows > 0);
    row = vt_copy_row(vt, -1, &count);
    assert(row != NULL && row[0] == -1);
    free(row);

    // Invalid rows and arguments fail without returning a partial frame.
    assert(vt_copy_row(vt, -state.history_rows - 1, &count) == NULL && count == 0);
    assert(vt_copy_row(vt, state.rows, &count) == NULL && count == 0);
    assert(vt_copy_row(vt, INT32_MIN, &count) == NULL && count == 0);
    assert(vt_copy_row(NULL, 0, &count) == NULL);
    assert(vt_copy_row(vt, 0, NULL) == NULL);

    // Default grapheme clustering keeps a regional-indicator pair in one cell.
    assert(vt_reset(vt));
    feed(vt, "\033[H\xf0\x9f\x87\xba\xf0\x9f\x87\xb8");
    row = vt_copy_row(vt, 0, &count);
    assert(row != NULL);
    int32_t *flag = row + VT_ROW_HEADER;
    assert(flag[1] == 4 && flag[2] == 2);
    assert(row[base + flag[0]] == 0xd83c && row[base + flag[0] + 1] == 0xddfa &&
           row[base + flag[0] + 2] == 0xd83c && row[base + flag[0] + 3] == 0xddf8);
    free(row);
    vt_destroy(vt);
}

static void test_palette_and_mode_colors(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    int32_t original[VT_PALETTE_SIZE];
    int32_t palette[VT_PALETTE_SIZE];
    assert(vt_copy_palette(vt, original));
    memcpy(palette, original, sizeof(palette));
    palette[1] = 0xff123456;
    assert(vt_set_palette(vt, palette));
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);
    assert(vt_copy_palette(vt, palette));
    assert(palette[1] == (int32_t)0xff123456u);
    assert(vt_reset_palette(vt));
    assert(vt_copy_palette(vt, palette));
    assert(memcmp(palette, original, sizeof(palette)) == 0);
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);

    feed(vt, "\033]4;2;#010203\033\\");
    assert(vt_copy_palette(vt, palette));
    assert(palette[2] == (int32_t)0xff010203u);
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);

    VtState state;
    assert(vt_set_color(vt, VT_COLOR_BACKGROUND, 0xff010203));
    assert(vt_get_state(vt, &state));
    assert(state.background == (int32_t)0xff010203u);
    assert(vt_set_color(vt, VT_COLOR_CURSOR, 0xff102030));
    assert(vt_get_state(vt, &state));
    assert(state.cursor_color == (int32_t)0xff102030u);
    assert((vt_take_events(vt) & VT_EVENT_COLORS) != 0);
    assert(vt_reset_color(vt, VT_COLOR_BACKGROUND));
    assert(vt_get_state(vt, &state));
    assert(state.background == -1);

    // Invalid color/palette values fail without mutating.
    assert(!vt_set_palette(vt, NULL));
    assert(!vt_set_color(vt, (VtColorSlot)7, 0xff000000));
    assert(!vt_get_state(vt, NULL));
    assert(!vt_get_state(NULL, &state));
    vt_destroy(vt);
}

enum { MAX_KEY_VECTORS = 96 };

typedef struct {
    char name[64];
    unsigned kitty_flags, cursor_app, keypad_app, backarrow, alt_esc, modify_other;
    uint8_t key, action;
    uint16_t mods, consumed;
    uint8_t utf8[VT_KEY_TEXT_LIMIT];
    size_t utf8_len;
    uint32_t unshifted;
    bool composing;
    uint8_t expected[VT_KEY_OUTPUT_LIMIT];
    size_t expected_len;
} KeyVector;

static unsigned long parse_unsigned(const char *text) {
    char *end = NULL;
    errno = 0;
    unsigned long value = strtoul(text, &end, 0);
    assert(errno == 0 && end != text && *end == '\0');
    return value;
}

static uint8_t parse_action(const char *text) {
    if (strcmp(text, "PRESS") == 0) return VT_KEY_ACTION_PRESS;
    if (strcmp(text, "REPEAT") == 0) return VT_KEY_ACTION_REPEAT;
    assert(strcmp(text, "RELEASE") == 0);
    return VT_KEY_ACTION_RELEASE;
}

static uint8_t parse_key(const char *text) {
    static const struct { const char *name; uint8_t id; } keys[] = {
        {"UNIDENTIFIED", 0}, {"DIGIT_8", 14}, {"A", 19}, {"C", 21},
        {"H", 26}, {"J", 28}, {"P", 34}, {"SEMICOLON", 48},
        {"BACKSPACE", 52}, {"CONTROL_LEFT", 55}, {"ENTER", 57},
        {"SHIFT_LEFT", 60}, {"SPACE", 62}, {"TAB", 63}, {"ARROW_UP", 77},
        {"NUMPAD_1", 80}, {"NUMPAD_ENTER", 93}, {"ESCAPE", 99}, {"F1", 100},
    };
    for (size_t i = 0; i < sizeof(keys) / sizeof(keys[0]); i++)
        if (strcmp(text, keys[i].name) == 0) return keys[i].id;
    fprintf(stderr, "unknown fixture key: %s\n", text);
    abort();
}

static size_t parse_hex(const char *text, uint8_t *out, size_t capacity) {
    if (strcmp(text, "-") == 0) return 0;
    size_t length = strlen(text);
    assert(length % 2 == 0 && length / 2 <= capacity);
    for (size_t i = 0; i < length / 2; i++) {
        unsigned value = 0;
        assert(sscanf(text + i * 2, "%2x", &value) == 1);
        out[i] = (uint8_t)value;
    }
    return length / 2;
}

static size_t load_key_vectors(KeyVector *vectors) {
    char path[1024];
    int path_len = snprintf(path, sizeof(path), "%s/ghostty_key_vectors.tsv",
                            VT_KITTY_FIXTURE_DIR);
    assert(path_len > 0 && (size_t)path_len < sizeof(path));
    FILE *file = fopen(path, "r");
    assert(file != NULL);
    char line[2048];
    size_t count = 0;
    while (fgets(line, sizeof(line), file)) {
        line[strcspn(line, "\r\n")] = '\0';
        if (line[0] == '#' || line[0] == '\0') continue;
        assert(count < MAX_KEY_VECTORS);
        char *fields[15];
        char *field = line;
        for (size_t i = 0; i < 15; i++) {
            assert(field != NULL);
            fields[i] = field;
            char *tab = strchr(field, '\t');
            if (i == 14) {
                assert(tab == NULL);
            } else {
                assert(tab != NULL);
                *tab = '\0';
                field = tab + 1;
            }
        }
        KeyVector *v = &vectors[count++];
        memset(v, 0, sizeof(*v));
        int name_len = snprintf(v->name, sizeof(v->name), "%s", fields[0]);
        assert(name_len > 0 && (size_t)name_len < sizeof(v->name));
        v->kitty_flags = (unsigned)parse_unsigned(fields[1]);
        v->cursor_app = (unsigned)parse_unsigned(fields[2]);
        v->keypad_app = (unsigned)parse_unsigned(fields[3]);
        v->backarrow = (unsigned)parse_unsigned(fields[4]);
        v->alt_esc = (unsigned)parse_unsigned(fields[5]);
        v->modify_other = (unsigned)parse_unsigned(fields[6]);
        v->key = parse_key(fields[7]);
        v->action = parse_action(fields[8]);
        v->mods = (uint16_t)parse_unsigned(fields[9]);
        v->consumed = (uint16_t)parse_unsigned(fields[10]);
        v->utf8_len = parse_hex(fields[11], v->utf8, sizeof(v->utf8));
        v->unshifted = (uint32_t)parse_unsigned(fields[12]);
        v->composing = parse_unsigned(fields[13]) != 0;
        v->expected_len = parse_hex(fields[14], v->expected, sizeof(v->expected));
    }
    fclose(file);
    assert(count > 30);
    return count;
}

static void test_key_vectors_direct(void) {
    static KeyVector vectors[MAX_KEY_VECTORS];
    size_t vector_count = load_key_vectors(vectors);
    GhosttyKeyEncoder encoder = NULL;
    GhosttyKeyEvent event = NULL;
    assert(ghostty_key_encoder_new(NULL, &encoder) == GHOSTTY_SUCCESS);
    assert(ghostty_key_event_new(NULL, &event) == GHOSTTY_SUCCESS);
    for (size_t i = 0; i < vector_count; i++) {
        const KeyVector *v = &vectors[i];
        uint8_t kitty_flags = (uint8_t)v->kitty_flags;
        bool cursor = v->cursor_app != 0, keypad = v->keypad_app != 0;
        bool backarrow = v->backarrow != 0, alt_esc = v->alt_esc != 0;
        bool modify = v->modify_other != 0;
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_KITTY_FLAGS, &kitty_flags) == GHOSTTY_SUCCESS);
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_CURSOR_KEY_APPLICATION, &cursor) == GHOSTTY_SUCCESS);
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_KEYPAD_KEY_APPLICATION, &keypad) == GHOSTTY_SUCCESS);
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_BACKARROW_KEY_MODE, &backarrow) == GHOSTTY_SUCCESS);
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_ALT_ESC_PREFIX, &alt_esc) == GHOSTTY_SUCCESS);
        assert(ghostty_key_encoder_set(encoder, GHOSTTY_KEY_ENCODER_OPT_MODIFY_OTHER_KEYS_STATE_2, &modify) == GHOSTTY_SUCCESS);
        GhosttyString utf8 = { .ptr = v->utf8_len ? v->utf8 : NULL, .len = v->utf8_len };
        assert(ghostty_key_event_set_action(event, (GhosttyKeyAction)v->action) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_key(event, vt_ghostty_key(v->key)) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_mods(event, v->mods) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_consumed_mods(event, v->consumed) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_composing(event, v->composing) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_unshifted_codepoint(event, v->unshifted) == GHOSTTY_SUCCESS);
        assert(ghostty_key_event_set_utf8(event, utf8) == GHOSTTY_SUCCESS);
        uint8_t out[VT_KEY_OUTPUT_LIMIT];
        size_t written = 0;
        GhosttyResult result = ghostty_key_encoder_encode(encoder, event, out, sizeof(out), &written);
        if (result != GHOSTTY_SUCCESS || written != v->expected_len ||
            (written && memcmp(out, v->expected, written) != 0)) {
            fprintf(stderr, "key vector failed: %s (result=%d written=%zu expected=%zu)\n",
                    v->name, (int)result, written, v->expected_len);
            abort();
        }
        assert(ghostty_key_event_set_utf8(event, (GhosttyString){0}) == GHOSTTY_SUCCESS);
    }
    ghostty_key_event_free(event);
    ghostty_key_encoder_free(encoder);
}

static void apply_key_modes(GhosttyVt *vt, const KeyVector *v) {
    if (v->kitty_flags) {
        char sequence[32];
        int length = snprintf(sequence, sizeof(sequence), "\033[>%uu", v->kitty_flags);
        assert(length > 0 && (size_t)length < sizeof(sequence));
        feed(vt, sequence);
    }
    feed(vt, v->cursor_app ? "\033[?1h" : "\033[?1l");
    feed(vt, "\033[?1035l");
    feed(vt, v->keypad_app ? "\033[?66h" : "\033[?66l");
    feed(vt, v->backarrow ? "\033[?67h" : "\033[?67l");
    feed(vt, v->alt_esc ? "\033[?1036h" : "\033[?1036l");
    feed(vt, v->modify_other ? "\033[>4;2m" : "\033[>4m");
}

static void test_ime_legacy_control_keys(void) {
    static const struct { uint8_t text; uint8_t expected; } cases[] = {
        {'i', 9}, {'m', 13}, {'[', 27}, {'C', 3}, {'I', 9}, {'A', 1},
    };
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        for (unsigned alt = 0; alt < 2; alt++) {
            VtKeyInput input = {.key = 0, .action = VT_KEY_ACTION_PRESS,
                .mods = 2 | (alt ? 4 : 0) | (cases[i].text == 'I' || cases[i].text == 'A' ? 1 : 0),
                .utf8 = &cases[i].text, .utf8_len = 1,
                .unshifted_codepoint = cases[i].text};
            uint8_t *out = NULL;
            size_t len = 0;
            assert(vt_encode_key(vt, &input, &out, &len) == 0);
            assert(len == 1 + alt && out[len - 1] == cases[i].expected);
            if (alt) assert(out[0] == 27);
            free(out);
            input.action = VT_KEY_ACTION_RELEASE;
            assert(vt_encode_key(vt, &input, &out, &len) == 0 && !out && !len);
        }
    }
    static const char *unmapped[] = {"9", "é", "😀"};
    for (size_t i = 0; i < sizeof(unmapped) / sizeof(unmapped[0]); i++) {
        for (unsigned mods = 2; mods <= 7; mods++) {
            if (!(mods & 2)) continue;
            for (unsigned action = VT_KEY_ACTION_RELEASE; action <= VT_KEY_ACTION_REPEAT; action++) {
                VtKeyInput input = {.key = 0, .action = action, .mods = mods,
                    .utf8 = (const uint8_t *)unmapped[i], .utf8_len = strlen(unmapped[i])};
                uint8_t *out = NULL;
                size_t len = 0, prefix = (mods & 4) ? 1 : 0;
                assert(vt_encode_key(vt, &input, &out, &len) == 0);
                if (action == VT_KEY_ACTION_RELEASE) {
                    assert(!out && !len);
                } else {
                    assert(len == prefix + input.utf8_len);
                    if (prefix) assert(out[0] == 27);
                    assert(memcmp(out + prefix, input.utf8, input.utf8_len) == 0);
                }
                free(out);
            }
        }
    }
    vt_destroy(vt);
}

static void test_key_vectors_bridge(void) {
    test_ime_legacy_control_keys();
    static KeyVector vectors[MAX_KEY_VECTORS];
    size_t vector_count = load_key_vectors(vectors);
    for (size_t i = 0; i < vector_count; i++) {
        const KeyVector *v = &vectors[i];
        GhosttyVt *vt = vt_create(10, 4);
        assert(vt && vt_keyboard_supported(vt));
        apply_key_modes(vt, v);
        expect_reply(vt, "");
        VtKeyInput input = {
            .key = v->key,
            .action = v->action,
            .mods = v->mods,
            .consumed_mods = v->consumed,
            .utf8 = v->utf8_len ? v->utf8 : NULL,
            .utf8_len = v->utf8_len,
            .unshifted_codepoint = v->unshifted,
            .composing = v->composing,
        };
        uint8_t *out = NULL;
        size_t length = 0;
        int result = vt_encode_key(vt, &input, &out, &length);
        if (result != 0 || length != v->expected_len ||
            (length && (!out || memcmp(out, v->expected, length) != 0))) {
            fprintf(stderr, "bridge key vector failed: %s (result=%d length=%zu expected=%zu)\n",
                    v->name, result, length, v->expected_len);
            abort();
        }
        assert(length == 0 || out != NULL);
        free(out);
        vt_destroy(vt);
    }
}

static int encode_key(GhosttyVt *vt, uint8_t key, uint8_t action, uint16_t mods,
                      const char *text, uint8_t **out, size_t *length) {
    VtKeyInput input = {
        .key = key,
        .action = action,
        .mods = mods,
        .utf8 = (const uint8_t *)text,
        .utf8_len = text ? strlen(text) : 0,
    };
    *out = NULL;
    *length = 0;
    return vt_encode_key(vt, &input, out, length);
}

static void test_keyboard_modes_and_reset(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt && vt_keyboard_supported(vt));
    assert(!vt_keyboard_supported(NULL));
    uint8_t *out = NULL;
    size_t length = 0;

    assert(encode_key(vt, 21, VT_KEY_ACTION_PRESS, 4, "c", &out, &length) == 0);
    assert(length == 2 && out[0] == 0x1b && out[1] == 'c');
    free(out);
    feed(vt, "\033[?1036l");
    assert(encode_key(vt, 21, VT_KEY_ACTION_PRESS, 4, "c", &out, &length) == 0);
    assert(length == 1 && out[0] == 'c');
    free(out);
    feed(vt, "\033[?1036h");

    assert(encode_key(vt, 77, VT_KEY_ACTION_PRESS, 0, NULL, &out, &length) == 0);
    assert(length == 3 && memcmp(out, "\033[A", 3) == 0);
    free(out);
    feed(vt, "\033[?1h");
    assert(encode_key(vt, 77, VT_KEY_ACTION_PRESS, 0, NULL, &out, &length) == 0);
    assert(length == 3 && memcmp(out, "\033OA", 3) == 0);
    free(out);
    feed(vt, "\033[?1l");

    feed(vt, "\033[>1u");
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    uint8_t main_encoded[32];
    assert(length < sizeof(main_encoded));
    memcpy(main_encoded, out, length);
    size_t main_length = length;
    free(out);
    feed(vt, "\033[?1049h");
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length != main_length || memcmp(out, main_encoded, length) != 0);
    free(out);
    feed(vt, "\033[?1049l");
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length == main_length && memcmp(out, main_encoded, length) == 0);
    free(out);

    assert(vt_reset(vt));
    assert(vt_keyboard_supported(vt));
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length != main_length || memcmp(out, main_encoded, length) != 0);
    free(out);
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length == 10 && memcmp(out, "\033[27;2;13~", 10) == 0);
    free(out);
    feed(vt, "\033[>1u");
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length == main_length && memcmp(out, main_encoded, length) == 0);
    free(out);
    feed(vt, "\033[<1u");
    assert(encode_key(vt, 57, VT_KEY_ACTION_PRESS, 1, NULL, &out, &length) == 0);
    assert(length == 10 && memcmp(out, "\033[27;2;13~", 10) == 0);
    free(out);
    vt_destroy(vt);
}

static void test_keyboard_state_is_unchanged(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt && vt_keyboard_supported(vt));
    feed(vt, "A\033[6n\033]2;Title\033\\\033[>1u\033[?1h");
    size_t pending = vt_reply_count(vt);
    assert(pending == 6);
    size_t before_count;
    int32_t *before = snapshot(vt, &before_count);
    size_t title_len;
    uint8_t *title_before = vt_copy_metadata(vt, VT_METADATA_TITLE, &title_len);
    assert(title_before && title_len == 5);
    uint8_t *out = NULL;
    size_t length = 0;
    assert(encode_key(vt, 19, VT_KEY_ACTION_PRESS, 1, "A", &out, &length) == 0);
    free(out);
    assert(encode_key(vt, 77, VT_KEY_ACTION_PRESS, 0, NULL, &out, &length) == 0);
    free(out);
    assert(vt_reply_count(vt) == pending);
    size_t after_count;
    int32_t *after = snapshot(vt, &after_count);
    assert(before_count == after_count &&
           memcmp(before, after, before_count * sizeof(int32_t)) == 0);
    size_t title_after_len;
    uint8_t *title_after = vt_copy_metadata(vt, VT_METADATA_TITLE, &title_after_len);
    assert(title_after && title_after_len == title_len &&
           memcmp(title_before, title_after, title_len) == 0);
    uint8_t replies[VT_REPLY_LIMIT];
    size_t reply_len = vt_drain(vt, replies);
    assert(reply_len == 6 && memcmp(replies, "\033[1;2R", 6) == 0);
    free(before);
    free(after);
    free(title_before);
    free(title_after);
    vt_destroy(vt);
}

static void expect_key_error(GhosttyVt *vt, const VtKeyInput *input) {
    uint8_t *out = (uint8_t *)1;
    size_t length = 99;
    assert(vt_encode_key(vt, input, &out, &length) == -2);
    assert(out == NULL && length == 0);
}

static void expect_bad_text(GhosttyVt *vt, const uint8_t *text, size_t length) {
    VtKeyInput input = {
        .key = 0,
        .action = VT_KEY_ACTION_PRESS,
        .utf8 = text,
        .utf8_len = length,
    };
    expect_key_error(vt, &input);
}

static void test_keyboard_validation(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt && vt_keyboard_supported(vt));
    uint8_t *out = NULL;
    size_t length = 0;
    const uint8_t emoji[] = {0xf0, 0x9f, 0x98, 0x80};
    VtKeyInput valid = {
        .key = 0,
        .action = VT_KEY_ACTION_PRESS,
        .utf8 = emoji,
        .utf8_len = sizeof(emoji),
    };
    assert(vt_encode_key(vt, &valid, &out, &length) == 0);
    assert(length == sizeof(emoji) && out && memcmp(out, emoji, sizeof(emoji)) == 0);
    free(out);

    const uint8_t invalid[][4] = {
        {0x80}, {0xc0, 0x80}, {0xc2}, {0xe0, 0x80, 0x80},
        {0xed, 0xa0, 0x80}, {0xf4, 0x90, 0x80, 0x80},
        {0xf0, 0x9f, 0x98}, {0xff}, {0x00}, {0x1b}, {0x7f},
        {0xc2, 0x80}, {0xc2, 0x9f},
    };
    const size_t invalid_lengths[] = {1, 2, 1, 3, 3, 4, 3, 1, 1, 1, 1, 2, 2};
    for (size_t i = 0; i < sizeof(invalid_lengths) / sizeof(invalid_lengths[0]); i++)
        expect_bad_text(vt, invalid[i], invalid_lengths[i]);

    uint8_t too_long[VT_KEY_TEXT_LIMIT + 1];
    memset(too_long, 'a', sizeof(too_long));
    expect_bad_text(vt, too_long, sizeof(too_long));

    uint8_t long_output[VT_KEY_TEXT_LIMIT];
    memset(long_output, 'a', sizeof(long_output));
    VtKeyInput oversize = {
        .key = 0,
        .action = VT_KEY_ACTION_PRESS,
        .utf8 = long_output,
        .utf8_len = VT_KEY_OUTPUT_LIMIT + 1,
    };
    expect_key_error(vt, &oversize);

    VtKeyInput bad = { .key = 0, .action = VT_KEY_ACTION_PRESS };
    bad.action = 3;
    expect_key_error(vt, &bad);
    bad.action = VT_KEY_ACTION_PRESS;
    bad.key = 130;
    expect_key_error(vt, &bad);
    bad.key = 0;
    bad.mods = 1u << 10;
    expect_key_error(vt, &bad);
    bad.mods = 0;
    bad.consumed_mods = 1u << 10;
    expect_key_error(vt, &bad);
    bad.consumed_mods = 0;
    bad.unshifted_codepoint = 0xD800;
    expect_key_error(vt, &bad);
    bad.unshifted_codepoint = 0x110000;
    expect_key_error(vt, &bad);
    bad.unshifted_codepoint = 0;

    uint8_t *tmp = (uint8_t *)1;
    size_t tmp_len = 99;
    assert(vt_encode_key(NULL, &bad, &tmp, &tmp_len) == -2 && tmp == NULL && tmp_len == 0);
    tmp = (uint8_t *)1;
    tmp_len = 99;
    assert(vt_encode_key(vt, NULL, &tmp, &tmp_len) == -2 && tmp == NULL && tmp_len == 0);
    assert(vt_encode_key(vt, &bad, NULL, &tmp_len) == -2);
    assert(vt_encode_key(vt, &bad, &tmp, NULL) == -2);

    feed(vt, "\033[>3u");
    assert(encode_key(vt, 57, VT_KEY_ACTION_RELEASE, 0, NULL, &out, &length) == 0);
    assert(out == NULL && length == 0);
    vt_destroy(vt);
}

static void test_utf8_split_decoding(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    const uint8_t euro[] = {0xe2, 0x82, 0xac};
    const uint8_t emoji[] = {0xf0, 0x9f, 0x9a, 0x80};
    for (size_t i = 0; i < sizeof(euro); i++) assert(vt_feed(vt, &euro[i], 1));
    for (size_t i = 0; i < sizeof(emoji); i++) assert(vt_feed(vt, &emoji[i], 1));
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    const int32_t points[] = {0x20ac, 0x1f680};
    text(frame, count, 0, 0, points, 1);
    text(frame, count, 1, 0, points + 1, 1);
    free(frame);
    vt_destroy(vt);
}

static void test_metadata_tracking(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    size_t length;
    assert(!vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    assert(!vt_take_metadata_changed(vt, VT_METADATA_PWD));
    feed(vt, "\033]2;split\033");
    feed(vt, "\\");
    assert(vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    assert(!vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    feed(vt, "\033]7;file:///tmp/a\033\\");
    assert(vt_take_metadata_changed(vt, VT_METADATA_PWD));
    assert(!vt_take_metadata_changed(vt, VT_METADATA_PWD));
    feed(vt, "\033]1337;CurrentDir=/home/user/my project\033\\");
    assert(vt_take_metadata_changed(vt, VT_METADATA_PWD));
    uint8_t *copy = vt_copy_metadata(vt, VT_METADATA_PWD, &length);
    assert(copy && length == strlen("/home/user/my project"));
    assert(memcmp(copy, "/home/user/my project", length) == 0);
    free(copy);

    // RIS clears both values without title/pwd callbacks; both flags report it.
    feed(vt, "\033c");
    copy = vt_copy_metadata(vt, VT_METADATA_TITLE, &length);
    assert(copy && length == 0);
    free(copy);
    copy = vt_copy_metadata(vt, VT_METADATA_PWD, &length);
    assert(copy && length == 0);
    free(copy);
    assert(vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    assert(vt_take_metadata_changed(vt, VT_METADATA_PWD));
    assert(!vt_take_metadata_changed(vt, VT_METADATA_TITLE));

    feed(vt, "\033]2;before-reset\033\\\033]7;file:///tmp/b\033\\");
    assert(vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    assert(vt_take_metadata_changed(vt, VT_METADATA_PWD));
    assert(vt_reset(vt));
    assert(vt_take_metadata_changed(vt, VT_METADATA_TITLE));
    assert(vt_take_metadata_changed(vt, VT_METADATA_PWD));
    copy = vt_copy_metadata(vt, VT_METADATA_TITLE, &length);
    assert(copy && length == 0);
    free(copy);
    vt_destroy(vt);
}

static void test_colors_snapshot(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    int32_t colors[VT_COLOR_COUNT];
    assert(vt_copy_colors(vt, colors));
    for (size_t i = 3; i < VT_COLOR_COUNT; i++)
        assert(colors[i] >= 0 && colors[i] <= 0xffffff);
    int32_t default_palette1 = colors[4];
    int32_t default_fg = colors[0], default_bg = colors[1], default_cursor = colors[2];
    assert(!vt_copy_colors(NULL, colors));

    feed(vt, "\033]10;rgb:12/34/56\033\\\033]11;rgb:ab/cd/ef\033\\");
    feed(vt, "\033]12;rgb:01/02/03\033\\");
    feed(vt, "\033]4;1;rgb:aa/bb/cc\033\\");
    assert(vt_copy_colors(vt, colors));
    assert(colors[0] == 0x123456 && colors[1] == 0xabcdef && colors[2] == 0x010203);
    assert(colors[4] == 0xaabbcc);
    feed(vt, "\033]104;1\033\\");
    assert(vt_copy_colors(vt, colors) && colors[4] == default_palette1);
    feed(vt, "\033]110\033\\");
    assert(vt_copy_colors(vt, colors) && colors[0] == default_fg);
    feed(vt, "\033]11;rgb:11/22/33\033\\\033]111\033\\");
    assert(vt_copy_colors(vt, colors) && colors[1] == default_bg);
    feed(vt, "\033]12;rgb:44/55/66\033\\\033]112\033\\");
    assert(vt_copy_colors(vt, colors) && colors[2] == default_cursor);
    feed(vt, "\033]4;1;rgb:aa/bb/cc\033\\\033]104\033\\");
    assert(vt_copy_colors(vt, colors) && colors[4] == default_palette1);

    // RIS restores the palette but leaves dynamic overrides; explicit reset restores defaults.
    feed(vt, "\033]10;rgb:12/34/56\033\\\033]4;1;rgb:aa/bb/cc\033\\\033c");
    assert(vt_copy_colors(vt, colors));
    assert(colors[0] == 0x123456 && colors[4] == default_palette1);
    assert(vt_reset(vt));
    assert(vt_copy_colors(vt, colors));
    assert(colors[0] == default_fg && colors[4] == default_palette1);
    vt_destroy(vt);
}

static void test_hyperlink_limits(void) {
    GhosttyVt *vt = vt_create(8, 3);
    assert(vt);
    size_t length;
    uint8_t *uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == 0 && uri[0] == 0);
    free(uri);
    feed(vt, "\033]8;id=one;https://example.com/a?b=c\033\\A");
    feed(vt, "\033]8;;\033\\");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    const char *expected = "https://example.com/a?b=c";
    assert(uri && length == strlen(expected) && memcmp(uri, expected, length) == 0);
    assert(uri[length] == 0);
    free(uri);
    uri = vt_copy_hyperlink(vt, 1, 0, &length);
    assert(uri && length == 0);
    free(uri);
    assert(vt_copy_hyperlink(vt, -1, 0, &length) == NULL);
    assert(vt_copy_hyperlink(vt, 8, 0, &length) == NULL);
    assert(vt_copy_hyperlink(vt, 0, 3, &length) == NULL);
    assert(vt_copy_hyperlink(vt, 0, 0, NULL) == NULL);

    // Alternate screen has its own links; switching back preserves primary links.
    feed(vt, "\033[?1049h\033[H\033]8;;https://alt.example/\033\\B\033]8;;\033\\");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == strlen("https://alt.example/") &&
           memcmp(uri, "https://alt.example/", length) == 0);
    free(uri);
    feed(vt, "\033[?1049l");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == strlen(expected) && memcmp(uri, expected, length) == 0);
    free(uri);

    // A wide glyph's cells both resolve to the link on the leading cell.
    feed(vt, "\033[?1049h\033[H\033]8;;https://wide.example/\033\\");
    feed(vt, "\xe4\xb8\xad\033]8;;\033\\");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == strlen("https://wide.example/"));
    free(uri);
    uri = vt_copy_hyperlink(vt, 1, 0, &length);
    assert(uri && length == strlen("https://wide.example/"));
    free(uri);
    feed(vt, "\033[?1049l");

    // Resize keeps the link attached to the content cell.
    assert(vt_resize(vt, 12, 4));
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == strlen(expected));
    free(uri);

    // In-stream RIS and explicit reset clear links.
    feed(vt, "\033c");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == 0);
    free(uri);
    feed(vt, "\033]8;;https://reset.example/\033\\X\033]8;;\033\\");
    assert(vt_reset(vt));
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == 0);
    free(uri);

    // A near-limit URI is accepted; an OSC 8 longer than the parser buffer is dropped.
    char long_uri[2100];
    memset(long_uri, 'a', sizeof(long_uri));
    long_uri[1900] = 0;
    feed(vt, "\033]8;;https://");
    feed(vt, long_uri);
    feed(vt, "\033\\L\033]8;;\033\\");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == strlen("https://") + 1900);
    free(uri);
    feed(vt, "\033c\033]8;;https://");
    long_uri[1900] = 'a';
    feed_bytes(vt, long_uri, sizeof(long_uri));
    feed(vt, "\033\\L\033]8;;\033\\");
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    assert(uri && length == 0);
    free(uri);

    // Lookup follows the visible viewport, including scrolled history rows.
    assert(vt_reset(vt));
    feed(vt, "\033[H\033]8;;https://scroll.example/\033\\S\033]8;;\033\\\r\n\r\n\r\n\r\n");
    VtState state;
    assert(vt_get_state(vt, &state) && state.history_rows > 0);
    assert(vt_set_viewport_row(vt, 0));
    uri = vt_copy_hyperlink(vt, 0, 0, &length);
    const char *scrolled = "https://scroll.example/";
    assert(uri && length == strlen(scrolled) && memcmp(uri, scrolled, length) == 0);
    free(uri);
    assert(vt_set_viewport_row(vt, (uint32_t)state.history_rows));
    vt_destroy(vt);
}

static void expect_notification(GhosttyVt *vt, size_t index,
                                const char *title, const char *body) {
    uint8_t *title_copy = NULL, *body_copy = NULL;
    size_t title_length = 0, body_length = 0;
    assert(vt_copy_notification(vt, index, &title_copy, &title_length,
                                &body_copy, &body_length));
    assert(title_copy && title_length == strlen(title));
    assert(title_length == 0 || memcmp(title_copy, title, title_length) == 0);
    assert(title_copy[title_length] == 0);
    assert(body_copy && body_length == strlen(body));
    assert(body_length == 0 || memcmp(body_copy, body, body_length) == 0);
    assert(body_copy[body_length] == 0);
    free(title_copy);
    free(body_copy);
}

static void test_notification_queue(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    assert(vt_notification_count(vt) == 0);
    uint8_t *title = NULL, *body = NULL;
    size_t title_length = 9, body_length = 9;
    assert(!vt_copy_notification(vt, 0, &title, &title_length, &body, &body_length));
    assert(!title && title_length == 0 && !body && body_length == 0);
    assert(!vt_copy_notification(vt, 0, NULL, &title_length, &body, &body_length));
    assert(vt_notification_count(NULL) == 0);

    const char split_osc9[] = "\033]9;he";
    feed(vt, split_osc9);
    feed(vt, "llo\007");
    assert(vt_notification_count(vt) == 1);
    expect_notification(vt, 0, "", "hello");

    feed(vt, "\033]777;notify;Title;Body\033");
    feed(vt, "\\");
    assert(vt_notification_count(vt) == 2);
    expect_notification(vt, 1, "Title", "Body");

    const char bytewise[] = "\033]777;notify;Split;Data\007";
    for (size_t i = 0; i < sizeof(bytewise) - 1; i++)
        assert(vt_feed(vt, (const uint8_t *)&bytewise[i], 1));
    assert(vt_notification_count(vt) == 3);
    expect_notification(vt, 2, "Split", "Data");

    // Oversize title and body are truncated to the per-field cap.
    char long_text[1500];
    memset(long_text, 'T', sizeof(long_text));
    feed(vt, "\033]777;notify;");
    assert(vt_feed(vt, (const uint8_t *)long_text, sizeof(long_text)));
    feed(vt, ";body\007");
    uint8_t *copy = NULL;
    assert(vt_copy_notification(vt, 3, &title, &title_length, &copy, &body_length));
    assert(title && title_length == VT_NOTIFICATION_TEXT_LIMIT);
    assert(memcmp(title, long_text, VT_NOTIFICATION_TEXT_LIMIT) == 0);
    assert(title[title_length] == 0);
    assert(copy && body_length == 4 && memcmp(copy, "body", 4) == 0);
    assert(copy[body_length] == 0);
    free(title);
    free(copy);

    vt_clear_notifications(vt);
    assert(vt_notification_count(vt) == 0);
    memset(long_text, 'B', sizeof(long_text));
    feed(vt, "\033]9;");
    assert(vt_feed(vt, (const uint8_t *)long_text, sizeof(long_text)));
    feed(vt, "\007");
    assert(vt_notification_count(vt) == 1);
    assert(vt_copy_notification(vt, 0, &title, &title_length, &copy, &body_length));
    assert(title && title_length == 0 && title[0] == 0);
    assert(copy && body_length == VT_NOTIFICATION_TEXT_LIMIT);
    assert(memcmp(copy, long_text, VT_NOTIFICATION_TEXT_LIMIT) == 0);
    assert(copy[body_length] == 0);
    free(title);
    free(copy);
    vt_clear_notifications(vt);

    // A full queue drops new notifications without failing input consumption.
    for (size_t i = 0; i < VT_NOTIFICATION_MAX + 1; i++) {
        char sequence[32];
        int length = snprintf(sequence, sizeof(sequence), "\033]9;n%zu\007", i);
        assert(length > 0 && (size_t)length < sizeof(sequence));
        feed(vt, sequence);
    }
    assert(vt_notification_count(vt) == VT_NOTIFICATION_MAX);
    for (size_t i = 0; i < VT_NOTIFICATION_MAX; i++) {
        char expected[16];
        int length = snprintf(expected, sizeof(expected), "n%zu", i);
        assert(length > 0);
        expect_notification(vt, i, "", expected);
    }
    feed(vt, "\033]9;dropped\007");
    assert(vt_notification_count(vt) == VT_NOTIFICATION_MAX);

    // RIS and explicit reset clear queued notifications.
    feed(vt, "\033c");
    assert(vt_notification_count(vt) == 0);
    feed(vt, "\033]9;before-reset\007");
    assert(vt_notification_count(vt) == 1);
    assert(vt_reset(vt));
    assert(vt_notification_count(vt) == 0);
    vt_clear_notifications(NULL);
    vt_destroy(vt);
}

static void expect_osc99(GhosttyVt *vt, size_t index, const char *expected) {
    uint8_t *content = NULL;
    size_t length = 0;
    assert(vt_copy_osc99_notification(vt, index, &content, &length));
    assert(content && length == strlen(expected));
    assert(length == 0 || memcmp(content, expected, length) == 0);
    assert(content[length] == 0);
    free(content);
}

static void test_osc99_notification_capture(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    assert(vt_osc99_notification_count(vt) == 0);
    uint8_t *content = NULL;
    size_t length = 9;
    assert(!vt_copy_osc99_notification(vt, 0, &content, &length));
    assert(!content && length == 0);
    assert(!vt_copy_osc99_notification(vt, 0, NULL, &length));
    assert(!vt_copy_osc99_notification(vt, 0, &content, NULL));
    assert(vt_osc99_notification_count(NULL) == 0);
    assert(!vt_take_notification_reset(NULL));

    feed(vt, "\033]99;i=a:d=0;p=body;he");
    feed(vt, "llo\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;i=a:d=0;p=body;hello");

    feed(vt, "\033]99;i=a:d=1;p=body;done\033");
    feed(vt, "\\");
    assert(vt_osc99_notification_count(vt) == 2);
    expect_osc99(vt, 1, "99;i=a:d=1;p=body;done");

    const char bytewise[] = "\033]99;bytewise\007";
    for (size_t i = 0; i < sizeof(bytewise) - 1; i++)
        assert(vt_feed(vt, (const uint8_t *)&bytewise[i], 1));
    assert(vt_osc99_notification_count(vt) == 3);
    expect_osc99(vt, 2, "99;bytewise");

    // Other OSCs, aborted sequences and oversize payloads are not queued.
    feed(vt, "\033]9;hello\007\033]777;notify;T;B\007\033]999;x\007");
    feed(vt, "\033]99;aborted\030\033]99;also\032");
    char long_text[VT_NOTIFICATION_OSC99_MAX_BYTES + 32];
    memset(long_text, 'x', sizeof(long_text));
    assert(vt_feed(vt, (const uint8_t *)"\033]99;", 5));
    assert(vt_feed(vt, (const uint8_t *)long_text, sizeof(long_text)));
    assert(vt_feed(vt, (const uint8_t *)"\007", 1));
    assert(vt_osc99_notification_count(vt) == 3);

    // Queue capacity drops extras but keeps scanning later sequences after clear.
    vt_clear_osc99_notifications(vt);
    assert(vt_osc99_notification_count(vt) == 0);
    for (size_t i = 0; i < VT_NOTIFICATION_OSC99_MAX + 1; i++) {
        char sequence[32];
        int n = snprintf(sequence, sizeof(sequence), "\033]99;n%zu\007", i);
        assert(n > 0 && (size_t)n < sizeof(sequence));
        feed(vt, sequence);
    }
    assert(vt_osc99_notification_count(vt) == VT_NOTIFICATION_OSC99_MAX);
    expect_osc99(vt, 0, "99;n0");
    expect_osc99(vt, VT_NOTIFICATION_OSC99_MAX - 1, "99;n3");

    // RIS clears queued notifications and partial capture and reports one reset.
    feed(vt, "\033]99;before");
    feed(vt, "\033c");
    assert(vt_osc99_notification_count(vt) == 0);
    assert(vt_take_notification_reset(vt));
    assert(!vt_take_notification_reset(vt));
    feed(vt, "\033]99;after-ris\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;after-ris");

    assert(vt_reset(vt));
    assert(vt_osc99_notification_count(vt) == 0);
    assert(!vt_take_notification_reset(vt));
    vt_clear_osc99_notifications(NULL);
    vt_destroy(vt);

    // Chunked feeding scans only consumed bytes and keeps split sequences intact.
    GhosttyVt *chunked = vt_create(10, 4);
    assert(chunked);
    const char first[] = "\033]99;split";
    size_t consumed = 0;
    assert(vt_feed_chunked(chunked, (const uint8_t *)first, sizeof(first) - 1,
                           &consumed) == VT_FEED_STATUS_OK);
    assert(consumed == sizeof(first) - 1);
    assert(vt_osc99_notification_count(chunked) == 0);
    const char second[] = "-chunk\007";
    assert(vt_feed_chunked(chunked, (const uint8_t *)second, sizeof(second) - 1,
                           &consumed) == VT_FEED_STATUS_OK);
    assert(consumed == sizeof(second) - 1);
    assert(vt_osc99_notification_count(chunked) == 1);
    expect_osc99(chunked, 0, "99;split-chunk");
    vt_destroy(chunked);
}

static void test_osc99_escape_transitions(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);

    // ST split across feeds must not emit on the ESC-only chunk.
    feed(vt, "\033]99;i=split:d=1;p=body;split-st\033");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\\");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;i=split:d=1;p=body;split-st");
    vt_clear_osc99_notifications(vt);

    // Bare ESC ends the OSC and a following CSI must not resurrect the capture.
    feed(vt, "\033]99;discarded\033");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "[2J");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033]99;i=after:d=1;p=body;ok\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;i=after:d=1;p=body;ok");
    vt_clear_osc99_notifications(vt);

    // ESC followed by BEL discards the capture; a later OSC still parses.
    feed(vt, "\033]99;aborted\033\007\033]99;i=next:d=1;p=body;yes\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;i=next:d=1;p=body;yes");
    vt_clear_osc99_notifications(vt);

    // Raw 0x9c is ill-formed UTF-8, not a C1 ST, so capture continues to BEL.
    assert(vt_feed(vt, (const uint8_t *)"\033]99;c1", 7));
    const uint8_t raw_c1 = 0x9c;
    assert(vt_feed(vt, &raw_c1, 1));
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;c1\234");
    vt_destroy(vt);
}

static void test_osc99_embedded_strings(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);

    // ESC ] 99 inside another string must not start OSC99 capture.
    feed(vt, "\033]777;outer\033]99;fake-osc\007tail\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033]99;real-osc\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;real-osc");
    vt_clear_osc99_notifications(vt);

    feed(vt, "\033Ppayload\033]99;fake-dcs\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033]99;real-dcs\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;real-dcs");
    vt_clear_osc99_notifications(vt);

    feed(vt, "\033_payload\033]99;fake-apc\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033]99;real-apc\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;real-apc");
    vt_clear_osc99_notifications(vt);

    // CAN/SUB abort a string; a following OSC99 still parses.
    feed(vt, "\033Paborted\030\033]99;real-can\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;real-can");
    vt_clear_osc99_notifications(vt);

    // BEL terminates a skipped non-99 OSC so a following OSC99 is captured.
    feed(vt, "\033]9;notice\007\033]99;after-bel\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;after-bel");
    vt_clear_osc99_notifications(vt);

    // BEL is content inside non-OSC strings, not a terminator.
    feed(vt, "\033Ppayload\007\033]99;inside-dcs\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);

    // RIS inside skipped DCS/APC/OSC strings resets scanning in one feed.
    feed(vt, "\033Ppayload\033c\033]99;dcs-single\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;dcs-single");
    assert(vt_take_notification_reset(vt));
    vt_clear_osc99_notifications(vt);

    feed(vt, "\033_payload\033c\033]99;apc-single\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;apc-single");
    assert(vt_take_notification_reset(vt));
    vt_clear_osc99_notifications(vt);

    feed(vt, "\033]2;title\033c\033]99;osc-single\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;osc-single");
    assert(vt_take_notification_reset(vt));
    vt_clear_osc99_notifications(vt);

    // BEL terminates a split skipped OSC; BEL inside APC/PM/SOS is content.
    feed(vt, "\033]9;split");
    feed(vt, "\007\033]99;after-split-bel\007");
    assert(vt_osc99_notification_count(vt) == 1);
    expect_osc99(vt, 0, "99;after-split-bel");
    vt_clear_osc99_notifications(vt);

    feed(vt, "\033_payload\007\033]99;inside-apc\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033^payload\007\033]99;inside-pm\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    feed(vt, "\033Xpayload\007\033]99;inside-sos\007more\033\\");
    assert(vt_osc99_notification_count(vt) == 0);
    vt_destroy(vt);
}

static void expect_clipboard(GhosttyVt *vt, size_t index, const char *expected, size_t expected_length,
                             bool expected_bel) {
    uint8_t *content = NULL;
    size_t length = 0;
    bool bel = true;
    assert(vt_copy_clipboard_request(vt, index, &content, &length, &bel));
    assert(content && length == expected_length);
    assert(length == 0 || memcmp(content, expected, length) == 0);
    assert(content[length] == 0);
    assert(bel == expected_bel);
    free(content);
    bool queried_bel = !expected_bel;
    assert(vt_clipboard_request_bel(vt, index, &queried_bel));
    assert(queried_bel == expected_bel);
}

static void expect_clipboard_text(GhosttyVt *vt, size_t index, const char *expected, bool expected_bel) {
    expect_clipboard(vt, index, expected, strlen(expected), expected_bel);
}

static void test_osc52_clipboard_capture(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    assert(vt_clipboard_request_count(vt) == 0);
    uint8_t *content = NULL;
    size_t length = 9;
    bool bel = true;
    assert(!vt_copy_clipboard_request(vt, 0, &content, &length, &bel));
    assert(!content && length == 0 && !bel);
    assert(!vt_copy_clipboard_request(vt, 0, NULL, &length, &bel));
    assert(!vt_copy_clipboard_request(vt, 0, &content, NULL, &bel));
    assert(!vt_copy_clipboard_request(vt, 0, &content, &length, NULL));
    assert(!vt_clipboard_request_bel(vt, 0, &bel));
    assert(!vt_clipboard_request_bel(vt, 0, NULL));
    assert(vt_clipboard_request_count(NULL) == 0);
    assert(!vt_take_clipboard_reset(NULL));

    feed(vt, "\033]52;c;SGVs");
    feed(vt, "bG8=\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;SGVsbG8=", true);

    feed(vt, "\033]52;c;SGVsbG8=\033");
    feed(vt, "\\");
    assert(vt_clipboard_request_count(vt) == 2);
    expect_clipboard_text(vt, 1, "52;c;SGVsbG8=", false);

    const char bytewise[] = "\033]52;;U3BsaXQ=\007";
    for (size_t i = 0; i < sizeof(bytewise) - 1; i++)
        assert(vt_feed(vt, (const uint8_t *)&bytewise[i], 1));
    assert(vt_clipboard_request_count(vt) == 3);
    expect_clipboard_text(vt, 2, "52;;U3BsaXQ=", true);
    vt_clear_clipboard_requests(vt);
    assert(vt_clipboard_request_count(vt) == 0);

    // Only the default c selection is captured; malformed and aborted forms are ignored.
    feed(vt, "\033]52;p;U3BsaXQ=\007\033]52;cp;U3BsaXQ=\007\033]52x\007");
    feed(vt, "\033]52;c\007\033]52;aborted\030\033]52;also\032");
    assert(vt_clipboard_request_count(vt) == 0);

    // Oversize captures are dropped without failing input consumption or queueing later input.
    char long_text[VT_CLIPBOARD_OSC52_MAX_BYTES + 32];
    memset(long_text, 'A', sizeof(long_text));
    assert(vt_feed(vt, (const uint8_t *)"\033]52;c;", 7));
    assert(vt_feed(vt, (const uint8_t *)long_text, sizeof(long_text)));
    assert(vt_feed(vt, (const uint8_t *)"\007", 1));
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\033]52;c;T0s=\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;T0s=", true);
    vt_clear_clipboard_requests(vt);

    // The maximum encoded payload plus the c selection prefix is accepted exactly.
    size_t max_payload = VT_CLIPBOARD_OSC52_MAX_BYTES - 5;
    uint8_t *max_input = malloc(max_payload);
    assert(max_input);
    memset(max_input, 'A', max_payload);
    assert(vt_feed(vt, (const uint8_t *)"\033]52;c;", 7));
    assert(vt_feed(vt, max_input, max_payload));
    assert(vt_feed(vt, (const uint8_t *)"\007", 1));
    assert(vt_clipboard_request_count(vt) == 1);
    uint8_t *max_content = NULL;
    size_t max_length = 0;
    assert(vt_copy_clipboard_request(vt, 0, &max_content, &max_length, &bel));
    assert(max_content && max_length == VT_CLIPBOARD_OSC52_MAX_BYTES && bel);
    assert(memcmp(max_content, "52;c;", 5) == 0);
    free(max_content);
    free(max_input);
    vt_clear_clipboard_requests(vt);

    // Queue capacity drops extras but keeps scanning after clear.
    for (size_t i = 0; i < VT_CLIPBOARD_OSC52_MAX + 1; i++) {
        char sequence[48];
        int n = snprintf(sequence, sizeof(sequence), "\033]52;c;n%zu\007", i);
        assert(n > 0 && (size_t)n < sizeof(sequence));
        feed(vt, sequence);
    }
    assert(vt_clipboard_request_count(vt) == VT_CLIPBOARD_OSC52_MAX);
    expect_clipboard_text(vt, 0, "52;c;n0", true);
    expect_clipboard_text(vt, VT_CLIPBOARD_OSC52_MAX - 1, "52;c;n3", true);

    // RIS clears queued requests and partial capture and reports one reset.
    vt_clear_clipboard_requests(vt);
    feed(vt, "\033]52;c;before");
    feed(vt, "\033c");
    assert(vt_clipboard_request_count(vt) == 0);
    assert(vt_take_clipboard_reset(vt));
    assert(!vt_take_clipboard_reset(vt));
    feed(vt, "\033]52;c;after-ris\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;after-ris", true);

    assert(vt_reset(vt));
    assert(vt_clipboard_request_count(vt) == 0);
    assert(!vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(NULL);
    vt_destroy(vt);

    // Chunked feeding scans only consumed bytes and keeps split sequences intact.
    GhosttyVt *chunked = vt_create(10, 4);
    assert(chunked);
    const char first[] = "\033]52;c;split";
    size_t consumed = 0;
    assert(vt_feed_chunked(chunked, (const uint8_t *)first, sizeof(first) - 1,
                           &consumed) == VT_FEED_STATUS_OK);
    assert(consumed == sizeof(first) - 1);
    assert(vt_clipboard_request_count(chunked) == 0);
    const char second[] = "-chunk\007";
    assert(vt_feed_chunked(chunked, (const uint8_t *)second, sizeof(second) - 1,
                           &consumed) == VT_FEED_STATUS_OK);
    assert(consumed == sizeof(second) - 1);
    assert(vt_clipboard_request_count(chunked) == 1);
    expect_clipboard_text(chunked, 0, "52;c;split-chunk", true);
    vt_destroy(chunked);
}

static void test_osc52_escape_transitions(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);

    feed(vt, "\033]52;c;split-st\033");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\\");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;split-st", false);
    vt_clear_clipboard_requests(vt);

    // Bare ESC and ESC followed by BEL discard the pending capture.
    feed(vt, "\033]52;c;discarded\033");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "[2J");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\033]52;c;aborted\033\007\033]52;c;ok\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;ok", true);
    vt_clear_clipboard_requests(vt);

    // Other OSC terminators recover so a following OSC 52 still parses.
    feed(vt, "\033]2;title\007\033]52;c;after-title\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;after-title", true);
    vt_clear_clipboard_requests(vt);

    // Raw 0x9c is ill-formed base64 data, not a C1 ST, so capture continues to BEL.
    assert(vt_feed(vt, (const uint8_t *)"\033]52;c;c1", 9));
    const uint8_t raw_c1 = 0x9c;
    assert(vt_feed(vt, &raw_c1, 1));
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard(vt, 0, "52;c;c1\234", 8, true);
    vt_clear_clipboard_requests(vt);

    // An 8-bit C1 OSC introducer is not captured.
    const uint8_t c1_osc[] = "\23552;c;Y2k=\007";
    assert(vt_feed(vt, c1_osc, sizeof(c1_osc) - 1));
    assert(vt_clipboard_request_count(vt) == 0);
    vt_destroy(vt);
}

static void test_osc52_embedded_strings(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);

    feed(vt, "\033]777;outer\033]52;c;fake-osc\007tail\033\\");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\033]52;c;real-osc\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;real-osc", true);
    vt_clear_clipboard_requests(vt);

    feed(vt, "\033Ppayload\033]52;c;fake-dcs\007more\033\\");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\033]52;c;real-dcs\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;real-dcs", true);
    vt_clear_clipboard_requests(vt);

    feed(vt, "\033_payload\033]52;c;fake-apc\007more\033\\");
    assert(vt_clipboard_request_count(vt) == 0);
    feed(vt, "\033]52;c;real-apc\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;real-apc", true);
    vt_clear_clipboard_requests(vt);

    // CAN/SUB abort a string; a following OSC 52 still parses.
    feed(vt, "\033Paborted\030\033]52;c;real-can\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;real-can", true);
    vt_destroy(vt);
}

static void test_osc52_ris_in_skipped_strings(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);

    // RIS inside skipped DCS/APC/OSC strings resets scanning in one feed.
    feed(vt, "\033Ppayload\033c\033]52;c;dcs-single\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;dcs-single", true);
    assert(vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(vt);

    feed(vt, "\033_payload\033c\033]52;c;apc-single\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;apc-single", true);
    assert(vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(vt);

    feed(vt, "\033]2;title\033c\033]52;c;osc-single\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;osc-single", true);
    assert(vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(vt);

    // Splitting ESC and c across feeds still recovers and captures the following OSC 52.
    feed(vt, "\033Ppayload\033");
    feed(vt, "c\033]52;c;dcs-split\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;dcs-split", true);
    assert(vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(vt);

    feed(vt, "\033]2;title\033");
    feed(vt, "c\033]52;c;osc-split\007");
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;osc-split", true);
    assert(vt_take_clipboard_reset(vt));
    vt_clear_clipboard_requests(vt);
    vt_destroy(vt);
}

static void test_osc52_mixed_reply_ordering(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    uint8_t out[16];

    // A parser query after OSC 52 stays unread until the OSC is drained; the
    // query before it is already available, preserving stream order.
    const char bel[] = "\033[6n\033]52;c;?\007\033[6n";
    size_t consumed = 0;
    VtFeedStatus status =
        vt_feed_chunked(vt, (const uint8_t *)bel, sizeof(bel) - 1, &consumed);
    assert(status == VT_FEED_STATUS_PAUSED);
    assert(consumed == sizeof("\033[6n\033]52;c;?\007") - 1);
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;?", true);
    assert(vt_stream_reply_count(vt) == 6);
    assert(vt_stream_drain(vt, out, sizeof(out)) == 6);
    assert(memcmp(out, "\033[1;1R", 6) == 0);
    vt_clear_clipboard_requests(vt);
    size_t rest = sizeof(bel) - 1 - consumed;
    status = vt_feed_chunked(vt, (const uint8_t *)bel + consumed, rest, &consumed);
    assert(status == VT_FEED_STATUS_OK && consumed == rest);
    assert(vt_clipboard_request_count(vt) == 0);
    assert(vt_stream_reply_count(vt) == 6);
    assert(vt_stream_drain(vt, out, sizeof(out)) == 6);
    assert(memcmp(out, "\033[1;1R", 6) == 0);

    // ST split at its ESC also pauses before feeding trailing parser input.
    const char st[] = "\033[6n\033]52;c;?\033\\\033[6n";
    status = vt_feed_chunked(vt, (const uint8_t *)st, sizeof(st) - 1, &consumed);
    assert(status == VT_FEED_STATUS_PAUSED);
    assert(consumed == sizeof("\033[6n\033]52;c;?\033\\") - 1);
    assert(vt_clipboard_request_count(vt) == 1);
    expect_clipboard_text(vt, 0, "52;c;?", false);
    assert(vt_stream_reply_count(vt) == 6);
    assert(vt_stream_drain(vt, out, sizeof(out)) == 6);
    assert(memcmp(out, "\033[1;1R", 6) == 0);
    vt_clear_clipboard_requests(vt);
    rest = sizeof(st) - 1 - consumed;
    status = vt_feed_chunked(vt, (const uint8_t *)st + consumed, rest, &consumed);
    assert(status == VT_FEED_STATUS_OK && consumed == rest);
    assert(vt_clipboard_request_count(vt) == 0);
    assert(vt_stream_reply_count(vt) == 6);
    assert(vt_stream_drain(vt, out, sizeof(out)) == 6);
    assert(memcmp(out, "\033[1;1R", 6) == 0);
    vt_destroy(vt);
}

typedef struct {
    int writes;
    int reads;
    int write_result;
    bool write_remember;
    int read_result;
    bool read_available;
    bool read_image_available;
    bool read_remember;
    const char *read_text;
    const uint8_t *read_image;
    size_t read_image_len;
    bool last_write_granted;
    bool last_write_can_remember;
    bool last_read_granted;
    bool last_read_can_remember;
    bool last_read_list;
    char last_write_name[64];
    size_t last_write_name_len;
    size_t last_contents_len;
    char last_mimes[4][64];
    size_t last_mime_lens[4];
    char last_data[4][256];
    size_t last_data_lens[4];
    char last_read_name[64];
    size_t last_read_name_len;
    char read_mimes[4][64];
    size_t read_mime_lens[4];
    size_t read_mimes_len;
} TestClipboardHost;

static VtClipboardResult test_clipboard_read(
    void *userdata, VtClipboardLocation location, const char *const *mimes,
    const size_t *mime_lengths, size_t mimes_len, bool list, const char *name,
    size_t name_length, bool granted, bool can_remember, uint8_t *text_out,
    size_t text_capacity, size_t *text_length, bool *text_available,
    uint8_t *image_out, size_t image_capacity, size_t *image_length,
    bool *image_available, bool *remember) {
    (void)location;
    TestClipboardHost *h = userdata;
    h->reads++;
    h->last_read_granted = granted;
    h->last_read_can_remember = can_remember;
    h->last_read_list = list;
    h->last_read_name_len = name_length < sizeof(h->last_read_name)
        ? name_length : sizeof(h->last_read_name) - 1;
    if (name_length) memcpy(h->last_read_name, name, h->last_read_name_len);
    h->last_read_name[h->last_read_name_len] = 0;
    h->read_mimes_len = mimes_len < 4 ? mimes_len : 4;
    for (size_t i = 0; i < h->read_mimes_len; i++) {
        size_t n = mime_lengths[i] < sizeof(h->read_mimes[i]) - 1
            ? mime_lengths[i] : sizeof(h->read_mimes[i]) - 1;
        memcpy(h->read_mimes[i], mimes[i], n);
        h->read_mimes[i][n] = 0;
        h->read_mime_lens[i] = n;
    }
    if (text_length) *text_length = 0;
    if (text_available) *text_available = false;
    if (image_length) *image_length = 0;
    if (image_available) *image_available = false;
    if (remember) *remember = false;
    if (h->read_result != VT_CLIPBOARD_RESULT_SUCCESS) return (VtClipboardResult)h->read_result;
    size_t len = h->read_text ? strlen(h->read_text) : 0;
    if (len > text_capacity || h->read_image_len > image_capacity)
        return VT_CLIPBOARD_RESULT_IO_ERROR;
    if (len) memcpy(text_out, h->read_text, len);
    if (h->read_image_len) memcpy(image_out, h->read_image, h->read_image_len);
    if (text_length) *text_length = len;
    if (text_available) *text_available = h->read_available;
    if (image_length) *image_length = h->read_image_len;
    if (image_available) *image_available = h->read_image_available;
    if (remember) *remember = h->read_remember;
    return VT_CLIPBOARD_RESULT_SUCCESS;
}

static VtClipboardResult test_clipboard_write(
    void *userdata, VtClipboardLocation location, const VtClipboardContent *contents,
    size_t contents_len, const char *name, size_t name_length, bool granted,
    bool can_remember, bool *remember) {
    (void)location;
    TestClipboardHost *h = userdata;
    h->writes++;
    h->last_write_granted = granted;
    h->last_write_can_remember = can_remember;
    h->last_write_name_len = name_length < sizeof(h->last_write_name)
        ? name_length : sizeof(h->last_write_name) - 1;
    if (name_length) memcpy(h->last_write_name, name, h->last_write_name_len);
    h->last_write_name[h->last_write_name_len] = 0;
    h->last_contents_len = contents_len < 4 ? contents_len : 4;
    for (size_t i = 0; i < h->last_contents_len; i++) {
        size_t mn = contents[i].mime_length < sizeof(h->last_mimes[i]) - 1
            ? contents[i].mime_length : sizeof(h->last_mimes[i]) - 1;
        memcpy(h->last_mimes[i], contents[i].mime, mn);
        h->last_mimes[i][mn] = 0;
        h->last_mime_lens[i] = mn;
        size_t dn = contents[i].data_length < sizeof(h->last_data[i]) - 1
            ? contents[i].data_length : sizeof(h->last_data[i]) - 1;
        memcpy(h->last_data[i], contents[i].data, dn);
        h->last_data[i][dn] = 0;
        h->last_data_lens[i] = dn;
    }
    if (remember) *remember = h->write_remember;
    return (VtClipboardResult)h->write_result;
}

static void install_test_clipboard_host(GhosttyVt *vt, TestClipboardHost *host) {
    VtClipboardHost handlers = {
        .userdata = host,
        .read = test_clipboard_read,
        .write = test_clipboard_write,
    };
    assert(vt_set_clipboard_host(vt, &handlers));
}

static size_t drain_reply_text(GhosttyVt *vt, char *out, size_t capacity) {
    size_t total = 0;
    while (true) {
        size_t pending = vt_reply_count(vt);
        if (!pending) break;
        assert(total + 1 < capacity);
        size_t got = vt_drain(vt, (uint8_t *)out + total);
        assert(got > 0 && got <= pending && got <= capacity - total - 1);
        total += got;
    }
    out[total] = 0;
    return total;
}

static size_t count_substrings(const char *haystack, const char *needle) {
    size_t count = 0;
    const char *at = haystack;
    while ((at = strstr(at, needle)) != NULL) {
        count++;
        at += strlen(needle);
    }
    return count;
}

static size_t drain_stream_text(GhosttyVt *vt, char *out, size_t capacity) {
    size_t total = 0;
    while (true) {
        size_t pending = vt_stream_reply_count(vt);
        if (!pending) break;
        assert(pending <= capacity - total - 1);
        size_t got = vt_stream_drain(vt, (uint8_t *)out + total, pending);
        assert(got == pending);
        total += got;
    }
    out[total] = 0;
    return total;
}

static void test_kitty_clipboard_write_and_status(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = { .write_result = VT_CLIPBOARD_RESULT_SUCCESS };
    install_test_clipboard_host(vt, &host);

    // With a host installed the upstream parser owns OSC 52 too, so the raw
    // capture queue must stay empty while the host receives the request.
    feed(vt, "\033]52;c;SGVsbG8=\033\\");
    assert(host.writes == 1);
    assert(host.last_contents_len == 1);
    assert(strcmp(host.last_mimes[0], "text/plain") == 0);
    assert(strcmp(host.last_data[0], "Hello") == 0);
    assert(vt_clipboard_request_count(vt) == 0);
    char reply[4096];
    assert(drain_reply_text(vt, reply, sizeof(reply)) == 0);
    host.writes = 0;

    // Multi-MIME, chunked and aliased write transaction.
    host.write_result = VT_CLIPBOARD_RESULT_SUCCESS;
    feed(vt, "\033]5522;type=write:id=42\033\\");
    feed(vt, "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;R2hvc3Q=\033\\");
    feed(vt, "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;dHk=\033\\");
    feed(vt, "\033]5522;type=wdata:mime=dGV4dC9odG1s;PGI+aGk8L2I+\033\\");
    feed(vt, "\033]5522;type=walias:mime=dGV4dC9wbGFpbg==;VEVYVCBVVEY4X1NUUklORw==\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    assert(host.writes == 1);
    assert(host.last_contents_len == 4);
    assert(strcmp(host.last_mimes[0], "text/plain") == 0);
    assert(strcmp(host.last_data[0], "Ghostty") == 0);
    assert(strcmp(host.last_mimes[1], "text/html") == 0);
    assert(strcmp(host.last_data[1], "<b>hi</b>") == 0);
    assert(strcmp(host.last_mimes[2], "TEXT") == 0);
    assert(strcmp(host.last_data[2], "Ghostty") == 0);
    assert(strcmp(host.last_mimes[3], "UTF8_STRING") == 0);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=write:status=DONE:id=42\033\\") == 0);

    // Clear is a committed transaction with zero representations.
    host.writes = 0;
    feed(vt, "\033]5522;type=write:id=clr\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    assert(host.writes == 1 && host.last_contents_len == 0);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=write:status=DONE:id=clr\033\\") == 0);

    // Every write result maps to the matching Kitty status.
    struct { int result; const char *status; } cases[] = {
        { VT_CLIPBOARD_RESULT_DENIED, "EPERM" },
        { VT_CLIPBOARD_RESULT_UNSUPPORTED, "ENOSYS" },
        { VT_CLIPBOARD_RESULT_BUSY, "EBUSY" },
        { VT_CLIPBOARD_RESULT_INVALID_DATA, "EINVAL" },
        { VT_CLIPBOARD_RESULT_IO_ERROR, "EIO" },
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        host.write_result = cases[i].result;
        feed(vt, "\033]5522;type=write:id=s\033\\");
        feed(vt, "\033]5522;type=wdata\033\\");
        drain_reply_text(vt, reply, sizeof(reply));
        char expected[80];
        snprintf(expected, sizeof(expected),
                 "\033]5522;type=write:status=%s:id=s\033\\", cases[i].status);
        assert(strcmp(reply, expected) == 0);
    }

    // Oversize write transactions fail with EFBIG before the host sees them.
    host.write_result = VT_CLIPBOARD_RESULT_SUCCESS;
    host.writes = 0;
    const size_t decoded = VT_CLIPBOARD_WRITE_MAX_BYTES + 1;
    const size_t encoded = ((decoded + 2) / 3) * 4;
    char *b64 = malloc(encoded + 1);
    assert(b64);
    memset(b64, 'A', encoded);
    b64[encoded] = 0;
    feed(vt, "\033]5522;type=write:id=big\033\\");
    const char wdata_prefix[] = "\033]5522;type=wdata:mime=dGV4dC9wbGFpbg==;";
    assert(vt_feed(vt, (const uint8_t *)wdata_prefix, sizeof(wdata_prefix) - 1));
    assert(vt_feed(vt, (const uint8_t *)b64, encoded));
    assert(vt_feed(vt, (const uint8_t *)"\033\\", 2));
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=write:status=EFBIG:id=big\033\\") == 0);
    assert(host.writes == 0);
    free(b64);
    vt_destroy(vt);
}

static void test_kitty_clipboard_read_list_and_grants(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = "Hello",
        .read_available = true,
    };
    install_test_clipboard_host(vt, &host);
    char reply[4096];

    // Default host denial yields the protocol status.
    host.read_result = VT_CLIPBOARD_RESULT_DENIED;
    feed(vt, "\033]5522;type=read:id=r0;dGV4dC9wbGFpbg==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=read:status=EPERM:id=r0\033\\") == 0);
    host.read_result = VT_CLIPBOARD_RESULT_UNSUPPORTED;
    feed(vt, "\033]5522;type=read:id=r1;L2ltYWdlL3BuZw==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=read:status=ENOSYS:id=r1\033\\") == 0);
    host.read_result = VT_CLIPBOARD_RESULT_BUSY;
    feed(vt, "\033]5522;type=read:id=rb;dGV4dC9wbGFpbg==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=read:status=EBUSY:id=rb\033\\") == 0);
    host.read_result = VT_CLIPBOARD_RESULT_IO_ERROR;
    feed(vt, "\033]5522;type=read:id=re;dGV4dC9wbGFpbg==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply, "\033]5522;type=read:status=EIO:id=re\033\\") == 0);

    // Success returns data and the available list.
    host.read_result = VT_CLIPBOARD_RESULT_SUCCESS;
    feed(vt, "\033]5522;type=read:id=r2;dGV4dC9wbGFpbg==\033\\");
    assert(host.reads >= 1);
    assert(host.read_mimes_len == 1 && strcmp(host.read_mimes[0], "text/plain") == 0);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply,
        "\033]5522;type=read:status=OK:id=r2\033\\"
        "\033]5522;type=read:status=DATA:id=r2:mime=dGV4dC9wbGFpbg==;SGVsbG8=\033\\"
        "\033]5522;type=read:status=DONE:id=r2\033\\") == 0);

    // Listing-only requests receive the available MIME types.
    feed(vt, "\033]5522;type=read:id=r3;Lg==\033\\");
    assert(host.last_read_list);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strstr(reply, "type=read:status=OK:id=r3") != NULL);
    assert(strstr(reply, ":mime=Lg==;dGV4dC9wbGFpbgo=\033\\") != NULL);

    // Session password grants round-trip through the write callback.
    host.write_result = VT_CLIPBOARD_RESULT_SUCCESS;
    host.write_remember = true;
    feed(vt, "\033]5522;type=write:id=g1:pw=c2VjcmV0:name=YXBw\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(!host.last_write_granted && host.last_write_can_remember);
    assert(strcmp(host.last_write_name, "app") == 0);
    feed(vt, "\033]5522;type=write:id=g2:pw=c2VjcmV0:name=YXBw\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(host.last_write_granted);
    // RIS clears session grants.
    feed(vt, "\033c");
    drain_reply_text(vt, reply, sizeof(reply));
    feed(vt, "\033]5522;type=write:id=g3:pw=c2VjcmV0:name=YXBw\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(!host.last_write_granted);
    // Explicit reset also clears grants.
    feed(vt, "\033]5522;type=write:id=g4:pw=c2VjcmV0:name=YXBw\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(host.last_write_granted);
    assert(vt_reset(vt));
    feed(vt, "\033]5522;type=write:id=g5:pw=c2VjcmV0:name=YXBw\033\\");
    feed(vt, "\033]5522;type=wdata\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(!host.last_write_granted);
    vt_destroy(vt);
}

static void test_kitty_clipboard_read_mime_aliases(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = "Hello",
        .read_available = true,
    };
    install_test_clipboard_host(vt, &host);
    char reply[4096];
    struct {
        const char *id;
        const char *payload;
        const char *mime;
        const char *mime_b64;
    } cases[] = {
        { "a1", "VEVYVA==", "TEXT", "VEVYVA==" },
        { "a2", "VVRGOF9TVFJJTkc=", "UTF8_STRING", "VVRGOF9TVFJJTkc=" },
        { "a3", "U1RSSU5H", "STRING", "U1RSSU5H" },
        { "a4", "dGV4dC9wbGFpbjtjaGFyc2V0PXV0Zi04", "text/plain;charset=utf-8",
          "dGV4dC9wbGFpbjtjaGFyc2V0PXV0Zi04" },
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        char sequence[256];
        int n = snprintf(sequence, sizeof(sequence),
                         "\033]5522;type=read:id=%s;%s\033\\",
                         cases[i].id, cases[i].payload);
        assert(n > 0 && (size_t)n < sizeof(sequence));
        feed(vt, sequence);
        assert(host.read_mimes_len == 1 &&
               strcmp(host.read_mimes[0], cases[i].mime) == 0);
        drain_reply_text(vt, reply, sizeof(reply));
        char expected[512];
        int m = snprintf(expected, sizeof(expected),
            "\033]5522;type=read:status=OK:id=%s\033\\"
            "\033]5522;type=read:status=DATA:id=%s:mime=%s;SGVsbG8=\033\\"
            "\033]5522;type=read:status=DONE:id=%s\033\\",
            cases[i].id, cases[i].id, cases[i].mime_b64, cases[i].id);
        assert(m > 0 && (size_t)m < sizeof(expected));
        assert(strcmp(reply, expected) == 0);
    }

    // Every requested text alias is served in order; non-text requests are ignored.
    feed(vt, "\033]5522;type=read:id=a5;VEVYVCBVVEY4X1NUUklORw==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(count_substrings(reply, "status=DATA") == 2);
    assert(strstr(reply, "mime=VEVYVA==;SGVsbG8=") != NULL);
    assert(strstr(reply, "mime=VVRGOF9TVFJJTkc=;SGVsbG8=") != NULL);
    assert(strstr(reply, "status=DONE:id=a5") != NULL);

    feed(vt, "\033]5522;type=read:id=a6;aW1hZ2UvcG5nIFRFWFQ=\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(count_substrings(reply, "status=DATA") == 1);
    assert(strstr(reply, "mime=VEVYVA==;SGVsbG8=") != NULL);
    assert(strstr(reply, "aW1hZ2UvcG5n") == NULL);
    vt_destroy(vt);
}

static void test_kitty_paste_events(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = "Ghostty",
        .read_available = true,
    };
    install_test_clipboard_host(vt, &host);
    feed(vt, "\033[?5522h");
    bool enabled = false;
    assert(vt_mode(vt, VT_MODE_KITTY_PASTE_EVENTS, &enabled) && enabled);
    char stream[8192];
    drain_reply_text(vt, stream, sizeof(stream));

    bool pasted = false;
    assert(vt_paste_text(vt, (const uint8_t *)"secret", 6, true, &pasted) == 0);
    assert(pasted);
    drain_stream_text(vt, stream, sizeof(stream));
    assert(strstr(stream, "\033]5522;type=read:status=OK:pw=") == stream);
    assert(strstr(stream, "secret") == NULL);
    assert(host.reads == 0);
    const char *pw_start = strstr(stream, "pw=") + 3;
    const char *pw_end = strstr(pw_start, "\033\\");
    assert(pw_end && pw_end > pw_start);
    char pw[64];
    size_t pw_len = (size_t)(pw_end - pw_start);
    assert(pw_len < sizeof(pw));
    memcpy(pw, pw_start, pw_len);
    pw[pw_len] = 0;

    char sequence[256];
    int length = snprintf(sequence, sizeof(sequence),
        "\033]5522;type=read:pw=%s:name=UGFzdGUgZXZlbnQ=;dGV4dC9wbGFpbg==\033\\", pw);
    assert(length > 0 && (size_t)length < sizeof(sequence));
    feed(vt, sequence);
    assert(host.reads == 1 && host.last_read_granted);
    drain_stream_text(vt, stream, sizeof(stream));
    assert(strstr(stream, ";R2hvc3R0eQ==\033\\") != NULL);
    feed(vt, sequence);
    assert(host.reads == 2 && !host.last_read_granted);

    // A text-only paste with mode 5522 disabled still writes bracketed data.
    feed(vt, "\033[?5522l");
    drain_stream_text(vt, stream, sizeof(stream));
    assert(vt_paste_text(vt, (const uint8_t *)"plain", 5, true, &pasted) == 0);
    assert(pasted);
    drain_stream_text(vt, stream, sizeof(stream));
    assert(strcmp(stream, "plain") == 0);
    vt_destroy(vt);
}

static void test_kitty_clipboard_image_read_and_list(void) {
    static const uint8_t png[] = {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = "Hello",
        .read_available = true,
        .read_image = png,
        .read_image_len = sizeof(png),
        .read_image_available = true,
    };
    install_test_clipboard_host(vt, &host);
    char reply[4096];

    feed(vt, "\033]5522;type=read:id=img;aW1hZ2UvcG5n\033\\");
    assert(host.read_mimes_len == 1 && strcmp(host.read_mimes[0], "image/png") == 0);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply,
        "\033]5522;type=read:status=OK:id=img\033\\"
        "\033]5522;type=read:status=DATA:id=img:mime=aW1hZ2UvcG5n;iVBORw0KGgo=\033\\"
        "\033]5522;type=read:status=DONE:id=img\033\\") == 0);

    // Mixed requests serve both representations in requested order.
    feed(vt, "\033]5522;type=read:id=mix;dGV4dC9wbGFpbiBpbWFnZS9wbmc=\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(count_substrings(reply, "status=DATA") == 2);
    const char *text_data = strstr(reply, "mime=dGV4dC9wbGFpbg==;SGVsbG8=");
    const char *image_data = strstr(reply, "mime=aW1hZ2UvcG5n;iVBORw0KGgo=");
    assert(text_data && image_data && text_data < image_data);
    assert(strstr(reply, "status=DONE:id=mix") != NULL);

    // Listings advertise text/plain then image/png when both are available.
    feed(vt, "\033]5522;type=read:id=lst;LiB0ZXh0L3BsYWluIGltYWdlL3BuZw==\033\\");
    assert(host.last_read_list);
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strstr(reply, ":mime=Lg==;dGV4dC9wbGFpbiBpbWFnZS9wbmcK") != NULL);

    // Image-only listings omit text/plain when only the image is available.
    host.read_text = NULL;
    host.read_available = false;
    feed(vt, "\033]5522;type=read:id=imglist;Lg==\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strstr(reply, ":mime=Lg==;aW1hZ2UvcG5nCg==") != NULL);
    assert(strstr(reply, "dGV4dC9wbGFpbg") == NULL);

    // An image request with no image data must not fall back to unrequested text.
    host.read_image = NULL;
    host.read_image_len = 0;
    host.read_image_available = false;
    host.read_text = "Hello";
    host.read_available = true;
    feed(vt, "\033]5522;type=read:id=none;aW1hZ2UvcG5n\033\\");
    drain_reply_text(vt, reply, sizeof(reply));
    assert(strcmp(reply,
        "\033]5522;type=read:status=OK:id=none\033\\"
        "\033]5522;type=read:status=DONE:id=none\033\\") == 0);
    vt_destroy(vt);
}

static void test_kitty_clipboard_image_paste_and_read(void) {
    static const uint8_t png[] = {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_image = png,
        .read_image_len = sizeof(png),
        .read_image_available = true,
    };
    install_test_clipboard_host(vt, &host);
    feed(vt, "\033[?5522h");
    char *stream = malloc(VT_STREAM_REPLY_LIMIT + 1);
    assert(stream);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);

    bool pasted = false;
    assert(vt_paste_image(vt, png, sizeof(png), &pasted) == 0);
    assert(pasted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    assert(strstr(stream, "\033]5522;type=read:status=OK:pw=") == stream);
    assert(strstr(stream, ":mime=Lg==:pw=") != NULL);
    assert(strstr(stream, ";aW1hZ2UvcG5nCg==") != NULL);
    assert(strstr(stream, "iVBORw0KGgo=") == NULL);
    assert(host.reads == 0);
    const char *pw_start = strstr(stream, "pw=") + 3;
    const char *pw_end = strstr(pw_start, "\033\\");
    assert(pw_end && pw_end > pw_start);
    char pw[64];
    size_t pw_len = (size_t)(pw_end - pw_start);
    assert(pw_len < sizeof(pw));
    memcpy(pw, pw_start, pw_len);
    pw[pw_len] = 0;

    char sequence[256];
    int length = snprintf(sequence, sizeof(sequence),
        "\033]5522;type=read:pw=%s:name=UGFzdGUgZXZlbnQ=;aW1hZ2UvcG5n\033\\", pw);
    assert(length > 0 && (size_t)length < sizeof(sequence));
    feed(vt, sequence);
    assert(host.reads == 1 && host.last_read_granted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    assert(strstr(stream, "status=OK") != NULL);
    assert(strstr(stream, ":mime=aW1hZ2UvcG5n;iVBORw0KGgo=") != NULL);
    assert(strstr(stream, "status=DONE") != NULL);
    feed(vt, sequence);
    assert(host.reads == 2 && !host.last_read_granted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);

    // RIS clears the one-time password grant from a paste event.
    assert(vt_paste_image(vt, png, sizeof(png), &pasted) == 0 && pasted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    const char *ris_pw = strstr(stream, "pw=") + 3;
    const char *ris_end = strstr(ris_pw, "\033\\");
    assert(ris_end && ris_end > ris_pw && (size_t)(ris_end - ris_pw) < sizeof(pw));
    pw_len = (size_t)(ris_end - ris_pw);
    memcpy(pw, ris_pw, pw_len);
    pw[pw_len] = 0;
    feed(vt, "\033c");
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    assert(snprintf(sequence, sizeof(sequence),
        "\033]5522;type=read:pw=%s:name=UGFzdGUgZXZlbnQ=;aW1hZ2UvcG5n\033\\", pw) > 0);
    feed(vt, sequence);
    assert(host.reads == 3 && !host.last_read_granted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);

    // Explicit reset also clears grants.
    feed(vt, "\033[?5522h");
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    assert(vt_paste_image(vt, png, sizeof(png), &pasted) == 0 && pasted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    const char *reset_pw = strstr(stream, "pw=") + 3;
    const char *reset_end = strstr(reset_pw, "\033\\");
    assert(reset_end && reset_end > reset_pw && (size_t)(reset_end - reset_pw) < sizeof(pw));
    pw_len = (size_t)(reset_end - reset_pw);
    memcpy(pw, reset_pw, pw_len);
    pw[pw_len] = 0;
    assert(vt_reset(vt));
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    assert(snprintf(sequence, sizeof(sequence),
        "\033]5522;type=read:pw=%s:name=UGFzdGUgZXZlbnQ=;aW1hZ2UvcG5n\033\\", pw) > 0);
    feed(vt, sequence);
    assert(host.reads == 4 && !host.last_read_granted);
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);

    // Mode 5522 disabled writes nothing for an image paste.
    feed(vt, "\033[?5522h\033[?5522l");
    drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1);
    pasted = true;
    assert(vt_paste_image(vt, png, sizeof(png), &pasted) == 0);
    assert(!pasted);
    assert(drain_stream_text(vt, stream, VT_STREAM_REPLY_LIMIT + 1) == 0);

    // Null, empty and oversized images are rejected without writing.
    pasted = true;
    assert(vt_paste_image(vt, NULL, 0, &pasted) == -1 && !pasted);
    assert(vt_paste_image(vt, png, 0, &pasted) == -1 && !pasted);
    uint8_t *oversize = malloc(VT_CLIPBOARD_IMAGE_LIMIT + 1);
    assert(oversize);
    memset(oversize, 0x5a, VT_CLIPBOARD_IMAGE_LIMIT + 1);
    pasted = true;
    assert(vt_paste_image(vt, oversize, VT_CLIPBOARD_IMAGE_LIMIT + 1, &pasted) == -1);
    assert(!pasted && vt_stream_reply_count(vt) == 0);
    free(oversize);
    free(stream);
    vt_destroy(vt);
}

static void test_kitty_clipboard_image_max_read(void) {
    uint8_t *image = malloc(VT_CLIPBOARD_IMAGE_LIMIT);
    char *text = malloc(VT_CLIPBOARD_TEXT_LIMIT + 1);
    assert(image && text);
    for (size_t i = 0; i < VT_CLIPBOARD_IMAGE_LIMIT; i++)
        image[i] = (uint8_t)(i * 31u);
    memset(text, 'A', VT_CLIPBOARD_TEXT_LIMIT);
    text[VT_CLIPBOARD_TEXT_LIMIT] = 0;

    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = text,
        .read_available = true,
        .read_image = image,
        .read_image_len = VT_CLIPBOARD_IMAGE_LIMIT,
        .read_image_available = true,
    };
    install_test_clipboard_host(vt, &host);
    char *out = malloc(VT_STREAM_REPLY_LIMIT + 1);
    assert(out);

    feed(vt, "\033]5522;type=read:id=big;aW1hZ2UvcG5n\033\\");
    assert(!vt->stream_fatal);
    size_t pending = vt_stream_reply_count(vt);
    assert(pending > VT_CLIPBOARD_IMAGE_LIMIT);
    assert(pending <= VT_STREAM_REPLY_LIMIT);
    assert(vt_stream_drain(vt, (uint8_t *)out, pending) == pending);
    out[pending] = 0;
    assert(count_substrings(out, "status=DATA") == VT_CLIPBOARD_IMAGE_LIMIT / 4096);
    assert(strstr(out, "status=DONE:id=big") != NULL);

    // Max image plus three max text aliases stay inside the stream reply limit.
    feed(vt, "\033]5522;type=read:id=worst;"
             "dGV4dC9wbGFpbiBVVEY4X1NUUklORyBTVFJJTkcgaW1hZ2UvcG5n\033\\");
    assert(!vt->stream_fatal);
    pending = vt_stream_reply_count(vt);
    assert(pending > VT_CLIPBOARD_IMAGE_LIMIT);
    assert(pending <= VT_STREAM_REPLY_LIMIT);
    assert(vt_stream_drain(vt, (uint8_t *)out, pending) == pending);
    out[pending] = 0;
    assert(count_substrings(out, "status=DATA") == 304);
    assert(strstr(out, "status=DONE:id=worst") != NULL);
    free(out);
    free(text);
    free(image);
    vt_destroy(vt);
}

typedef struct {
    int frees;
} FreeProbe;

static void free_probe(void *userdata) {
    ((FreeProbe *)userdata)->frees++;
}

static void test_clipboard_host_failure_and_ownership(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    GhosttyTerminal saved = vt->terminal;
    FreeProbe first = {0}, second = {0}, failed = {0}, destroyed = {0}, null_vt = {0};
    VtClipboardHost host = {
        .userdata = &first,
        .free_userdata = free_probe,
    };
    assert(vt_set_clipboard_host(vt, &host));
    assert(first.frees == 0);

    host.userdata = &second;
    assert(vt_set_clipboard_host(vt, &host));
    assert(first.frees == 1 && second.frees == 0);

    // A failed option install still releases the new userdata exactly once.
    vt->terminal = NULL;
    host.userdata = &failed;
    assert(!vt_set_clipboard_host(vt, &host));
    assert(failed.frees == 1 && second.frees == 1 && first.frees == 1);
    assert(!vt->clipboard_host_set);
    vt->terminal = saved;

    host.userdata = &destroyed;
    assert(vt_set_clipboard_host(vt, &host));
    assert(destroyed.frees == 0);
    vt_destroy(vt);
    assert(destroyed.frees == 1);

    host.userdata = &null_vt;
    assert(!vt_set_clipboard_host(NULL, &host));
    assert(null_vt.frees == 1);
}

static void test_clipboard_write_contents_bounds(void) {
    assert(VT_CLIPBOARD_WRITE_MAX_CONTENTS == 128);
    GhosttyClipboardContent source[128];
    for (size_t i = 0; i < 128; i++) {
        source[i].mime = (GhosttyString){ .ptr = (const uint8_t *)"text/plain", .len = 10 };
        source[i].data = (GhosttyString){ .ptr = (const uint8_t *)"x", .len = 1 };
    }
    VtClipboardContent stack[8];
    VtClipboardContent *out = (VtClipboardContent *)0x1;
    assert(vt_copy_clipboard_contents(NULL, 0, stack, 8, &out) == VT_CLIPBOARD_RESULT_SUCCESS);
    assert(out == stack);
    assert(vt_copy_clipboard_contents(source, 8, stack, 8, &out) == VT_CLIPBOARD_RESULT_SUCCESS);
    assert(out == stack && out[7].mime_length == 10 && out[7].data_length == 1);
    assert(vt_copy_clipboard_contents(source, 9, stack, 8, &out) == VT_CLIPBOARD_RESULT_SUCCESS);
    assert(out != stack && out[8].data == source[8].data.ptr);
    free(out);
    out = NULL;
    assert(vt_copy_clipboard_contents(source, 128, NULL, 0, &out) == VT_CLIPBOARD_RESULT_SUCCESS);
    assert(out && out[127].mime_length == 10);
    free(out);
    out = (VtClipboardContent *)0x1;
    assert(vt_copy_clipboard_contents(source, 129, stack, 8, &out) == VT_CLIPBOARD_RESULT_UNSUPPORTED);
    assert(out == NULL);
    out = (VtClipboardContent *)0x1;
    assert(vt_copy_clipboard_contents(source, SIZE_MAX, stack, 8, &out) == VT_CLIPBOARD_RESULT_IO_ERROR);
    assert(out == NULL);
    out = (VtClipboardContent *)0x1;
    assert(vt_copy_clipboard_contents(NULL, 1, stack, 8, &out) == VT_CLIPBOARD_RESULT_IO_ERROR);
    assert(out == NULL);
}

static void test_clipboard_host_osc52_and_large_read(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    TestClipboardHost host = {
        .read_result = VT_CLIPBOARD_RESULT_SUCCESS,
        .read_text = "Hello",
        .read_available = true,
    };
    install_test_clipboard_host(vt, &host);
    char reply[4096];

    // OSC 52 reads use the host callback and encode the clipboard text.
    feed(vt, "\033]52;c;?\033\\");
    assert(host.reads == 1);
    assert(drain_reply_text(vt, reply, sizeof(reply)) > 0);
    assert(strcmp(reply, "\033]52;c;SGVsbG8=\033\\") == 0);

    char *big = malloc(VT_CLIPBOARD_TEXT_LIMIT + 1);
    char *out = malloc(160000);
    assert(big && out);
    memset(big, 'A', VT_CLIPBOARD_TEXT_LIMIT);
    big[VT_CLIPBOARD_TEXT_LIMIT] = 0;
    host.read_text = big;
    host.read_available = true;

    feed(vt, "\033]52;c;?\033\\");
    size_t got = drain_reply_text(vt, out, 160000);
    assert(got > 87384 && strstr(out, "\033]52;c;") == out);

    const char *kitty_read = "\033]5522;type=read:id=m;dGV4dC9wbGFpbg==\033\\";
    assert(vt_feed(vt, (const uint8_t *)kitty_read, strlen(kitty_read)));
    got = drain_reply_text(vt, out, 160000);
    assert(got > 87384);
    assert(count_substrings(out, "status=DATA") == 16);
    assert(strstr(out, "status=DONE") != NULL);

    // Backlog larger than the reserve pauses without FATAL, and legacy feed
    // refuses without consuming while its stream reserve is occupied.
    uint8_t queries[4096];
    for (size_t i = 0; i < sizeof(queries); i += 4)
        memcpy(queries + i, "\033[6n", 4);
    while (true) {
        size_t consumed = 0;
        VtFeedStatus status = vt_feed_chunked(vt, queries, sizeof(queries), &consumed);
        assert(status != VT_FEED_STATUS_FATAL);
        assert(consumed <= sizeof(queries));
        if (status == VT_FEED_STATUS_PAUSED) break;
        assert(status == VT_FEED_STATUS_OK && consumed == sizeof(queries));
    }
    size_t backlog = vt_stream_reply_count(vt);
    assert(backlog > VT_STREAM_REPLY_LIMIT - VT_STREAM_REPLY_RESERVE);
    assert(!vt_feed(vt, (const uint8_t *)kitty_read, strlen(kitty_read)));
    assert(!vt->stream_fatal && vt_stream_reply_count(vt) == backlog);
    size_t consumed = 0;
    VtFeedStatus status = vt_feed_chunked(vt, (const uint8_t *)kitty_read,
                                          strlen(kitty_read), &consumed);
    assert(status == VT_FEED_STATUS_PAUSED && consumed == 0);
    assert(!vt->stream_fatal);

    char *drained = malloc(backlog + 1);
    assert(drained);
    size_t drained_total = 0;
    while (drained_total < backlog) {
        size_t n = vt_stream_drain(vt, (uint8_t *)drained + drained_total,
                                   backlog - drained_total);
        assert(n > 0);
        drained_total += n;
    }
    assert(vt_stream_reply_count(vt) == 0);
    free(drained);

    status = vt_feed_chunked(vt, (const uint8_t *)kitty_read, strlen(kitty_read), &consumed);
    assert(status == VT_FEED_STATUS_OK && consumed == strlen(kitty_read));
    size_t length = 0;
    while (vt_stream_reply_count(vt) > 0) {
        size_t n = vt_stream_drain(vt, (uint8_t *)out + length, 160000 - length - 1);
        assert(n > 0);
        length += n;
    }
    out[length] = 0;
    assert(length > 87384);
    assert(count_substrings(out, "status=DATA") == 16);
    assert(strstr(out, "status=DONE") != NULL);
    assert(!vt->stream_fatal);
    free(big);
    free(out);
    vt_destroy(vt);
}

static void test_paste_sanitizes_c0_c1_controls(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    char out[256];
    bool pasted = false;

    const uint8_t input[] = {
        'a', 0x00, 'b', 0x07, 'c', 0x08, 'd', 0x1b, 'e', 0x7f, 'f', 0xc2, 0x9b, 'g'
    };
    assert(vt_paste_text(vt, input, sizeof(input), true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) == strlen("a b c d e f g"));
    assert(strcmp(out, "a b c d e f g") == 0);

    feed(vt, "\033[?2004h");
    const uint8_t bracketed[] = {'a', '\t', 'b', '\n', 'c'};
    assert(vt_paste_text(vt, bracketed, sizeof(bracketed), true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) > 0);
    assert(strcmp(out, "\033[200~a\tb\nc\033[201~") == 0);

    const uint8_t framed[] = {'\033', '[', '2', '0', '0', '~', 'x'};
    assert(vt_paste_text(vt, framed, sizeof(framed), true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) > 0);
    assert(strcmp(out, "\033[200~ [200~x\033[201~") == 0);

    feed(vt, "\033[?2004l");
    const uint8_t plain[] = {'a', '\t', 'b', '\n', 'c', '\r', '\n', 'd'};
    assert(vt_paste_text(vt, plain, sizeof(plain), true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) > 0);
    assert(strcmp(out, "a\tb\rc\r\rd") == 0);
    vt_destroy(vt);
}

static void test_paste_framing_safety_and_cap(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    char out[70000];
    bool pasted = false;

    assert(vt_paste_text(vt, (const uint8_t *)"a\033b\nc\177", 6, true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) == 6);
    assert(strcmp(out, "a b\rc ") == 0);

    pasted = true;
    assert(vt_paste_text(vt, (const uint8_t *)"line\n", 5, false, &pasted) == 2);
    assert(!pasted && vt_stream_reply_count(vt) == 0);

    feed(vt, "\033[?2004h");
    assert(vt_paste_text(vt, (const uint8_t *)"a\033b\nc", 5, true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) > 0);
    assert(strcmp(out, "\033[200~a b\nc\033[201~") == 0);

    pasted = true;
    assert(vt_paste_text(vt, (const uint8_t *)"x\033[201~y", 8, false, &pasted) == 2);
    assert(!pasted && vt_stream_reply_count(vt) == 0);
    assert(vt_paste_text(vt, (const uint8_t *)"x\033[201~y", 8, true, &pasted) == 0);
    assert(pasted);
    assert(drain_stream_text(vt, out, sizeof(out)) > 0);
    assert(strcmp(out, "\033[200~x [201~y\033[201~") == 0);

    feed(vt, "\033[?2004l");
    char *max_text = malloc(VT_PASTE_TEXT_LIMIT + 2);
    assert(max_text);
    memset(max_text, 'p', VT_PASTE_TEXT_LIMIT + 1);
    max_text[VT_PASTE_TEXT_LIMIT + 1] = 0;
    pasted = true;
    assert(vt_paste_text(vt, (const uint8_t *)max_text, VT_PASTE_TEXT_LIMIT + 1,
                         true, &pasted) == -1);
    assert(!pasted && vt_stream_reply_count(vt) == 0);
    assert(vt_paste_text(vt, (const uint8_t *)max_text, VT_PASTE_TEXT_LIMIT,
                         true, &pasted) == 0);
    assert(pasted);
    size_t length = drain_stream_text(vt, out, sizeof(out));
    assert(length == VT_PASTE_TEXT_LIMIT);
    assert(out[0] == 'p' && out[length - 1] == 'p');
    free(max_text);
    vt_destroy(vt);
}

static void test_progress_state(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    int32_t state = 7, percent = 7;
    bool valid = true;
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(!valid && state == GHOSTTY_TERMINAL_PROGRESS_STATE_REMOVE && percent == -1);
    assert(!vt_get_progress(NULL, &state, &percent, &valid));
    assert(!vt_get_progress(vt, NULL, &percent, &valid));
    assert(!vt_get_progress(vt, &state, NULL, &valid));
    assert(!vt_get_progress(vt, &state, &percent, NULL));

    feed(vt, "\033]9;4;1");
    feed(vt, ";42\007");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(valid && state == GHOSTTY_TERMINAL_PROGRESS_STATE_SET && percent == 42);
    assert(vt_notification_count(vt) == 0);

    feed(vt, "\033]9;4;3\033\\");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(valid && state == GHOSTTY_TERMINAL_PROGRESS_STATE_INDETERMINATE && percent == -1);
    feed(vt, "\033]9;4;2;7\007");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(valid && state == GHOSTTY_TERMINAL_PROGRESS_STATE_ERROR && percent == 7);
    feed(vt, "\033]9;4;4;75\033\\");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(valid && state == GHOSTTY_TERMINAL_PROGRESS_STATE_PAUSE && percent == 75);

    feed(vt, "\033]9;4;0;\033\\");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(!valid && percent == -1);

    feed(vt, "\033]9;4;1;88\033\\\033c");
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(!valid && percent == -1);
    feed(vt, "\033]9;4;1;88\033\\");
    assert(vt_reset(vt));
    assert(vt_get_progress(vt, &state, &percent, &valid));
    assert(!valid && percent == -1);
    vt_destroy(vt);
}

static void test_render_hold_and_modes(void) {
    GhosttyVt *vt = vt_create_pixels(10, 4, 9, 18);
    assert(vt);
    bool on = true;
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && !on);
    assert(vt_mode(vt, VT_MODE_FOCUS_EVENT, &on) && !on);
    assert(vt_mode(vt, VT_MODE_REPORT_COLOR_SCHEME, &on) && !on);
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && !on);
    assert(!vt_mode(vt, 0x8000, &on));
    assert(!vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, NULL));
    assert(!vt_mode(NULL, VT_MODE_SYNCHRONIZED_OUTPUT, &on));
    assert(!vt_render_held(NULL));

    feed(vt, "\033[?2026h");
    assert(vt_render_held(vt));
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && on);
    feed(vt, "\033[?2026h");
    assert(vt_render_held(vt));
    feed(vt, "\033[?20");
    feed(vt, "26l");
    assert(!vt_render_held(vt));
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && !on);

    feed(vt, "\033[?2026h");
    assert(vt_resize_pixels(vt, 12, 5, 11, 19));
    assert(!vt_render_held(vt));
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && !on);
    feed(vt, "\033[?2026h");
    assert(vt_resize(vt, 10, 4));
    assert(!vt_render_held(vt));

    feed(vt, "\033[?2026h");
    assert(vt_render_held(vt));
    feed(vt, "\033c");
    assert(!vt_render_held(vt));
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && !on);

    feed(vt, "\033[?2026h");
    assert(vt_render_held(vt));
    assert(vt_reset(vt));
    assert(!vt_render_held(vt));
    assert(vt_mode(vt, VT_MODE_SYNCHRONIZED_OUTPUT, &on) && !on);
    vt_destroy(vt);
}

static void test_focus_and_color_scheme(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt);
    bool on = true;
    uint8_t focus[VT_FOCUS_OUTPUT_LIMIT];
    size_t length = 99;
    assert(!vt_encode_focus(vt, true, focus, &length));
    assert(length == 0);
    feed(vt, "\033[?10");
    feed(vt, "04h");
    assert(vt_mode(vt, VT_MODE_FOCUS_EVENT, &on) && on);
    assert(vt_encode_focus(vt, true, focus, &length));
    assert(length == 3 && memcmp(focus, "\033[I", 3) == 0);
    assert(vt_encode_focus(vt, false, focus, &length));
    assert(length == 3 && memcmp(focus, "\033[O", 3) == 0);
    assert(!vt_encode_focus(vt, true, NULL, &length));
    assert(!vt_encode_focus(vt, true, focus, NULL));
    assert(!vt_encode_focus(NULL, true, focus, &length));
    feed(vt, "\033c");
    assert(vt_mode(vt, VT_MODE_FOCUS_EVENT, &on) && !on);
    assert(!vt_encode_focus(vt, true, focus, &length));
    assert(length == 0);
    feed(vt, "\033[?1004h");
    assert(vt_reset(vt));
    assert(vt_mode(vt, VT_MODE_FOCUS_EVENT, &on) && !on);
    assert(!vt_encode_focus(vt, true, focus, &length) && length == 0);

    uint8_t scheme[VT_COLOR_SCHEME_OUTPUT_LIMIT];
    expect_reply(vt, "");
    feed(vt, "\033[?996n");
    expect_reply(vt, "");
    assert(!vt_set_color_scheme(NULL, true, true));
    assert(vt_set_color_scheme(vt, true, true));
    assert(!vt_encode_color_scheme(vt, scheme, &length));
    assert(length == 0);
    feed(vt, "\033[?996n");
    expect_reply(vt, "\033[?997;1n");
    feed(vt, "\033[?99");
    feed(vt, "6n");
    expect_reply(vt, "\033[?997;1n");

    feed(vt, "\033[?2031h");
    assert(vt_mode(vt, VT_MODE_REPORT_COLOR_SCHEME, &on) && on);
    assert(vt_encode_color_scheme(vt, scheme, &length));
    assert(length == 9 && memcmp(scheme, "\033[?997;1n", 9) == 0);
    assert(vt_set_color_scheme(vt, true, false));
    feed(vt, "\033[?996n");
    expect_reply(vt, "\033[?997;2n");
    assert(vt_encode_color_scheme(vt, scheme, &length));
    assert(length == 9 && memcmp(scheme, "\033[?997;2n", 9) == 0);
    assert(!vt_encode_color_scheme(vt, NULL, &length));
    assert(!vt_encode_color_scheme(vt, scheme, NULL));

    assert(vt_set_color_scheme(vt, false, true));
    feed(vt, "\033[?996n");
    expect_reply(vt, "");
    assert(!vt_encode_color_scheme(vt, scheme, &length) && length == 0);

    // Host color scheme survives RIS and explicit reset; mode 2031 does not.
    assert(vt_set_color_scheme(vt, true, true));
    feed(vt, "\033c");
    assert(vt_mode(vt, VT_MODE_REPORT_COLOR_SCHEME, &on) && !on);
    assert(!vt_encode_color_scheme(vt, scheme, &length));
    feed(vt, "\033[?996n");
    expect_reply(vt, "\033[?997;1n");
    feed(vt, "\033[?2031h");
    assert(vt_reset(vt));
    assert(vt_mode(vt, VT_MODE_REPORT_COLOR_SCHEME, &on) && !on);
    assert(!vt_encode_color_scheme(vt, scheme, &length));
    feed(vt, "\033[?996n");
    expect_reply(vt, "\033[?997;1n");
    vt_destroy(vt);
}

static int encode_mouse(GhosttyVt *vt, int32_t action, int32_t button, int32_t mods,
                        int32_t column, int32_t row,
                        uint8_t out[VT_MOUSE_OUTPUT_LIMIT], size_t *length) {
    VtMouseInput input = {
        .action = action,
        .button = button,
        .mods = mods,
        .column = column,
        .row = row,
    };
    *length = 0;
    return vt_encode_mouse(vt, &input, out, length);
}

static void expect_mouse(GhosttyVt *vt, int32_t action, int32_t button, int32_t mods,
                         int32_t column, int32_t row,
                         const uint8_t *expected, size_t expected_len) {
    uint8_t out[VT_MOUSE_OUTPUT_LIMIT];
    size_t length = 0;
    assert(encode_mouse(vt, action, button, mods, column, row, out, &length) == 0);
    assert(length == expected_len);
    if (length) assert(memcmp(out, expected, length) == 0);
}

static void expect_mouse_tracking(GhosttyVt *vt, bool active) {
    VtState state;
    assert(vt_get_state(vt, &state));
    assert(((state.flags & VT_STATE_MOUSE_TRACKING) != 0) == active);
}

static void expect_mouse_state(GhosttyVt *vt, int32_t shape, int32_t shift_capture) {
    int32_t got_shape, got_shift_capture;
    assert(vt_get_mouse_state(vt, &got_shape, &got_shift_capture));
    assert(got_shape == shape);
    assert(got_shift_capture == shift_capture);
}

static void test_mouse_shape_and_shift_capture(void) {
    GhosttyVt *vt = vt_create(10, 4);
    assert(vt != NULL);
    int32_t shape, shift_capture;
    assert(!vt_get_mouse_state(NULL, &shape, &shift_capture));
    assert(!vt_get_mouse_state(vt, NULL, &shift_capture));
    assert(!vt_get_mouse_state(vt, &shape, NULL));
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);

    // OSC 22 replaces the requested shape; unknown names leave it unchanged.
    feed(vt, "\033]22;pointer\007");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_POINTER, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    feed(vt, "\033]22;xterm\033\\");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    feed(vt, "\033]22;not-a-shape\007");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    feed(vt, "\033]8;;https://example.com\033\\link\033]8;;\033\\");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    // An incomplete OSC does not update the shape before its terminator.
    feed(vt, "\033]22;wait");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    feed(vt, "\007");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_WAIT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    // Empty OSC 22 and explicit reset restore the initial text shape.
    feed(vt, "\033]22;\007");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    feed(vt, "\033]22;crosshair\007");
    assert(vt_reset(vt));
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);

    // XTSHIFTESCAPE toggles capture and ignores invalid commands.
    feed(vt, "\033[>1s");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_TRUE);
    feed(vt, "\033[>0s");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_FALSE);
    feed(vt, "\033[>2s");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_FALSE);
    feed(vt, "\033[>s");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_FALSE);
    feed(vt, "\033[>1s\033]22;zoom-out\007");
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_ZOOM_OUT, VT_MOUSE_SHIFT_CAPTURE_TRUE);
    // RIS clears XTSHIFTESCAPE; explicit reset clears both shape and capture.
    feed(vt, "\033c");
    assert(vt_get_mouse_state(vt, &shape, &shift_capture));
    assert(shift_capture == VT_MOUSE_SHIFT_CAPTURE_UNSET);
    assert(shape == GHOSTTY_MOUSE_SHAPE_ZOOM_OUT);
    feed(vt, "\033[>1s");
    assert(vt_reset(vt));
    expect_mouse_state(vt, GHOSTTY_MOUSE_SHAPE_TEXT, VT_MOUSE_SHIFT_CAPTURE_UNSET);
    vt_destroy(vt);
}

static void test_mouse_encoding(void) {
    GhosttyVt *vt = vt_create_pixels(10, 4, 8, 16);
    assert(vt != NULL);
    expect_mouse_tracking(vt, false);

    // Inactive tracking produces no bytes.
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);

    feed(vt, "\033[?1000h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[M #\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_RELEASE, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[M##\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT,
                 (1 << 0) | (1 << 1), 3, 2,
                 (const uint8_t *)"\033[M4#\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_RIGHT, 0, 3, 2,
                 (const uint8_t *)"\033[M\x22#\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_MIDDLE, 0, 3, 2,
                 (const uint8_t *)"\033[M\x21#\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_FOUR, 0, 3, 2,
                 (const uint8_t *)"\033[M\x60#\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_FIVE, 0, 3, 2,
                 (const uint8_t *)"\033[M\x61#\"", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 0, 0,
                 (const uint8_t *)"\033[M !!", 6);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 99, 99,
                 (const uint8_t *)"\033[M *$", 6);

    feed(vt, "\033[?1006h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[<0;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_RELEASE, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[<0;3;2m", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 4, 2, NULL, 0);

    feed(vt, "\033[?1002h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 4, 2,
                 (const uint8_t *)"\033[<32;4;2M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 4, 2, NULL, 0);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT,
                 (1 << 0) | (1 << 2), 5, 2,
                 (const uint8_t *)"\033[<44;5;2M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 1 << 1, 6, 2,
                 (const uint8_t *)"\033[<48;6;2M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_RIGHT, 0, 3, 2,
                 (const uint8_t *)"\033[<2;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_MIDDLE, 0, 3, 2,
                 (const uint8_t *)"\033[<1;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_FOUR, 0, 1, 1,
                 (const uint8_t *)"\033[<64;1;1M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_FIVE, 0, 1, 1,
                 (const uint8_t *)"\033[<65;1;1M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_SIX, 0, 3, 2,
                 (const uint8_t *)"\033[<66;3;2M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_NINE, 0, 3, 2,
                 (const uint8_t *)"\033[<129;3;2M", 11);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 0, 0,
                 (const uint8_t *)"\033[<0;1;1M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 99, 99,
                 (const uint8_t *)"\033[<0;10;4M", 10);

    // Any-event mode reports buttonless hover motion, also deduplicated per cell.
    feed(vt, "\033[?1002l\033[?1003h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_UNKNOWN, 0, 3, 2,
                 (const uint8_t *)"\033[<35;3;2M", 10);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_UNKNOWN, 0, 3, 2, NULL, 0);

    // X10 tracking reports only left/middle/right presses and drops modifiers.
    feed(vt, "\033[?1000l\033[?1002l\033[?1003l\033[?9h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 1, 3, 2,
                 (const uint8_t *)"\033[<0;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_RELEASE, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_RIGHT, 0, 3, 2,
                 (const uint8_t *)"\033[<2;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_FOUR, 0, 3, 2, NULL, 0);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);

    // Inactive tracking drops events and reset restores the default modes.
    feed(vt, "\033[?9l");
    expect_mouse_tracking(vt, false);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);
    feed(vt, "\033[?1000h\033[?1006h");
    assert(vt_reset(vt));
    expect_mouse_tracking(vt, false);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2, NULL, 0);

    // Legacy transitions for UTF-8 and URxvt formats.
    feed(vt, "\033[?1000h\033[?1005h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[M #\"", 6);
    assert(vt_resize_pixels(vt, 300, 300, 8, 16));
    const uint8_t utf8_large[] = {0x1b, '[', 'M', 32, 0xc4, 0x80, 33};
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 224, 1,
                 utf8_large, sizeof(utf8_large));
    assert(vt_resize_pixels(vt, 10, 4, 8, 16));
    feed(vt, "\033[?1005l\033[?1015h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[32;3;2M", 9);
    expect_mouse(vt, VT_MOUSE_ACTION_RELEASE, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[35;3;2M", 9);
    feed(vt, "\033[?1015l\033[?1016h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_PRESS, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[<0;20;24M", 11);
    // SGR-Pixels reports pixel positions, so same-cell motion is never deduplicated.
    feed(vt, "\033[?1002h");
    expect_mouse_tracking(vt, true);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[<32;20;24M", 12);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 3, 2,
                 (const uint8_t *)"\033[<32;20;24M", 12);
    expect_mouse(vt, VT_MOUSE_ACTION_MOTION, VT_MOUSE_BUTTON_LEFT, 0, 4, 2,
                 (const uint8_t *)"\033[<32;28;24M", 12);

    // Validation and unsupported encoder paths return errors without output.
    uint8_t out[VT_MOUSE_OUTPUT_LIMIT];
    size_t length = 99;
    VtMouseInput valid = {
        .action = VT_MOUSE_ACTION_PRESS,
        .button = VT_MOUSE_BUTTON_LEFT,
        .column = 1,
        .row = 1,
    };
    VtMouseInput invalid = valid;
    invalid.action = 3;
    assert(vt_encode_mouse(vt, &invalid, out, &length) == -2 && length == 0);
    invalid = valid;
    invalid.button = 12;
    assert(vt_encode_mouse(vt, &invalid, out, &length) == -2 && length == 0);
    invalid = valid;
    invalid.mods = 1 << 10;
    assert(vt_encode_mouse(vt, &invalid, out, &length) == -2 && length == 0);
    assert(vt_encode_mouse(NULL, &valid, out, &length) == -2 && length == 0);
    assert(vt_encode_mouse(vt, NULL, out, &length) == -2 && length == 0);
    assert(vt_encode_mouse(vt, &valid, NULL, &length) == -2 && length == 0);
    assert(vt_encode_mouse(vt, &valid, out, NULL) == -2);
    vt_destroy(vt);
}

static void test_resize_request_and_2048(void) {
    GhosttyVt *vt = vt_create_pixels(10, 4, 9, 18);
    assert(vt);
    int32_t rows = 7, columns = 7;
    assert(!vt_take_resize_request(NULL, &rows, &columns));
    assert(!vt_take_resize_request(vt, NULL, &columns));
    assert(!vt_take_resize_request(vt, &rows, NULL));
    assert(!vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 0 && columns == 0);

    feed(vt, "\033[8;30;100t");
    assert(!vt_take_resize_request(vt, &rows, &columns));
    VtState state;
    assert(vt_get_state(vt, &state) && state.columns == 10 && state.rows == 4);
    assert(!vt_set_resize_window_enabled(NULL, true));
    assert(vt_set_resize_window_enabled(vt, true));

    feed(vt, "\033[8;2");
    feed(vt, "0;80t");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 20 && columns == 80);
    assert(!vt_take_resize_request(vt, &rows, &columns));
    assert(vt_get_state(vt, &state) && state.columns == 80 && state.rows == 20);

    feed(vt, "\033[8;30;100t\033[8;;120t");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 30 && columns == 120);
    feed(vt, "\033[8;0;0t");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 30 && columns == 120);
    feed(vt, "\033[?40h\033[?3h");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 30 && columns == 132);
    assert(vt_get_state(vt, &state) && state.columns == 132 && state.rows == 30);

    feed(vt, "\033[8;21;81t");
    assert(vt_set_resize_window_enabled(vt, false));
    assert(!vt_take_resize_request(vt, &rows, &columns));
    feed(vt, "\033[8;22;82t");
    assert(!vt_take_resize_request(vt, &rows, &columns));
    assert(vt_get_state(vt, &state) && state.columns == 81 && state.rows == 21);
    assert(vt_set_resize_window_enabled(vt, true));

    feed(vt, "\033[8;23;83t");
    feed(vt, "\033c");
    // RIS resets 132-column mode to 80; pending host sync matches the actual grid.
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 23 && columns == 80);
    assert(vt_get_state(vt, &state) && state.columns == 80 && state.rows == 23);
    feed(vt, "\033[8;24;84t");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 24 && columns == 84);
    feed(vt, "\033[8;25;85t");
    assert(vt_reset(vt));
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 25 && columns == 85);
    assert(vt_get_state(vt, &state) && state.columns == 85 && state.rows == 25);
    feed(vt, "\033[8;26;86t");
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 26 && columns == 86);
    assert(vt_get_state(vt, &state) && state.columns == 86 && state.rows == 26);
    assert(vt_resize_pixels(vt, 10, 4, 9, 18));

    bool on = true;
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && !on);
    feed(vt, "\033[?2048h");
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && on);
    expect_reply(vt, "\033[48;4;10;72;90t");
    assert(vt_resize_pixels(vt, 12, 5, 11, 19));
    expect_reply(vt, "\033[48;5;12;95;132t");
    feed(vt, "\033[?2048l");
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && !on);
    assert(vt_resize_pixels(vt, 10, 4, 9, 18));
    expect_reply(vt, "");

    feed(vt, "\033[?2048h");
    expect_reply(vt, "\033[48;4;10;72;90t");
    assert(vt_reset(vt));
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && !on);
    assert(vt_resize_pixels(vt, 11, 4, 9, 18));
    expect_reply(vt, "");
    feed(vt, "\033[?2048h");
    expect_reply(vt, "\033[48;4;11;72;99t");
    feed(vt, "\033c");
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && !on);
    assert(vt_resize_pixels(vt, 10, 4, 9, 18));
    expect_reply(vt, "");
    feed(vt, "\033[?2048h");
    expect_reply(vt, "\033[48;4;10;72;90t");

    // Enabling after a nearly full reply batch still sets the mode; overflow drops the batch.
    feed(vt, "\033[?2048l");
    char queries[682 * 4];
    for (size_t i = 0; i < 682; i++) memcpy(queries + i * 4, "\033[6n", 4);
    assert(vt_feed(vt, (const uint8_t *)queries, sizeof(queries)));
    assert(!vt_feed(vt, (const uint8_t *)"\033[?2048h", 8));
    uint8_t discarded[VT_REPLY_LIMIT];
    assert(vt_drain(vt, discarded) == 0);
    assert(vt_mode(vt, VT_MODE_IN_BAND_SIZE_REPORTS, &on) && on);
    feed(vt, "\033[?2048l");
    expect_reply(vt, "");
    feed(vt, "\033[?2048h");
    expect_reply(vt, "\033[48;4;10;72;90t");
    vt_destroy(vt);
}

static void test_resize_request_same_write_layout(void) {
    GhosttyVt *vt = vt_create_pixels(5, 3, 9, 18);
    assert(vt);
    // Disabled requests leave the grid and trailing output unchanged.
    feed(vt, "\033[8;4;40t\033[4;40HX");
    VtState state;
    assert(vt_get_state(vt, &state) && state.columns == 5 && state.rows == 3);

    assert(vt_set_resize_window_enabled(vt, true));
    feed(vt, "\033[8;4;40t\033[4;40HX");
    assert(vt_get_state(vt, &state) && state.columns == 40 && state.rows == 4);
    size_t count;
    int32_t *frame = snapshot(vt, &count);
    const int32_t x[] = {'X'};
    text(frame, count, 39, 3, x, 1);
    free(frame);

    // Oversized axes clamp before the trailing cursor position is processed.
    feed(vt, "\033[8;0;999t\033[4;512HZ");
    assert(vt_get_state(vt, &state) && state.columns == 512 && state.rows == 4);
    frame = snapshot(vt, &count);
    const int32_t z[] = {'Z'};
    text(frame, count, 511, 3, z, 1);
    free(frame);

    // DECCOLM's 132-column request lays out the rest of the same write at 132.
    feed(vt, "\033[?40h\033[?3h\033[1;132HX");
    assert(vt_get_state(vt, &state) && state.columns == 132 && state.rows == 4 &&
           state.cursor_col == 131 && state.cursor_row == 0);
    frame = snapshot(vt, &count);
    text(frame, count, 131, 0, x, 1);
    free(frame);
    int32_t rows = 0, columns = 0;
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 4 && columns == 132);

    feed(vt, "\033[8;0;0t");
    assert(vt_get_state(vt, &state) && state.columns == 132 && state.rows == 4);
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 4 && columns == 132);
    vt_destroy(vt);
}

static void test_resize_request_ris_same_write(void) {
    GhosttyVt *vt = vt_create_pixels(5, 3, 9, 18);
    assert(vt);
    assert(vt_set_resize_window_enabled(vt, true));

    // In-stream RIS keeps the already-applied grid and its pending host sync.
    feed(vt, "\033[8;6;44t\033c");
    VtState state;
    assert(vt_get_state(vt, &state) && state.columns == 44 && state.rows == 6);
    int32_t rows = 0, columns = 0;
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 6 && columns == 44);

    // DECCOLM followed by RIS in the same write resets to 80 columns; the
    // pending host sync still matches the resulting grid.
    feed(vt, "\033[?40h\033[?3h\033c");
    assert(vt_get_state(vt, &state) && state.columns == 80 && state.rows == 6);
    assert(vt_take_resize_request(vt, &rows, &columns));
    assert(rows == 6 && columns == 80);
    vt_destroy(vt);
}

static void expect_semantic_prompt(GhosttyVt *vt, size_t index, int32_t expected_kind,
                                   int32_t expected_prompt_kind, bool expected_has_exit,
                                   int32_t expected_exit, const char *expected_command,
                                   const char *expected_error) {
    int32_t kind = -1, prompt_kind = -1, exit_code = 99;
    bool has_exit = !expected_has_exit;
    uint8_t *command = NULL, *error = NULL;
    size_t command_length = 99, error_length = 99;
    assert(vt_copy_semantic_prompt(vt, index, &kind, &prompt_kind, &has_exit, &exit_code,
                                   &command, &command_length, &error, &error_length));
    assert(kind == expected_kind);
    assert(prompt_kind == expected_prompt_kind);
    assert(has_exit == expected_has_exit);
    assert(exit_code == expected_exit);
    assert(command_length == strlen(expected_command));
    assert(error_length == strlen(expected_error));
    assert(command[command_length] == 0 && error[error_length] == 0);
    if (command_length) assert(memcmp(command, expected_command, command_length) == 0);
    if (error_length) assert(memcmp(error, expected_error, error_length) == 0);
    free(command);
    free(error);
}

static void test_semantic_prompt_events(void) {
    GhosttyVt *vt = vt_create(20, 5);
    assert(vt);
    int32_t kind = 7, prompt_kind = 7, exit_code = 7;
    bool has_exit = true;
    uint8_t *command = (uint8_t *)1, *error = (uint8_t *)1;
    size_t command_length = 7, error_length = 7;
    assert(vt_semantic_prompt_count(NULL) == 0);
    vt_clear_semantic_prompts(NULL);
    assert(!vt_take_semantic_prompt_reset(NULL));
    assert(!vt_copy_semantic_prompt(vt, 0, &kind, &prompt_kind, &has_exit, &exit_code,
                                    &command, &command_length, &error, &error_length));
    assert(command == NULL && error == NULL);
    assert(vt_semantic_prompt_count(vt) == 0);

    // Split body: nothing is reported until the OSC completes.
    feed(vt, "\033]133;A;k=");
    assert(vt_semantic_prompt_count(vt) == 0);
    feed(vt, "r\007");
    assert(vt_semantic_prompt_count(vt) == 1);
    expect_semantic_prompt(vt, 0, VT_SEMANTIC_PROMPT_PROMPT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_RIGHT, false, 0, "", "");
    vt_clear_semantic_prompts(vt);
    assert(vt_semantic_prompt_count(vt) == 0);

    feed(vt, "\033]133;B\007");
    feed(vt, "\033]133;C;cmdline=$'echo bobr\\ kurwa'\033\\");
    feed(vt, "\033]133;C;cmdline_url=echo%20url\033\\");
    feed(vt, "\033]133;D;42;err=boom\007");
    feed(vt, "\033]133;D\007");
    assert(vt_semantic_prompt_count(vt) == 5);
    expect_semantic_prompt(vt, 0, VT_SEMANTIC_PROMPT_INPUT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "", "");
    expect_semantic_prompt(vt, 1, VT_SEMANTIC_PROMPT_OUTPUT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "echo bobr kurwa", "");
    expect_semantic_prompt(vt, 2, VT_SEMANTIC_PROMPT_OUTPUT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "echo url", "");
    expect_semantic_prompt(vt, 3, VT_SEMANTIC_PROMPT_COMMAND_END,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, true, 42, "", "boom");
    expect_semantic_prompt(vt, 4, VT_SEMANTIC_PROMPT_COMMAND_END,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "", "");
    vt_clear_semantic_prompts(vt);

    feed(vt, "\033]133;A\007");
    feed(vt, "\033]133;A;k=c\007");
    feed(vt, "\033]133;A;k=s\007");
    feed(vt, "\033]133;N\007");
    assert(vt_semantic_prompt_count(vt) == 4);
    expect_semantic_prompt(vt, 0, VT_SEMANTIC_PROMPT_PROMPT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "", "");
    expect_semantic_prompt(vt, 1, VT_SEMANTIC_PROMPT_PROMPT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_CONTINUATION, false, 0, "", "");
    expect_semantic_prompt(vt, 2, VT_SEMANTIC_PROMPT_PROMPT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_SECONDARY, false, 0, "", "");
    expect_semantic_prompt(vt, 3, VT_SEMANTIC_PROMPT_PROMPT_START,
                           VT_SEMANTIC_PROMPT_PROMPT_PRIMARY, false, 0, "", "");
    vt_clear_semantic_prompts(vt);

    // Malformed or unknown commands are silently ignored; fresh_line has no event.
    feed(vt, "\033]133;L\007\033]133;Cextra\007\033]133;Z\007\033]133;\007");
    assert(vt_semantic_prompt_count(vt) == 0);

    // An OSC longer than the pinned parser's buffer is dropped whole.
    char oversized[2300];
    int prefix = snprintf(oversized, sizeof(oversized), "\033]133;C;cmdline=");
    memset(oversized + prefix, 'a', sizeof(oversized) - (size_t)prefix - 3);
    oversized[sizeof(oversized) - 3] = '\007';
    oversized[sizeof(oversized) - 2] = 0;
    feed(vt, oversized);
    assert(vt_semantic_prompt_count(vt) == 0);

    // The queue is bounded; extra events in the same batch are dropped.
    for (int i = 0; i < 20; i++) feed(vt, "\033]133;B\007");
    assert(vt_semantic_prompt_count(vt) == VT_SEMANTIC_PROMPT_MAX);
    vt_clear_semantic_prompts(vt);

    // In-stream RIS clears queued events and sets the reset flag once.
    feed(vt, "\033]133;A\007\033c");
    assert(vt_semantic_prompt_count(vt) == 0);
    assert(vt_take_semantic_prompt_reset(vt));
    assert(!vt_take_semantic_prompt_reset(vt));

    // Explicit reset also clears queued events.
    feed(vt, "\033]133;A\007");
    assert(vt_semantic_prompt_count(vt) == 1);
    assert(vt_reset(vt));
    assert(vt_semantic_prompt_count(vt) == 0);
    vt_destroy(vt);
}

static bool copy_program_status(GhosttyVt *vt, size_t index, VtProgramStatusCopy *copy) {
    memset(copy, 0, sizeof(*copy));
    return vt_copy_program_status(vt, index, copy);
}

static void expect_program_status(GhosttyVt *vt, size_t index, int32_t state, int32_t kind,
                                  int32_t progress, const char *id, const char *app,
                                  const char *title, const char *message) {
    VtProgramStatusCopy copy;
    assert(copy_program_status(vt, index, &copy));
    assert(copy.state == state);
    assert(copy.kind == kind);
    assert(copy.progress == progress);
    assert(copy.id_length == strlen(id));
    assert(copy.app_length == strlen(app));
    assert(copy.title_length == strlen(title));
    assert(copy.message_length == strlen(message));
    assert(copy.id[copy.id_length] == 0 && copy.app[copy.app_length] == 0);
    assert(copy.title[copy.title_length] == 0 && copy.message[copy.message_length] == 0);
    if (*id) assert(memcmp(copy.id, id, copy.id_length) == 0);
    if (*app) assert(memcmp(copy.app, app, copy.app_length) == 0);
    if (*title) assert(memcmp(copy.title, title, copy.title_length) == 0);
    if (*message) assert(memcmp(copy.message, message, copy.message_length) == 0);
    vt_free_program_status_copy(&copy);
    assert(copy.id == NULL && copy.app == NULL && copy.title == NULL && copy.message == NULL);
}

static size_t find_program_status_index(GhosttyVt *vt, const char *id) {
    size_t count = vt_program_status_count(vt);
    for (size_t i = 0; i < count; i++) {
        VtProgramStatusCopy copy;
        if (!copy_program_status(vt, i, &copy)) continue;
        bool match = copy.id_length == strlen(id) &&
            (copy.id_length == 0 || memcmp(copy.id, id, copy.id_length) == 0);
        vt_free_program_status_copy(&copy);
        if (match) return i;
    }
    return SIZE_MAX;
}

static void test_program_status_records(void) {
    GhosttyVt *vt = vt_create(20, 5);
    assert(vt);
    uint64_t generation = vt_program_status_generation(vt);
    assert(vt_program_status_count(NULL) == 0);
    assert(vt_program_status_generation(NULL) == 0);
    VtProgramStatusCopy copy;
    assert(!vt_copy_program_status(NULL, 0, &copy));
    assert(!vt_copy_program_status(vt, 0, &copy));
    vt_free_program_status_copy(NULL);
    size_t snapshot_length = 0;
    uint8_t *snapshot = vt_copy_program_status_snapshot(vt, &snapshot_length);
    assert(snapshot && snapshot_length == 4 && snapshot[0] == 0 && snapshot[1] == 0 &&
           snapshot[2] == 0 && snapshot[3] == 0);
    free(snapshot);
    assert(!vt_copy_program_status_snapshot(NULL, &snapshot_length));
    assert(!vt_copy_program_status_snapshot(vt, NULL));

    feed(vt, "\033]7501;state=working:app=cargo:progress=40"
             ":title=QnVpbGQ=:msg=QnVpbGRpbmc\007");
    assert(vt_program_status_generation(vt) > generation);
    assert(vt_program_status_count(vt) == 1);
    expect_program_status(vt, 0, 1, 0, 40, "", "cargo", "Build", "Building");

    // A child inherits its nearest ancestor's app; a later parent fills it in.
    feed(vt, "\033]7501;state=blocked:kind=permission:progress=42:id=build/test\007");
    assert(vt_program_status_count(vt) == 2);
    size_t child = find_program_status_index(vt, "build/test");
    assert(child != SIZE_MAX);
    expect_program_status(vt, child, 3, 1, 42, "build/test", "cargo", "", "");
    feed(vt, "\033]7501;state=done:id=build:app=deploy\007");
    child = find_program_status_index(vt, "build/test");
    expect_program_status(vt, child, 3, 1, 42, "build/test", "deploy", "", "");
    // The child's own app takes precedence over every ancestor.
    feed(vt, "\033]7501;state=working:progress=5:id=build/test:app=test\007");
    expect_program_status(vt, find_program_status_index(vt, "build/test"),
                          1, 0, 5, "build/test", "test", "", "");
    // Replacing a record drops fields it omitted.
    feed(vt, "\033]7501;state=idle:kind=auth:progress=50:id=build/test\007");
    expect_program_status(vt, find_program_status_index(vt, "build/test"),
                          0, 0, -1, "build/test", "deploy", "", "");

    // Clear removes the addressed record and its descendants, but not siblings.
    feed(vt, "\033]7501;state=done:id=build/other\007");
    feed(vt, "\033]7501;state=done:id=builder\007");
    feed(vt, "\033]7501;state=clear:id=build\007");
    assert(find_program_status_index(vt, "build") == SIZE_MAX);
    assert(find_program_status_index(vt, "build/test") == SIZE_MAX);
    assert(find_program_status_index(vt, "build/other") == SIZE_MAX);
    assert(find_program_status_index(vt, "builder") != SIZE_MAX);
    assert(find_program_status_index(vt, "") != SIZE_MAX);

    // An invalid id discards the report instead of falling back to the root clear.
    feed(vt, "\033]7501;state=clear:id=bad@id\007");
    assert(find_program_status_index(vt, "") != SIZE_MAX);
    feed(vt, "\033]7501;state=unknown\007");
    feed(vt, "\033]7501;state=done:msg=***\007");
    assert(find_program_status_index(vt, "") != SIZE_MAX);
    // A report matching no id adds a record rather than clearing everything.
    assert(vt_program_status_count(vt) > 0);

    // Prompt start removes working/blocked records but keeps done/error/idle.
    feed(vt, "\033]7501;state=clear\007");
    assert(vt_program_status_count(vt) == 0);
    feed(vt, "\033]7501;state=working:id=w\007");
    feed(vt, "\033]7501;state=blocked:id=b\007");
    feed(vt, "\033]7501;state=done:id=d\007");
    feed(vt, "\033]7501;state=error:id=e\007");
    feed(vt, "\033]7501;state=idle:id=i\007");
    assert(vt_program_status_count(vt) == 5);
    feed(vt, "\033]133;A\007");
    assert(vt_program_status_count(vt) == 3);
    assert(find_program_status_index(vt, "w") == SIZE_MAX);
    assert(find_program_status_index(vt, "b") == SIZE_MAX);
    assert(find_program_status_index(vt, "d") != SIZE_MAX);
    assert(find_program_status_index(vt, "e") != SIZE_MAX);
    assert(find_program_status_index(vt, "i") != SIZE_MAX);
    assert(vt_semantic_prompt_count(vt) == 1);
    vt_clear_semantic_prompts(vt);

    // At most 256 records are kept; the least recently updated record is evicted.
    feed(vt, "\033]7501;state=clear\007");
    char report[128];
    for (int i = 0; i < 260; i++) {
        int length = snprintf(report, sizeof(report), "\033]7501;state=idle:id=r%d\007", i);
        assert(length > 0 && (size_t)length < sizeof(report));
        feed(vt, report);
    }
    assert(vt_program_status_count(vt) == VT_PROGRAM_STATUS_MAX);
    assert(find_program_status_index(vt, "r0") == SIZE_MAX);
    assert(find_program_status_index(vt, "r3") == SIZE_MAX);
    assert(find_program_status_index(vt, "r4") != SIZE_MAX);
    assert(find_program_status_index(vt, "r259") != SIZE_MAX);
    feed(vt, "\033]7501;state=done:id=r259\007");
    assert(vt_program_status_count(vt) == VT_PROGRAM_STATUS_MAX);
    expect_program_status(vt, find_program_status_index(vt, "r259"),
                          2, 0, -1, "r259", "", "", "");

    // The binary snapshot matches the copied records and is bounded.
    snapshot = vt_copy_program_status_snapshot(vt, &snapshot_length);
    assert(snapshot);
    assert(snapshot_length > 4);
    assert(snapshot[0] == 0 && snapshot[1] == 0 && snapshot[2] == 1 && snapshot[3] == 0);
    free(snapshot);

    // RIS and explicit reset clear every record and advance the generation.
    generation = vt_program_status_generation(vt);
    feed(vt, "\033c");
    assert(vt_program_status_count(vt) == 0);
    assert(vt_program_status_generation(vt) > generation);
    feed(vt, "\033]7501;state=working\007");
    generation = vt_program_status_generation(vt);
    assert(vt_reset(vt));
    assert(vt_program_status_count(vt) == 0);
    assert(vt_program_status_generation(vt) > generation);

    // Oversized OSC 7501 is dropped without echoing anything to the program.
    char oversized[2300];
    int prefix = snprintf(oversized, sizeof(oversized), "\033]7501;state=done:msg=");
    memset(oversized + prefix, 'A', sizeof(oversized) - (size_t)prefix - 3);
    oversized[sizeof(oversized) - 3] = '\007';
    oversized[sizeof(oversized) - 2] = 0;
    feed(vt, oversized);
    assert(vt_program_status_count(vt) == 0);
    expect_reply(vt, "");

    // Support query replies with the query's terminator through write_pty.
    feed(vt, "\033]7501;?\033\\");
    expect_reply(vt, "\033]7501;?:states=idle,working,done,blocked,error"
                     ":kinds=permission,question,auth\033\\");
    feed(vt, "\033]7501;?\007");
    expect_reply(vt, "\033]7501;?:states=idle,working,done,blocked,error"
                     ":kinds=permission,question,auth\007");
    vt_destroy(vt);
}

static void expect_tn_query_reply(GhosttyVt *vt, const char *name) {
    char expected[512];
    int pos = snprintf(expected, sizeof(expected), "\033P1+r544E=");
    assert(pos > 0);
    for (const char *p = name; *p; p++) {
        int written = snprintf(expected + pos, sizeof(expected) - (size_t)pos, "%02X",
                               (unsigned char)*p);
        assert(written == 2);
        pos += written;
    }
    assert((size_t)pos + 2 < sizeof(expected));
    expected[pos++] = '\033';
    expected[pos++] = '\\';
    expected[pos] = 0;
    feed(vt, "\033P+q544E\033\\");
    expect_reply(vt, expected);
}

static void test_xtgettcap_terminfo_name(void) {
    GhosttyVt *vt = vt_create(20, 5);
    assert(vt);
    assert(!vt_set_terminfo_name(NULL, (const uint8_t *)"xterm-256color", 14));
    assert(!vt_set_terminfo_name(vt, NULL, 1));

    // Unset names leave TN unanswered, while the static capability map works.
    feed(vt, "\033P+q544E\033\\");
    expect_reply(vt, "");
    feed(vt, "\033P+q436F\033\\");
    expect_reply(vt, "\033P1+r436F=323536\033\\");

    const char *termux = "xterm-termux-ghostty";
    assert(vt_set_terminfo_name(vt, (const uint8_t *)termux, strlen(termux)));
    expect_tn_query_reply(vt, termux);

    // Split DCS input still answers once complete.
    feed(vt, "\033P+q544");
    feed(vt, "E\033\\");
    char expected[512];
    int pos = snprintf(expected, sizeof(expected), "\033P1+r544E=");
    for (const char *p = termux; *p; p++)
        pos += snprintf(expected + pos, sizeof(expected) - (size_t)pos, "%02X", (unsigned char)*p);
    expected[pos++] = '\033';
    expected[pos++] = '\\';
    expected[pos] = 0;
    expect_reply(vt, expected);

    const char *fallback = "xterm-256color";
    assert(vt_set_terminfo_name(vt, (const uint8_t *)fallback, strlen(fallback)));
    expect_tn_query_reply(vt, fallback);

    // RIS and explicit reset preserve the configured name.
    feed(vt, "\033c");
    expect_tn_query_reply(vt, fallback);
    assert(vt_reset(vt));
    expect_tn_query_reply(vt, fallback);

    // Empty and NULL clear it; names over the limit are rejected without changing state.
    assert(vt_set_terminfo_name(vt, (const uint8_t *)"", 0));
    feed(vt, "\033P+q544E\033\\");
    expect_reply(vt, "");
    char max_name[VT_TERMINFO_NAME_LIMIT + 1];
    memset(max_name, 'a', VT_TERMINFO_NAME_LIMIT);
    max_name[VT_TERMINFO_NAME_LIMIT] = 0;
    assert(vt_set_terminfo_name(vt, (const uint8_t *)max_name, VT_TERMINFO_NAME_LIMIT));
    expect_tn_query_reply(vt, max_name);
    char too_long[VT_TERMINFO_NAME_LIMIT + 1];
    memset(too_long, 'b', sizeof(too_long));
    assert(!vt_set_terminfo_name(vt, (const uint8_t *)too_long, sizeof(too_long)));
    expect_tn_query_reply(vt, max_name);
    assert(vt_set_terminfo_name(vt, NULL, 0));
    feed(vt, "\033P+q544E\033\\");
    expect_reply(vt, "");
    vt_destroy(vt);
}

static void expect_xtversion_reply(GhosttyVt *vt, const char *identity) {
    char expected[VT_XTVERSION_LIMIT + 32];
    int pos = snprintf(expected, sizeof(expected), "\033P>|%s\033\\", identity);
    assert(pos > 0 && (size_t)pos < sizeof(expected));
    feed(vt, "\033[>q");
    expect_reply(vt, expected);
}

static void test_identity_queries_and_cursor_defaults(void) {
    GhosttyVt *vt = vt_create(20, 5);
    assert(vt);

    // DA defaults stay honest VT220/ANSI color without branded identity.
    feed(vt, "\033[c");
    expect_reply(vt, "\033[?62;22c");
    feed(vt, "\033[>c");
    expect_reply(vt, "\033[>1;0;0c");
    feed(vt, "\033[=c");
    expect_reply(vt, "\033P!|00000000\033\\");

    expect_xtversion_reply(vt, "Termux");
    feed(vt, "\033[>");
    expect_reply(vt, "");
    feed(vt, "q");
    expect_reply(vt, "\033P>|Termux\033\\");

    feed(vt, "\005");
    expect_reply(vt, "Termux");

    const char *identity = "Termux 0.118.0";
    assert(vt_set_xtversion(vt, (const uint8_t *)identity, strlen(identity)));
    expect_xtversion_reply(vt, identity);

    char max_identity[VT_XTVERSION_LIMIT + 1];
    memset(max_identity, 'a', VT_XTVERSION_LIMIT);
    max_identity[VT_XTVERSION_LIMIT] = 0;
    assert(vt_set_xtversion(vt, (const uint8_t *)max_identity, VT_XTVERSION_LIMIT));
    expect_xtversion_reply(vt, max_identity);
    char too_long[VT_XTVERSION_LIMIT + 1];
    memset(too_long, 'b', sizeof(too_long));
    assert(!vt_set_xtversion(vt, (const uint8_t *)too_long, sizeof(too_long)));
    expect_xtversion_reply(vt, max_identity);
    assert(!vt_set_xtversion(vt, (const uint8_t *)"bad\033", 4));
    expect_xtversion_reply(vt, max_identity);
    assert(!vt_set_xtversion(vt, NULL, 1));
    assert(!vt_set_xtversion(NULL, (const uint8_t *)identity, strlen(identity)));
    assert(vt_set_xtversion(vt, (const uint8_t *)"", 0));
    expect_xtversion_reply(vt, "Termux");

    assert(vt_set_xtversion(vt, (const uint8_t *)identity, strlen(identity)));
    feed(vt, "\033c");
    expect_xtversion_reply(vt, identity);
    assert(vt_reset(vt));
    expect_xtversion_reply(vt, identity);
    feed(vt, "\005");
    expect_reply(vt, "Termux");

    VtState state;
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BLOCK);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) == 0);
    assert(!vt_set_cursor_defaults(NULL, VT_CURSOR_STYLE_BAR, true));
    assert(!vt_set_cursor_defaults(vt, 99, true));
    assert(vt_set_cursor_defaults(vt, VT_CURSOR_STYLE_UNDERLINE, true));
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_UNDERLINE);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) != 0);

    feed(vt, "\033[2 q");
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BLOCK);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) == 0);
    assert(vt_set_cursor_defaults(vt, VT_CURSOR_STYLE_BAR, false));
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BLOCK);
    feed(vt, "\033[0 q");
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BAR);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) == 0);

    feed(vt, "\033c");
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BAR);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) == 0);
    assert(vt_reset(vt));
    assert(vt_get_state(vt, &state));
    assert(state.cursor_style == VT_CURSOR_STYLE_BAR);
    assert((state.flags & VT_STATE_CURSOR_BLINKING) == 0);
    vt_destroy(vt);
}

int main(void) {
    test_viewport_state_modes_and_events();
    test_scrollback_and_viewport_scroll();
    test_row_copy_utf16_styles_and_history();
    test_palette_and_mode_colors();
    test_invalid_dimensions();
    test_session_operations();
    test_title_byte_limit();
    test_content_and_snapshot();
    test_replies_and_instances();
    test_chunked_feed_split_and_abort();
    test_chunked_feed_backpressure_and_reset();
    test_alternate_screen();
    test_utf8_split_decoding();
    test_metadata_tracking();
    test_colors_snapshot();
    test_hyperlink_limits();
    test_notification_queue();
    test_osc99_notification_capture();
    test_osc99_escape_transitions();
    test_osc99_embedded_strings();
    test_osc52_clipboard_capture();
    test_osc52_escape_transitions();
    test_osc52_embedded_strings();
    test_osc52_ris_in_skipped_strings();
    test_osc52_mixed_reply_ordering();
    test_kitty_clipboard_write_and_status();
    test_kitty_clipboard_read_list_and_grants();
    test_kitty_clipboard_read_mime_aliases();
    test_kitty_clipboard_image_read_and_list();
    test_kitty_clipboard_image_paste_and_read();
    test_kitty_clipboard_image_max_read();
    test_kitty_paste_events();
    test_paste_sanitizes_c0_c1_controls();
    test_clipboard_host_failure_and_ownership();
    test_clipboard_write_contents_bounds();
    test_clipboard_host_osc52_and_large_read();
    test_paste_framing_safety_and_cap();
    test_progress_state();
    test_render_hold_and_modes();
    test_focus_and_color_scheme();
    test_mouse_encoding();
    test_mouse_shape_and_shift_capture();
    test_resize_request_and_2048();
    test_resize_request_same_write_layout();
    test_resize_request_ris_same_write();
    test_semantic_prompt_events();
    test_program_status_records();
    test_xtgettcap_terminfo_name();
    test_identity_queries_and_cursor_defaults();
    test_kitty_direct_and_fetch();
    test_kitty_storage_formats_and_caps();
    test_kitty_png_header_validation();
    test_kitty_png_decoder_paths();
    test_kitty_allocator_budget();
    test_kitty_media_and_queries();
    test_kitty_geometry_validation();
    test_kitty_placement_cap();
    test_kitty_storage_eviction();
    test_kitty_screens_scroll_resize_and_reset();
    test_kitty_animation();
    test_kitty_placements_kinds();
    test_key_vectors_direct();
    test_key_vectors_bridge();
    test_keyboard_modes_and_reset();
    test_keyboard_state_is_unchanged();
    test_keyboard_validation();
    return 0;
}
