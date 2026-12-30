# Ticket 03: Retarget More Menu Grouped Card Corners Dynamically

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 1

## Scope
Files owned:
- `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_more_menu.xml`
- `app/src/main/java/com/miku/ray/ui/bottomsheet/MoreMenuBottomSheet.kt`
- `app/src/test/java/com/mikubox/mihomo/MoreMenuBottomSheetCornersTest.kt` (new)

## Requirements
1. Audit verified concrete corner bugs in `uwu_bottom_sheet_more_menu.xml` + `MoreMenuBottomSheet.kt`:
   - `quick_actions_header` uses `CardView.Middle` (`:206`), `real_ping_all` uses `CardView.Middle` (`:987`), `management_header` uses `CardView.Middle` (`:1111`).
   - Hiding rows (`MoreMenuBottomSheet.kt:71-103`) never retargets `shapeAppearanceModel` / `shapeAppearanceOverlay`.
   - When an expandable group is collapsed, its header stays `Middle` (`4dp` corners) instead of `Single` (`28dp` all corners).
   - When a group is expanded, its visible items must have:
     - First visible row (header when visible, else first visible item): `Top` (28/28/4/4) — or `Single` (28/28/28/28) if only 1 visible row!
     - Middle visible rows: `Middle` (4/4/4/4).
     - Last visible row: `Bottom` (4/4/28/28).
2. Fix static XML defaults AND add a single cohesive corner-assignment helper in `MoreMenuBottomSheet.kt` invoked on initial view setup, every visibility filter update, and every group expand/collapse transition (re-using the repo's exact `ShapeAppearance.App.CardView.{Top,Middle,Bottom,Single}` styles!).
3. Do NOT alter `ShareConfigBottomSheet` or action click semantics.

## TDD Slices (Red → Green)
1. Collapsed quick-actions and management headers both resolve to `Single` (`28dp` on all 4 corners).
2. Expanded quick-actions group assigns `Top` to header (or first visible row), `Middle` to inner visible rows, and `Bottom` to last visible row — even when trailing/leading rows (`real_ping_all`, etc.) are `GONE`.
3. Expanded management group with traffic/test/country/scroll/pin rows hidden resolves exact `Top` / `Middle` / `Bottom` (or `Single` when only header remains) with no adjacent unclosed groups or square outer corners.
4. Toggling expand/collapse updates corners dynamically without changing click handlers or visibility rules.

## Comments

- Collapsed `quick_actions_header` and `management_header` now default to `ShapeAppearance.App.CardView.Single`; `real_ping_all` defaults to `Bottom`.
- `MoreMenuBottomSheet` retargets visible `MaterialCardView` rows in the quick-actions, management, and order groups on initial setup, visibility filtering, and every `ExpandableView` expansion update. One visible row uses `Single`; two or more use `Top` / `Middle` / `Bottom` from the repo card styles.
- Red: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.MoreMenuBottomSheetCornersTest' --no-daemon --console=plain` failed 5/5 with `quick_actions_header topLeft expected:<28.0> but was:<4.0>`.
- Green: the same command passed 5/5 (`tests=5 failures=0 errors=0`). `git diff --check` was clean. Click listeners and existing hide/show rules stayed intact.
