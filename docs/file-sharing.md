# File sharing

Termux exposes two Android share targets backed by `FileReceiverActivity`:

- **FileShareReceiverActivity** ("Save file in ~/downloads/") saves a single
  shared file and shows the existing name/action dialog. For multiple shared
  files it saves the whole batch into a new subdirectory under `~/downloads/`
  and offers **Open directory** or **Copy paths**.
- **FileShareCopyPathReceiverActivity** ("Save and copy Termux path") saves the
  shared file(s) and copies the resulting path(s) to the Android clipboard, with
  a toast.

Both targets accept `ACTION_SEND` and `ACTION_SEND_MULTIPLE` for the supported
MIME types (`application/*`, `audio/*`, `image/*`, `message/*`, `multipart/*`,
`text/*`, `video/*`). URI lists are read from `EXTRA_STREAM` (`Uri`,
`ArrayList<Uri>`, or `Parcelable[]`) and/or the intent `ClipData`, deduplicated
in order. `ACTION_SEND_MULTIPLE` and any share with more than one URI use
multi-file mode.

## Multi-file behavior

- Files are saved into a fresh directory under `~/downloads/` (the app-private
  `files/home/downloads` directory). The directory base name comes from
  `EXTRA_TITLE`, then `EXTRA_SUBJECT`, sanitized to a leaf name and falling back
  to `shared-files`. Collisions use `-1`, `-2`, ... with atomic `mkdir()`.
- File names come from the content provider's `OpenableColumns.DISPLAY_NAME` (or
  the `file://` basename), then are sanitized to a leaf name and capped at 200
  characters; invalid names fall back to `shared-file`. Duplicate names in the
  same batch get `-1`, `-2`, ... before the extension.
- Limits: at most 100 files per share, 512 MiB per file, and 1 GiB total. On any
  failure (open/read/size/rename), temporary files and the new subdirectory are
  deleted and an error dialog is shown so no partial batch is left behind.
- The normal receiver's multi-file dialog has **Open directory** (opens the
  saved subdirectory in Termux) and **Copy paths** (same clipboard format as the
  copy-path alias).
- The copy-path alias in multi-file mode copies a space-separated list of
  shell-quoted absolute paths, for example
  `'/data/data/com.termux/files/home/downloads/batch/a.txt' '/data/data/com.termux/files/home/downloads/batch/it'\''s b.txt'`.
  Each path is wrapped in single quotes with embedded `'` escaped as `'\''`, so
  pasting into a shell yields the exact paths. Single-file shares keep the
  existing raw absolute path behavior. Copy-path shares always save the shared
  file contents into `~/downloads` and copy the saved path(s).
- Multi-file shares do not invoke `termux-file-editor` (the editor program takes
  one file argument).

## Verification status

- JVM/Robolectric (`:app:testDebugUnitTest`, `FileReceiverActivityTest`):
  SEND_MULTIPLE manifest targets, EXTRA_STREAM and ClipData URI
  parsing/deduplication, directory and filename sanitization/collisions, unique
  directory creation, shell-quoted path-list formatting, multi-file save and
  copy-path/dialog flows, count limit, size-limit rejection with temporary-file
  cleanup, and cleanup of a partially written batch on read failure.
- x86_64 API 33 lab (fresh disposable guest, debug APK from this branch): sent an
  `ACTION_SEND_MULTIPLE` share with two content-provider URIs in `EXTRA_STREAM`
  (and the same URIs in `ClipData`) with title `lab batch` to
  `FileShareCopyPathReceiverActivity` via an explicit component. Confirmed
  `~/downloads/lab batch/first.txt` and
  `~/downloads/lab batch/it's second file.txt` were saved with expected contents,
  and the clipboard contained
  `'/data/data/com.termux/files/home/downloads/lab batch/first.txt' '/data/data/com.termux/files/home/downloads/lab batch/it'\''s second file.txt'`.
  A second send created `~/downloads/lab batch-1/` without overwriting the first
  batch. The normal alias multi-file dialog and error/failure paths were not
  exercised on the lab (JVM/Robolectric only). ARM64 runtime is unverified.
