#ifndef TERMUX_GHOSTTY_VT_BRIDGE_H
#define TERMUX_GHOSTTY_VT_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define VT_REPLY_LIMIT 4096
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
// Explicit reset replaces the parser, retaining geometry and pending replies.
// On failure the previous terminal remains usable. In-stream RIS is unchanged.
bool vt_reset(GhosttyVt *vt);

// Caller frees the copied OSC bytes (including for empty values). Length
// excludes the terminating NUL. The pinned VT may truncate mid-UTF-8 sequence
// at 1024 bytes for titles or 4096 for working directory URIs.
typedef enum { VT_METADATA_TITLE, VT_METADATA_PWD } VtMetadata;
uint8_t *vt_copy_metadata(GhosttyVt *vt, VtMetadata field, size_t *length);

// True once after a title/pwd callback or in-stream RIS clearing. Consumes
// the flag so each change is reported once across mutations.
bool vt_take_metadata_changed(GhosttyVt *vt, VtMetadata field);

// Copies effective foreground, background, cursor, then the 256-color palette
// as 0xRRGGBB; unset colors are -1. out must hold VT_COLOR_COUNT entries.
bool vt_copy_colors(const GhosttyVt *vt, int32_t out[VT_COLOR_COUNT]);

// Caller frees the copied URI (including empty). Returns NULL for invalid
// arguments/bounds, URI read failure, or a URI longer than VT_HYPERLINK_LIMIT.
// A valid cell without a hyperlink returns a zero-length copy.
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

#endif
