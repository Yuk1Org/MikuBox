# 71: Delete partial sound file when AlertSettingsActivity copyBounded fails

Type: bug
Status: resolved
Blocked by: none

## What to build

`AlertSettingsActivity.AlertSettingsFragment.saveCustomSound()` opens
`destination.outputStream()` directly and runs `ManagedAssetFiles.copyBounded()`
without deleting `destination` if the copy fails or hits the size cap. Only
the subsequent `MediaPlayer.prepare()` block deletes `destination`. As a
result, an oversized or failed sound import leaves a partial file orphaned in
`filesDir/sounds`.

Previously, `BoundedAssetImportTest.oversizedSoundPreservesExistingSoundAndPreference`
masked this because `waitUntil` silently timed out after 3 s without failing
or idling `Looper.getMainLooper()`.

Wrap the entire write-and-validate lifecycle of `destination` in one cleanup
scope (write to a staged temp file or delete `destination` on any failure) so
no orphaned file survives when copy or validation fails.

## Acceptance criteria

- [x] `AlertSettingsActivity.saveCustomSound()` leaves only the previous sound file in `filesDir/sounds` when `copyBounded()` rejects an oversized sound.
- [x] `BoundedAssetImportTest.oversizedSoundPreservesExistingSoundAndPreference` idles the main looper, fails on timeout, and verifies exact directory contents and error toast.
- [x] `BoundedAssetImportTest` passes.

## Answer

- RED: `BoundedAssetImportTest.oversizedSoundPreservesExistingSoundAndPreference`
  (after idling `Looper.getMainLooper()`, waiting for the custom toast view, and
  making `waitUntil` fail on timeout) failed with:
  `expected:<[connect_sound_old.m4a]> but was:<[connect_sound_1798084260911.m4a, connect_sound_old.m4a]>`.
- GREEN: Staged the import to a hidden temp file preserving the extension,
  validated via `MediaPlayer.prepare()`, atomically renamed to `destination`,
  and deleted both `staged` and `destination` on any failure in
  `AlertSettingsActivity.AlertSettingsFragment.saveCustomSound()`.
  `BoundedAssetImportTest` passed.
