# 39: Bound provider-backed asset imports before writing to app storage

Type: task
Status: open
Blocked by: none

## What to build

Banner, theme-banner, sound, custom-character, and custom-font imports copy an
untrusted provider stream directly into app storage with `copyTo` and no byte
cap. A provider can make the app persist an arbitrarily large file before any
format validation runs.

## Acceptance criteria

- [ ] Oversized banner/theme-banner/custom-character imports fail without leaving temp or target files.
- [ ] Oversized sound and custom-font imports preserve the previous managed asset and preferences.
- [ ] Reads stop at the configured cap plus one byte, and existing valid imports remain green.
