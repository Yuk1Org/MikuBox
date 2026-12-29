# Ticket 04: Align Font & Indicator Picker Sheet Chrome

Type: task
Status: ready-for-agent
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 1

## Scope
Files owned:
- `app/src/main/java/com/miku/ray/ui/bottomsheet/FontPickerBottomSheet.kt`
- `app/src/main/java/com/miku/ray/ui/bottomsheet/IndicatorStyleBottomSheet.kt`
- `mikuray-ui/src/main/res/layout/uwu_layout_bottom_sheet_font_picker.xml`
- `mikuray-ui/src/main/res/layout/uwu_layout_bottom_sheet_indicator_style.xml`
- `app/src/test/java/com/mikubox/mihomo/PickerBottomSheetChromeTest.kt` (new; do not break `IndicatorStyleAndUiSettingsTest.kt`)

## Requirements
1. Both sheets currently duplicate `BaseBottomSheetFragment`'s inset/blur setup AND force `match_parent` full-height (`recycler` weight=1), so short lists open as oversized empty sheets.
2. Refactor both sheets to extend `BaseBottomSheetFragment` (or share its exact window blur + nav-bar/status-bar inset helper without duplicating it; verify `BaseBottomSheetFragment` methods like `setupParticles` / `loadBannerSheet` are optional so sheets without banners don't crash or show broken views!).
3. Change both layouts to `layout_height="wrap_content"` with capped scrolling list height so short lists hug their content and long lists scroll cleanly inside the capped sheet above the nav bar (respecting status bar / landscape max height).
4. Preserve all selection callbacks, preview rendering, and existing `IndicatorStyleAndUiSettingsTest` behavior.

## TDD Slices (Red → Green)
1. `FontPickerBottomSheet` uses `BaseBottomSheetFragment`, has `wrap_content` root height (not `match_parent`), applies window blur + bottom inset, caps max height cleanly, and preserves font selection callback.
2. `IndicatorStyleBottomSheet` uses `BaseBottomSheetFragment`, has `wrap_content` root height, applies window blur + bottom inset, caps max height cleanly, and preserves indicator selection callback.
