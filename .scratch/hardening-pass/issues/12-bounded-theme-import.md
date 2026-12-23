# 12: Enforce bounded stream read in ThemeShareManager.importFrom

Type: task
Status: claimed
Blocked by: none

## What to build

Eliminate the pre-allocation DoS in `ThemeShareManager.importFrom()` where the entire stream is read into memory via `readText()` before checking `MAX_THEME_FILE_BYTES`:

- Replace `input.bufferedReader(Charsets.UTF_8).readText()` with a bounded UTF-8 byte reader that stops at `MAX_THEME_FILE_BYTES + 1` bytes and returns `ImportResult.Error(...)` cleanly without allocating unbounded heap.
- Keep valid theme imports intact (including multi-byte UTF-8 characters split across read buffer boundaries).

## Acceptance criteria

- [ ] An input stream exceeding `MAX_THEME_FILE_BYTES` stops reading at `MAX_THEME_FILE_BYTES + 1` bytes and returns `ImportResult.Error` mentioning the size limit.
- [ ] A valid theme JSON (including multi-byte UTF-8 across buffer boundaries) imports cleanly without corruption.
- [ ] No unbounded `readText()` or `readBytes()` remains in `ThemeShareManager.importFrom()`.

## Comments
