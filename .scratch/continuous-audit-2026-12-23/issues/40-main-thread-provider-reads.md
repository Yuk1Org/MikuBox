# 40: Move provider queries and imported-file reads off the main thread

Type: task
Status: resolved
Blocked by: none

## What to build

`MainActivity` performs provider `openInputStream` and up to 16 MiB of file
reading synchronously in ActivityResult callbacks. Incoming `content://`
intents also query `DISPLAY_NAME` on the main thread before deciding whether to
show a backup/theme confirmation. `UiSettingsActivity` queries the provider for
a custom-font display name on the main thread before launching its IO copy. A
slow or blocked provider therefore freezes the UI and risks an ANR.

## Acceptance criteria

- [x] `MainActivity` import stream reads and incoming-intent metadata queries run on a background dispatcher.
- [x] `UiSettingsActivity` custom-font display-name queries run before the IO copy without touching the main thread.
- [x] User-visible error/success feedback still runs on the main thread and existing file-import tests remain green.
- [x] A test provider records that its `query` and `openInputStream` calls are not made on the main looper.

## Answer

- RED: `MainThreadProviderIoTest` recorded both provider `query` and
  `openInputStream` on the main thread (`/tmp/ticket-40-red2.log`).
- GREEN: `MainActivity` now performs file reads and `content://` incoming-intent
  metadata queries under `Dispatchers.IO`; `UiSettingsActivity` resolves the
  custom-font display name inside the IO block. Focused and related regression
  suites passed (`/tmp/ticket-40-green3.log`, `/tmp/ticket-40-regression3.log`).
- CI note: run `51398605365` passed all new and regression tests; its single
  failure was an existing Robolectric JPEG decode heap spike in
  `UiFeedbackAndWeatherTest` (`java.lang.OutOfMemoryError` inside
  `MemoryCacheImageInputStream`), unrelated to this change. A follow-up commit
  will reduce the remaining test memory pressure so CI is green.
