# Embedded UI Polish (P0 + P1 + P2)

Type: spec
Status: in-progress

## Problem

An exhaustive read-only audit at `605aef8` found that while MikuBox's baseline screens/dialogs (`dialog_total_traffic_detail.xml`, `dialog_delete_confirm.xml`, `uwu_bottom_sheet_share_config.xml`) share a cohesive Material 3 Expressive / `uwu_*` visual language, several embedded dialogs, bottom sheets, programmatic forms, and panels diverge badly:

- **P0**: QR export (`QrCodeExportDialog` + `item_qrcode.xml`) drops a fixed `336dp × 336dp` `fitXY` bitmap inside a `91%`-width `AlertDialog` with `match_parent` height, zero quiet-zone frame, no config name, no scroll container, and three squeezed buttons.
- **P1**: Live custom color picker (`dialog_custom_color_picker.xml`) lacks HEX readout, preview chip, `BrightnessSlideBar`, top padding, and scrolling; `MoreMenuBottomSheet` leaves expandable headers and hidden-row boundaries with static `Middle` corners; `AutomationPreferences` and `VisualConfigEditor` build raw `EditText`/untranslated Chinese dialogs without blur; `dialog_url_test_progress.xml` fixes its list height at `320dp`; slider dialogs use `8dp` padding and uncapped scroll heights.
- **P2**: Dead `dialog_custom_color.xml` and `dialog_config_filter.xml` remain in tree; `FontPickerBottomSheet` / `IndicatorStyleBottomSheet` force full-height and duplicate `BaseBottomSheetFragment` chrome; password/WebDAV/import forms use `match_parent` scroll roots or `48dp` extra margins; remaining `.show()` calls omit `showBlur()`; `QrCaptureActivity` omits edge-to-edge insets; theme swatches lack `contentDescription` and `ExitPickerPanel` pills are `34dp` tall.

## Agreed Design Decisions

1. **QR Export**: Redesign as a `BaseBottomSheetFragment`-based **BottomSheet** matching `uwu_bottom_sheet_share_config.xml` (`uwu_bottom_sheet_*` visual style), displaying a responsive rounded white quiet-zone QR card (`MARGIN=4` in `QRCodeDecoder`), visible config name/hint, scrollable content for narrow/landscape windows, and Save PNG / Share Image actions. Keep `QrCodeExportDialog`'s public entry points compatible for `MainActivity` and `SubSettingActivity`.
2. **Color Picker & Dead Layouts**: Delete confirmed-dead `app/src/main/res/layout/dialog_custom_color.xml` and `mikuray-ui/src/main/res/layout/dialog_config_filter.xml` (after re-verifying zero references). Upgrade the live `dialog_custom_color_picker.xml` + `CustomColorPickerDialog.kt` with a live HEX preview chip, `BrightnessSlideBar`, `dialogPreferredPadding`, and capped scrollable container.
3. **Full Scope (P0 + P1 + P2)**: Land all tickets `01` through `09` in file-disjoint vertical slices.
4. **TDD Seams & Visual Verification**: Test at the agreed public seams using strict Red → Green vertical slices, then verify full host gates and execute the `eta34` screenshot matrix across light, dark, AMOLED, narrow width (`320dp`), and landscape.

## Canonical Design Tokens

- App theme parent: `Theme.Material3Expressive.DayNight.NoActionBar` (`mikuray-ui/src/main/res/values/themes.xml`)
- Bottom sheet: `AppThemeBottomSheetDialog` (`35dp` top corners, `0dp` bottom, `?attr/colorBg`, `BaseBottomSheetFragment` window blur + nav-bar/status-bar insets)
- Alert dialog: `AppThemeAlertDialog` (`28dp` corner radius, `?attr/colorSurfaceContainer`, `91%` width, `adjustResize`, centered 24dp icon tinted `?attr/colorOnSurface`, `showBlur()`)
- Night / AMOLED True Black: `colorBg=#ff000000`, `colorCard=#ff131313`, dialog surface `#ff131313`
- Grouped cards: `ShapeAppearance.App.CardView.{Top,Middle,Bottom,Single}` (`28dp` outer / `4dp` inner)
- Tonal cards: `16dp`/`18dp`/`28dp` radius, `0dp` elevation, `0dp` stroke
- Padding: `?attr/dialogPreferredPadding` (dialogs), `16dp` outer horizontal margin (bottom-sheet cards)
- Inputs: outlined `TextInputLayout` + `TextInputEditText` (matching `uwu_dialog_edittext.xml`, `dialog_mikuray_password.xml`, `dialog_webdav.xml`)
- Touch targets: `48dp` minimum (`dimens.xml`)
- Sliders: Material `Slider` (never legacy `SeekBar`)

## Agreed Public TDD Seams

| Seam | Catches | Misses |
| --- | --- | --- |
| `QrCodeExportDialog.show` / BottomSheet layout | responsive QR sizing, `fitCenter`, white quiet-zone card, visible config name, Save/Share/Close controls, scroll container | real camera scan of photographed display |
| `QRCodeDecoder.createQRCode` pixel border check | quiet-zone margin >= 4 modules, black-on-white contrast | dialog window clipping |
| `CustomColorPickerDialog` inflated layout | capped height, `BrightnessSlideBar`, live HEX readout & preview, scroll container, apply/reset semantics | touch feel of wheel |
| `MoreMenuBottomSheet` after collapse/expand/hide | dynamic `Single`/`Top`/`Middle`/`Bottom` corner shape overlays on visible rows | `ExpandableLayout` animation frame timing |
| `FontPickerBottomSheet` / `IndicatorStyleBottomSheet` | wrap-content capped height, `BaseBottomSheetFragment` inset/blur reuse, selection preserved | visual density tuning |
| `AutomationPreferences` / `VisualConfigEditor` / `ProfileGroupPicker` / `ImportConfirmation` dialogs | `TextInputLayout` fields, localized strings (4 locales), `showBlur()` / blur flag, scrollable long output | script evaluation engine |
| `TestProgressDialogController` & form dialog XMLs | capped list/scroll height (no fixed `320dp` or `match_parent` scroll roots), ping color contrast, `chipMinTouchTargetSize`, dropped `48dp` margins | long-list fling smoothness |
| Slider dialogs | `?attr/dialogPreferredPadding`, capped multi-slider scroll containers, `UiPrefSpecs` invariants, narrow-width buttons | subjective aesthetic balance |
| `QrCaptureActivity` / `ThemeColorDialog` / `ExitPickerPanel` | insets handling, swatch `contentDescription`, `48dp` pill touch height | live camera sensor behavior |
| Dead layout absence | accidental reintroduction of `dialog_custom_color.xml` or `dialog_config_filter.xml` | visual polish |

## Ticket Graph

### Wave 1 (file-disjoint, parallel)
- [01-qr-export-sheet](issues/01-qr-export-sheet.md) — QR export BottomSheet + `MARGIN=4`
- [02-color-picker-and-dead-layouts](issues/02-color-picker-and-dead-layouts.md) — Live color picker upgrade + delete dead layouts
- [03-more-menu-corners](issues/03-more-menu-corners.md) — Dynamic grouped-card corner retargeting
- [04-picker-sheet-chrome](issues/04-picker-sheet-chrome.md) — Font & indicator picker sheets chrome/height

### Wave 2 (file-disjoint, parallel, after Wave 1 merges)
- [05-programmatic-form-dialogs](issues/05-programmatic-form-dialogs.md) — Automation, VisualConfigEditor, ProfileGroupPicker, ImportConfirmation, MainActivity add-menu blur + 4-locale strings
- [06-scroll-and-progress-dialogs](issues/06-scroll-and-progress-dialogs.md) — URL test progress, ping colors/chip target, password/WebDAV/import scroll geometry
- [07-slider-dialogs](issues/07-slider-dialogs.md) — Slider/particles/snowflakes/blur dialog padding, scroll caps, narrow buttons
- [08-scanner-and-a11y](issues/08-scanner-and-a11y.md) — QR scanner insets, theme color swatch a11y, ExitPicker 48dp pill targets

### Wave 3 (after Wave 2 merges)
- [09-eta34-screenshot-matrix](issues/09-eta34-screenshot-matrix.md) — Host gates + `eta34` screenshot matrix (light/dark/AMOLED/narrow/landscape) & visual sign-off

## Rules

- Strict TDD per slice: failing test first at agreed seam, minimal implementation to turn green, no horizontal slicing or implementation-coupled assertions.
- Anonymous identity: every commit uses `Yuk1Org <admin@yuk1.org>` as author and committer; zero personal names/emails/usernames/home paths; no trailers.
- Do not touch Go/Mihomo submodule or `fix/ci-test-exit10`.
- Keep all work on local branches until coordinator reviews and merges. No `git push` or tags.
