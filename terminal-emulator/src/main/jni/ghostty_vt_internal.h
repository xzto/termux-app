#ifndef TERMUX_GHOSTTY_VT_INTERNAL_H
#define TERMUX_GHOSTTY_VT_INTERNAL_H

#include <ghostty/vt.h>

#include "ghostty_vt_bridge.h"

typedef struct {
    size_t used;
    size_t limit;
} VtAllocBudget;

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
};

GhosttyKey vt_ghostty_key(uint8_t id);

#endif
