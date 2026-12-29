# Ticket 01: Redesign QR Export as a `uwu_*` BottomSheet

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 1

## Scope
Files owned:
- `mikuray-ui/src/main/res/layout/item_qrcode.xml` (update or replace — keep clean if still referenced anywhere; check callers first)
- `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_qr_export.xml` (new)
- `app/src/main/java/com/miku/ray/ui/bottomsheet/QrCodeExportBottomSheet.kt` (new, extends `BaseBottomSheetFragment`)
- `app/src/main/java/com/miku/ray/util/QrCodeExportDialog.kt` (keep public facade `showForResult`, `show`, `suggestedFileName`, `writeShareFile`, `writeToUri`, `handleSaveResult` compatible for `MainActivity` and `SubSettingActivity`)
- `app/src/main/java/com/miku/ray/util/QRCodeDecoder.kt` (default quiet zone `MARGIN = 4`)
- `app/src/test/java/com/mikubox/mihomo/QrCodeExportTest.kt`
- `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_share_config.xml` (optional minor `layout_height="wrap_content"` fix only if safe)

Do NOT touch `strings.xml` in Wave 1 (reuse existing `title_qr_code`, `qr_code_description`, `qr_save_image`, `qr_share_image`, `share_configuration`, `share_qrcode`, `toast_failure`, etc. — check available strings before adding anything).

## Requirements
1. Replace the ugly `AlertDialog` + fixed `336dp` `fitXY` raw `ImageView` with `QrCodeExportBottomSheet` extending `BaseBottomSheetFragment`, matching `uwu_bottom_sheet_share_config.xml` visual language:
   - Root `?attr/colorBg`, id `bottom_sheet`, `NestedScrollView` so narrow (`320dp`) and landscape windows scroll cleanly without clipping.
   - `UwuHeaderIconView` (`rmx_qr_code_line`) + bold `colorPrimary` title (`@string/title_qr_code`).
   - Rounded `28dp` tonal `colorCard` container displaying:
     - Visible config/profile `name` (ellipsized cleanly if very long, max 2 lines, centered).
     - Dedicated **white (`#FFFFFFFF`) rounded quiet-zone frame** (padded e.g. `16dp`) around `iv_qcode` so QR modules stay sharp and scannable on light, dark, and AMOLED themes.
     - Responsive `iv_qcode` (`scaleType="fitCenter"`, `adjustViewBounds="true"`, square sizing capped so it fits comfortably inside `320dp` portrait AND never overwhelms landscape — e.g., max width `260dp`–`280dp` or constraint `dimensionRatio="1:1"` with `maxWidth`/`maxHeight`).
   - Clean Save PNG (`qr_save_image`) and Share Image (`qr_share_image`) grouped action cards (`ShapeAppearance.App.CardView.Top` / `Bottom`, matching `uwu_bottom_sheet_share_config.xml` rows, `minHeight` >= `60dp` / `48dp`), plus dismiss/close behavior (swipe down, tap outside, or clean cancel action if desired — no squeezed 3-button AlertDialog bar!).
   - Keep `QrCodeExportDialog.show(...)` passing callback/state safely across configuration changes if feasible (note: `Bitmap` and lambda cannot go directly in Fragment `Bundle` safely without careful handling — design cleanly using an in-memory request/holder keyed by token or ViewModel/callback registry that handles `dismiss` / `onDestroy` cleanly without leaking Activity!).
2. Raise `QRCodeDecoder.createQRCode` default `MARGIN` from `2` to `4` (ZXing quiet-zone standard) while keeping black-on-white encoding and decode round-trip intact.
3. Keep `QrCodeExportDialog`'s PNG write/share/save/too-large/unavailable behavior 100% intact.

## TDD Slices (Red → Green)
1. `QRCodeDecoder.createQRCode` quiet-zone test: assert border modules are white for at least 4-module quiet zone and decode still matches input.
2. `QrCodeExportDialog.show` opens `QrCodeExportBottomSheet` (not AlertDialog), displays config name, white quiet-zone QR container, `fitCenter` responsive `iv_qcode` (not fixed `336dp`, fits `320dp` screen), `NestedScrollView`, and Save/Share actions that invoke save callback and share intent cleanly without leaking activity references on dismiss/recreate.
3. Keep all existing `QrCodeExportTest` assertions green (PNG file naming, pruning, save URI result, TooLarge/Unavailable snackbars).

## Comments

Resolved by replacing the QR `AlertDialog` with `QrCodeExportBottomSheet` and raising `QRCodeDecoder` quiet zone from `MARGIN=2` to `MARGIN=4`.

Red proof: `createQrCodeKeepsFourModuleQuietZoneAndStillDecodes` failed against the old encoder with `Quiet zone must be at least 4 modules, measured 2.1666667 (module=24.0px)`. New sheet tests failed to compile until `QrCodeExportBottomSheet` and the `uwu_bottom_sheet_qr_export` layout existed.

Green proof: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.QrCodeExportTest' --tests 'com.mikubox.mihomo.MainActionsAndDedupTest' --rerun-tasks` passed `QrCodeExportTest` 7/7 and `MainActionsAndDedupTest` 12/12. `Round5ThemeWeatherTest.qrCodeExportPrunesOnlyFilesOlderThanOneHour` and `UiFeedbackAndWeatherTest` 21/21 also passed. `git diff --check` was clean. `strings.xml` was not changed.

Screenshot notes for ticket 09: check short and long profile names, blank name hidden, light/dark/AMOLED contrast of the white quiet-zone frame, `320dp` width, and landscape scrolling.
