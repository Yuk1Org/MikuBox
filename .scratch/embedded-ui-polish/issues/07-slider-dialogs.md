# Ticket 07: Align Slider, Particles, Snowflakes & Blur Dialogs

Type: task
Status: ready-for-agent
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
