#include "ghostty_vt_bridge.h"

#include <assert.h>
#include <stdint.h>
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

int main(void) {
    test_invalid_dimensions();
    test_session_operations();
    test_title_byte_limit();
    test_content_and_snapshot();
    test_replies_and_instances();
    test_alternate_screen();
    return 0;
}
