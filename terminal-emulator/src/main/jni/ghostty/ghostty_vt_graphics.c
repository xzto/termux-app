#include "ghostty_vt_graphics.h"
#include "ghostty_vt_internal.h"

#include <limits.h>
#include <stdlib.h>
#include <string.h>

static size_t bytes_per_pixel(GhosttyKittyImageFormat format) {
    switch (format) {
    case GHOSTTY_KITTY_IMAGE_FORMAT_RGB: return 3;
    case GHOSTTY_KITTY_IMAGE_FORMAT_RGBA: return 4;
    case GHOSTTY_KITTY_IMAGE_FORMAT_GRAY: return 1;
    case GHOSTTY_KITTY_IMAGE_FORMAT_GRAY_ALPHA: return 2;
    default: return 0;
    }
}

void vt_graphics_frame_free(VtGraphicsFrame *frame) {
    if (!frame) return;
    free(frame->placements);
    memset(frame, 0, sizeof(*frame));
    frame->next_animation_ms = -1;
}

void vt_graphics_pixels_free(VtImagePixels *pixels) {
    if (!pixels) return;
    free(pixels->pixels);
    memset(pixels, 0, sizeof(*pixels));
}

static bool placement_valid(const GhosttyVt *vt, const VtImagePlacement *p) {
    if (!p->grid_cols || !p->grid_rows || !p->pixel_width || !p->pixel_height ||
        !p->source_width || !p->source_height || !p->image_generation)
        return false;
    if (p->layer < (int32_t)GHOSTTY_IMAGE_LAYER_BELOW_BACKGROUND ||
        p->layer > (int32_t)GHOSTTY_IMAGE_LAYER_ABOVE_TEXT)
        return false;
    if (p->kitty_kind > (uint32_t)GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_FIXED)
        return false;
    if ((uint64_t)p->source_x + p->source_width > UINT32_MAX ||
        (uint64_t)p->source_y + p->source_height > UINT32_MAX)
        return false;

    // Ghostty saturates destination sizes on overflow, so reject values that
    // could have come from a saturated grid or aspect-ratio calculation.
    if ((uint64_t)p->grid_cols * (uint64_t)vt->size.cell_width > UINT32_MAX ||
        (uint64_t)p->grid_rows * (uint64_t)vt->size.cell_height > UINT32_MAX ||
        p->pixel_width == UINT32_MAX || p->pixel_height == UINT32_MAX)
        return false;
    if (p->kitty_kind != GHOSTTY_RENDER_STATE_KITTY_PLACEMENT_KIND_VIRTUAL &&
        (p->cell_offset_x >= (uint32_t)vt->size.cell_width ||
         p->cell_offset_y >= (uint32_t)vt->size.cell_height))
        return false;
    return true;
}

static uint32_t read_u32_be(const uint8_t *data) {
    return ((uint32_t)data[0] << 24) | ((uint32_t)data[1] << 16) |
           ((uint32_t)data[2] << 8) | (uint32_t)data[3];
}

bool vt_png_validate(const uint8_t *data, size_t data_len,
                     uint32_t *width, uint32_t *height) {
    if (!data || !width || !height || !data_len ||
        data_len > VT_KITTY_MAX_ENCODED_PNG_BYTES)
        return false;
    static const uint8_t signature[8] = {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    // Signature + IHDR length/type + 13-byte IHDR payload + CRC.
    static const uint8_t ihdr[8] = {0, 0, 0, 13, 'I', 'H', 'D', 'R'};
    if (data_len < 33u || memcmp(data, signature, sizeof(signature)) != 0)
        return false;
    if (memcmp(data + 8, ihdr, sizeof(ihdr)) != 0)
        return false;

    uint32_t w = read_u32_be(data + 16);
    uint32_t h = read_u32_be(data + 20);
    if (!w || !h || w > VT_KITTY_MAX_DIMENSION || h > VT_KITTY_MAX_DIMENSION)
        return false;
    uint64_t pixels = (uint64_t)w * (uint64_t)h;
    if (pixels > VT_KITTY_MAX_PIXELS || pixels > SIZE_MAX / 4u ||
        pixels * 4u > VT_KITTY_MAX_IMAGE_BYTES)
        return false;

    *width = w;
    *height = h;
    return true;
}

bool vt_graphics_prepare(GhosttyVt *vt, uint64_t now_ms, VtGraphicsFrame *frame) {
    if (!vt || !frame) return false;
    memset(frame, 0, sizeof(*frame));
    frame->next_animation_ms = -1;

    GhosttyKittyGraphics graphics = NULL;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS,
                             &graphics) != GHOSTTY_SUCCESS || !graphics) {
        // Kitty graphics disabled; still report an empty frame.
        if (ghostty_render_state_update(vt->render_state, vt->terminal) != GHOSTTY_SUCCESS)
            return false;
        uint64_t generation = 0;
        if (ghostty_render_state_get(vt->render_state,
                                     GHOSTTY_RENDER_STATE_DATA_IMAGE_PLACEMENTS_GENERATION,
                                     &generation) == GHOSTTY_SUCCESS)
            frame->placements_generation = generation;
        return true;
    }

    uint64_t next_ms = 0;
    GhosttyResult tick = ghostty_kitty_graphics_animation_tick(graphics, now_ms, &next_ms);
    if (tick == GHOSTTY_SUCCESS) {
        frame->next_animation_ms = next_ms > (uint64_t)INT64_MAX ? INT64_MAX : (int64_t)next_ms;
    } else if (tick != GHOSTTY_NO_VALUE && tick != GHOSTTY_UNSUPPORTED) {
        return false;
    }

    if (ghostty_render_state_update(vt->render_state, vt->terminal) != GHOSTTY_SUCCESS)
        return false;

    uint64_t storage_generation = 0;
    if (ghostty_kitty_graphics_get(graphics, GHOSTTY_KITTY_GRAPHICS_DATA_GENERATION,
                                   &storage_generation) == GHOSTTY_SUCCESS)
        frame->storage_generation = storage_generation;

    uint64_t placements_generation = 0;
    if (ghostty_render_state_get(vt->render_state,
                                 GHOSTTY_RENDER_STATE_DATA_IMAGE_PLACEMENTS_GENERATION,
                                 &placements_generation) != GHOSTTY_SUCCESS)
        return false;
    frame->placements_generation = placements_generation;

    if (ghostty_render_state_get(vt->render_state,
                                 GHOSTTY_RENDER_STATE_DATA_IMAGE_ITERATOR,
                                 &vt->image_iterator) != GHOSTTY_SUCCESS)
        return false;

    VtImagePlacement *items = NULL;
    size_t count = 0, capacity = 0;
    while (ghostty_render_state_image_iterator_next(vt->image_iterator)) {
        GhosttyImageProtocol protocol;
        if (ghostty_render_state_image_get(vt->image_iterator,
                                           GHOSTTY_RENDER_STATE_IMAGE_DATA_PROTOCOL,
                                           &protocol) != GHOSTTY_SUCCESS) {
            free(items);
            return false;
        }
        if (protocol != GHOSTTY_IMAGE_PROTOCOL_KITTY) continue;

        if (count == VT_KITTY_MAX_PLACEMENTS) {
            free(items);
            return false;
        }
        if (count == capacity) {
            size_t next_capacity = capacity ? capacity * 2 : 16;
            if (next_capacity > VT_KITTY_MAX_PLACEMENTS) next_capacity = VT_KITTY_MAX_PLACEMENTS;
            VtImagePlacement *next = realloc(items, next_capacity * sizeof(*items));
            if (!next) {
                free(items);
                return false;
            }
            items = next;
            capacity = next_capacity;
        }

        VtImagePlacement *p = &items[count];
        memset(p, 0, sizeof(*p));
        p->protocol = protocol;

        uint32_t grid_cols = 0, grid_rows = 0;
        uint32_t cell_offset_x = 0, cell_offset_y = 0;
        uint32_t pixel_width = 0, pixel_height = 0;
        uint32_t source_x = 0, source_y = 0, source_width = 0, source_height = 0;
        GhosttyImageLayer layer = 0;
        GhosttyRenderStateKittyPlacementKind kind = 0;
        const GhosttyRenderStateImageData keys[] = {
            GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_ID,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_IMAGE_GENERATION,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_LAYER,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_Z,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_COL,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_VIEWPORT_ROW,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_GRID_COLS,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_GRID_ROWS,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_X,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_CELL_OFFSET_Y,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_WIDTH,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_PIXEL_HEIGHT,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_X,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_Y,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_WIDTH,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_SOURCE_HEIGHT,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_KITTY_PLACEMENT_ID,
            GHOSTTY_RENDER_STATE_IMAGE_DATA_KITTY_KIND,
        };
        void *values[] = {
            &p->image_id,
            &p->image_generation,
            &layer,
            &p->z,
            &p->viewport_col,
            &p->viewport_row,
            &grid_cols,
            &grid_rows,
            &cell_offset_x,
            &cell_offset_y,
            &pixel_width,
            &pixel_height,
            &source_x,
            &source_y,
            &source_width,
            &source_height,
            &p->kitty_placement_id,
            &kind,
        };
        size_t written = 0;
        if (ghostty_render_state_image_get_multi(
                vt->image_iterator, sizeof(keys) / sizeof(keys[0]), keys, values,
                &written) != GHOSTTY_SUCCESS ||
            written != sizeof(keys) / sizeof(keys[0])) {
            free(items);
            return false;
        }
        p->layer = (int32_t)layer;
        p->grid_cols = grid_cols;
        p->grid_rows = grid_rows;
        p->cell_offset_x = cell_offset_x;
        p->cell_offset_y = cell_offset_y;
        p->pixel_width = pixel_width;
        p->pixel_height = pixel_height;
        p->source_x = source_x;
        p->source_y = source_y;
        p->source_width = source_width;
        p->source_height = source_height;
        p->kitty_kind = (uint32_t)kind;
        if (!placement_valid(vt, p)) {
            free(items);
            return false;
        }
        count++;
    }

    frame->placement_count = count;
    frame->placements = items;
    return true;
}

bool vt_graphics_fetch_image(GhosttyVt *vt, uint32_t image_id,
                             uint64_t expected_generation, uint32_t max_bytes,
                             VtImagePixels *out) {
    if (!vt || !out) return false;
    memset(out, 0, sizeof(*out));

    GhosttyKittyGraphics graphics = NULL;
    if (ghostty_terminal_get(vt->terminal, GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS,
                             &graphics) != GHOSTTY_SUCCESS || !graphics)
        return false;

    GhosttyKittyGraphicsImage image = ghostty_kitty_graphics_image(graphics, image_id);
    if (!image) return false;

    uint32_t width = 0, height = 0;
    GhosttyKittyImageFormat format = GHOSTTY_KITTY_IMAGE_FORMAT_MAX_VALUE;
    uint64_t generation = 0;
    size_t expected_len = 0;
    const GhosttyKittyGraphicsImageData keys[] = {
        GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH,
        GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT,
        GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_FORMAT,
        GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_GENERATION,
        GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_EXPECTED_LEN,
    };
    void *values[] = { &width, &height, &format, &generation, &expected_len };
    if (ghostty_kitty_graphics_image_get_multi(image, sizeof(keys) / sizeof(keys[0]),
                                               keys, values, NULL) != GHOSTTY_SUCCESS)
        return false;
    if (!generation || generation != expected_generation) return false;

    if (!width || !height || width > VT_KITTY_MAX_DIMENSION ||
        height > VT_KITTY_MAX_DIMENSION)
        return false;
    uint64_t pixel_count = (uint64_t)width * (uint64_t)height;
    if (pixel_count > VT_KITTY_MAX_PIXELS) return false;
    size_t bpp = bytes_per_pixel(format);
    if (!bpp || pixel_count > SIZE_MAX / bpp) return false;
    size_t expected = (size_t)pixel_count * bpp;
    if (expected > VT_KITTY_MAX_IMAGE_BYTES || expected != expected_len) return false;
    if (max_bytes && expected > max_bytes) return false;

    GhosttyString pixels;
    if (ghostty_kitty_graphics_image_get(image, GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_PIXELS,
                                         &pixels) != GHOSTTY_SUCCESS)
        return false;
    if (!pixels.ptr || pixels.len != expected) return false;

    uint8_t *copy = malloc(expected);
    if (!copy) return false;
    memcpy(copy, pixels.ptr, expected);

    out->width = width;
    out->height = height;
    out->format = (uint32_t)format;
    out->generation = generation;
    out->length = expected;
    out->pixels = copy;
    return true;
}
