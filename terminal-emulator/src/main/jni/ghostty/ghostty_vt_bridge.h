#ifndef TERMUX_GHOSTTY_VT_BRIDGE_H
#define TERMUX_GHOSTTY_VT_BRIDGE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define VT_REPLY_LIMIT 4096

// Chunked feed keeps each parser call bounded and reserves reply space before
// consuming input that can generate replies. The reserve covers the worst-case
// encoded Kitty read reply: one 1 MiB image plus three 64 KiB text aliases with
// maximal id/location/MIME metadata (up to four requested types, ~1.94 MiB),
// leaving the previous 128 KiB backlog headroom.
#define VT_FEED_CHUNK_LIMIT 4096u
#define VT_STREAM_REPLY_LIMIT (2048u * 1024u)
#define VT_STREAM_REPLY_RESERVE ((2048u - 128u) * 1024u)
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

// Cursor styles match TerminalConstants.CURSOR_STYLE_*.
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

// Bounded OSC 9/777 notification queue; oversize fields are truncated
// (possibly mid-UTF-8) and notifications beyond the queue capacity are dropped.
#define VT_NOTIFICATION_MAX 4u
#define VT_NOTIFICATION_TEXT_LIMIT 1024u
// OSC 133 shell integration events are queued in order and capped per session;
// command/error text is capped at the pinned parser's OSC payload limit.
#define VT_SEMANTIC_PROMPT_MAX 16u
#define VT_SEMANTIC_PROMPT_TEXT_LIMIT 2048u
// OSC 7501 program status keeps at most 256 records (the specification maximum)
// with the specification's per-field byte limits.
#define VT_PROGRAM_STATUS_MAX 256u
#define VT_PROGRAM_STATUS_ID_LIMIT 128u
#define VT_PROGRAM_STATUS_APP_LIMIT 32u
#define VT_PROGRAM_STATUS_TITLE_LIMIT 192u
#define VT_PROGRAM_STATUS_MESSAGE_LIMIT 2048u
#define VT_TERMINFO_NAME_LIMIT 128u
#define VT_XTVERSION_LIMIT 128u
// Bounded raw OSC 99 capture from the parser input boundary. Each queued
// sequence includes the leading "99;" and fits the Java parser's 256-byte
// metadata plus 4096-byte encoded payload limits.
#define VT_NOTIFICATION_OSC99_MAX 4u
#define VT_NOTIFICATION_OSC99_MAX_BYTES 4356u
// Bounded raw OSC 52 capture from the parser input boundary. Only the default
// `c` selection is captured; each entry fits the Java parser's selection
// overhead plus 87384-byte encoded payload cap.
#define VT_CLIPBOARD_OSC52_MAX 4u
#define VT_CLIPBOARD_OSC52_MAX_BYTES 87389u
// Kitty OSC 5522 write transactions are capped well below upstream's 64 MiB default.
#define VT_CLIPBOARD_WRITE_MAX_BYTES 65536u
#define VT_CLIPBOARD_WRITE_MAX_CONTENTS 128u
#define VT_CLIPBOARD_TEXT_LIMIT 65536u
#define VT_CLIPBOARD_IMAGE_LIMIT (1024u * 1024u)
#define VT_PASTE_TEXT_LIMIT 65536u
#define VT_MODE_KITTY_PASTE_EVENTS 5522u
#define VT_FOCUS_OUTPUT_LIMIT 8u
#define VT_COLOR_SCHEME_OUTPUT_LIMIT 16u
#define VT_MOUSE_OUTPUT_LIMIT 128u
// OSC 22 shapes use the pinned GhosttyMouseShape values; unknown values map to default.
#define VT_MOUSE_SHAPE_DEFAULT 0
#define VT_MOUSE_SHAPE_MAX 33
#define VT_MOUSE_SHIFT_CAPTURE_UNSET 0
#define VT_MOUSE_SHIFT_CAPTURE_FALSE 1
#define VT_MOUSE_SHIFT_CAPTURE_TRUE 2
#define VT_MODE_FOCUS_EVENT 1004u
#define VT_MODE_SYNCHRONIZED_OUTPUT 2026u
#define VT_MODE_REPORT_COLOR_SCHEME 2031u
#define VT_MODE_IN_BAND_SIZE_REPORTS 2048u

// Clipboard decisions made synchronously by the embedder. The native parser
// only forwards decoded requests; host callbacks must copy any data they want
// to retain because request buffers are borrowed for the call only.
typedef enum {
    VT_CLIPBOARD_LOCATION_STANDARD = 0,
    VT_CLIPBOARD_LOCATION_SELECTION = 1,
    VT_CLIPBOARD_LOCATION_PRIMARY = 2,
} VtClipboardLocation;

typedef enum {
    VT_CLIPBOARD_RESULT_SUCCESS = 0,
    VT_CLIPBOARD_RESULT_DENIED = 1,
    VT_CLIPBOARD_RESULT_UNSUPPORTED = 2,
    VT_CLIPBOARD_RESULT_BUSY = 3,
    VT_CLIPBOARD_RESULT_INVALID_DATA = 4,
    VT_CLIPBOARD_RESULT_IO_ERROR = 5,
} VtClipboardResult;

typedef struct {
    const uint8_t *mime;
    size_t mime_length;
    const uint8_t *data;
    size_t data_length;
} VtClipboardContent;

typedef struct {
    void *userdata;
    void (*free_userdata)(void *userdata);
    // Synchronous read decision. On success fill text_out/text_length and
    // image_out/image_length (raw PNG), plus separate text/image availability
    // and remember flags. Lengths may be zero for list-only replies.
    VtClipboardResult (*read)(void *userdata, VtClipboardLocation location,
                              const char *const *mimes, const size_t *mime_lengths,
                              size_t mimes_len, bool list, const char *name,
                              size_t name_length, bool granted, bool can_remember,
                              uint8_t *text_out, size_t text_capacity,
                              size_t *text_length, bool *text_available,
                              uint8_t *image_out, size_t image_capacity,
                              size_t *image_length, bool *image_available,
                              bool *remember);
    // Synchronous write decision. contents_len == 0 clears the destination.
    VtClipboardResult (*write)(void *userdata, VtClipboardLocation location,
                               const VtClipboardContent *contents, size_t contents_len,
                               const char *name, size_t name_length, bool granted,
                               bool can_remember, bool *remember);
} VtClipboardHost;

// One serialized owner. No callback crosses into Java or writes to a PTY.
typedef struct GhosttyVt GhosttyVt;

// Installs synchronous clipboard/read-write policy handlers and enables Kitty
// mode 5522 paste events. Passing NULL clears the handlers. On both success and
// failure the previous and new host userdata are released via free_userdata
// exactly once before returning; callers must not free userdata after a call.
bool vt_set_clipboard_host(GhosttyVt *vt, const VtClipboardHost *host);
// Paste text as the user clipboard action. Returns 0 pasted/nothing, 2 unsafe
// rejected when allow_unsafe is false, or -1 invalid/io error. The Android JNI
// path passes allow_unsafe=true (legacy policy); the bridge pre-sanitizes
// unsafe bytes before libghostty-vt applies mode 5522 events or mode 2004 framing.
int vt_paste_text(GhosttyVt *vt, const uint8_t *text, size_t len, bool allow_unsafe,
                  bool *pasted);
// Paste a raw bounded PNG as the user clipboard action. Emits a mode 5522
// paste event listing image/png with no data on the stream until the program's
// follow-up granted read; writes nothing when mode 5522 is disabled. Returns
// 0 on success/nothing, or -1 invalid/oversize/io error with no write.
int vt_paste_image(GhosttyVt *vt, const uint8_t *image, size_t len, bool *pasted);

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

size_t vt_notification_count(const GhosttyVt *vt);
// Caller frees both NUL-terminated copies, including for empty strings.
bool vt_copy_notification(const GhosttyVt *vt, size_t index,
                          uint8_t **title, size_t *title_length,
                          uint8_t **body, size_t *body_length);
void vt_clear_notifications(GhosttyVt *vt);

size_t vt_osc99_notification_count(const GhosttyVt *vt);
// Caller frees the NUL-terminated copy, including for empty content.
bool vt_copy_osc99_notification(const GhosttyVt *vt, size_t index,
                                uint8_t **content, size_t *content_length);
void vt_clear_osc99_notifications(GhosttyVt *vt);
// True once after an in-stream RIS cleared notifications or partial OSC 99 state.
bool vt_take_notification_reset(GhosttyVt *vt);

size_t vt_clipboard_request_count(const GhosttyVt *vt);
// Caller frees the NUL-terminated copy, including for empty content. *bel is
// true for BEL-terminated requests and false for ST-terminated requests.
bool vt_copy_clipboard_request(const GhosttyVt *vt, size_t index,
                               uint8_t **content, size_t *content_length, bool *bel);
bool vt_clipboard_request_bel(const GhosttyVt *vt, size_t index, bool *bel);
void vt_clear_clipboard_requests(GhosttyVt *vt);
// True once after an in-stream RIS cleared queued or partial OSC 52 state.
bool vt_take_clipboard_reset(GhosttyVt *vt);

// Latest OSC 9;4 progress report; remove, RIS and explicit reset leave valid false.
bool vt_get_progress(const GhosttyVt *vt, int32_t *state, int32_t *percent, bool *valid);

// OSC 133 semantic prompt events, matching GhosttySemanticPromptKind and
// GhosttySemanticPromptPromptKind. A reset clears queued events and sets the
// reset flag once; explicit reset leaves it to the host reset path.
typedef enum {
    VT_SEMANTIC_PROMPT_PROMPT_START = 1,
    VT_SEMANTIC_PROMPT_INPUT_START = 2,
    VT_SEMANTIC_PROMPT_OUTPUT_START = 3,
    VT_SEMANTIC_PROMPT_COMMAND_END = 4,
} VtSemanticPromptKind;

typedef enum {
    VT_SEMANTIC_PROMPT_PROMPT_PRIMARY = 0,
    VT_SEMANTIC_PROMPT_PROMPT_RIGHT = 1,
    VT_SEMANTIC_PROMPT_PROMPT_CONTINUATION = 2,
    VT_SEMANTIC_PROMPT_PROMPT_SECONDARY = 3,
} VtSemanticPromptPromptKind;

size_t vt_semantic_prompt_count(const GhosttyVt *vt);
// Caller frees command and error (NUL-terminated copies, possibly empty).
bool vt_copy_semantic_prompt(const GhosttyVt *vt, size_t index,
                             int32_t *kind, int32_t *prompt_kind,
                             bool *has_exit_code, int32_t *exit_code,
                             uint8_t **command, size_t *command_length,
                             uint8_t **error, size_t *error_length);
void vt_clear_semantic_prompts(GhosttyVt *vt);
// True once after an in-stream RIS cleared queued or pending prompt state.
bool vt_take_semantic_prompt_reset(GhosttyVt *vt);

// OSC 7501 program status records, matching GhosttyProgramStatusState and
// GhosttyProgramStatusKind. Records are bounded to VT_PROGRAM_STATUS_MAX and
// evict the least recently updated record when a new id would exceed it.
typedef struct {
    int32_t state;
    int32_t kind;
    int32_t progress;
    uint8_t *id;
    uint8_t *app;
    uint8_t *title;
    uint8_t *message;
    size_t id_length;
    size_t app_length;
    size_t title_length;
    size_t message_length;
} VtProgramStatusCopy;

// Increments whenever a report, clear, RIS, reset or prompt cleanup changes records.
uint64_t vt_program_status_generation(const GhosttyVt *vt);
size_t vt_program_status_count(const GhosttyVt *vt);
// Caller frees the copied fields with vt_free_program_status_copy. app is the
// nearest ancestor's app when the record itself did not send one.
bool vt_copy_program_status(const GhosttyVt *vt, size_t index, VtProgramStatusCopy *out);
void vt_free_program_status_copy(VtProgramStatusCopy *copy);
// Caller frees the snapshot. Big-endian u32 count, then per record: state,
// kind, progress, id_len, app_len, title_len, message_len and UTF-8 bytes.
uint8_t *vt_copy_program_status_snapshot(const GhosttyVt *vt, size_t *length);

// Configures the XTGETTCAP TN reply name; NULL or zero length clears it.
// Names longer than VT_TERMINFO_NAME_LIMIT are rejected.
bool vt_set_terminfo_name(GhosttyVt *vt, const uint8_t *name, size_t len);
// Configures the XTVERSION identity reply (printable ASCII, bounded). Empty or
// NULL keeps the fixed "Termux" identity.
bool vt_set_xtversion(GhosttyVt *vt, const uint8_t *identity, size_t len);
// Configures DECSCUSR default cursor style (VT_CURSOR_STYLE_*) and blink.
bool vt_set_cursor_defaults(GhosttyVt *vt, int32_t style, bool blink);
bool vt_render_held(const GhosttyVt *vt);
// Query a DEC private mode value (focus 1004, sync 2026, color scheme 2031, size 2048).
bool vt_mode(const GhosttyVt *vt, uint16_t mode, bool *out);

// Host color scheme answers CSI ? 996 n while valid; unsolicited reports are
// only encoded while mode 2031 is enabled.
bool vt_set_color_scheme(GhosttyVt *vt, bool valid, bool dark);
// False when mode 1004 is disabled. Output is CSI I/O.
bool vt_encode_focus(const GhosttyVt *vt, bool gained,
                     uint8_t out[VT_FOCUS_OUTPUT_LIMIT], size_t *length);
// False when mode 2031 is disabled or no scheme is set. Output is CSI ? 997;1/2 n.
bool vt_encode_color_scheme(const GhosttyVt *vt,
                            uint8_t out[VT_COLOR_SCHEME_OUTPUT_LIMIT], size_t *length);

// Window resize requests are ignored until explicitly enabled.
bool vt_set_resize_window_enabled(GhosttyVt *vt, bool enabled);
// Takes the latest effective grid {rows, columns} applied by the native
// callback for the host PTY/transport resize, or false when none is pending.
bool vt_take_resize_request(GhosttyVt *vt, int32_t *rows, int32_t *columns);

// Caller frees the copied URI (including empty). Coordinates are in the
// visible viewport. Returns NULL for invalid arguments/bounds, URI read
// failure, or a URI longer than VT_HYPERLINK_LIMIT. A valid cell without a
// hyperlink returns a zero-length copy.
uint8_t *vt_copy_hyperlink(GhosttyVt *vt, int x, int y, size_t *length);

// Feed/resize overflow discards the whole pending batch after mutation;
// never replay it. Drain after create and each mutation, including reset.
// With a clipboard host installed vt_feed uses the bounded stream reply queue
// and returns false without consuming input when its reserve is already used.
bool vt_feed(GhosttyVt *vt, const uint8_t *bytes, size_t len);
size_t vt_reply_count(const GhosttyVt *vt);
// Drains at most VT_REPLY_LIMIT bytes; in stream mode call in a loop until zero.
size_t vt_drain(GhosttyVt *vt, uint8_t out[VT_REPLY_LIMIT]);

typedef enum {
    VT_FEED_STATUS_OK = 0,
    VT_FEED_STATUS_PAUSED = 1,
    VT_FEED_STATUS_FATAL = 2,
} VtFeedStatus;

// Feed at most len bytes, stopping at a control-string boundary or before the
// reply queue drops below its reserve. *consumed bytes were consumed in order
// and must not be replayed; retry from *consumed after draining replies.
// FATAL is after consumption: discard the session, never retry.
VtFeedStatus vt_feed_chunked(GhosttyVt *vt, const uint8_t *bytes, size_t len,
                             size_t *consumed);
size_t vt_stream_reply_count(const GhosttyVt *vt);
size_t vt_stream_drain(GhosttyVt *vt, uint8_t *out, size_t max_len);

// Caller frees the frame. Header: cols, rows, cursor x, y, visible.
// Row-major cells: absolute UTF-32 word offset, length, width, flags, fg, bg.
// Colors: -1 default, 0x01000000 | palette index, or 24-bit RGB.
// The UTF-32 payload follows the last cell.
int32_t *vt_snapshot(GhosttyVt *vt, size_t *word_count);

// Bounded viewport state, rows and color surfaces. All functions return false
// or NULL without partial output on invalid arguments or limits.
bool vt_get_state(GhosttyVt *vt, VtState *out);
// Current OSC 22 pointer shape (VT_MOUSE_SHAPE_*) and XTSHIFTESCAPE state
// (VT_MOUSE_SHIFT_CAPTURE_*). Invalid or missing shape state reports default.
bool vt_get_mouse_state(const GhosttyVt *vt, int32_t *pointer_shape, int32_t *shift_capture);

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

// Mouse action and button values match the pinned Ghostty C enums.
typedef enum {
    VT_MOUSE_ACTION_PRESS = 0,
    VT_MOUSE_ACTION_RELEASE = 1,
    VT_MOUSE_ACTION_MOTION = 2,
} VtMouseAction;

typedef enum {
    VT_MOUSE_BUTTON_UNKNOWN = 0,
    VT_MOUSE_BUTTON_LEFT = 1,
    VT_MOUSE_BUTTON_RIGHT = 2,
    VT_MOUSE_BUTTON_MIDDLE = 3,
    VT_MOUSE_BUTTON_FOUR = 4,
    VT_MOUSE_BUTTON_FIVE = 5,
    VT_MOUSE_BUTTON_SIX = 6,
    VT_MOUSE_BUTTON_SEVEN = 7,
    VT_MOUSE_BUTTON_EIGHT = 8,
    VT_MOUSE_BUTTON_NINE = 9,
    VT_MOUSE_BUTTON_TEN = 10,
    VT_MOUSE_BUTTON_ELEVEN = 11,
} VtMouseButton;

typedef struct {
    int32_t action;
    int32_t button;
    int32_t mods;    // Ghostty modifier layout: shift 1, ctrl 2, alt 4, super 8, locks 16/32, sides 64..512.
    int32_t column;  // One-based; clamped to the active grid before encoding.
    int32_t row;
} VtMouseInput;

// 0 = bytes or no output, -1 = encoder unavailable, -2 = invalid input/oversize.
// Reports only while the terminal's effective mouse tracking mode is active;
// *length is 0 otherwise. Same-cell motion is deduplicated except for SGR-Pixels.
int vt_encode_mouse(GhosttyVt *vt, const VtMouseInput *in,
                    uint8_t out[VT_MOUSE_OUTPUT_LIMIT], size_t *length);

#endif
