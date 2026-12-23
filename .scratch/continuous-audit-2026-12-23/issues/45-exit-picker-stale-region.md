# 45: Clear stale exit-picker region filters when category changes

Type: task
Status: resolved
Blocked by: none

## What to build

`ExitPickerPanel` keeps the chosen region when the user switches between the
All, Groups, and Nodes categories. Region pills are derived from the old
category, so switching to a category that has no entries for the chosen region
leaves an empty result list and a selected region pill that is no longer
available.

## Acceptance criteria

- [x] Region pills are counted only from entries allowed by the active category.
- [x] Changing category or search clears a region filter that has no matching entries.
- [x] Switching from a selected region to Nodes shows the node rows and removes the stale region pill.
- [x] Existing picker row rendering and selection behavior remain unchanged.

## Answer

- RED: `ExitPickerPanelTest.categoryChangeClearsARegionFilterThatWouldHideEveryResult`
  observed zero rows after switching from a selected HK region to Nodes
  (`/tmp/ticket45-red.log`).
- GREEN: `refilter()` counts regions only within the active category, clears an
  incompatible `region`, and rebuilds the pills without recursively invoking
  `refilter()` (`/tmp/ticket45-green.log`).
