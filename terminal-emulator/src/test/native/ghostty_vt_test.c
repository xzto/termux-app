#include "ghostty_vt_bridge.h"
#include "ghostty_vt_graphics.h"
#include "ghostty_vt_internal.h"

#include <ghostty/vt.h>

#include <assert.h>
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
    uint8_t data[8192];
    size_t len = fread(data, 1, sizeof(data), file);
    assert(!ferror(file) && len > 0 && len < sizeof(data));
    fclose(file);
    feed_bytes(vt, data, len);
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
    test_alternate_screen();
    test_kitty_direct_and_fetch();
    test_kitty_storage_formats_and_caps();
    test_kitty_allocator_budget();
    test_kitty_media_and_queries();
    test_kitty_geometry_validation();
    test_kitty_placement_cap();
    test_kitty_storage_eviction();
    test_kitty_screens_scroll_resize_and_reset();
    test_kitty_animation();
    test_kitty_placements_kinds();
    return 0;
}
