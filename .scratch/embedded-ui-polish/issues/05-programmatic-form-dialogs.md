# Ticket 05: Shared M3 Programmatic Form Dialogs, Localization & Blur Parity

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 2

## Scope
Files owned:
- `app/src/main/java/com/mikubox/mihomo/core/AutomationPreferences.kt`
- `app/src/main/java/com/miku/ray/ui/server/VisualConfigEditor.kt`
- `app/src/main/java/com/miku/ray/ui/server/ProfileGroupPicker.kt`
- `app/src/main/java/com/mikubox/mihomo/core/ImportConfirmation.kt` (check exact path first)
- `app/src/main/java/com/miku/ray/ui/main/MainActivity.kt` (add-menu `showBlur()` site only)
- String resources across ALL 4 locales (`mikuray-ui/src/main/res/values{,-zh-rCN,-in,-ru}/strings.xml` or `app/src/main/res/values*/strings.xml` — follow repo convention; verify `python3 tools/locale-coverage.py --ci` passes!)
- `app/src/test/java/com/mikubox/mihomo/ProgrammaticDialogsTest.kt` (new)

## Requirements
1. **`AutomationPreferences.kt`**:
   - Replace raw `EditText` script/name inputs with outlined `TextInputLayout` + `TextInputEditText` using `?attr/dialogPreferredPadding` horizontal spacing and `NestedScrollView` for long script output (do not dump up to 16,000 chars into an unstyled raw `setMessage`).
   - Route ALL dialog builders through `showBlur()`.
2. **`VisualConfigEditor.kt`**:
   - Extract ALL hardcoded Chinese titles/labels (`编辑字段`, `编辑分流规则`, `规则类型`, `匹配内容（MATCH 留空）`, `目标策略`, `添加`, etc.) into string resources across all 4 locales (`values`, `values-zh-rCN`, `values-in`, `values-ru`).
   - Wrap bare `TextInputEditText` inputs in outlined `TextInputLayout` with proper spacing.
   - Route ALL dialog builders through `showBlur()`.
3. **`ProfileGroupPicker.kt`**, **`ImportConfirmation.kt`**, and **`MainActivity.kt` add-menu dialog**:
   - Route every `.show()` call through `showBlur()` without altering confirm/cancel/create/import semantics.
4. Keep a tiny cohesive helper for building consistent M3 outlined dialog input containers if reused across these 3 files (avoid duplicated boilerplate).

## TDD Slices (Red → Green)
1. `AutomationPreferences` script/name/result dialogs use outlined `TextInputLayout`, scrollable output container, and apply blur (`WindowBlurUtils`).
2. `VisualConfigEditor` field/rule/add dialogs resolve localized titles/labels (non-Chinese in default English locale!), wrap inputs in `TextInputLayout`, and apply blur.
3. `ProfileGroupPicker`, `ImportConfirmation`, and `MainActivity` add-menu dialogs apply blur while preserving existing actions.
4. `python3 tools/locale-coverage.py --ci` passes with 0 missing/placeholder errors.

## Comments

- Replaced `AutomationPreferences` raw script/name `EditText` fields with outlined `TextInputLayout` + `TextInputEditText`, and moved long script result/error text into a capped selectable monospace `CappedNestedScrollView`. All automation dialogs now go through `showBlur()`.
- Moved hardcoded `VisualConfigEditor` dialog titles, labels, hints, and validation errors into `profile_editor_*` strings for `values`, `values-zh-rCN`, `values-in`, and `values-ru`. Field/rule/add inputs are outlined and padded with `dialogPreferredPadding`; every editor dialog uses `showBlur()`.
- Routed `ProfileGroupPicker`, `ImportConfirmation`, and the `MainActivity` add-menu dialog through `showBlur()` without changing confirm/cancel/create/import actions. Shared outlined-input helpers live in `VisualConfigEditor.kt`.
- Red: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.ProgrammaticDialogsTest' --no-daemon --console=plain` failed 3/4 (`Script editor must wrap inputs in TextInputLayout`, `Field editor still shows Chinese copy in the default locale: 编辑字段`, `Create group must apply WindowBlurUtils overlay`). The zh-rCN case already passed because the old titles were hardcoded Chinese.
- Green: the same `ProgrammaticDialogsTest` command passed 4/4. Related suites also passed: `Round4ImportYamlHttpTest` 14/14, `Round5CoreServicesTest` 21/21, `SubscriptionMainThreadIoTest` 11/11, `NavigationAndSearchTest` 7/7, `AutomationScriptLimitTest` 2/2. `python3 tools/locale-coverage.py --ci` reported 0 missing / 0 plurals / 0 placeholder errors. `git diff --check` was clean.
