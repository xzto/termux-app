#ifndef TERMUX_GHOSTTY_VT_GRAPHICS_H
#define TERMUX_GHOSTTY_VT_GRAPHICS_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "ghostty_vt_bridge.h"

// Bounds applied to the single serialized session. The terminal storage
// limit applies per active screen (primary and alternate each get one).
#define VT_KITTY_IMAGE_STORAGE_LIMIT (8u * 1024u * 1024u)
#define VT_KITTY_ALLOC_LIMIT (32u * 1024u * 1024u)
#define VT_KITTY_APC_MAX_BYTES 65536u
#define VT_KITTY_MAX_DIMENSION 4096u
#define VT_KITTY_MAX_PIXELS (2u * 1024u * 1024u)
#define VT_KITTY_MAX_IMAGE_BYTES (8u * 1024u * 1024u)
#define VT_KITTY_MAX_ENCODED_PNG_BYTES (8u * 1024u * 1024u)
#define VT_KITTY_MAX_PLACEMENTS 2048u

// A validated copy of one render-state image placement. All positions are
// relative to the captured viewport; fixed placements may have negative
// values when partially off-screen.
typedef struct {
    int32_t protocol;
    uint32_t image_id;
    uint64_t image_generation;
    int32_t layer;
    int32_t z;
    int32_t viewport_col;
    int32_t viewport_row;
    uint32_t grid_cols;
    uint32_t grid_rows;
    uint32_t cell_offset_x;
    uint32_t cell_offset_y;
    uint32_t pixel_width;
    uint32_t pixel_height;
    uint32_t source_x;
    uint32_t source_y;
    uint32_t source_width;
    uint32_t source_height;
    uint32_t kitty_placement_id;
    uint32_t kitty_kind;
} VtImagePlacement;

typedef struct {
    uint64_t placements_generation;
    uint64_t storage_generation;
    int64_t next_animation_ms;  // -1 when no animation is playing
    size_t placement_count;
    VtImagePlacement *placements;
} VtGraphicsFrame;

typedef struct {
    uint32_t width;
    uint32_t height;
    uint32_t format;
    uint64_t generation;
    size_t length;
    uint8_t *pixels;
} VtImagePixels;

// Tick animations, update the reusable render state, and copy the placement
// list (capped at VT_KITTY_MAX_PLACEMENTS). Returns false on allocation,
// iterator, or invalid/saturated placement failure; the frame is empty then.
bool vt_graphics_prepare(GhosttyVt *vt, uint64_t now_ms, VtGraphicsFrame *frame);
void vt_graphics_frame_free(VtGraphicsFrame *frame);

// Copy one image's pixels after validating the caller's generation and all
// dimension/format/length limits. max_bytes == 0 applies only the built-in
// VT_KITTY_MAX_IMAGE_BYTES cap. Returns false when the image is gone, stale,
// incomplete, or exceeds the caps.
bool vt_graphics_fetch_image(GhosttyVt *vt, uint32_t image_id,
                             uint64_t expected_generation, uint32_t max_bytes,
                             VtImagePixels *out);
void vt_graphics_pixels_free(VtImagePixels *pixels);

// Validate the PNG signature/IHDR prefix and enforce the encoded input,
// dimension, pixel-count, and decoded byte caps before decoding.
bool vt_png_validate(const uint8_t *data, size_t data_len,
                     uint32_t *width, uint32_t *height);

#endif
