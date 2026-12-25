#ifndef TERMUX_GHOSTTY_VT_INTERNAL_H
#define TERMUX_GHOSTTY_VT_INTERNAL_H

#include <ghostty/vt.h>

#include "ghostty_vt_bridge.h"

typedef struct {
    size_t used;
    size_t limit;
} VtAllocBudget;

typedef struct {
    uint8_t id[VT_PROGRAM_STATUS_ID_LIMIT];
    uint8_t app[VT_PROGRAM_STATUS_APP_LIMIT];
    uint8_t title[VT_PROGRAM_STATUS_TITLE_LIMIT];
    uint8_t message[VT_PROGRAM_STATUS_MESSAGE_LIMIT];
    size_t id_length;
    size_t app_length;
    size_t title_length;
    size_t message_length;
    int32_t state;
    int32_t kind;
    int32_t progress;
    uint64_t updated;
} VtProgramStatusRecord;

typedef struct {
    int32_t kind;
    int32_t prompt_kind;
    bool has_exit_code;
    int32_t exit_code;
    uint8_t command[VT_SEMANTIC_PROMPT_TEXT_LIMIT];
    uint8_t error[VT_SEMANTIC_PROMPT_TEXT_LIMIT];
    size_t command_length;
    size_t error_length;
} VtSemanticPromptEvent;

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
    GhosttyMouseEncoder mouse_encoder;
    GhosttyMouseEvent mouse_event;
    GhosttyRenderState render_state;
    GhosttyRenderStateImageIterator image_iterator;
    GhosttySizeReportSize size;
    VtAllocBudget budget;
    GhosttyAllocator allocator;
    uint8_t replies[VT_REPLY_LIMIT];
    size_t used;
    bool overflow;
    uint8_t *stream_replies;
    size_t stream_head;
    size_t stream_used;
    bool stream_mode;
    bool stream_fatal;
    uint32_t events;
    int32_t scroll_counter;
    VtEventProbe probe;
    bool metadata_changed[2];
    size_t notification_count;
    struct {
        uint8_t title[VT_NOTIFICATION_TEXT_LIMIT];
        uint8_t body[VT_NOTIFICATION_TEXT_LIMIT];
        size_t title_length;
        size_t body_length;
    } notifications[VT_NOTIFICATION_MAX];
    bool notification_reset;
    size_t osc99_count;
    struct {
        uint8_t data[VT_NOTIFICATION_OSC99_MAX_BYTES];
        size_t length;
    } osc99[VT_NOTIFICATION_OSC99_MAX];
    uint8_t osc99_scan_state;
    uint8_t osc99_number[8];
    uint8_t osc99_number_length;
    bool osc99_capture_overflow;
    size_t osc99_capture_length;
    uint8_t osc99_capture[VT_NOTIFICATION_OSC99_MAX_BYTES];
    bool clipboard_reset;
    bool osc52_emitted;
    size_t clipboard_request_count;
    struct {
        uint8_t data[VT_CLIPBOARD_OSC52_MAX_BYTES];
        size_t length;
        bool bel;
    } clipboard_requests[VT_CLIPBOARD_OSC52_MAX];
    uint8_t osc52_scan_state;
    uint8_t osc52_number[2];
    uint8_t osc52_number_length;
    bool osc52_number_overflow;
    uint8_t osc52_selection[1];
    uint8_t osc52_selection_length;
    bool osc52_capture_overflow;
    size_t osc52_capture_length;
    uint8_t osc52_capture[VT_CLIPBOARD_OSC52_MAX_BYTES];
    bool clipboard_host_set;
    VtClipboardHost clipboard_host;
    uint8_t clipboard_read_text[VT_CLIPBOARD_TEXT_LIMIT];
    uint8_t clipboard_read_image[VT_CLIPBOARD_IMAGE_LIMIT];
    int32_t progress_state;
    int32_t progress_percent;
    bool progress_valid;
    bool render_held;
    bool color_scheme_valid;
    bool color_scheme_dark;
    bool resize_window_enabled;
    bool resize_window_applying;
    bool resize_request_valid;
    uint16_t resize_rows;
    uint16_t resize_columns;
    uint8_t terminfo_name[VT_TERMINFO_NAME_LIMIT];
    size_t terminfo_name_length;
    uint8_t xtversion[VT_XTVERSION_LIMIT];
    size_t xtversion_length;
    int32_t cursor_style;
    bool cursor_blink;
    size_t semantic_prompt_count;
    VtSemanticPromptEvent semantic_prompts[VT_SEMANTIC_PROMPT_MAX];
    bool semantic_prompt_reset;
    size_t program_status_count;
    uint64_t program_status_generation;
    uint64_t program_status_sequence;
    VtProgramStatusRecord program_status[VT_PROGRAM_STATUS_MAX];
};

GhosttyKey vt_ghostty_key(uint8_t id);

// Copies borrowed clipboard write entries into caller stack or malloc-owned
// storage. Rejects counts above VT_CLIPBOARD_WRITE_MAX_CONTENTS with
// UNSUPPORTED and size overflow/allocation failure with IO_ERROR.
VtClipboardResult vt_copy_clipboard_contents(const GhosttyClipboardContent *source,
                                             size_t count,
                                             VtClipboardContent *stack,
                                             size_t stack_capacity,
                                             VtClipboardContent **out);

#endif
