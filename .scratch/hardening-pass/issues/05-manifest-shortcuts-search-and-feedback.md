# 05: Fix QR shortcut crash, dead manifest entries, import feedback, settings search, and tile preferences

Type: task
Status: resolved
Blocked by: 01

## What to build

Eliminate dead/crashing navigation entries and misleading settings UI:

- Register `ScScannerActivity` in the manifest (non-exported, translucent, excluded from recents) so the "Scan QR code" app shortcut opens cleanly without crashing; remove the dead declaration for nonexistent `com.miku.ray.ui.ScannerActivity`.
- Deliver import result feedback reliably in `ScScannerActivity` and `UrlSchemeActivity` (via `Toast` or passing a result extra to `MainActivity`) instead of attaching a snackbar to an activity immediately destroyed by `finish()`, and switch `UrlSchemeActivity` off the unrelated logcat layout.
- Exclude hidden disabled settings (`on_demand`, all `on-demand.*` keys, and `pref_is_booted`) from Settings Search indexing so search never jumps to invisible rows, and remove stale "on-demand connection" / wrong `mihomo_on_demand_setup` copy.
- Immediately refresh `external-controller.address` and `external-controller.secret` preference summaries/values when `external-controller` is toggled on in Core Settings.
- Restore Quick Settings tile long-press (`QS_TILE_PREFERENCES`) cleanly via a small exported relay activity (keeping `MainActivity` non-exported) and clean up unreachable `MainActivity` dead intent-filter wiring.

## Acceptance criteria

- [x] Manifest resolves `ScScannerActivity` (non-exported) and no longer declares nonexistent `com.miku.ray.ui.ScannerActivity`.
- [x] `QS_TILE_PREFERENCES` resolves to exported `TilePreferencesActivity` relay (launching `SettingsActivity` with `FLAG_ACTIVITY_NEW_TASK` and validating `EXTRA_COMPONENT_NAME`) while keeping `MainActivity` non-exported in release manifests.
- [x] `ScScannerActivity` and `UrlSchemeActivity` resolve Activity-localized strings and display `applicationContext` `Toast` feedback that outlives `finish()`, `ScScannerActivity` imports on `Dispatchers.IO` with `try/catch`, and `UrlSchemeActivity` uses `R.layout.activity_none`.
- [x] Settings Search excludes `on_demand`, all 7 `on-demand.*` keys, and `pref_is_booted`, and `SearchConfiguration` preserves `bannedKeys` across `Bundle`/`Parcel` round-trips with zero NPE at `PreferenceParser.java:44`.
- [x] Toggling `external-controller` ON immediately refreshes address and secret preference UI (and clears `find-process-mode` `summaryProvider` before setting summary on API < 29).
- [x] `python3 tools/locale-coverage.py --ci` passes (`locale coverage OK`).

## Comments

- First review caught `SearchConfiguration.toBundle()`/`fromBundle()` dropping `bannedKeys` and `SearchIndexItem(Parcel)` nulling `searchConfiguration` (NPE on rotation/process death), `ScScannerActivity` main-thread import, `Toast` locale bypass on API < 33, `TilePreferencesActivity` recents/extra validation, and `AutomationPreferences` resource coupling. All 6 resolved in follow-up commit `a5279fb`.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `3a665d5` (commits `ec1a8a6` + `a5279fb`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge on top of Ticket 01's pruned suite: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 14s`, including `NavigationAndSearchTest` 7/7 with full `Parcel` round-trip test) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
Follow-up note: `MainActivity.handleIncomingFileIntent` remains dead for external `ACTION_VIEW` intents since `.mikubackup`/`.mikutheme` manifest filters were removed earlier.
