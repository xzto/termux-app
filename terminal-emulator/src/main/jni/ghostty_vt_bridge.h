#ifndef TERMUX_GHOSTTY_VT_BRIDGE_H
#define TERMUX_GHOSTTY_VT_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define VT_REPLY_LIMIT 4096

// One serialized owner. No callback crosses into Java or writes to a PTY.
typedef struct GhosttyVt GhosttyVt;

GhosttyVt *vt_create(int cols, int rows);
void vt_destroy(GhosttyVt *vt);
bool vt_resize(GhosttyVt *vt, int cols, int rows);
// Overflow discards the entire reply batch, not the parser state.
bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len);
size_t vt_drain(GhosttyVt *vt, uint8_t out[VT_REPLY_LIMIT]);

// Caller frees the frame. Header: cols, rows, cursor x, y, visible.
// Row-major cells: absolute UTF-32 word offset, length, width, flags, fg, bg.
// Colors: -1 default, 0x01000000 | palette index, or 24-bit RGB.
// The UTF-32 payload follows the last cell.
int32_t *vt_snapshot(GhosttyVt *vt, size_t *word_count);

#endif
