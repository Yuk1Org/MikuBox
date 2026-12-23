# 03: Enforce path-traversal protection, bounded reads, and safe redirects on imports and backups

Type: task
Status: resolved
Blocked by: 01

## What to build

Close the backup path-traversal vulnerability and bound untrusted input sizes and redirects across import, subscription, and WebDAV paths:

- Backup restore must reject any entry whose path is empty, absolute, contains `..`, or resolves outside the restore directory by canonical path comparison.
- Backup import must stream-read with a hard byte cap instead of allocating the full stream into memory before checking size, and temporary banner/sound backup files created in cache must be deleted in `finally`.
- Subscription download, WebDAV download, and URI/file import must enforce bounded byte limits and fail explicitly with a clear error when exceeded.
- Subscription HTTP redirect loop must reject non-HTTP(S) `Location` targets (no `ClassCastException`) and refuse `https://` to `http://` protocol downgrades.

## Acceptance criteria

- [x] A crafted `.mikubackup` entry targeting an absolute path (or traversal/`..`/backslash/empty/canonical escape) writes zero files outside the restore root and rejects mixed archives before any MMKV restore.
- [x] A backup stream larger than the configured cap fails before reading unbounded bytes into heap.
- [x] Temporary cache files for banner/sound export/restore are cleaned up after both success and failure (verified with `openCount == 2`).
- [x] A local HTTP server serving a response exceeding the subscription size limit is rejected without saving partial/corrupt data (and WebDAV preserves pre-existing `destFile` without pre-deleting).
- [x] Redirecting to `file://...`, blank-host URLs (`http:///path`, `https://`), or downgrading `https://` → `http://` fails cleanly with an explicit error (no `ClassCastException`).

## Comments

- Spec review: PASS. Standards review: no Blockers; applied 3 quick hardenings in `cad4618` (removed `destFile.delete()` before `renameTo`, added non-blank host check, asserted `openCount == 2` in failure-cleanup test).
- Out-of-scope follow-up FYI: `MainActivity.readContentFromUri` and `ThemeShareManager.kt:166` still perform unbounded reads (note: `MainActivity.readContentFromUri` cap included in Ticket 09).

## Answer

Merged anonymously into `chore/setup-agent-skills` at `79f58e0` (commits `b1e04a1` + `cad4618`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 8s`, including `BackupAndImportSecurityTest` 17/17).
