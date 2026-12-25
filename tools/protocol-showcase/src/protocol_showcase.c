/*
 * protocol-showcase: self-contained terminal protocol test TUI.
 *
 * Original code for the Termux app repository (GPLv3 only).
 * See README.md for protocol references and their licenses.
 */
#define _POSIX_C_SOURCE 200809L

#include <errno.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#include "cat_images.h"

#define ESC "\033"
#define CSI ESC "["
#define OSC ESC "]"
#define ST ESC "\\"
#define BEL "\007"

static int g_fd = STDOUT_FILENO;
static int g_interactive = 0;
static int g_have_termios = 0;
static struct termios g_orig_termios;
static volatile sig_atomic_t g_stop = 0;
static unsigned g_graphics_ids; /* bits 0..5: image ids 101..106 uploaded by this run */
static int g_kitty_flags_pushed = 0;
static int g_final_cleanup_done = 0;

/* Safe to send on every exit: leave alt screen, disable input modes,
 * clear scroll region/SGR, reset cursor style, show cursor, clear screen
 * and home cursor, reset keypad/cursor modes. Kitty keyboard pop and image
 * deletes are tracked and emitted by cleanup_sequences; no RIS here: that
 * would wipe the user's scrollback. */
static const char CLEANUP[] =
    ESC "[0m"
    ESC "[0 q"
    ESC "[?25h"
    ESC "[?7h"
    ESC "[?6l"
    ESC "[r"
    ESC "[?1049l"
    ESC "[?1000l"
    ESC "[?1002l"
    ESC "[?1003l"
    ESC "[?1005l"
    ESC "[?1006l"
    ESC "[?1015l"
    ESC "[?2004l"
    ESC "[?1004l"
    ESC "[?2048l"
    ESC "[?2031l"
    ESC "[?5522l"
    ESC "[?2026l"
    ESC ">"
    ESC "[?1l"
    ESC "[2J"
    ESC "[H"
    ESC "[0m";

/* ------------------------------------------------------------------ */
/* Low-level output and input                                          */
/* ------------------------------------------------------------------ */

static void emit_n(const char *s, size_t n)
{
    while (n > 0) {
        ssize_t w = write(g_fd, s, n);
        if (w <= 0) {
            if (w < 0 && errno == EINTR)
                continue;
            return;
        }
        s += (size_t)w;
        n -= (size_t)w;
    }
}

static void emit(const char *s)
{
    emit_n(s, strlen(s));
}

static void emitf(const char *fmt, ...)
{
    char buf[2048];
    va_list ap;
    int n;

    va_start(ap, fmt);
    n = vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (n < 0)
        return;
    if ((size_t)n >= sizeof buf)
        n = (int)sizeof buf - 1;
    emit_n(buf, (size_t)n);
}

static void emit_bytes_escaped(const unsigned char *b, size_t n)
{
    size_t i;

    for (i = 0; i < n; i++) {
        unsigned char c = b[i];
        if (c == 0x1b)
            emit("\\e");
        else if (c == '\r')
            emit("\\r");
        else if (c == '\n')
            emit("\\n");
        else if (c == '\t')
            emit("\\t");
        else if (c == 0x07)
            emit("\\a");
        else if (c < 0x20 || c == 0x7f)
            emitf("\\x%02x", c);
        else
            emit_n((const char *)&c, 1);
    }
}

static long now_ms(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0)
        return 0;
    return (long)ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static void wait_ms(int ms)
{
    struct timespec ts;
    if (!g_interactive || ms <= 0)
        return;
    ts.tv_sec = ms / 1000;
    ts.tv_nsec = (long)(ms % 1000) * 1000000L;
    while (nanosleep(&ts, &ts) != 0 && errno == EINTR) {
        if (g_stop)
            break;
    }
}

/* Wait up to timeout_ms for one read; -1/0 means timeout, EINTR, EOF. */
static int read_bytes_timeout(unsigned char *buf, size_t cap, int timeout_ms)
{
    struct pollfd pfd;
    ssize_t n;

    if (!g_interactive || g_stop || cap == 0)
        return 0;
    pfd.fd = STDIN_FILENO;
    pfd.events = POLLIN;
    pfd.revents = 0;
    if (poll(&pfd, 1, timeout_ms) <= 0)
        return 0;
    n = read(STDIN_FILENO, buf, cap);
    return n > 0 ? (int)n : 0;
}

/* Collect one response burst: wait first_ms for the first byte and
 * idle_ms for any follow-up bytes. */
static size_t collect_input(unsigned char *buf, size_t cap, int first_ms, int idle_ms)
{
    size_t n = 0;
    int timeout = first_ms;

    while (n + 1 < cap && !g_stop) {
        int r = read_bytes_timeout(buf + n, cap - 1 - n, timeout);
        if (r <= 0)
            break;
        n += (size_t)r;
        timeout = idle_ms;
    }
    buf[n] = 0;
    return n;
}

static int buf_contains(const unsigned char *buf, size_t n, const char *needle)
{
    size_t m = strlen(needle);
    size_t i;

    if (m == 0 || n < m)
        return 0;
    for (i = 0; i + m <= n; i++) {
        if (memcmp(buf + i, needle, m) == 0)
            return 1;
    }
    return 0;
}

static void wait_key(const char *prompt)
{
    unsigned char buf[64];

    if (!g_interactive)
        return;
    emit(prompt);
    while (!g_stop) {
        if (read_bytes_timeout(buf, sizeof buf, 250) > 0) {
            emit("\r\n");
            return;
        }
    }
}

/* ------------------------------------------------------------------ */
/* Terminal mode, cleanup, winsize                                     */
/* ------------------------------------------------------------------ */

static void kitty_pop_flags(void)
{
    if (g_kitty_flags_pushed) {
        emit(CSI "<u");
        g_kitty_flags_pushed = 0;
    }
}

static void cleanup_sequences(void)
{
    unsigned mask = g_graphics_ids;
    int id;

    g_graphics_ids = 0;
    kitty_pop_flags();
    for (id = 0; id < 6; id++) {
        if (mask & (1u << id))
            emitf(ESC "_Ga=d,d=I,i=%d,q=2" ST, 101 + id);
    }
    emit_n(CLEANUP, sizeof CLEANUP - 1);
}

static void restore_termios(void)
{
    if (g_have_termios) {
        tcsetattr(STDIN_FILENO, TCSANOW, &g_orig_termios);
        g_have_termios = 0;
    }
}

static void final_cleanup(void)
{
    if (g_final_cleanup_done)
        return;
    g_final_cleanup_done = 1;
    cleanup_sequences();
    restore_termios();
}

static void on_signal(int sig)
{
    (void)sig;
    g_stop = 1;
}

static void install_signals(void)
{
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_signal;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0; /* no SA_RESTART so poll/nanosleep return promptly */
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    sigaction(SIGQUIT, &sa, NULL);
}

static void enable_raw_mode(void)
{
    struct termios raw;

    if (tcgetattr(STDIN_FILENO, &g_orig_termios) != 0)
        return;
    g_have_termios = 1;
    raw = g_orig_termios;
    raw.c_iflag &= ~(tcflag_t)(BRKINT | ICRNL | INPCK | ISTRIP | IXON);
    raw.c_oflag &= ~(tcflag_t)(OPOST);
    raw.c_cflag |= (tcflag_t)CS8;
    raw.c_lflag &= ~(tcflag_t)(ECHO | ICANON | IEXTEN | ISIG);
    raw.c_cc[VMIN] = 1;
    raw.c_cc[VTIME] = 0;
    tcsetattr(STDIN_FILENO, TCSANOW, &raw);
    atexit(final_cleanup);
}

static void get_winsize(int *rows, int *cols)
{
    struct winsize ws;

    *rows = 24;
    *cols = 80;
    if (ioctl(STDOUT_FILENO, TIOCGWINSZ, &ws) == 0 && ws.ws_row > 0 && ws.ws_col > 0) {
        *rows = ws.ws_row;
        *cols = ws.ws_col;
    }
}

/* ------------------------------------------------------------------ */
/* Base64, CRC32, Adler32, PNG generator                               */
/* ------------------------------------------------------------------ */

static const char B64[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

static size_t b64_encode(const uint8_t *in, size_t len, char *out)
{
    size_t i = 0, o = 0;

    while (i < len) {
        uint32_t v = (uint32_t)in[i] << 16;
        size_t rem = len - i;
        if (rem > 1)
            v |= (uint32_t)in[i + 1] << 8;
        if (rem > 2)
            v |= (uint32_t)in[i + 2];
        out[o++] = B64[(v >> 18) & 63];
        out[o++] = B64[(v >> 12) & 63];
        out[o++] = rem > 1 ? B64[(v >> 6) & 63] : '=';
        out[o++] = rem > 2 ? B64[v & 63] : '=';
        i += 3;
    }
    out[o] = '\0';
    return o;
}

static int b64_val(unsigned char c)
{
    if (c >= 'A' && c <= 'Z')
        return c - 'A';
    if (c >= 'a' && c <= 'z')
        return c - 'a' + 26;
    if (c >= '0' && c <= '9')
        return c - '0' + 52;
    if (c == '+')
        return 62;
    if (c == '/')
        return 63;
    return -1;
}

static int b64_decode(const char *in, size_t len, uint8_t *out, size_t cap, size_t *out_len)
{
    size_t i = 0, o = 0;

    while (i < len) {
        size_t rem = len - i;
        int a, b, c = -1, d = -1;
        if (rem < 2)
            return 0;
        a = b64_val((unsigned char)in[i]);
        b = b64_val((unsigned char)in[i + 1]);
        if (a < 0 || b < 0)
            return 0;
        if (rem > 2 && in[i + 2] != '=') {
            c = b64_val((unsigned char)in[i + 2]);
            if (c < 0)
                return 0;
        }
        if (rem > 3 && in[i + 3] != '=') {
            d = b64_val((unsigned char)in[i + 3]);
            if (d < 0)
                return 0;
        }
        if (o >= cap)
            return 0;
        out[o++] = (uint8_t)((a << 2) | (b >> 4));
        if (c >= 0) {
            if (o >= cap)
                return 0;
            out[o++] = (uint8_t)(((b & 15) << 4) | (c >> 2));
            if (d >= 0) {
                if (o >= cap)
                    return 0;
                out[o++] = (uint8_t)(((c & 3) << 6) | d);
            }
        }
        if (rem <= 4)
            break;
        i += 4;
    }
    *out_len = o;
    return 1;
}

static uint32_t crc32_update(uint32_t crc, const uint8_t *d, size_t n)
{
    size_t i;

    for (i = 0; i < n; i++) {
        int k;
        crc ^= d[i];
        for (k = 0; k < 8; k++)
            crc = (crc & 1u) ? (crc >> 1) ^ 0xEDB88320u : crc >> 1;
    }
    return crc;
}

static uint32_t adler32_buf(const uint8_t *d, size_t n)
{
    uint32_t a = 1, b = 0;
    size_t i;

    for (i = 0; i < n; i++) {
        a = (a + d[i]) % 65521u;
        b = (b + a) % 65521u;
    }
    return (b << 16) | a;
}

static void put_be32(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)(v >> 24);
    p[1] = (uint8_t)(v >> 16);
    p[2] = (uint8_t)(v >> 8);
    p[3] = (uint8_t)v;
}

static uint32_t get_be32(const uint8_t *p)
{
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) |
           ((uint32_t)p[2] << 8) | (uint32_t)p[3];
}

static int png_chunk(uint8_t *out, size_t cap, size_t *pos, const char *type,
                     const uint8_t *data, size_t len)
{
    size_t need = 12 + len;
    uint32_t crc;

    if (*pos + need > cap)
        return 0;
    put_be32(out + *pos, (uint32_t)len);
    memcpy(out + *pos + 4, type, 4);
    if (len > 0)
        memcpy(out + *pos + 8, data, len);
    crc = crc32_update(0xFFFFFFFFu, out + *pos + 4, 4 + len) ^ 0xFFFFFFFFu;
    put_be32(out + *pos + 8 + len, crc);
    *pos += need;
    return 1;
}

/* Build a valid 16x12 RGBA PNG entirely at runtime (no external file). */
static int build_png(uint8_t *out, size_t cap, size_t *out_len, int *w_out, int *h_out)
{
    enum { W = 16, H = 12 };
    uint8_t raw[H * (1 + W * 4)];
    uint8_t z[2 + 5 + sizeof raw + 4];
    uint8_t ihdr[13];
    size_t rp = 0, zp = 0, pos = 0;
    int x, y;
    uint32_t adler;

    for (y = 0; y < H; y++) {
        raw[rp++] = 0; /* filter: None */
        for (x = 0; x < W; x++) {
            uint8_t alpha = 255;
            if (x >= 6 && x < 10 && y >= 3 && y < 9)
                alpha = 160; /* translucent center patch tests alpha blend */
            raw[rp++] = (uint8_t)(x * 17);
            raw[rp++] = (uint8_t)(y * 21);
            raw[rp++] = (uint8_t)(255 - x * 13);
            raw[rp++] = alpha;
        }
    }

    z[zp++] = 0x78;
    z[zp++] = 0x01;
    z[zp++] = 0x01; /* final stored deflate block */
    z[zp++] = (uint8_t)(rp & 0xff);
    z[zp++] = (uint8_t)((rp >> 8) & 0xff);
    z[zp++] = (uint8_t)(~rp & 0xff);
    z[zp++] = (uint8_t)((~rp >> 8) & 0xff);
    memcpy(z + zp, raw, rp);
    zp += rp;
    adler = adler32_buf(raw, rp);
    put_be32(z + zp, adler);
    zp += 4;

    memcpy(out + pos, "\x89PNG\r\n\x1a\n", 8);
    pos += 8;
    put_be32(ihdr, W);
    put_be32(ihdr + 4, H);
    ihdr[8] = 8;  /* bit depth */
    ihdr[9] = 6;  /* RGBA */
    ihdr[10] = 0; /* compression */
    ihdr[11] = 0; /* filter */
    ihdr[12] = 0; /* interlace */
    if (!png_chunk(out, cap, &pos, "IHDR", ihdr, sizeof ihdr))
        return 0;
    if (!png_chunk(out, cap, &pos, "IDAT", z, zp))
        return 0;
    if (!png_chunk(out, cap, &pos, "IEND", NULL, 0))
        return 0;
    *out_len = pos;
    *w_out = W;
    *h_out = H;
    return 1;
}

/* Validate signature, all chunk CRCs, IHDR fields and our zlib stream. */
static int validate_png(const uint8_t *d, size_t n, int *w_out, int *h_out)
{
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    size_t pos = 8, idat_off = 0, idat_len = 0;
    int saw_ihdr = 0, saw_iend = 0, w = 0, h = 0;

    if (n < 8 || memcmp(d, sig, 8) != 0)
        return 0;
    while (pos + 12 <= n) {
        uint32_t len = get_be32(d + pos);
        uint32_t want;
        const uint8_t *data;
        if ((size_t)len > n - pos - 12)
            return 0;
        data = d + pos + 8;
        want = crc32_update(0xFFFFFFFFu, d + pos + 4, 4 + len) ^ 0xFFFFFFFFu;
        if (want != get_be32(d + pos + 8 + len))
            return 0;
        if (memcmp(d + pos + 4, "IHDR", 4) == 0) {
            if (len != 13)
                return 0;
            w = (int)get_be32(data);
            h = (int)get_be32(data + 4);
            if (data[8] != 8 || data[9] != 6)
                return 0;
            saw_ihdr = 1;
        } else if (memcmp(d + pos + 4, "IDAT", 4) == 0) {
            if (idat_len == 0) {
                idat_off = pos + 8;
                idat_len = len;
            }
        } else if (memcmp(d + pos + 4, "IEND", 4) == 0) {
            saw_iend = 1;
            pos += 12;
            break;
        }
        pos += 12 + len;
    }
    if (!saw_ihdr || !saw_iend || pos != n || idat_len < 11)
        return 0;
    {
        const uint8_t *z = d + idat_off;
        uint32_t alen;
        size_t rlen = (size_t)h * (1 + (size_t)w * 4);
        if (z[0] != 0x78 || z[1] != 0x01 || z[2] != 0x01)
            return 0;
        if ((size_t)(z[3] | (z[4] << 8)) != rlen)
            return 0;
        if ((uint16_t)(z[5] | (z[6] << 8)) != (uint16_t)~rlen)
            return 0;
        if (2 + 5 + rlen + 4 != idat_len)
            return 0;
        alen = adler32_buf(z + 7, rlen);
        if (get_be32(z + 7 + rlen) != alen)
            return 0;
    }
    if (w_out)
        *w_out = w;
    if (h_out)
        *h_out = h;
    return 1;
}

/* Structural validation for compressed embedded PNG fixtures. */
static int validate_png_container(const uint8_t *d, size_t n, int *w_out, int *h_out)
{
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    size_t pos = 8;
    int saw_ihdr = 0, saw_idat = 0, saw_iend = 0, w = 0, h = 0;

    if (n < 8 || memcmp(d, sig, 8) != 0)
        return 0;
    while (pos + 12 <= n) {
        uint32_t len = get_be32(d + pos);
        uint32_t want;
        const uint8_t *data;
        if ((size_t)len > n - pos - 12)
            return 0;
        data = d + pos + 8;
        want = crc32_update(0xFFFFFFFFu, d + pos + 4, 4 + len) ^ 0xFFFFFFFFu;
        if (want != get_be32(d + pos + 8 + len))
            return 0;
        if (memcmp(d + pos + 4, "IHDR", 4) == 0) {
            if (len != 13 || saw_ihdr)
                return 0;
            w = (int)get_be32(data);
            h = (int)get_be32(data + 4);
            if (w <= 0 || h <= 0 || data[8] != 8 || data[9] != 6 ||
                data[10] != 0 || data[11] != 0 || data[12] != 0)
                return 0;
            saw_ihdr = 1;
        } else if (memcmp(d + pos + 4, "IDAT", 4) == 0) {
            saw_idat = 1;
        } else if (memcmp(d + pos + 4, "IEND", 4) == 0) {
            if (len != 0)
                return 0;
            saw_iend = 1;
            pos += 12;
            break;
        }
        pos += 12 + len;
    }
    if (!saw_ihdr || !saw_idat || !saw_iend || pos != n)
        return 0;
    if (w_out)
        *w_out = w;
    if (h_out)
        *h_out = h;
    return 1;
}

/* Expand the embedded real-cat map into direct RGBA bytes. */
static int build_direct_cat(uint8_t *out, size_t cap, int *w_out, int *h_out)
{
    enum { W = CAT_DIRECT_WIDTH, H = CAT_DIRECT_HEIGHT };
    int x, y;

    if (cap < (size_t)W * H * 4)
        return 0;
    for (y = 0; y < H; y++) {
        const char *row = CAT_DIRECT_MAP[y];
        if (!row || strlen(row) != W)
            return 0;
        for (x = 0; x < W; x++) {
            const char *p = strchr(CAT_DIRECT_PALETTE_CHARS, row[x]);
            uint32_t v;
            size_t i = ((size_t)y * W + (size_t)x) * 4;
            if (!p)
                return 0;
            v = CAT_DIRECT_PALETTE_RGBA[(size_t)(p - CAT_DIRECT_PALETTE_CHARS)];
            out[i] = (uint8_t)(v >> 24);
            out[i + 1] = (uint8_t)(v >> 16);
            out[i + 2] = (uint8_t)(v >> 8);
            out[i + 3] = (uint8_t)v;
        }
    }
    *w_out = W;
    *h_out = H;
    return 1;
}

static char *b64_alloc(const uint8_t *data, size_t len)
{
    size_t cap = 4 * ((len + 2) / 3) + 1;
    char *s = malloc(cap);
    if (s)
        b64_encode(data, len, s);
    return s;
}

/* ------------------------------------------------------------------ */
/* Reusable UI helpers                                                 */
/* ------------------------------------------------------------------ */

static void showcase_begin(const char *title, const char *expected)
{
    emit(ESC "[0m" ESC "[?25h" ESC "[2J" ESC "[H");
    emitf(ESC "[1;36m%s" ESC "[0m\r\n", title);
    if (expected)
        emitf(ESC "[2mEXPECTED: %s" ESC "[0m\r\n\r\n", expected);
}

static void print_received(const unsigned char *buf, size_t n, const char *empty)
{
    if (n > 0)
        emit_bytes_escaped(buf, n);
    else
        emit(empty ? empty : "(no response)");
}

/* Building blocks for Kitty graphics chunked transfer. */
static void kitty_send(const char *controls, const uint8_t *data, size_t len, size_t chunk_raw)
{
    size_t off = 0;

    if (len == 0)
        return;
    while (off < len) {
        size_t n = len - off;
        int more;
        char *b64;
        if (n > chunk_raw)
            n = chunk_raw;
        more = (off + n < len);
        b64 = b64_alloc(data + off, n);
        if (!b64)
            return;
        if (off == 0)
            emitf(ESC "_G%s,m=%d;", controls, more ? 1 : 0);
        else
            emitf(ESC "_Gm=%d;", more ? 1 : 0);
        emit(b64);
        emit(ST);
        free(b64);
        off += n;
    }
}

/* ------------------------------------------------------------------ */
/* Showcases                                                           */
/* ------------------------------------------------------------------ */

static void show_basic(void)
{
    int i;
    static const int samples[] = {16, 21, 27, 33, 39, 45, 46, 51, 87, 123, 160, 196, 201, 214, 226, 231, 240, 255};

    showcase_begin("01 Basic: colors, text attributes, cursor, CPR/DA queries",
                   "16/256/truecolor samples, attributes, cursor shapes, and query replies");

    emit("SGR attributes:\r\n  ");
    emit(ESC "[0mnormal " ESC "[1mbold " ESC "[2mdim " ESC "[3mitalic " ESC "[4munderline " ESC "[9mstrike "
         ESC "[7mreverse " ESC "[53moverline" ESC "[0m\r\n\r\n");

    emit("16 fg: ");
    for (i = 0; i < 16; i++)
        emitf(ESC "[%dm%02d" ESC "[0m ", i < 8 ? 30 + i : 90 + i - 8, i);
    emit("\r\n16 bg: ");
    for (i = 0; i < 16; i++)
        emitf(ESC "[%dm%02d" ESC "[0m ", i < 8 ? 40 + i : 100 + i - 8, i);
    emit("\r\n256:   ");
    for (i = 0; i < (int)(sizeof samples / sizeof samples[0]); i++)
        emitf(ESC "[48;5;%dm %3d " ESC "[0m", samples[i], samples[i]);
    emit("\r\n24bit: ");
    for (i = 0; i < 12; i++) {
        int r = i * 23, g = 255 - i * 21, b = (i * 47) % 256;
        emitf(ESC "[48;2;%d;%d;%dm " ESC "[0m", r, g, b);
    }
    emit("\r\n\r\nCursor shapes (DECSCUSR): blinking block, steady bar, steady underline, default.\r\n");
    emit(ESC "[1 q");
    wait_ms(200);
    emit(ESC "[6 q");
    wait_ms(200);
    emit(ESC "[4 q");
    wait_ms(200);
    emit(ESC "[0 q");
    emit("DECSC/DECRC: ");
    emit(ESC "7" ESC "[4;12Hsaved/restored-cursor" ESC "8 done.");
    emit("\r\n\r\nQueries: CPR (CSI 6 n) and primary DA (CSI c).\r\n");
    emit(ESC "[6n" ESC "[c");
    if (g_interactive) {
        unsigned char buf[512];
        size_t n = collect_input(buf, sizeof buf, 500, 120);
        emit("Replies: ");
        print_received(buf, n, "(no reply; CPR/DA may be disabled)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    wait_key("PASS if colors/attributes render, cursor shapes change, and CPR/DA replies arrived.\r\nPress any key to return...");
}

static void show_osc8(void)
{
    showcase_begin("02 OSC 8: hyperlinks",
                   "underlined clickable links; plain non-link text after close");
    emit("Link 1: " ESC "[4m" OSC "8;;https://github.com/termux/termux-app" ST
         "Termux App on GitHub" OSC "8;;" ST ESC "[0m\r\n");
    emit("Link 2 (id=demo): " OSC "8;id=demo;https://example.com/path?q=1" ST
         "Example with id and query" OSC "8;;" ST "\r\n");
    emit("Plain text: this is NOT a link (OSC 8 closed with empty URI).\r\n\r\n");
    emit("Click each link; terminal/browser should open the configured URL.\r\n");
    wait_key("PASS if links are underlined/clickable and the plain text is not a link.\r\nPress any key to return...");
}

static void show_title_palette(void)
{
    showcase_begin("03 Title, palette and color OSCs (0/2, 4, 10/11/12, 104)",
                   "title changes; color query replies; palette swatches become pure R/G/B then restore");

    emit("Querying fg (OSC 10), bg (OSC 11), cursor (OSC 12), palette 1 and 2 (OSC 4):\r\n");
    emit(OSC "10;?" ST OSC "11;?" ST OSC "12;?" ST OSC "4;1;?" ST OSC "4;2;?" ST);
    if (g_interactive) {
        unsigned char buf[1024];
        size_t n = collect_input(buf, sizeof buf, 600, 120);
        emit("Replies: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("\r\nSetting title via OSC 0 and OSC 2.\r\n");
    emit(OSC "0;Protocol Showcase - OSC 0 title" BEL);
    emit(OSC "2;Protocol Showcase - OSC 2 title" ST);
    emit("Palette test: setting index 1=red, 2=green, 3=blue via OSC 4.\r\n");
    emit("before: " ESC "[31mRED1" ESC "[0m " ESC "[32mGRN2" ESC "[0m " ESC "[34mBLU3" ESC "[0m\r\n");
    emit(OSC "4;1;rgb:ff/00/00" ST OSC "4;2;rgb:00/ff/00" ST OSC "4;3;rgb:00/00/ff" ST);
    emit("after : " ESC "[31mRED1" ESC "[0m " ESC "[32mGRN2" ESC "[0m " ESC "[34mBLU3" ESC "[0m (expect pure R/G/B)\r\n");
    wait_key("PASS if title changed, query replies arrived, and swatches became pure RGB.\r\nPress any key to restore palette/title...");
    emit(OSC "104;1;2;3" ST OSC "104" ST OSC "0;Protocol Showcase Menu" ST);
    emit("Palette reset (OSC 104) and title restored.\r\n");
    wait_key("Press any key to return...");
}

static void show_graphics(void)
{
    enum { W = 16, H = 12 };
    uint8_t rgb[W * H * 3];
    uint8_t rgba[W * H * 4];
    uint8_t png[4096];
    uint8_t cat_rgba[CAT_DIRECT_WIDTH * CAT_DIRECT_HEIGHT * 4];
    size_t png_len = 0;
    int png_w = 0, png_h = 0, cat_w = 0, cat_h = 0;
    int x, y;
    int have_cat = build_direct_cat(cat_rgba, sizeof cat_rgba, &cat_w, &cat_h) &&
                   cat_w == CAT_DIRECT_WIDTH && cat_h == CAT_DIRECT_HEIGHT;

    for (y = 0; y < H; y++) {
        for (x = 0; x < W; x++) {
            size_t i3 = ((size_t)y * W + (size_t)x) * 3;
            size_t i4 = ((size_t)y * W + (size_t)x) * 4;
            rgb[i3] = (uint8_t)(x * 17);
            rgb[i3 + 1] = (uint8_t)(y * 21);
            rgb[i3 + 2] = (uint8_t)(255 - x * 13);
            rgba[i4] = (uint8_t)(x * 17);
            rgba[i4 + 1] = (uint8_t)(y * 21);
            rgba[i4 + 2] = (uint8_t)((x + y) * 9);
            rgba[i4 + 3] = (uint8_t)(((x / 2 + y / 2) & 1) ? 255 : 110);
        }
    }

    showcase_begin("04 Kitty graphics: RGB/RGBA/PNG/cats, chunked, placement, query, delete",
                   "reply, 5 images (2 cats), selective + delete-all");

    emit("1) Query terminal support (a=q, i=106):\r\n");
    emit(ESC "_Gi=106,s=1,v=1,a=q,t=d,f=24;AAAA" ST);
    if (g_interactive) {
        unsigned char buf[512];
        size_t n = collect_input(buf, sizeof buf, 500, 120);
        emit("Reply: ");
        print_received(buf, n, "(no reply; kitty graphics may be unsupported)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("2) Transmitting RGB, RGBA, generated PNG, cat PNG and direct RGBA cat (chunked)...\r\n");
    g_graphics_ids |= 1u;
    kitty_send("a=t,f=24,s=16,v=12,i=101,q=2", rgb, sizeof rgb, 192);
    emit(ESC "[10;3H");
    emit(ESC "_Ga=p,i=101,p=1,c=8,r=4,q=2" ST);

    g_graphics_ids |= 2u;
    kitty_send("a=t,f=32,s=16,v=12,i=102,q=2", rgba, sizeof rgba, 192);
    emit(ESC "[10;14H");
    emit(ESC "_Ga=p,i=102,p=1,c=8,r=4,q=2" ST);

    if (build_png(png, sizeof png, &png_len, &png_w, &png_h)) {
        g_graphics_ids |= 4u;
        kitty_send("a=t,f=100,i=103,q=2", png, png_len, 192);
        emit(ESC "[10;25H");
        emit(ESC "_Ga=p,i=103,p=1,c=8,r=4,q=2" ST);
    }

    g_graphics_ids |= 8u;
    kitty_send("a=t,f=100,i=104,q=2", CAT_PNG_BYTES, sizeof CAT_PNG_BYTES, 192);
    emit(ESC "[10;35H");
    emit(ESC "_Ga=p,i=104,p=1,c=12,r=6,q=2" ST);

    if (have_cat) {
        g_graphics_ids |= 16u;
        kitty_send("a=t,f=32,s=48,v=48,i=105,q=2", cat_rgba, sizeof cat_rgba, 192);
        emit(ESC "[10;48H");
        emit(ESC "_Ga=p,i=105,p=1,c=12,r=6,q=2" ST);
    }
    emit(ESC "[17;3HRGB 101");
    emit(ESC "[17;14HRGBA 102");
    emit(ESC "[17;25HPNG 103");
    emit(ESC "[17;35HCat PNG 104");
    emit(ESC "[17;48HCat RGBA 105");
    emit(ESC "[19;1H");
    wait_key("PASS if five images are visible: RGB gradient, alpha checker, generated PNG, cat PNG and direct RGBA cat.\r\nPress any key to delete image 101 only...");
    if (g_stop)
        return;
    emit(ESC "_Ga=d,d=i,i=101,q=2" ST);
    wait_key("PASS if RGB image vanished and RGBA/PNG/cat images remain. Press any key to delete all...");
    if (g_stop)
        return;
    emit(ESC "_Ga=d,d=a,q=2" ST);
    wait_key("PASS if all images are deleted. Press any key to return...");
}

static void show_keyboard(void)
{
    long start;

    showcase_begin("05 Kitty keyboard: query, push flags, CSI u key reporting",
                   "flag query reply, then typed keys as CSI ... u; press Ctrl-] to finish (8s timeout)");

    emit("1) Query current flags (CSI ? u), then push flags 31 (CSI > 31 u):\r\n");
    emit("   bits: 1=disambiguate 2=events 4=alternates 8=all-keys 16=text\r\n");
    emit(CSI "?u");
    if (g_interactive) {
        unsigned char buf[256];
        size_t n = collect_input(buf, sizeof buf, 400, 120);
        emit("Reply: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;
    emit(CSI ">31u" CSI "?u");
    g_kitty_flags_pushed = 1;
    if (g_interactive) {
        unsigned char buf[256];
        size_t n = collect_input(buf, sizeof buf, 400, 120);
        emit("After push: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }

    emit("\r\nType keys now: letters, Ctrl+C, arrows, F1, Enter, Esc, backspace.\r\n");
    emit("Expected: CSI unicode-key-code;modifiers:event-type u (e.g. CSI 97 u for 'a').\r\n");
    emit("Press Ctrl-] to finish (8 second timeout)...\r\n");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000) {
            unsigned char buf[512];
            size_t n = collect_input(buf, sizeof buf, 350, 70);
            if (n > 0) {
                emit("\r\nRECV ");
                emit_bytes_escaped(buf, n);
                if (buf_contains(buf, n, CSI "93;5u") ||
                    buf_contains(buf, n, CSI "93;5:") ||
                    buf_contains(buf, n, "\035"))
                    break;
            }
        }
        emit("\r\n");
        kitty_pop_flags();
        emit("\r\n");
    } else {
        kitty_pop_flags();
        emit("\r\n");
    }
    wait_key("PASS if query returned CSI ? flags u and typed keys produced CSI ... u reports.\r\nPress any key to return...");
}

static void show_notify(void)
{
    showcase_begin("06 Notifications: OSC 9 and OSC 777",
                   "two notifications (OSC 9 text, OSC 777 title/body), subject to OS permission");
    emit("Sending OSC 9 (BEL terminated) and OSC 777 (notify;title;body, ST terminated)...\r\n");
    emit(OSC "9;Protocol Showcase: OSC 9 notification" BEL);
    wait_ms(400);
    emit(OSC "777;notify;Protocol Showcase;OSC 777 notification body" ST);
    wait_ms(400);
    emit("Sent both. Some terminals require notification permission.\r\n");
    wait_key("PASS if notifications appeared (or permission prompt was shown).\r\nPress any key to return...");
}

static void show_osc99(void)
{
    showcase_begin("07 OSC 99: desktop notifications (kitty)",
                   "single-line and chunked title+body notification");
    emit("Sending single-line OSC 99 and chunked title/body (i=showcase1 d=0 then p=body)...\r\n");
    emit(OSC "99;;Simple OSC 99 notification from protocol-showcase" ST);
    wait_ms(300);
    emit(OSC "99;i=showcase1:d=0;Protocol Showcase" ST);
    emit(OSC "99;i=showcase1:p=body;Chunked title and body via OSC 99" ST);
    wait_ms(300);
    emit("Sent OSC 99 notifications.\r\n");
    wait_key("PASS if OSC 99 notifications appeared with title/body.\r\nPress any key to return...");
}

static void show_progress(void)
{
    static const struct {
        int state, pct;
        const char *label;
    } steps[] = {
        {1, 20, "normal 20%"},
        {1, 65, "normal 65%"},
        {3, -1, "indeterminate"},
        {4, 65, "paused 65%"},
        {2, 100, "error 100%"},
        {0, -1, "clear/remove"},
    };
    size_t i;

    showcase_begin("08 OSC 9;4: taskbar/tab progress states",
                   "progress indicator follows normal, indeterminate, paused, error, then clears");
    emit("Sending OSC 9;4 states (normal 20/65, indeterminate, paused, error, clear)...\r\n");
    for (i = 0; i < sizeof steps / sizeof steps[0]; i++) {
        if (steps[i].pct >= 0)
            emitf(OSC "9;4;%d;%d" ST, steps[i].state, steps[i].pct);
        else
            emitf(OSC "9;4;%d" ST, steps[i].state);
        emitf("  state=%d %s\r\n", steps[i].state, steps[i].label);
        wait_ms(500);
    }
    emit("Done; progress cleared with state 0.\r\n");
    wait_key("PASS if terminal/tab/taskbar progress followed these states and cleared.\r\nPress any key to return...");
}

static void show_osc52(void)
{
    static const char text[] = "protocol-showcase-osc52";
    char *b64;
    unsigned char buf[2048];
    size_t n;

    showcase_begin("09 OSC 52: plain-text clipboard write/read/clear",
                   "default selection c write, read query and clear; prompts/read policy apply");
    b64 = b64_alloc((const uint8_t *)text, sizeof text - 1);
    if (!b64) {
        emit("Allocation failed.\r\n");
        wait_key("Press any key to return...");
        return;
    }
    emitf("Payload \"%s\" (%zu bytes; caps: 64 KiB decoded, 87384 encoded).\r\n",
          text, sizeof text - 1);
    emit("Writes/clears need terminal-clipboard-writes=true plus confirmation\r\n");
    emit("(or always-allow); read queries need terminal-clipboard-reads=true.\r\n\r\n");
    emit("1) Writing to default selection c (may prompt)...\r\n");
    emitf(OSC "52;c;%s" BEL, b64);
    free(b64);
    wait_key("Press any key after handling any write prompt...");
    if (g_stop)
        return;

    emit("\r\n2) Reading with OSC 52;c;? (reply or empty/denied per policy)...\r\n");
    emit(OSC "52;c;?" ST);
    if (g_interactive) {
        n = collect_input(buf, sizeof buf, 800, 150);
        emit("Reply: ");
        print_received(buf, n, "(no reply; read may be blocked by policy)");
        emit("\r\n");
        {
            size_t i;
            for (i = 0; i + 6 < n; i++) {
                if (buf[i] == 0x1b && buf[i + 1] == ']' && buf[i + 2] == '5' && buf[i + 3] == '2' && buf[i + 4] == ';') {
                    size_t j = i + 5, start, end;
                    while (j < n && buf[j] != ';' && buf[j] != 0x07 && buf[j] != 0x1b)
                        j++;
                    if (j >= n || buf[j] != ';') {
                        i = j;
                        continue;
                    }
                    start = ++j;
                    while (j < n && buf[j] != 0x07 && !(buf[j] == 0x1b && j + 1 < n && buf[j + 1] == '\\'))
                        j++;
                    end = j;
                    if (end > start) {
                        uint8_t decoded[1024];
                        size_t dlen = 0;
                        char payload[2048];
                        size_t plen = end - start;
                        if (plen >= sizeof payload)
                            plen = sizeof payload - 1;
                        memcpy(payload, buf + start, plen);
                        payload[plen] = '\0';
                        if (b64_decode(payload, plen, decoded, sizeof decoded - 1, &dlen)) {
                            decoded[dlen] = '\0';
                            emit("Decoded clipboard: ");
                            emit_bytes_escaped(decoded, dlen);
                            emit("\r\n");
                        }
                    }
                    break;
                }
            }
        }
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("\r\n3) Clearing selection c (empty payload; same write permission/confirmation)...\r\n");
    emit(OSC "52;c;" ST);
    emit("Clearing is a write; cleanup does not restore the previous clipboard.\r\n");
    wait_key("PASS if write and clear were accepted or prompted and the read returned the written text, an empty reply, or a denial per policy.\r\nPress any key to return...");
}

/* Extract the base64 one-time password from a mode 5522 paste event burst. */
static int extract_paste_pw(const unsigned char *buf, size_t n, char *out, size_t cap)
{
    static const char key[] = "pw=";
    size_t i, o = 0;

    if (cap == 0)
        return 0;
    for (i = 0; i + sizeof key - 1 < n; i++) {
        if (memcmp(buf + i, key, sizeof key - 1) != 0)
            continue;
        i += sizeof key - 1;
        while (i < n && o + 1 < cap && buf[i] != 0x1b && buf[i] != ':' &&
               buf[i] != '\r' && buf[i] != '\n')
            out[o++] = (char)buf[i++];
        out[o] = '\0';
        return o > 0;
    }
    return 0;
}

static void show_osc5522(void)
{
    static const char text[] = "protocol-showcase-osc5522";
    static const char app_name[] = "Protocol Showcase";
    char mime_text64[32], mime_jpeg64[32], mime_list64[16], name64[64];
    char *payload64;
    unsigned char buf[4096];
    size_t n;

    showcase_begin("10 OSC 5522: Kitty clipboard by MIME, read/list, paste events",
                   "text/plain write/read/list; unsupported MIME status; mode 5522 paste listing");
    payload64 = b64_alloc((const uint8_t *)text, sizeof text - 1);
    if (!payload64) {
        emit("Allocation failed.\r\n");
        wait_key("Press any key to return...");
        return;
    }
    b64_encode((const uint8_t *)"text/plain", 10, mime_text64);
    b64_encode((const uint8_t *)"image/jpeg", 10, mime_jpeg64);
    b64_encode((const uint8_t *)".", 1, mime_list64);
    b64_encode((const uint8_t *)app_name, sizeof app_name - 1, name64);
    emitf("Payload \"%s\" (%zu bytes; write cap 64 KiB decoded per transaction).\r\n",
          text, sizeof text - 1);
    emit("Policy: text MIME aliases only (text/plain, text/plain;charset=utf-8,\r\n");
    emit("UTF8_STRING, TEXT, STRING); writes/clears prompt unless always-allow and\r\n");
    emit("async confirmation replies EBUSY; reads/listings need read opt-in.\r\n\r\n");

    emit("1) Write text/plain transaction (write + wdata + commit)...\r\n");
    emitf(OSC "5522;type=write:id=showcase-w:name=%s" ST, name64);
    emitf(OSC "5522;type=wdata:mime=%s;%s" ST, mime_text64, payload64);
    emit(OSC "5522;type=wdata" ST);
    free(payload64);
    if (g_interactive) {
        n = collect_input(buf, sizeof buf, 600, 150);
        emit("Reply: ");
        print_received(buf, n, "(no reply; OSC 5522 may be unsupported)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    emit("Status: DONE=written, EBUSY=confirmation pending, EPERM=disabled/denied,\r\n");
    emit("ENOSYS=unsupported MIME, EINVAL=malformed, EFBIG=over 64 KiB.\r\n");
    wait_key("Press any key after handling any write prompt...");
    if (g_stop)
        return;

    emit("\r\n2) Read text/plain by MIME (id=showcase-r)...\r\n");
    emitf(OSC "5522;type=read:id=showcase-r;%s" ST, mime_text64);
    if (g_interactive) {
        n = collect_input(buf, sizeof buf, 600, 150);
        emit("Reply: ");
        print_received(buf, n, "(no reply; read may be disabled or unsupported)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("\r\n3) List available MIME types (targets '.' => Lg==)...\r\n");
    emitf(OSC "5522;type=read:id=showcase-list;%s" ST, mime_list64);
    if (g_interactive) {
        n = collect_input(buf, sizeof buf, 600, 150);
        emit("Reply: ");
        print_received(buf, n, "(no reply; listing follows read policy)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("\r\n4) Request unsupported image/jpeg MIME (expect ENOSYS status)...\r\n");
    emitf(OSC "5522;type=read:id=showcase-jpeg;%s" ST, mime_jpeg64);
    if (g_interactive) {
        n = collect_input(buf, sizeof buf, 600, 150);
        emit("Reply: ");
        print_received(buf, n, "(no reply; ENOSYS expected for an unsupported MIME)");
        emit("\r\n");
    } else {
        emit("\r\n");
    }
    if (g_stop)
        return;

    emit("\r\n5) Enable mode 5522 paste events (CSI ? 5522 h); paste text now (8s)...\r\n");
    emit(CSI "?5522h");
    if (g_interactive) {
        long start = now_ms();
        char pw[256] = "";
        int saw_event = 0;

        while (!g_stop && now_ms() - start < 8000) {
            n = collect_input(buf, sizeof buf, 350, 100);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (extract_paste_pw(buf, n, pw, sizeof pw)) {
                    saw_event = 1;
                    break;
                }
            }
        }
        if (saw_event && !g_stop) {
            emit("Paste event listing received; following up with one-time pw read...\r\n");
            emitf(OSC "5522;type=read:pw=%s:name=%s;%s" ST, pw, name64, mime_text64);
            n = collect_input(buf, sizeof buf, 800, 150);
            emit("Follow-up reply: ");
            print_received(buf, n, "(no reply)");
            emit("\r\n");
        } else if (!g_stop) {
            emit("No mode 5522 paste event observed (paste from terminal clipboard during the window).\r\n");
        }
    }
    emit(CSI "?5522l");
    emit("Mode 5522 disabled; paste-event password grants clear on reset/close.\r\n");
    wait_key("PASS if write/read/list/unsupported status packets followed the protocol and mode 5522 emitted a paste-event listing with pw. Clipboard is not restored.\r\nPress any key to return...");
}

static void show_cwd(void)
{
    char host[256];
    char cwd[4096];
    char *encoded = NULL;
    size_t cap, o = 0, i;

    showcase_begin("11 OSC 7: current working directory",
                   "open a new tab/shell and check it starts in the advertised directory");
    host[0] = '\0';
    if (gethostname(host, sizeof host - 1) != 0)
        strcpy(host, "localhost");
    host[sizeof host - 1] = '\0';
    if (!getcwd(cwd, sizeof cwd))
        strcpy(cwd, "/");
    cap = strlen(cwd) * 3 + 1;
    encoded = malloc(cap);
    if (!encoded) {
        emit("Allocation failed.\r\n");
        wait_key("Press any key to return...");
        return;
    }
    for (i = 0; cwd[i]; i++) {
        unsigned char c = (unsigned char)cwd[i];
        if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
            c == '/' || c == '-' || c == '_' || c == '.' || c == '~') {
            encoded[o++] = (char)c;
        } else {
            static const char hex[] = "0123456789ABCDEF";
            encoded[o++] = '%';
            encoded[o++] = hex[c >> 4];
            encoded[o++] = hex[c & 15];
        }
    }
    encoded[o] = '\0';
    emit("Sending OSC 7: file://");
    emit(host);
    emit(encoded);
    emit("\r\n");
    emit(OSC "7;file://");
    emit(host);
    emit(encoded);
    emit(ST);
    emit("\r\nPASS: open a new shell/tab in this terminal; it should start in the directory above.\r\n");
    free(encoded);
    wait_key("Press any key to return...");
}

static void show_focus(void)
{
    long start;
    int saw_in = 0, saw_out = 0;

    showcase_begin("12 Focus reporting: mode 1004",
                   "CSI I on focus in and CSI O on focus out; switch windows then back (8s timeout)");
    emit("Enabling CSI ? 1004 h. Switch to another window and back now (up to 8s)...\r\n");
    emit(CSI "?1004h");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000) {
            unsigned char buf[256];
            size_t n = collect_input(buf, sizeof buf, 350, 80);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (buf_contains(buf, n, CSI "I"))
                    saw_in = 1;
                if (buf_contains(buf, n, CSI "O"))
                    saw_out = 1;
                if (saw_in && saw_out)
                    break;
            }
        }
        emitf("Focus-in seen: %s; Focus-out seen: %s\r\n", saw_in ? "yes" : "no", saw_out ? "yes" : "no");
    }
    emit(CSI "?1004l");
    wait_key("PASS if CSI I/O reports arrived when focus changed. Press any key to return...");
}

static void show_sync(void)
{
    int frames, i, j;

    showcase_begin("13 Synchronized output: mode 2026",
                   "animated bar updates with no flicker/tearing; DECRQM reply for 2026");
    emit("DECRQM query for mode 2026: " CSI "?2026$p\r\n");
    if (g_interactive) {
        unsigned char buf[128];
        size_t n = collect_input(buf, sizeof buf, 300, 80);
        emit("Reply: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
    }
    emit("Animating with CSI ? 2026 h ... l around each frame...\r\n");
    frames = g_interactive ? 24 : 4;
    for (i = 0; i < frames; i++) {
        int fill = (i + 1) * 30 / frames;
        emit(ESC "[?2026h");
        emit(ESC "[10;1H" ESC "[2K[");
        for (j = 0; j < 30; j++)
            emit(j < fill ? "#" : " ");
        emitf("] frame %02d/%02d", i + 1, frames);
        emit(ESC "[?2026l");
        wait_ms(60);
    }
    emit("\r\nMode 2026 updates completed and left disabled.\r\n");
    wait_key("PASS if the bar updated smoothly without partial frames or flicker.\r\nPress any key to return...");
}

static void show_color_scheme(void)
{
    long start;
    int got_initial = 0, got_update = 0;

    showcase_begin("14 Color scheme: mode 996 query / mode 2031 updates",
                   "query returns CSI ? 997;1n (dark) or ;2n (light); toggling theme sends updates");
    emit("Querying current color scheme (CSI ? 996 n)...\r\n");
    emit(CSI "?996n");
    if (g_interactive) {
        unsigned char buf[256];
        size_t n = collect_input(buf, sizeof buf, 500, 120);
        emit("Reply: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
        if (buf_contains(buf, n, "997;1n"))
            emit("Parsed: dark\r\n"), got_initial = 1;
        else if (buf_contains(buf, n, "997;2n"))
            emit("Parsed: light\r\n"), got_initial = 1;
    }

    emit("Enabling updates (CSI ? 2031 h). Toggle the terminal's light/dark theme now (up to 8s)...\r\n");
    emit(CSI "?2031h");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000) {
            unsigned char buf[256];
            size_t n = collect_input(buf, sizeof buf, 350, 80);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (buf_contains(buf, n, "997;1n"))
                    emit("Parsed update: dark\r\n"), got_update = 1;
                else if (buf_contains(buf, n, "997;2n"))
                    emit("Parsed update: light\r\n"), got_update = 1;
                if (buf_contains(buf, n, "997;"))
                    break;
            }
        }
        emitf("Initial reply: %s; theme update: %s\r\n",
              got_initial ? "yes" : "no", got_update ? "yes" : "no");
    }
    emit(CSI "?2031l");
    wait_key("PASS if mode 996 replied with 997;1/2 and a theme change sent a 997 update.\r\nPress any key to return...");
}

static void show_resize(void)
{
    long start;
    int got_resize = 0;

    showcase_begin("15 Size/resize: XTWINOPS 18/14/16 and in-band mode 2048",
                   "CSI 8;rows;cols t and CSI 4/6 pixel replies; mode 2048 sends CSI 48;... t on resize");
    emit("Sending XTWINOPS queries: CSI 18 t (text), CSI 14 t (pixels), CSI 16 t (cell)...\r\n");
    emit(CSI "18t" CSI "14t" CSI "16t");
    if (g_interactive) {
        unsigned char buf[512];
        size_t n = collect_input(buf, sizeof buf, 600, 120);
        emit("Replies: ");
        print_received(buf, n, "(no reply)");
        emit("\r\n");
    }

    emit("Enabling in-band resize notifications (CSI ? 2048 h).\r\n");
    emit("Resize the terminal window now (up to 8s)...\r\n");
    emit(CSI "?2048h");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000) {
            unsigned char buf[256];
            size_t n = collect_input(buf, sizeof buf, 350, 80);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (buf_contains(buf, n, CSI "48;")) {
                    got_resize = 1;
                    break;
                }
            }
        }
        emitf("In-band resize report seen: %s\r\n", got_resize ? "yes" : "no");
    }
    emit(CSI "?2048l");
    wait_key("PASS if XTWINOPS replies arrived and a resize produced CSI 48;rows;cols;height;width t.\r\nPress any key to return...");
}

static void show_mouse(void)
{
    long start;

    showcase_begin("16 Mouse: SGR reporting (modes 1000 + 1006)",
                   "clicks/wheel produce CSI < button ; col ; row M (press) / m (release); q stops");
    emit("Enabling CSI ? 1000 h and CSI ? 1006 h.\r\n");
    emit("Click, wheel, drag anywhere in the window. Press q to stop (8s timeout).\r\n");
    emit(CSI "?1000h" CSI "?1006h");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000) {
            unsigned char buf[512];
            size_t n = collect_input(buf, sizeof buf, 350, 80);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (n == 1 && (buf[0] == 'q' || buf[0] == 3))
                    break;
            }
        }
    }
    emit(CSI "?1006l" CSI "?1000l");
    wait_key("PASS if click/wheel/release produced SGR mouse reports (M/m suffix).\r\nPress any key to return...");
}

static void show_paste(void)
{
    long start;
    int done = 0;

    showcase_begin("17 Bracketed paste: mode 2004",
                   "pasted text is wrapped in CSI 200 ~ ... CSI 201 ~; Ctrl-] skips (8s timeout)");
    emit("Enabling CSI ? 2004 h. Paste text now (terminal paste shortcut)...\r\n");
    emit("Expected markers: " ESC "[200~ before and " ESC "[201~ after the payload.\r\n");
    emit(CSI "?2004h");
    if (g_interactive) {
        start = now_ms();
        while (!g_stop && now_ms() - start < 8000 && !done) {
            unsigned char buf[1024];
            size_t n = collect_input(buf, sizeof buf, 350, 100);
            if (n > 0) {
                emit("RECV ");
                emit_bytes_escaped(buf, n);
                emit("\r\n");
                if (buf_contains(buf, n, CSI "201~"))
                    done = 1;
                if (n == 1 && buf[0] == 0x1d)
                    break;
            }
        }
        emit(done ? "Paste end marker (CSI 201~) seen.\r\n" : "No complete paste marker observed.\r\n");
    }
    emit(CSI "?2004l");
    wait_key("PASS if paste markers wrapped the pasted payload exactly once.\r\nPress any key to return...");
}

static void show_altscreen(void)
{
    showcase_begin("18 Alternate screen: mode 1049",
                   "PRIMARY-SCREEN-MARKER survives; alternate content disappears on exit");
    emit("Primary screen marker before entering alt screen:\r\n");
    emit(ESC "[1;33mPRIMARY-SCREEN-MARKER" ESC "[0m\r\n");
    emit("Cursor and main-screen contents should be restored after leaving 1049.\r\n");
    wait_key("Press any key to enter alternate screen (CSI ? 1049 h)...");
    if (g_stop)
        return;
    emit(CSI "?1049h" ESC "[2J" ESC "[H");
    emit("ALTERNATE SCREEN (1049)\r\n");
    emit("This is a separate buffer. Anything drawn here should vanish on exit.\r\n");
    wait_key("Press any key to leave alternate screen (CSI ? 1049 l)...");
    emit(CSI "?1049l");
    emit("\r\nBack on primary screen: PASS if PRIMARY-SCREEN-MARKER is still intact.\r\n");
    wait_key("Press any key to return...");
}

static void show_graphemes(void)
{
    int rows, cols, start, end, i, max_rows;
    char cat[] = "e\xcc\x81";      /* e + combining acute */
    char ns[] = "n\xcc\x83";       /* n + combining tilde */
    char um[] = "a\xcc\x88";       /* a + combining diaeresis */

    get_winsize(&rows, &cols);
    max_rows = rows;
    showcase_begin("19 Scroll region, wide glyphs, combining and emoji graphemes",
                   "columns align on cell boundaries; scroll region scrolls only inside rows; header stays fixed");

    emit("CJK wide:    | \xe6\xbc\xa2\xe5\xad\x97\xe3\x83\x86\xe3\x82\xb9\xe3\x83\x88 | \xe5\x85\xa8\xe8\xa7\x92\xef\xbc\xa1\xef\xbc\xa2\xef\xbc\xa3 | half 123\r\n");
    emitf("Combining:   | %s %s %s | cafe\xcc\x81 |\r\n", cat, um, ns);
    emit("Emoji:       | \xf0\x9f\x91\xa8\xe2\x80\x8d\xf0\x9f\x91\xa9\xe2\x80\x8d\xf0\x9f\x91\xa7\xe2\x80\x8d\xf0\x9f\x91\xa6 | \xf0\x9f\x91\x8d\xf0\x9f\x8f\xbd | \xf0\x9f\x87\xba\xf0\x9f\x87\xb8 | 1\xef\xb8\x8f\xe2\x83\xa3 | \xe2\x9d\xa4\xef\xb8\x8f |\r\n");
    emit("Box/arrows:  | \xe2\x94\x8c\xe2\x94\x80\xe2\x94\xac\xe2\x94\x80\xe2\x94\x90 | \xe2\x94\x82  \xe2\x94\x82  \xe2\x94\x82 | \xe2\x94\x94\xe2\x94\x80\xe2\x94\xb4\xe2\x94\x80\xe2\x94\x98 |\r\n");
    emit("RTL Arabic:  | \xd9\x85\xd8\xb1\xd8\xad\xd8\xa8\xd8\xa7 \xd8\xa8\xd8\xa7\xd9\x84\xd8\xb9\xd8\xa7\xd9\x84\xd9\x85 |\r\n");

    if (rows < 14)
        rows = 14;
    start = rows - 7;
    end = rows - 2;
    if (start < 8)
        start = 8;
    if (end <= start)
        end = start + 4;
    if (end > max_rows) {
        end = max_rows;
        if (start >= end)
            start = end > 1 ? end - 1 : 1;
    }
    emitf("\r\nScroll region DECSTBM rows %d-%d: printing 8 lines; lines should scroll only inside the region.\r\n", start, end);
    emitf(CSI "%d;%dr", start, end);
    emitf(CSI "%d;1H", start);
    for (i = 1; i <= 8; i++)
        emitf("  scroll-region line %d/8: ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789\r\n", i);
    emit(CSI "r");
    emitf(CSI "%d;1H", end + 1 <= max_rows ? end + 1 : max_rows);
    emit("Region reset (CSI r). PASS if the text above stayed fixed and only region lines scrolled.\r\n");
    (void)cols;
    wait_key("Press any key to return...");
}

static void show_ris(void)
{
    showcase_begin("20 RIS reset: ESC c",
                   "screen clears, cursor homes, attributes/modes reset; shell stays usable");
    emit(ESC "[1;31mWARNING: RIS (ESC c) clears the screen and resets terminal modes.\r\n" ESC "[0m");
    emit("It does not send RIS on exit; only this explicit test does.\r\n");
    wait_key("Press any key to send RIS (ESC c)...");
    if (g_stop)
        return;
    emit(ESC "c");
    emit("RIS sent. PASS if screen cleared, cursor is at top-left, modes/colors reset, and input still works.\r\n");
    wait_key("Press any key to return to menu...");
}

/* Kitty sends at most 4096 raw bytes per DATA packet; bound each packet and
 * cap accumulated decoded paste data so a hostile reply cannot grow forever. */
#define PASTE_PKT_MAX 12288u
#define PASTE_META_MAX 2048u
#define PASTE_PAYLOAD_MAX 8192u
#define PASTE_CHUNK_MAX 6144u
#define PASTE_DATA_MAX (4u * 1024u * 1024u)
#define PASTE_PREVIEW_MAX 512u
#define PASTE_READ_TIMEOUT_MS 10000

typedef struct {
    char type[16];
    char status[16];
    char mime[128];
    char pw[256];
} Osc5522Meta;

typedef struct {
    char mime[128];
    uint8_t *data;
    size_t len;
    size_t cap;
} PasteContent;

static void paste_copy_n(char *dst, size_t cap, const char *src, size_t len)
{
    if (cap == 0)
        return;
    if (len >= cap)
        len = cap - 1;
    memcpy(dst, src, len);
    dst[len] = '\0';
}

static int paste_is_space(unsigned char c)
{
    return c == ' ' || c == '\t' || c == '\r' || c == '\n';
}

/* Classify supported pasted MIME families, including text aliases. */
static int paste_mime_kind(const char *mime)
{
    char base[32];
    size_t n = 0;

    if (!mime)
        return 0;
    while (mime[n] && mime[n] != ';' && n + 1 < sizeof base) {
        unsigned char c = (unsigned char)mime[n];
        if (c >= 'A' && c <= 'Z')
            c = (unsigned char)(c - 'A' + 'a');
        base[n++] = (char)c;
    }
    while (n > 0 && paste_is_space((unsigned char)base[n - 1]))
        n--;
    base[n] = '\0';
    if (strcmp(base, "text/plain") == 0 || strcmp(base, "utf8_string") == 0 ||
        strcmp(base, "text") == 0 || strcmp(base, "string") == 0)
        return 1;
    if (strcmp(base, "image/png") == 0)
        return 2;
    return 0;
}

/* Extract one complete OSC 5522 packet; return 1 when consumed, 0 if partial. */
static int osc5522_take(unsigned char *buf, size_t *len, char *meta, size_t meta_cap,
                        char *payload, size_t payload_cap, int *too_big)
{
    static const unsigned char prefix[] = {0x1b, ']', '5', '5', '2', '2', ';'};
    const size_t prefix_len = sizeof prefix;
    size_t start = 0, i, end = 0, content_end = 0, sep = 0;
    size_t mstart, mlen, pstart = 0, plen = 0;

    *too_big = 0;
    meta[0] = '\0';
    payload[0] = '\0';
    while (start + prefix_len <= *len) {
        if (memcmp(buf + start, prefix, prefix_len) == 0)
            break;
        start++;
    }
    if (start + prefix_len > *len) {
        if (*len > prefix_len - 1) {
            memmove(buf, buf + *len - (prefix_len - 1), prefix_len - 1);
            *len = prefix_len - 1;
        }
        return 0;
    }
    if (start > 0) {
        memmove(buf, buf + start, *len - start);
        *len -= start;
    }
    for (i = prefix_len; i < *len; i++) {
        if (buf[i] == 0x07) {
            end = i + 1;
            content_end = i;
            break;
        }
        if (buf[i] == 0x1b) {
            if (i + 1 >= *len)
                return 0;
            if (buf[i + 1] == '\\') {
                end = i + 2;
                content_end = i;
                break;
            }
        }
    }
    if (end == 0)
        return 0;
    for (i = prefix_len; i < content_end; i++) {
        if (buf[i] == ';') {
            sep = i;
            break;
        }
    }
    if (sep != 0) {
        mstart = prefix_len;
        mlen = sep - prefix_len;
        pstart = sep + 1;
        plen = content_end - pstart;
    } else {
        mstart = prefix_len;
        mlen = content_end - prefix_len;
        pstart = 0;
        plen = 0;
    }
    if (mlen >= meta_cap || plen >= payload_cap) {
        *too_big = 1;
    } else {
        paste_copy_n(meta, meta_cap, (const char *)buf + mstart, mlen);
        if (plen > 0)
            paste_copy_n(payload, payload_cap, (const char *)buf + pstart, plen);
    }
    memmove(buf, buf + end, *len - end);
    *len -= end;
    return 1;
}

static void parse_osc5522_meta(const char *raw, Osc5522Meta *out)
{
    const char *p = raw;

    memset(out, 0, sizeof *out);
    while (p && *p) {
        const char *colon = strchr(p, ':');
        size_t flen = colon ? (size_t)(colon - p) : strlen(p);
        const char *eq = memchr(p, '=', flen);
        if (eq) {
            size_t klen = (size_t)(eq - p);
            const char *val = eq + 1;
            size_t vlen = flen - klen - 1;
            if (klen == 4 && memcmp(p, "type", 4) == 0) {
                paste_copy_n(out->type, sizeof out->type, val, vlen);
            } else if (klen == 6 && memcmp(p, "status", 6) == 0) {
                paste_copy_n(out->status, sizeof out->status, val, vlen);
            } else if (klen == 2 && memcmp(p, "pw", 2) == 0) {
                paste_copy_n(out->pw, sizeof out->pw, val, vlen);
            } else if (klen == 4 && memcmp(p, "mime", 4) == 0) {
                uint8_t dec[128];
                char tmp[512];
                size_t dlen = 0;
                if (vlen < sizeof tmp) {
                    memcpy(tmp, val, vlen);
                    tmp[vlen] = '\0';
                    if (b64_decode(tmp, vlen, dec, sizeof dec - 1, &dlen)) {
                        dec[dlen] = '\0';
                        paste_copy_n(out->mime, sizeof out->mime,
                                     (const char *)dec, dlen);
                    }
                }
            }
        }
        p = colon ? colon + 1 : NULL;
    }
}

static int paste_add_request(char req[][128], int count, int max, const char *mime)
{
    int i;

    if (count >= max || paste_mime_kind(mime) == 0)
        return count;
    for (i = 0; i < count; i++) {
        if (strcmp(req[i], mime) == 0)
            return count;
    }
    paste_copy_n(req[count], sizeof req[count], mime, strlen(mime));
    return count + 1;
}

static int paste_collect_mimes(const char *b64_payload, char req[][128], int count, int max)
{
    uint8_t dec[4096];
    char *p;
    size_t dlen = 0;

    if (b64_payload[0] == '\0' ||
        !b64_decode(b64_payload, strlen(b64_payload), dec, sizeof dec - 1, &dlen))
        return count;
    dec[dlen] = '\0';
    p = (char *)dec;
    while (*p) {
        char *tok;
        while (*p && paste_is_space((unsigned char)*p))
            p++;
        if (!*p)
            break;
        tok = p;
        while (*p && !paste_is_space((unsigned char)*p))
            p++;
        if (*p)
            *p++ = '\0';
        count = paste_add_request(req, count, max, tok);
    }
    return count;
}

static PasteContent *paste_content_slot(PasteContent *contents, int *count,
                                        int max, const char *mime)
{
    int i;

    for (i = 0; i < *count; i++) {
        if (strcmp(contents[i].mime, mime) == 0)
            return &contents[i];
    }
    if (*count >= max || mime[0] == '\0' || strcmp(mime, ".") == 0)
        return NULL;
    memset(&contents[*count], 0, sizeof contents[*count]);
    paste_copy_n(contents[*count].mime, sizeof contents[*count].mime, mime, strlen(mime));
    (*count)++;
    return &contents[*count - 1];
}

static int paste_content_append(PasteContent *c, const uint8_t *chunk, size_t n)
{
    size_t need = c->len + n;
    size_t newcap;
    uint8_t *np;

    if (n == 0)
        return 1;
    if (need < c->len || need > PASTE_DATA_MAX)
        return 0;
    if (need > c->cap) {
        newcap = c->cap ? c->cap : 4096;
        while (newcap < need)
            newcap *= 2;
        if (newcap > PASTE_DATA_MAX)
            newcap = PASTE_DATA_MAX;
        np = realloc(c->data, newcap);
        if (!np)
            return 0;
        c->data = np;
        c->cap = newcap;
    }
    memcpy(c->data + c->len, chunk, n);
    c->len += n;
    return 1;
}

static void paste_contents_free(PasteContent *contents, int count)
{
    int i;

    for (i = 0; i < count; i++)
        free(contents[i].data);
}

/* Lenient PNG header read: validates signature and IHDR, ignores later chunks. */
static int png_header_info(const uint8_t *d, size_t n, int *w_out, int *h_out,
                           int *depth_out, int *color_out)
{
    static const uint8_t sig[8] = {0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    uint32_t len, w, h;

    if (n < 29 || memcmp(d, sig, 8) != 0)
        return 0;
    len = get_be32(d + 8);
    if (len != 13 || memcmp(d + 12, "IHDR", 4) != 0)
        return 0;
    w = get_be32(d + 16);
    h = get_be32(d + 20);
    if (w == 0 || h == 0 || w > 0x7fffffffu || h > 0x7fffffffu)
        return 0;
    *w_out = (int)w;
    *h_out = (int)h;
    *depth_out = d[24];
    *color_out = d[25];
    return 1;
}

/* Wait for the paste trigger: p/P reads the clipboard; q/Q/Esc/Ctrl-] cancels. */
static int wait_clipboard_paste_key(void)
{
    unsigned char c;

    while (!g_stop) {
        if (read_bytes_timeout(&c, 1, 250) <= 0)
            continue;
        if (c == 'p' || c == 'P')
            return 1;
        if (c == 'q' || c == 'Q' || c == 0x1b || c == 0x1d)
            return 0;
    }
    return 0;
}

static void show_clipboard_paste(void)
{
    static const char app_name[] = "Protocol Showcase";
    static const char default_mimes[] = "text/plain image/png";
    char name64[64], default64[64];
    char meta[PASTE_META_MAX];
    char payload[PASTE_PAYLOAD_MAX];
    unsigned char pktbuf[PASTE_PKT_MAX];
    size_t pktlen = 0;
    int too_big = 0;

    showcase_begin("21 Clipboard paste: OSC 5522 read text + image",
                   "press p to read clipboard text/plain + image/png; text preview, PNG metadata + image 106");
    b64_encode((const uint8_t *)app_name, sizeof app_name - 1, name64);
    b64_encode((const uint8_t *)default_mimes, sizeof default_mimes - 1, default64);

    emit("Press p to paste: directly requests clipboard text/plain and image/png\r\n");
    emit("with an OSC 5522 read (no paste-event password). Text is previewed escaped\r\n");
    emit("and a PNG is displayed via Kitty graphics id 106 (tracked for cleanup).\r\n\r\n");

    if (!g_interactive) {
        emit("Noninteractive dump: no clipboard access; emitting deterministic read request.\r\n");
        emitf(OSC "5522;type=read:id=showcase-paste:name=%s;%s" ST, name64, default64);
        emit("\r\n");
        wait_key("Press any key to return...");
        return;
    }

    emit("Press p to paste (q/Esc/Ctrl-] cancels)...\r\n");
    if (!wait_clipboard_paste_key()) {
        if (!g_stop) {
            emit("\r\nClipboard read cancelled.\r\n");
            wait_key("Press any key to return...");
        }
        return;
    }
    emit("\r\nReading clipboard via OSC 5522 (text/plain image/png, 10s timeout)...\r\n");
    emitf(OSC "5522;type=read:id=showcase-paste:name=%s;%s" ST, name64, default64);

    {
        PasteContent contents[4];
        int content_count = 0;
        int resp_ok = 0, resp_done = 0, resp_bad = 0;
        int discard = 0, oversize = 0, invalid = 0;
        char resp_status[16] = "";
        long start = now_ms(), last = start;
        int i;

        memset(contents, 0, sizeof contents);
        pktlen = 0;
        while (!g_stop && !resp_done && !resp_bad &&
               now_ms() - start < PASTE_READ_TIMEOUT_MS) {
            int r;
            if (pktlen >= sizeof pktbuf) {
                discard = 1;
                oversize = 1;
                pktlen = 0;
            }
            r = read_bytes_timeout(pktbuf + pktlen, sizeof pktbuf - pktlen, 200);
            if (r > 0) {
                pktlen += (size_t)r;
                last = now_ms();
                while (osc5522_take(pktbuf, &pktlen, meta, sizeof meta,
                                    payload, sizeof payload, &too_big)) {
                    Osc5522Meta m;
                    if (too_big) {
                        discard = 1;
                        oversize = 1;
                        continue;
                    }
                    parse_osc5522_meta(meta, &m);
                    if (strcmp(m.type, "read") != 0)
                        continue;
                    if (strcmp(m.status, "OK") == 0) {
                        resp_ok = 1;
                    } else if (strcmp(m.status, "DATA") == 0) {
                        size_t plen = strlen(payload);
                        if (discard || m.mime[0] == '\0' || strcmp(m.mime, ".") == 0)
                            continue;
                        if (plen == 0)
                            continue;
                        if (plen >= PASTE_PAYLOAD_MAX) {
                            discard = 1;
                            oversize = 1;
                            continue;
                        }
                        {
                            PasteContent *slot = paste_content_slot(contents, &content_count,
                                                                    4, m.mime);
                            size_t approx = (plen / 4) * 3 + 3;
                            uint8_t chunk[PASTE_CHUNK_MAX];
                            size_t chunk_len = 0;
                            if (!slot)
                                continue;
                            if (slot->len + approx > PASTE_DATA_MAX) {
                                discard = 1;
                                oversize = 1;
                            } else if (!b64_decode(payload, plen, chunk, sizeof chunk, &chunk_len)) {
                                invalid = 1;
                            } else if (!paste_content_append(slot, chunk, chunk_len)) {
                                discard = 1;
                                oversize = 1;
                            }
                        }
                    } else if (strcmp(m.status, "DONE") == 0) {
                        resp_done = 1;
                        break;
                    } else {
                        paste_copy_n(resp_status, sizeof resp_status,
                                     m.status, strlen(m.status));
                        resp_bad = 1;
                        break;
                    }
                }
            } else {
                long now = now_ms();
                if ((resp_ok && now - last > 800) || (!resp_ok && now - start > 3000))
                    break;
            }
        }
        emit("\r\n");
        if (resp_bad) {
            if (strcmp(resp_status, "EPERM") == 0) {
                emit("Clipboard read denied (EPERM): allow clipboard reads in the terminal and retry.\r\n");
            } else {
                emitf("Clipboard read failed: %s (check read policy/grant and MIME support).\r\n",
                      resp_status);
            }
        } else if (!resp_ok && !resp_done) {
            emit("No reply to clipboard read (timed out; read may be denied or unsupported).\r\n");
            emit("Hint: allow clipboard reads in the terminal and retry.\r\n");
        } else {
            emitf("Clipboard read: OK=%s DONE=%s types=%d%s\r\n",
                  resp_ok ? "yes" : "no", resp_done ? "yes" : "no", content_count,
                  oversize ? " (size cap exceeded; rest discarded)" : "");
        }
        if (invalid)
            emit("Some DATA chunks had invalid base64 and were skipped.\r\n");
        if (content_count == 0 && (resp_ok || resp_done) && !oversize)
            emit("Clipboard returned no text/plain or image/png data (empty or filtered).\r\n");
        for (i = 0; i < content_count; i++) {
            PasteContent *c = &contents[i];
            int kind = paste_mime_kind(c->mime);
            if (kind == 1) {
                size_t show = c->len > PASTE_PREVIEW_MAX ? PASTE_PREVIEW_MAX : c->len;
                emitf("Text: MIME %s, %zu bytes. Preview:\r\n  ", c->mime, c->len);
                emit_bytes_escaped(c->data, show);
                if (c->len > show)
                    emit(" ... (preview truncated)");
                emit("\r\n");
            } else if (kind == 2) {
                int w = 0, h = 0, depth = 0, color = 0;
                emitf("Image: MIME %s, %zu encoded bytes.\r\n", c->mime, c->len);
                if (!png_header_info(c->data, c->len, &w, &h, &depth, &color)) {
                    emit("PNG header parse failed; image not displayed.\r\n");
                } else {
                    emitf("PNG header: %dx%d, bit depth %d, color type %d.\r\n",
                          w, h, depth, color);
                    g_graphics_ids |= 32u;
                    emit("\r\n");
                    kitty_send("a=t,f=100,i=106,q=2", c->data, c->len, 192);
                    emit(ESC "_Ga=p,i=106,p=1,c=12,r=6,q=2" ST);
                    emit("\r\nKitty graphics: image 106 placed (12x6 cells; tracked for cleanup).\r\n");
                }
            } else {
                emitf("Other data: MIME %s, %zu bytes (not displayed).\r\n",
                      c->mime, c->len);
            }
        }
        paste_contents_free(contents, content_count);
    }
    if (g_stop)
        return;
    wait_key("PASS if pressing p returned text/plain or image/png: text preview or PNG metadata + image 106 displayed. Cleanup removes only tracked image ids 101-106; clipboard is not restored.\r\nPress any key to return...");
}

/* ------------------------------------------------------------------ */
/* Showcase table and runner                                           */
/* ------------------------------------------------------------------ */

typedef struct {
    const char *slug;
    const char *name;
    const char *required; /* token asserted by --self-test */
    void (*fn)(void);
} Showcase;

static const Showcase SHOWCASES[] = {
    {"basic", "Basic colors, attributes, cursor, CPR/DA", ESC "[48;2;", show_basic},
    {"osc8", "OSC 8 hyperlinks", OSC "8;;https://", show_osc8},
    {"title_palette", "Title/palette/color OSCs", OSC "4;1;rgb:ff/00/00", show_title_palette},
    {"kitty_graphics", "Kitty graphics RGB/RGBA/PNG/cats", ESC "_Ga=t,f=24", show_graphics},
    {"kitty_keyboard", "Kitty keyboard query/CSI u", CSI ">31u", show_keyboard},
    {"notify", "Notifications OSC 9/777", OSC "777;notify;", show_notify},
    {"osc99", "OSC 99 desktop notifications", OSC "99;i=showcase1:d=0;", show_osc99},
    {"progress", "OSC 9;4 progress states", OSC "9;4;1;20" ST, show_progress},
    {"osc52", "OSC 52 plain-text clipboard", OSC "52;c;?", show_osc52},
    {"osc5522", "Kitty clipboard by MIME (OSC 5522)", OSC "5522;type=write:id=showcase-w", show_osc5522},
    {"cwd", "OSC 7 current working directory", OSC "7;file://", show_cwd},
    {"focus", "Focus reporting mode 1004", CSI "?1004h", show_focus},
    {"sync", "Synchronized output mode 2026", CSI "?2026h", show_sync},
    {"color_scheme", "Color scheme 996 query/2031 updates", CSI "?2031h", show_color_scheme},
    {"resize", "XTWINOPS 18/14/16 and in-band 2048", CSI "?2048h", show_resize},
    {"mouse", "Mouse SGR reporting 1000/1006", CSI "?1006h", show_mouse},
    {"paste", "Bracketed paste mode 2004", CSI "?2004h", show_paste},
    {"altscreen", "Alternate screen mode 1049", CSI "?1049h", show_altscreen},
    {"graphemes", "Scroll region, wide and emoji graphemes", "\xf0\x9f\x91\xa8", show_graphemes},
    {"ris", "RIS reset ESC c", ESC "c", show_ris},
    {"clipboard_paste", "Clipboard paste text + image (5522)", OSC "5522;type=read:id=showcase-paste", show_clipboard_paste},
};

#define NSCASES (sizeof SHOWCASES / sizeof SHOWCASES[0])

static int find_showcase(const char *arg)
{
    size_t i;
    char *end = NULL;
    long idx;

    if (!arg)
        return -1;
    for (i = 0; i < NSCASES; i++) {
        if (strcmp(arg, SHOWCASES[i].slug) == 0)
            return (int)i;
    }
    errno = 0;
    idx = strtol(arg, &end, 10);
    if (errno == 0 && end && *end == '\0' && idx >= 1 && idx <= (long)NSCASES)
        return (int)idx - 1;
    return -1;
}

static void run_showcase(size_t idx)
{
    if (idx >= NSCASES)
        return;
    SHOWCASES[idx].fn();
    cleanup_sequences();
}

/* ------------------------------------------------------------------ */
/* Menu                                                               */
/* ------------------------------------------------------------------ */

enum { KEY_UP = 1000, KEY_DOWN, KEY_ENTER };

static size_t format_menu_row(char *out, size_t cap, size_t idx, int selected)
{
    int n;

    if (idx >= NSCASES || cap == 0)
        return 0;
    if (selected)
        n = snprintf(out, cap, "> %2zu. %-15s %-40s", idx + 1, SHOWCASES[idx].slug, SHOWCASES[idx].name);
    else
        n = snprintf(out, cap, "  %2zu. %-15s %s", idx + 1, SHOWCASES[idx].slug, SHOWCASES[idx].name);
    if (n < 0)
        return 0;
    return (size_t)n < cap ? (size_t)n : cap - 1;
}

/* Keep the last column unused so writing a full-width inverse-video line
 * cannot wrap and look like a second cursor. */
static void emit_line_clipped(const char *s, int cols)
{
    size_t n = strlen(s);
    int limit = cols > 1 ? cols - 1 : 0;

    if (limit > 0 && n > (size_t)limit)
        n = (size_t)limit;
    emit_n(s, n);
}

static void draw_menu(size_t sel, const char *status)
{
    size_t i;
    int rows, cols;

    get_winsize(&rows, &cols);
    (void)rows;
    emit(ESC "[?25l" ESC "[2J" ESC "[H");
    emit(ESC "[1;36m");
    emit_line_clipped("Protocol Showcase - terminal protocol test menu", cols);
    emit(ESC "[0m\r\n");
    emit(ESC "[2m");
    emit_line_clipped("Select with Up/Down or j/k; Enter run; a run all; q quit; ? help.", cols);
    emit(ESC "[0m\r\n");
    for (i = 0; i < NSCASES; i++) {
        char row[256];
        format_menu_row(row, sizeof row, i, i == sel);
        if (i == sel) {
            emit(ESC "[7m");
            emit_line_clipped(row, cols);
            emit(ESC "[0m\r\n");
        } else {
            emit_line_clipped(row, cols);
            emit("\r\n");
        }
    }
    emit("\r\n");
    emit(ESC "[2m");
    emit_line_clipped(status && *status ? status : "Modes reset; clipboard/notification side effects remain.", cols);
    /* Exactly 25 lines for 21 showcases; omitting the trailing newline keeps
     * 25-row terminals from scrolling the menu. */
    emit(ESC "[0m");
}

static void draw_help(void)
{
    static const char *lines[] = {
        "Protocol Showcase help",
        "",
        "  Up/Down or k/j   move selection",
        "  Enter            run selected showcase",
        "  a                run all showcases",
        "  ? or h           show this help",
        "  q or Ctrl-C      quit and restore the shell",
        "",
        "Each showcase waits for a key, then cleanup disables its test",
        "modes before returning to this menu. Exit cleanup clears the",
        "screen, homes and shows the cursor, resets DECSCUSR style,",
        "keypad/cursor keys, mouse, focus, bracketed paste, alternate",
        "screen, Kitty paste events (5522), sync, resize, color-scheme and",
        "Kitty keyboard flags, and frees tracked Kitty graphics images.",
        "",
        "Press any key to return to the menu (q quits).",
    };
    size_t i;
    int rows, cols;

    get_winsize(&rows, &cols);
    (void)rows;
    emit(ESC "[?25l" ESC "[2J" ESC "[H");
    for (i = 0; i < sizeof lines / sizeof lines[0]; i++) {
        if (i == 0)
            emit(ESC "[1;36m");
        else if (i == sizeof lines / sizeof lines[0] - 1)
            emit(ESC "[2m");
        emit_line_clipped(lines[i], cols);
        if (i == 0 || i == sizeof lines / sizeof lines[0] - 1)
            emit(ESC "[0m");
        emit("\r\n");
    }
}

static int menu_read_key(void)
{
    for (;;) {
        unsigned char c;
        if (g_stop)
            return -1;
        if (read_bytes_timeout(&c, 1, 250) <= 0)
            continue;
        if (c == 0x1b) {
            unsigned char seq[2];
            int r1 = read_bytes_timeout(seq, 1, 50);
            if (r1 > 0 && (seq[0] == '[' || seq[0] == 'O')) {
                int r2 = read_bytes_timeout(seq + 1, 1, 50);
                if (r2 > 0) {
                    if (seq[1] == 'A')
                        return KEY_UP;
                    if (seq[1] == 'B')
                        return KEY_DOWN;
                }
            }
            continue;
        }
        if (c == 'k')
            return KEY_UP;
        if (c == 'j')
            return KEY_DOWN;
        if (c == '\r' || c == '\n')
            return KEY_ENTER;
        if (c == 'q' || c == 'Q' || c == 3)
            return 'q';
        if (c == 'a')
            return 'a';
        if (c == '?' || c == 'h')
            return '?';
    }
}

static int help_read_key(void)
{
    unsigned char c;

    while (!g_stop) {
        if (read_bytes_timeout(&c, 1, 250) <= 0)
            continue;
        if (c == 'q' || c == 'Q' || c == 3)
            return 'q';
        return 0;
    }
    return -1;
}

static void interactive_menu(void)
{
    size_t sel = 0;
    char status[128] = "";
    int key;

    g_interactive = 1;
    install_signals();
    enable_raw_mode();
    signal(SIGWINCH, SIG_IGN);
    while (!g_stop) {
        draw_menu(sel, status);
        key = menu_read_key();
        if (key < 0 || key == 'q')
            break;
        if (key == KEY_UP) {
            sel = sel == 0 ? NSCASES - 1 : sel - 1;
            status[0] = '\0';
        } else if (key == KEY_DOWN) {
            sel = (sel + 1) % NSCASES;
            status[0] = '\0';
        } else if (key == '?') {
            draw_help();
            key = help_read_key();
            if (key < 0 || key == 'q')
                break;
        } else if (key == 'a') {
            size_t i;
            for (i = 0; i < NSCASES && !g_stop; i++) {
                run_showcase(i);
                if (g_stop)
                    break;
            }
            if (!g_stop)
                snprintf(status, sizeof status, "Ran all %zu showcases; cleanup sent.", NSCASES);
            else
                snprintf(status, sizeof status, "Stopped after %zu showcase(s).", i);
        } else if (key == KEY_ENTER) {
            run_showcase(sel);
            if (!g_stop)
                snprintf(status, sizeof status, "Ran %s; cleanup sent.", SHOWCASES[sel].slug);
        }
    }
    final_cleanup();
}

/* ------------------------------------------------------------------ */
/* Noninteractive modes                                               */
/* ------------------------------------------------------------------ */

static void print_list(void)
{
    size_t i;
    for (i = 0; i < NSCASES; i++)
        printf("%2zu  %-15s %s\n", i + 1, SHOWCASES[i].slug, SHOWCASES[i].name);
}

static void print_help(void)
{
    printf("protocol-showcase - self-contained terminal protocol test TUI\n\n");
    printf("Usage:\n");
    printf("  protocol-showcase                 interactive ANSI menu (requires a tty)\n");
    printf("  protocol-showcase --list          list showcases with ids and slugs\n");
    printf("  protocol-showcase --dump ID|all   write raw escape sequences to stdout\n");
    printf("  protocol-showcase --self-test     run fixture and generator self-checks\n");
    printf("  protocol-showcase --help          show this help\n\n");
    printf("Menu keys: Up/Down or k/j move, Enter run, a run all, ? help,\n");
    printf("q or Ctrl-C quit. Exit clears the screen, restores modes/cursor style\n");
    printf("and homes the cursor before returning to the shell.\n\n");
    printf("--dump output is raw terminal control data; redirect it to a file unless\n");
    printf("you intend to send it to a terminal. Test IDs are 1-based.\n");
}

static char *render_showcase(size_t idx, size_t *len_out)
{
    FILE *f = tmpfile();
    int tmpfd, oldfd = g_fd;
    long size;
    char *buf = NULL;

    if (!f)
        return NULL;
    tmpfd = fileno(f);
    g_fd = tmpfd;
    run_showcase(idx);
    g_fd = oldfd;
    size = (long)lseek(tmpfd, 0, SEEK_END);
    if (size > 0) {
        buf = malloc((size_t)size + 1);
        if (buf) {
            ssize_t got;
            lseek(tmpfd, 0, SEEK_SET);
            got = read(tmpfd, buf, (size_t)size);
            if (got < 0)
                got = 0;
            buf[got] = '\0';
            *len_out = (size_t)got;
        }
    } else {
        *len_out = 0;
    }
    fclose(f);
    return buf;
}

static int self_test(void)
{
    uint8_t png[4096];
    size_t png_len = 0;
    int png_w = 0, png_h = 0;
    int failures = 0;
    size_t i, total = 0;

    printf("protocol-showcase self-test\n");
    if (!build_png(png, sizeof png, &png_len, &png_w, &png_h)) {
        printf("FAIL png: build_png failed\n");
        failures++;
    } else if (!validate_png(png, png_len, &png_w, &png_h)) {
        printf("FAIL png: validate_png failed\n");
        failures++;
    } else if (png_w != 16 || png_h != 12 || png_len < 100) {
        printf("FAIL png: unexpected dimensions/size (%dx%d, %zu bytes)\n", png_w, png_h, png_len);
        failures++;
    } else {
        printf("PASS png: valid 16x12 RGBA PNG, %zu bytes, chunk CRC + zlib adler ok\n", png_len);
    }

    {
        int hw = 0, hh = 0, hd = 0, hc = 0;
        int ok = png_header_info(png, png_len, &hw, &hh, &hd, &hc) &&
                 hw == 16 && hh == 12 && hd == 8 && hc == 6 &&
                 png_header_info(png, 29, &hw, &hh, &hd, &hc) &&
                 hw == 16 && hh == 12 && hd == 8 && hc == 6;
        if (!ok) {
            printf("FAIL png header: IHDR parse/lenient header-only check failed\n");
            failures++;
        } else {
            printf("PASS png header: 16x12 depth 8 color 6, lenient header-only parse ok\n");
        }
    }

    {
        int cw = 0, ch = 0;
        if (!validate_png_container(CAT_PNG_BYTES, sizeof CAT_PNG_BYTES, &cw, &ch)) {
            printf("FAIL cat png: invalid embedded PNG container\n");
            failures++;
        } else if (cw != CAT_PNG_WIDTH || ch != CAT_PNG_HEIGHT ||
                   cw > 64 || ch > 64 || sizeof CAT_PNG_BYTES > 4096) {
            printf("FAIL cat png: unexpected size (%dx%d, %zu bytes)\n",
                   cw, ch, sizeof CAT_PNG_BYTES);
            failures++;
        } else {
            printf("PASS cat png: valid 48x48 RGBA PNG, %zu bytes, chunk CRC ok\n",
                   sizeof CAT_PNG_BYTES);
        }
    }

    {
        uint8_t cat_rgba[CAT_DIRECT_WIDTH * CAT_DIRECT_HEIGHT * 4];
        int cw = 0, ch = 0;
        int ok = build_direct_cat(cat_rgba, sizeof cat_rgba, &cw, &ch);
        int transparent = 0, opaque = 0;
        uint32_t first = 0;
        int varied = 0;

        if (ok) {
            for (i = 0; i < sizeof cat_rgba; i += 4) {
                uint32_t px = ((uint32_t)cat_rgba[i] << 24) |
                              ((uint32_t)cat_rgba[i + 1] << 16) |
                              ((uint32_t)cat_rgba[i + 2] << 8) |
                              (uint32_t)cat_rgba[i + 3];
                if (cat_rgba[i + 3] == 0)
                    transparent = 1;
                if (cat_rgba[i + 3] == 255)
                    opaque = 1;
                if (i == 0)
                    first = px;
                else if (px != first)
                    varied = 1;
            }
        }
        if (!ok || cw != CAT_DIRECT_WIDTH || ch != CAT_DIRECT_HEIGHT ||
            cw > 64 || ch > 64 || transparent || !opaque || !varied) {
            printf("FAIL cat rgba: build_direct_cat failed or empty fixture\n");
            failures++;
        } else {
            printf("PASS cat rgba: valid 48x48 direct RGBA, %zu bytes, photo map ok\n",
                   sizeof cat_rgba);
        }
    }

    {
        static const char known[] = "showcase-clipboard";
        char enc[64];
        uint8_t dec[64];
        size_t dlen = 0;
        b64_encode((const uint8_t *)known, strlen(known), enc);
        if (!b64_decode(enc, strlen(enc), dec, sizeof dec, &dlen) ||
            dlen != strlen(known) || memcmp(dec, known, dlen) != 0) {
            printf("FAIL base64: roundtrip failed (%s)\n", enc);
            failures++;
        } else {
            printf("PASS base64: roundtrip ok (%s)\n", enc);
        }
    }

    {
        unsigned char stream[] = OSC "5522;type=read:status=OK:pw=b3Rw" ST
                                 OSC "5522;type=read:status=DATA:mime=Lg==:pw=b3Rw;dGV4dC9wbGFpbiBpbWFnZS9wbmcK" ST
                                 OSC "5522;type=read:status=DONE:pw=b3Rw" ST;
        size_t slen = sizeof stream - 1;
        char meta[PASTE_META_MAX], payload[PASTE_PAYLOAD_MAX];
        char reqs[4][128];
        int reqn = 0, ok = 0, saw_done = 0, too_big = 0, bad = 0;
        while (osc5522_take(stream, &slen, meta, sizeof meta, payload, sizeof payload, &too_big)) {
            Osc5522Meta m;
            if (too_big) {
                bad = 1;
                break;
            }
            parse_osc5522_meta(meta, &m);
            if (strcmp(m.status, "OK") == 0 && strcmp(m.pw, "b3Rw") == 0) {
                ok = 1;
            } else if (strcmp(m.status, "DATA") == 0 && strcmp(m.mime, ".") == 0) {
                reqn = paste_collect_mimes(payload, reqs, reqn, 4);
            } else if (strcmp(m.status, "DONE") == 0) {
                saw_done = 1;
            }
        }
        if (bad || !ok || !saw_done || slen != 0 || reqn != 2 ||
            strcmp(reqs[0], "text/plain") != 0 || strcmp(reqs[1], "image/png") != 0) {
            printf("FAIL paste parse: synthetic paste event parse failed\n");
            failures++;
        } else {
            printf("PASS paste parse: paste OK/pw, targets listing and DONE parsed\n");
        }
    }

    {
        static const char *required[] = {
            ESC "[0 q", ESC "[?25h", ESC "[?1049l", ESC "[?1000l", ESC "[?1006l",
            ESC "[?2004l", ESC "[?5522l", ESC "[?1004l", ESC "[?2048l",
            ESC "[?2031l", ESC "[?2026l", ESC ">", ESC "[?1l", ESC "[2J" ESC "[H"
        };
        size_t j;
        int ok = 1;

        for (j = 0; j < sizeof required / sizeof required[0]; j++) {
            if (!buf_contains((const unsigned char *)CLEANUP, sizeof CLEANUP - 1, required[j]))
                ok = 0;
        }
        if (!ok) {
            printf("FAIL cleanup: missing cursor/style/mode/clear-home reset token\n");
            failures++;
        } else {
            printf("PASS cleanup: cursor style/show, modes and clear+home tokens present\n");
        }
    }

    {
        FILE *f = tmpfile();
        int oldfd = g_fd;
        char *cbuf = NULL;
        long csize = 0;
        int ok = 0;

        if (f) {
            g_fd = fileno(f);
            g_graphics_ids = 0x3fu;
            cleanup_sequences();
            g_fd = oldfd;
            csize = (long)lseek(fileno(f), 0, SEEK_END);
            if (csize > 0) {
                cbuf = malloc((size_t)csize + 1);
                if (cbuf) {
                    ssize_t got;
                    lseek(fileno(f), 0, SEEK_SET);
                    got = read(fileno(f), cbuf, (size_t)csize);
                    if (got > 0) {
                        cbuf[got] = '\0';
                        ok = buf_contains((const unsigned char *)cbuf, (size_t)got,
                                          ESC "_Ga=d,d=I,i=106,q=2" ST) &&
                             !buf_contains((const unsigned char *)cbuf, (size_t)got,
                                           ESC "_Ga=d,d=I,i=107,q=2" ST);
                    }
                }
            }
            fclose(f);
        }
        free(cbuf);
        if (!ok) {
            printf("FAIL tracked cleanup: missing tracked id 106 delete or extra id\n");
            failures++;
        } else {
            printf("PASS tracked cleanup: deletes only tracked ids 101-106\n");
        }
    }

    {
        size_t max_row = 0;
        int ok = 1;

        for (i = 0; i < NSCASES; i++) {
            char row[256];
            size_t len = format_menu_row(row, sizeof row, i, 1);
            if (len == 0 || len > 65 || len >= sizeof row || strchr(row, 0x1b)) {
                ok = 0;
                break;
            }
            if (len > max_row)
                max_row = len;
            len = format_menu_row(row, sizeof row, i, 0);
            if (len == 0 || len > 65 || len >= sizeof row || strchr(row, 0x1b)) {
                ok = 0;
                break;
            }
        }
        if (!ok) {
            printf("FAIL menu: row exceeds 65 columns or contains escapes\n");
            failures++;
        } else {
            printf("PASS menu: %zu rows fit 65 columns (max selected %zu)\n", NSCASES, max_row);
        }
    }

    {
        static const char *tokens[] = {
            ESC "_Ga=t,f=100,i=104", ESC "_Ga=p,i=104,p=1,c=12,r=6",
            ESC "_Ga=t,f=32,s=48,v=48,i=105", ESC "_Ga=p,i=105,p=1,c=12,r=6",
            ESC "_Ga=d,d=a,q=2"
        };
        size_t len = 0, j;
        char *buf = render_showcase(3, &len);
        int ok = buf != NULL;

        if (ok) {
            for (j = 0; j < sizeof tokens / sizeof tokens[0]; j++) {
                if (!buf_contains((const unsigned char *)buf, len, tokens[j]))
                    ok = 0;
            }
        }
        free(buf);
        if (!ok) {
            printf("FAIL cat graphics: missing cat transmit/place/delete tokens\n");
            failures++;
        } else {
            printf("PASS cat graphics: cat PNG + direct RGBA transmit/place/delete tokens present\n");
        }
    }

    {
        static const char *osc52_tokens[] = {
            OSC "52;c;?", OSC "52;c;" ST
        };
        static const char *osc5522_tokens[] = {
            OSC "5522;type=write:id=showcase-w",
            OSC "5522;type=wdata:mime=dGV4dC9wbGFpbg==;",
            OSC "5522;type=wdata" ST,
            OSC "5522;type=read:id=showcase-r;dGV4dC9wbGFpbg==" ST,
            OSC "5522;type=read:id=showcase-list;Lg==" ST,
            OSC "5522;type=read:id=showcase-jpeg;aW1hZ2UvanBlZw==" ST,
            CSI "?5522h", CSI "?5522l"
        };
        static const char *paste_tokens[] = {
            "Press p to paste",
            OSC "5522;type=read:id=showcase-paste",
            ";dGV4dC9wbGFpbiBpbWFnZS9wbmc=" ST
        };
        int osc52_idx = find_showcase("osc52");
        int osc5522_idx = find_showcase("osc5522");
        int paste_idx = find_showcase("clipboard_paste");
        size_t len52 = 0, len5522 = 0, lenpaste = 0, j;
        char *osc52_buf = osc52_idx >= 0 ? render_showcase((size_t)osc52_idx, &len52) : NULL;
        char *osc5522_buf = osc5522_idx >= 0 ? render_showcase((size_t)osc5522_idx, &len5522) : NULL;
        char *paste_buf = paste_idx >= 0 ? render_showcase((size_t)paste_idx, &lenpaste) : NULL;
        int ok = osc52_buf != NULL && osc5522_buf != NULL && paste_buf != NULL;

        if (ok) {
            for (j = 0; j < sizeof osc52_tokens / sizeof osc52_tokens[0]; j++) {
                if (!buf_contains((const unsigned char *)osc52_buf, len52, osc52_tokens[j]))
                    ok = 0;
            }
            for (j = 0; j < sizeof osc5522_tokens / sizeof osc5522_tokens[0]; j++) {
                if (!buf_contains((const unsigned char *)osc5522_buf, len5522, osc5522_tokens[j]))
                    ok = 0;
            }
            for (j = 0; j < sizeof paste_tokens / sizeof paste_tokens[0]; j++) {
                if (!buf_contains((const unsigned char *)paste_buf, lenpaste, paste_tokens[j]))
                    ok = 0;
            }
            if (buf_contains((const unsigned char *)paste_buf, lenpaste, CSI "?5522h"))
                ok = 0;
        }
        free(osc52_buf);
        free(osc5522_buf);
        free(paste_buf);
        if (!ok) {
            printf("FAIL clipboard protocols: missing OSC 52/5522 token or unexpected mode 5522 in clipboard_paste\n");
            failures++;
        } else {
            printf("PASS clipboard protocols: OSC 52 write/read/clear and OSC 5522 write/read/list/unsupported tokens, clipboard_paste read request without mode 5522\n");
        }
    }

    for (i = 0; i < NSCASES; i++) {
        size_t len = 0;
        char *buf = render_showcase(i, &len);
        size_t cleanup_len = sizeof CLEANUP - 1;
        int has_required, has_cleanup;

        if (!buf) {
            printf("FAIL showcase %02zu %s: render failed\n", i + 1, SHOWCASES[i].slug);
            failures++;
            continue;
        }
        total += len;
        has_required = buf_contains((const unsigned char *)buf, len, SHOWCASES[i].required);
        has_cleanup = len >= cleanup_len &&
                      memcmp(buf + len - cleanup_len, CLEANUP, cleanup_len) == 0;
        if (len == 0 || !has_required || !has_cleanup) {
            printf("FAIL showcase %02zu %s: len=%zu required=%s cleanup=%s\n",
                   i + 1, SHOWCASES[i].slug, len,
                   has_required ? "yes" : "no", has_cleanup ? "yes" : "no");
            failures++;
        } else {
            printf("PASS showcase %02zu %-15s %6zu bytes, required token + cleanup ok\n",
                   i + 1, SHOWCASES[i].slug, len);
        }
        free(buf);
    }

    if (failures == 0)
        printf("SELF-TEST OK: %zu showcases, %zu generated bytes total\n", NSCASES, total);
    else
        printf("SELF-TEST FAILED: %d failure(s)\n", failures);
    return failures == 0 ? 0 : 1;
}

int main(int argc, char **argv)
{
    if (argc >= 2) {
        if (strcmp(argv[1], "--help") == 0 || strcmp(argv[1], "-h") == 0) {
            print_help();
            return 0;
        }
        if (strcmp(argv[1], "--list") == 0) {
            print_list();
            return 0;
        }
        if (strcmp(argv[1], "--self-test") == 0) {
            return self_test();
        }
        if (strcmp(argv[1], "--dump") == 0) {
            size_t i;
            g_interactive = 0;
            if (argc < 3) {
                fprintf(stderr, "--dump requires an ID or 'all'\n");
                return 2;
            }
            if (strcmp(argv[2], "all") == 0) {
                for (i = 0; i < NSCASES; i++)
                    run_showcase(i);
                return 0;
            }
            {
                int idx = find_showcase(argv[2]);
                if (idx < 0) {
                    fprintf(stderr, "unknown showcase: %s (use --list)\n", argv[2]);
                    return 2;
                }
                run_showcase((size_t)idx);
                return 0;
            }
        }
        fprintf(stderr, "unknown argument: %s (use --help)\n", argv[1]);
        return 2;
    }

    if (!isatty(STDIN_FILENO) || !isatty(STDOUT_FILENO)) {
        fprintf(stderr, "interactive menu requires a tty; use --list, --dump ID|all, or --self-test\n");
        return 2;
    }
    interactive_menu();
    return 0;
}
