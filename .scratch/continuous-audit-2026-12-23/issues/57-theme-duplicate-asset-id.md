# 57: Reject duplicate asset IDs in ThemeShareManager.validateAssets

Type: task
Status: resolved
Blocked by: none

## What to build

`ThemeShareManager.validateAssets()` allows multiple entries with the same
asset `id` (for example, two `"homeBanner"` entries). `stageAssets()` stores
staged files in a map keyed by `id` (overwriting the earlier entry), while
`commitStagedAssets()` iterates over the full `assets` list — installing the
second asset's bytes twice and leaving the first installed file orphaned on
disk.

Reject duplicate known asset IDs in `validateAssets()` before staging or
mutating settings.

## Acceptance criteria

- [x] Importing a `.mikutheme` with duplicate known asset IDs returns `ImportResult.Error`.
- [x] Existing banner/sound/font assets and settings remain untouched when a duplicate-ID theme is rejected.
- [x] `BoundedThemeImportTest` passes.

## Answer

- RED: `BoundedThemeImportTest.duplicateAssetIdsAreRejectedWithoutMutatingExistingAssets`
  succeeded with `Success(importedAssetCount=2)` instead of rejecting duplicate IDs.
- GREEN: Added duplicate-ID rejection in `ThemeShareManager.validateAssets()`
  using a `HashSet<String>`. `BoundedThemeImportTest` and
  `ManagedAssetDeletionTest` passed.
