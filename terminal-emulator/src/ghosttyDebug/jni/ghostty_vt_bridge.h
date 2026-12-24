#ifndef TERMUX_GHOSTTY_VT_BRIDGE_H
#define TERMUX_GHOSTTY_VT_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define VT_REPLY_LIMIT 4096
#define VT_KEY_TEXT_LIMIT 256
#define VT_KEY_OUTPUT_LIMIT 128

// Scrollback is bounded below the 32 MiB allocator budget. Ghostty prunes at
// page granularity, so the effective row count can rise above the line limit.
#define VT_SCROLLBACK_MAX_LINES 2000u
#define VT_SCROLLBACK_MAX_BYTES (8u * 1024u * 1024u)
#define VT_PALETTE_SIZE 256

// Per-cell UTF-16 cap (32 codepoints, 64 UTF-16 units) and per-row total.
#define VT_CELL_MAX_UTF16 64u
#define VT_ROW_HEADER 6
#define VT_ROW_CELL 5

// vt_get_state flags.
#define VT_STATE_CURSOR_VISIBLE (1u << 0)
#define VT_STATE_ALTERNATE_SCREEN (1u << 1)
#define VT_STATE_REVERSE_VIDEO (1u << 2)
#define VT_STATE_MOUSE_TRACKING (1u << 3)
#define VT_STATE_CURSOR_KEYS_APP (1u << 4)
#define VT_STATE_KEYPAD_APP (1u << 5)
#define VT_STATE_BRACKETED_PASTE (1u << 6)
#define VT_STATE_CURSOR_BLINKING (1u << 7)
#define VT_STATE_VIEWPORT_ACTIVE (1u << 8)
#define VT_STATE_FOREGROUND_SET (1u << 9)
#define VT_STATE_BACKGROUND_SET (1u << 10)
#define VT_STATE_CURSOR_COLOR_SET (1u << 11)

// vt_take_events bits.
#define VT_EVENT_BELL (1u << 0)
#define VT_EVENT_COLORS (1u << 1)
#define VT_EVENT_CURSOR (1u << 2)

// Cursor styles match TerminalEmulator.TERMINAL_CURSOR_STYLE_*.
#define VT_CURSOR_STYLE_BLOCK 0
#define VT_CURSOR_STYLE_UNDERLINE 1
#define VT_CURSOR_STYLE_BAR 2

typedef struct {
    int32_t columns;
    int32_t rows;
    int32_t history_rows;
    int32_t viewport_top_row;  // external coordinate: -history_rows .. 0
    int32_t cursor_col;
    int32_t cursor_row;
    int32_t cursor_style;
    int32_t scroll_counter;
    int32_t foreground;        // 0xFFRRGGBB, or -1 when unset
    int32_t background;        // 0xFFRRGGBB, or -1 when unset
    int32_t cursor_color;      // 0xFFRRGGBB, or -1 when unset
    uint32_t flags;
} VtState;

typedef enum {
    VT_COLOR_FOREGROUND = 0,
    VT_COLOR_BACKGROUND = 1,
    VT_COLOR_CURSOR = 2,
} VtColorSlot;

#define VT_COLOR_COUNT 259
#define VT_HYPERLINK_LIMIT 2048

// One serialized owner. No callback crosses into Java or writes to a PTY.
typedef struct GhosttyVt GhosttyVt;

GhosttyVt *vt_create(int cols, int rows);
GhosttyVt *vt_create_pixels(int cols, int rows, int cell_width, int cell_height);
void vt_destroy(GhosttyVt *vt);
bool vt_resize(GhosttyVt *vt, int cols, int rows);
bool vt_resize_pixels(GhosttyVt *vt, int cols, int rows, int cell_width, int cell_height);
bool vt_scroll_viewport(GhosttyVt *vt, int32_t delta_rows);
// Absolute scrollbar row (0 is oldest scrollback, history_rows is active top).
bool vt_set_viewport_row(GhosttyVt *vt, uint32_t row);
// Explicit reset replaces the parser, retaining geometry and pending replies.
// On failure the previous terminal remains usable. In-stream RIS is unchanged.
bool vt_reset(GhosttyVt *vt);

// Caller frees the copied OSC bytes (including for empty values). Length
// excludes the terminating NUL. The pinned VT may truncate mid-UTF-8 sequence
// at 1024 bytes for titles or 4096 for working directory URIs.
typedef enum { VT_METADATA_TITLE, VT_METADATA_PWD } VtMetadata;
uint8_t *vt_copy_metadata(GhosttyVt *vt, VtMetadata field, size_t *length);

// True once after a title/pwd callback, in-stream RIS clearing, or explicit
// reset clearing a value. Consumes the flag so each change is reported once.
bool vt_take_metadata_changed(GhosttyVt *vt, VtMetadata field);

// Copies effective foreground, background, cursor, then the 256-color palette
// as 0xRRGGBB; unset colors are -1. out must hold VT_COLOR_COUNT entries.
bool vt_copy_colors(const GhosttyVt *vt, int32_t out[VT_COLOR_COUNT]);

// Caller frees the copied URI (including empty). Coordinates are in the
// visible viewport. Returns NULL for invalid arguments/bounds, URI read
// failure, or a URI longer than VT_HYPERLINK_LIMIT. A valid cell without a
// hyperlink returns a zero-length copy.
uint8_t *vt_copy_hyperlink(GhosttyVt *vt, int x, int y, size_t *length);

// Feed/resize overflow discards the whole pending batch after mutation;
// never replay it. Drain after create and each mutation, including reset.
bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len);
size_t vt_reply_count(const GhosttyVt *vt);
size_t vt_drain(GhosttyVt *vt, uint8_t out[VT_REPLY_LIMIT]);

// Caller frees the frame. Header: cols, rows, cursor x, y, visible.
// Row-major cells: absolute UTF-32 word offset, length, width, flags, fg, bg.
// Colors: -1 default, 0x01000000 | palette index, or 24-bit RGB.
// The UTF-32 payload follows the last cell.
int32_t *vt_snapshot(GhosttyVt *vt, size_t *word_count);

// Bounded viewport state, rows and color surfaces. All functions return false
// or NULL without partial output on invalid arguments or limits.
bool vt_get_state(GhosttyVt *vt, VtState *out);

// Packed row copy at an external row coordinate (-history_rows .. rows-1).
// Header: external row, columns, wrapped flag, UTF-16 length, total words, 0.
// Per column (5 words): text offset, UTF-16 length, width (0/1/2), style low,
// style high. Style is the existing 64-bit TextStyle encoding. The UTF-16
// payload follows the column table as uint16 values in int32 words. Spacer
// tails emit no text; all other blank cells emit a space.
int32_t *vt_copy_row(GhosttyVt *vt, int32_t external_row, size_t *word_count);

bool vt_copy_palette(GhosttyVt *vt, int32_t out[VT_PALETTE_SIZE]);
bool vt_set_palette(GhosttyVt *vt, const int32_t palette[VT_PALETTE_SIZE]);
bool vt_reset_palette(GhosttyVt *vt);
bool vt_set_color(GhosttyVt *vt, VtColorSlot slot, int32_t argb);
bool vt_reset_color(GhosttyVt *vt, VtColorSlot slot);

int32_t vt_scroll_counter(const GhosttyVt *vt);
void vt_clear_scroll_counter(GhosttyVt *vt);
// Clears and returns VT_EVENT_* bits accumulated since the last call.
uint32_t vt_take_events(GhosttyVt *vt);

// Native key action and input. Key IDs are TerminalKeyEvent.Key ordinals;
// mods use the Ghostty modifier layout.
typedef enum {
    VT_KEY_ACTION_RELEASE = 0,
    VT_KEY_ACTION_PRESS = 1,
    VT_KEY_ACTION_REPEAT = 2,
} VtKeyAction;

typedef struct {
    uint8_t key;
    uint8_t action;
    uint16_t mods;
    uint16_t consumed_mods;
    const uint8_t *utf8;
    size_t utf8_len;
    uint32_t unshifted_codepoint;
    bool composing;
} VtKeyInput;

bool vt_keyboard_supported(const GhosttyVt *vt);
// 0 = bytes or no output, -1 = unsupported, -2 = error/oversize.
// On success *out is malloc-owned; length 0 means no output and *out is NULL.
int vt_encode_key(GhosttyVt *vt, const VtKeyInput *in, uint8_t **out, size_t *len);

#endif
