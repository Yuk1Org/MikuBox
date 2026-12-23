# 05: Fix QR shortcut crash, dead manifest entries, import feedback, settings search, and tile preferences

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Eliminate dead/crashing navigation entries and misleading settings UI:

- Register `ScScannerActivity` in the manifest (non-exported, translucent, excluded from recents) so the "Scan QR code" app shortcut opens cleanly without crashing; remove the dead declaration for nonexistent `com.miku.ray.ui.ScannerActivity`.
- Deliver import result feedback reliably in `ScScannerActivity` and `UrlSchemeActivity` (via `Toast` or passing a result extra to `MainActivity`) instead of attaching a snackbar to an activity immediately destroyed by `finish()`, and switch `UrlSchemeActivity` off the unrelated logcat layout.
- Exclude hidden disabled settings (`on_demand`, all `on-demand.*` keys, and `pref_is_booted`) from Settings Search indexing so search never jumps to invisible rows, and remove stale "on-demand connection" / wrong `mihomo_on_demand_setup` copy.
- Immediately refresh `external-controller.address` and `external-controller.secret` preference summaries/values when `external-controller` is toggled on in Core Settings.
- Restore Quick Settings tile long-press (`QS_TILE_PREFERENCES`) cleanly via a small exported relay activity (keeping `MainActivity` non-exported) and clean up unreachable `MainActivity` dead intent-filter wiring.

## Acceptance criteria

- [ ] Manifest resolves `ScScannerActivity` (non-exported) and no longer declares nonexistent `com.miku.ray.ui.ScannerActivity`.
- [ ] `QS_TILE_PREFERENCES` resolves to an exported relay activity that opens app settings without exporting `MainActivity`.
- [ ] `ScScannerActivity` and `UrlSchemeActivity` display import outcome feedback that outlives `finish()`, and `UrlSchemeActivity` no longer inflates the logcat binding.
- [ ] Settings Search excludes `on_demand`, all `on-demand.*` keys, and `pref_is_booted`.
- [ ] Toggling `external-controller` ON immediately reflects the newly generated address and secret in the preference UI.
- [ ] `python3 tools/locale-coverage.py --ci` passes.

## Comments
