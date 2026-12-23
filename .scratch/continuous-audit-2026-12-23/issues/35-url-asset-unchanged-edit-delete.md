# 35: Preserve downloaded URL assets on unchanged or failed edits

Type: task
Status: resolved
Blocked by: none

## What to build

`UserAssetUrlActivity.saveServer()` unconditionally deletes the existing
downloaded file for an edited URL asset before writing the updated metadata.
Saving an already-downloaded asset without changing its name therefore removes
the file while leaving metadata pointing to the same name. A metadata write
failure also deletes the old file before reporting nothing.

Write metadata first and report failure without finishing the editor or
deleting any file. Only delete the previous managed file when the metadata
write succeeds and the remark actually changes.

## Acceptance criteria

- [x] Saving an unchanged URL asset keeps its downloaded file.
- [x] Renaming an edited URL asset removes the old downloaded file after metadata succeeds.
- [x] A failed metadata write returns failure, keeps the editor open, and preserves the old file and metadata.
- [x] Existing unsafe-name and delete-safety protections remain green.

## Answer

- RED: `GeoAssetsTest.editingUrlAssetWithoutChangesPreservesDownloadedFile`
  failed with `Unchanged edit must not delete the downloaded asset file`
  (`/tmp/ticket-35-red1.log`).
- GREEN: unchanged-edit, rename, and failed-write tests passed after
  `MmkvManager.encodeAsset()` returned the real write result and
  `UserAssetUrlActivity.saveServer()` reordered metadata persistence before
  conditional old-file cleanup (`/tmp/ticket-35-green2.log`).
