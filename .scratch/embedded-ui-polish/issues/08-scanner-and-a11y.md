# Ticket 08: QR Scanner Insets, Theme Swatch A11y & ExitPicker Touch Targets

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 2

## Scope
Files owned:
- `app/src/main/java/com/miku/ray/ui/scanner/QrCaptureActivity.kt` (locate exact path first)
- `app/src/main/res/layout/zxl_camera_scan.xml`
- `mikuray-ui/src/main/res/layout/dialog_theme_color.xml`
- `mikuray-ui/src/main/res/layout/item_theme_color.xml`
- `app/src/main/java/com/miku/ray/ui/dialog/ThemeColorDialog.kt`
- `mikuray-ui/src/main/res/layout/dialog_app_icon_picker.xml`
- `mikuray-ui/src/main/res/layout/dialog_tab_icon_picker.xml`
- `app/src/main/java/com/miku/ray/ui/main/ExitPickerPanel.kt`
- `app/src/test/java/com/mikubox/mihomo/ExitPickerPanelTest.kt` (extend)
- `app/src/test/java/com/mikubox/mihomo/ThemeColorAndScannerA11yTest.kt` (new)

## Requirements
1. **QR Scanner (`QrCaptureActivity` + `zxl_camera_scan.xml`)**:
   - Apply `WindowInsetsCompat` system-bar padding (status bar + nav bar) so back/flashlight controls never sit under system bars in edge-to-edge mode; preserve flashlight `contentDescription` and contrast on dark/AMOLED themes.
2. **Theme Color Picker (`dialog_theme_color.xml`, `item_theme_color.xml`, `ThemeColorDialog.kt`)**:
   - Fix grid padding (`?attr/dialogPreferredPadding` instead of cramped `4dp`/`8dp`).
   - Add meaningful `contentDescription` on each color swatch (color name or `#RRGGBB` + selected state) and verify check icon tint has strong contrast on light & dark swatches (compute luminance or use proper contrast-checked tint instead of hardcoded `textColorPrimaryInverse`).
3. **App/Tab Icon Pickers (`dialog_app_icon_picker.xml`, `dialog_tab_icon_picker.xml`)**:
   - Align `dialog_tab_icon_picker.xml` "None" row radius from `10dp` to repo baseline (`16dp`/`18dp`) and give icon grids bounded max height + clean dialog padding.
4. **ExitPickerPanel (`ExitPickerPanel.kt`)**:
   - Raise region filter pill touch target height from `34dp` to `>= 48dp` (keep sleek visual pill via `minHeight = 48dp` or padding/inset drawable so it stays crisp visually while meeting the repo's `48dp` touch dimen!), and upgrade search input to match the outlined/tonal M3 input style cleanly.

## TDD Slices (Red → Green)
1. `ExitPickerPanel`: region pills have touch target height >= `48dp` and search input preserves filtering behavior.
2. `ThemeColorDialog`: swatches expose non-empty `contentDescription`, check icon contrast works on both very light and very dark swatches, and grid uses dialog-preferred padding.
3. `QrCaptureActivity`: applies system-bar insets to flashlight/top controls without clipping.
4. `dialog_app_icon_picker` & `dialog_tab_icon_picker` have bounded max height and aligned corner radius.

## Comments

- `QrCaptureActivity` now draws edge-to-edge and pads a flashlight overlay with `systemBars | displayCutout` insets. The flashlight keeps `qr_flashlight_toggle`, a 48dp target, and a dark scrim so the white icon stays readable on light previews.
- `ThemeColorDialog` swatches use `dialogPreferredPadding`, expose `#RRGGBB` plus selected state, and tint the check/pencil from swatch contrast instead of `textColorPrimaryInverse`.
- App/tab icon pickers wrap their grids in `CappedNestedScrollView` with dialog padding; the tab None row radius is `18dp`.
- `ExitPickerPanel` region/category pills are `48dp` touch targets with a `7dp` inset visual pill, and search is an outlined `TextInputLayout` that still filters exits.
- Red: `ExitPickerPanelTest` failed on 34px pills and a missing outlined search field; `ThemeColorAndScannerA11yTest` failed on 4dp theme padding, missing swatch descriptions, uncapped icon pickers, and flashlight insets/scrim.
- Green: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.ExitPickerPanelTest' --tests 'com.mikubox.mihomo.ThemeColorAndScannerA11yTest' --no-daemon --console=plain` → ExitPickerPanelTest 3/3, ThemeColorAndScannerA11yTest 5/5. `git diff --check` was clean.
