#ifndef TERMUX_GHOSTTY_VT_INTERNAL_H
#define TERMUX_GHOSTTY_VT_INTERNAL_H

#include <ghostty/vt.h>

#include "ghostty_vt_bridge.h"

typedef struct {
    size_t used;
    size_t limit;
} VtAllocBudget;

typedef struct {
    GhosttyColorRgb foreground;
    GhosttyColorRgb background;
    GhosttyColorRgb cursor;
    GhosttyColorRgb palette[VT_PALETTE_SIZE];
    GhosttyCursorStyle cursor_style;
    bool cursor_visible;
    bool cursor_blinking;
    uint32_t flags;  // local presence bits
    size_t history_rows;
} VtEventProbe;

struct GhosttyVt {
    GhosttyTerminal terminal;
    GhosttyKeyEncoder key_encoder;
    GhosttyKeyEvent key_event;
    GhosttyRenderState render_state;
    GhosttyRenderStateImageIterator image_iterator;
    GhosttySizeReportSize size;
    VtAllocBudget budget;
    GhosttyAllocator allocator;
    uint8_t replies[VT_REPLY_LIMIT];
    size_t used;
    bool overflow;
    uint32_t events;
    int32_t scroll_counter;
    VtEventProbe probe;
    bool metadata_changed[2];
};

GhosttyKey vt_ghostty_key(uint8_t id);

#endif
