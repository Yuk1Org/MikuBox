# 03: Enforce path-traversal protection, bounded reads, and safe redirects on imports and backups

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Close the backup path-traversal vulnerability and bound untrusted input sizes and redirects across import, subscription, and WebDAV paths:

- Backup restore must reject any entry whose path is empty, absolute, contains `..`, or resolves outside the restore directory by canonical path comparison.
- Backup import must stream-read with a hard byte cap instead of allocating the full stream into memory before checking size, and temporary banner/sound backup files created in cache must be deleted in `finally`.
- Subscription download, WebDAV download, and URI/file import must enforce bounded byte limits and fail explicitly with a clear error when exceeded.
- Subscription HTTP redirect loop must reject non-HTTP(S) `Location` targets (no `ClassCastException`) and refuse `https://` to `http://` protocol downgrades.

## Acceptance criteria

- [ ] A crafted `.mikubackup` entry targeting an absolute path (e.g. `/tmp/escape` or app data path) writes zero files outside the restore root.
- [ ] A backup stream larger than the configured cap fails before reading unbounded bytes into heap.
- [ ] Temporary cache files for banner/sound restore are cleaned up after both success and failure.
- [ ] A local HTTP server serving a response exceeding the subscription size limit is rejected without saving partial/corrupt data.
- [ ] Redirecting to `file://...` or downgrading `https://` → `http://` fails cleanly with an explicit error (no `ClassCastException`).

## Comments
