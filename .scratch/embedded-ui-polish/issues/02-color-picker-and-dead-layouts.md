# Ticket 02: Upgrade Live Custom Color Picker & Remove Dead Layouts

Type: task
Status: ready-for-agent
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 1

## Scope
Files owned:
- `mikuray-ui/src/main/res/layout/dialog_custom_color_picker.xml`
- `app/src/main/java/com/miku/ray/ui/dialog/CustomColorPickerDialog.kt`
- `app/src/test/java/com/mikubox/mihomo/CustomColorPickerDialogTest.kt` (new)
- DELETE after re-verifying zero references:
  - `app/src/main/res/layout/dialog_custom_color.xml`
  - `mikuray-ui/src/main/res/layout/dialog_config_filter.xml`

Do NOT touch `strings.xml` (use existing strings/labels like `android.R.string.ok`, `android.R.string.cancel`, reset string already used in `CustomColorPickerDialog.kt`, etc.).

## Requirements
1. Re-grep the entire repo for `dialog_custom_color` (exact, not `dialog_custom_color_picker`) and `dialog_config_filter` / `DialogCustomColorBinding` / `DialogConfigFilterBinding`. Delete both dead layout XMLs once zero references are confirmed.
2. Upgrade `dialog_custom_color_picker.xml` + `CustomColorPickerDialog.kt` to match the repo's M3 baseline (`dialog_total_traffic_detail.xml`):
   - Wrap content in a `NestedScrollView` with bounded max height (safe in landscape and `320dp` narrow screens).
   - Use `?attr/dialogPreferredPadding` horizontal and top padding (no `paddingTop="0dp"`).
   - Add a tonal preview card (`colorSurfaceContainerHighest`, `16dp`/`18dp` radius, `0dp` elevation/stroke) showing a live color swatch + formatted `#RRGGBB` HEX readout (`tv_color_hex`, monospace/tabular numerals).
   - Keep `ColorPickerView` at a sensible bounded height (e.g., `220dp`–`240dp` instead of uncapped `300dp`).
   - Wire `BrightnessSlideBar` (verify the library class available in the project — e.g. `com.skydoves.colorpickerview.sliders.BrightnessSlideBar` via `colorPickerView.attachBrightnessSlider(brightnessSlideBar)`!).
   - Keep `showBlur()`, Apply (OK), Cancel, and Reset behavior intact (evaluate keeping Reset as a clean tonal/text action inside the preview/dialog so narrow `320dp` button bars don't squeeze 3 filled expressive buttons, OR verify existing button IDs/behavior carefully).

## TDD Slices (Red → Green)
1. Assert dead layouts `dialog_custom_color` and `dialog_config_filter` do not exist in resources / repo.
2. Inflate/show `CustomColorPickerDialog`: assert `NestedScrollView` root, `?attr/dialogPreferredPadding`-equivalent horizontal/top padding, visible HEX readout `#RRGGBB` updating when color changes, preview swatch matching selected color, attached `BrightnessSlideBar`, capped picker height (`<= 240dp`), and Apply / Reset / Cancel callbacks + `WindowBlurUtils` blur applied.
