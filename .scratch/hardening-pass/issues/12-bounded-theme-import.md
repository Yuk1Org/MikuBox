# 12: Enforce bounded stream read in ThemeShareManager.importFrom

Type: task
Status: resolved
Blocked by: none

## What to build

Eliminate the pre-allocation DoS in `ThemeShareManager.importFrom()` where the entire stream is read into memory via `readText()` before checking `MAX_THEME_FILE_BYTES`:

- Replace `input.bufferedReader(Charsets.UTF_8).readText()` with a bounded UTF-8 byte reader that stops at `MAX_THEME_FILE_BYTES + 1` bytes and returns `ImportResult.Error(...)` cleanly without allocating unbounded heap.
- Keep valid theme imports intact (including multi-byte UTF-8 characters split across read buffer boundaries).

## Acceptance criteria

- [x] An input stream exceeding `MAX_THEME_FILE_BYTES` stops reading at `MAX_THEME_FILE_BYTES + 1` bytes and returns `ImportResult.Error` mentioning the size limit.
- [x] A valid theme JSON (including multi-byte UTF-8 across buffer boundaries) imports cleanly without corruption.
- [x] No unbounded `readText()` or `readBytes()` remains in `ThemeShareManager.importFrom()`.

## Comments
- Two-axis review: Spec passed. Standards flagged the ~110-line duplicated `BoundedThemeShadowMmkv` shadow and mirrored 50 MiB constant; in `ef73717` the test now reuses `UiFeedbackShadowMmkv` and references public `ThemeShareManager.MAX_THEME_FILE_BYTES`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `5d9391a` (commit `0ac8ff3`, review fix-up `ef73717`, both `Yuk1Org <admin@yuk1.org>`). Verified green after merge: `./gradlew :app:testDebugUnitTest :app:testMihomoBridge --console=plain` (`BUILD SUCCESSFUL`, 152/152 tests including `BoundedThemeImportTest` 2/2), `./gradlew :app:lintDebug :app:assembleDebug --console=plain` (`BUILD SUCCESSFUL`), and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
