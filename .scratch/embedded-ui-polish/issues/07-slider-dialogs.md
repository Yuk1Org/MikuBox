# Ticket 07: Align Slider, Particles, Snowflakes & Blur Dialogs

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 2

## Scope
Files owned:
- `mikuray-ui/src/main/res/layout/dialog_*_slider*.xml` (DPI, font size, banner height, header top row padding, selected banner dim, sheet banner dim, banner character layout)
- `mikuray-ui/src/main/res/layout/dialog_particles_settings.xml`
- `mikuray-ui/src/main/res/layout/dialog_snowflakes_settings.xml`
- `mikuray-ui/src/main/res/layout/dialog_blur_intensity.xml`
- `mikuray-ui/src/main/res/layout/dialog_blur_bottom_intensity.xml`
- Matching `app/src/main/java/com/miku/ray/ui/dialog/*Dialog.kt` (excluding `CustomColorPickerDialog.kt`, `ThemeColorDialog.kt`, `AppIconPickerDialog.kt`, `TabIconPickerDialog.kt`)
- `app/src/test/java/com/mikubox/mihomo/SliderDialogLayoutTest.kt` (new; keep `Round5ThemeWeatherTest.kt` slider assertions green!)

## Requirements
1. Align horizontal padding across ALL slider/particles/snowflakes/blur dialogs from `8dp` to `?attr/dialogPreferredPadding` (add clean top/bottom breathing room where cramped).
2. Add bounded max height on multi-slider `ScrollView`/`NestedScrollView` containers (`dialog_particles_settings.xml`, `dialog_snowflakes_settings.xml`, `dialog_banner_character_layout_slider.xml`) so landscape/compact screens never overflow.
3. Keep `UiPrefSpecs` clamping, live preview updates, Apply/Cancel/Reset semantics, and `showBlur()` intact.
4. Check 3-button bar fit at `320dp` width (if moving Reset to a subtle header/inline action or keeping standard AlertDialog buttons — ensure all labels fit cleanly without awkward wrapping/clipping on `320dp`!). Note: verify any existing tests expecting AlertDialog button positions (`BUTTON_POSITIVE`/`BUTTON_NEGATIVE`/`BUTTON_NEUTRAL`) in `Round5ThemeWeatherTest.kt` before changing button slots!

## TDD Slices (Red → Green)
1. Inflate every slider/particles/snowflakes/blur dialog layout and assert horizontal padding matches `dialogPreferredPadding` (not `8dp`) and multi-slider layouts wrap in bounded scrollable containers.
2. Verify Reset/Cancel/OK behavior and `UiPrefSpecs` clamping stay intact across all updated dialogs (preserving `Round5ThemeWeatherTest` compatibility).

## Comments

- Aligned all 11 slider/particles/snowflakes/blur layouts from cramped `8dp` horizontal padding to `?attr/dialogPreferredPadding`, with `dialogPreferredPadding` top and `8dp` bottom breathing room. Exact files: `dialog_dpi_slider.xml`, `dialog_font_size_slider.xml`, `dialog_banner_height_slider.xml`, `dialog_header_top_row_padding_slider.xml`, `dialog_selected_banner_dim_slider.xml`, `dialog_sheet_banner_dim_slider.xml`, `dialog_banner_character_layout_slider.xml`, `dialog_particles_settings.xml`, `dialog_snowflakes_settings.xml`, `dialog_blur_intensity.xml`, `dialog_blur_bottom_intensity.xml`.
- Wrapped the multi-slider layouts, including the two blur dialogs, in the existing `com.miku.ray.ui.dialog.CappedNestedScrollView`. Dialog Kotlin classes, slider IDs, `UiPrefSpecs` clamping, live preview, Apply/Cancel/Reset, and `showBlur()` were left unchanged.
- Red: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.SliderDialogLayoutTest' --no-daemon --console=plain` failed 3/6 (`dialog_dpi_slider` paddingStart expected 24 but was 8; multi-slider roots were `ScrollView`/`LinearLayout`, not `CappedNestedScrollView`).
- Green: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.SliderDialogLayoutTest' --tests 'com.mikubox.mihomo.Round5ThemeWeatherTest' --no-daemon --console=plain` passed SliderDialogLayoutTest 6/6 and Round5ThemeWeatherTest 21/21. `git diff --check` was clean.
- Landscape `w640dp-h320dp-land` measurement: screen height 320px, cap `min(screen, max(180dp, 0.62*height))=198px`. Banner character, particles, snowflakes, blur intensity, and blur bottom all measured 198px and remained vertically scrollable.
- Narrow `w320dp` FontSize dialog: decor 320px, button bar 272px, Reset/Cancel/OK stayed on one row (`BUTTON_NEUTRAL`/`BUTTON_NEGATIVE`/`BUTTON_POSITIVE` slots unchanged). Robolectric `Paint.measureText` reported unusable widths (`Cancel=6px` at 14px), so text-clip proof is layout geometry only, not glyph metrics.
