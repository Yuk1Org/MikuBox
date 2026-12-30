# Ticket 06: Fix Scroll Geometry & Contrast on Progress and Form Dialogs

Type: task
Status: resolved
Spec: `.scratch/embedded-ui-polish/spec.md`
Wave: 2

## Scope
Files owned:
- `mikuray-ui/src/main/res/layout/dialog_url_test_progress.xml`
- `mikuray-ui/src/main/res/layout/item_url_test_result.xml`
- `app/src/main/java/com/miku/ray/util/TestProgressDialogController.kt`
- `mikuray-ui/src/main/res/layout/dialog_mikuray_password.xml`
- `mikuray-ui/src/main/res/layout/dialog_webdav.xml`
- `mikuray-ui/src/main/res/layout/dialog_subscription_import.xml`
- `app/src/main/java/com/miku/ray/util/SubscriptionImportNameDialog.kt` (only if needed)
- `app/src/test/java/com/mikubox/mihomo/DialogScrollGeometryTest.kt` (new)

## Requirements
1. **`dialog_url_test_progress.xml` + `TestProgressDialogController.kt` + `item_url_test_result.xml`**:
   - Replace fixed `320dp` result `RecyclerView` height with wrap-content + bounded max height (respecting screen/landscape height so title + progress + list + button bar never overflow!).
   - Fix `item_url_test_result.xml` chip touch target (`chipMinTouchTargetSize` if clickable, or ensure clean vertical alignment) and replace hardcoded `colorPing` / `colorPingRed` with contrast-safe theme-aware colors (or verify >= 4.5:1 on both light `colorSurfaceContainer` and AMOLED `#ff131313`).
2. **`dialog_mikuray_password.xml` & `dialog_webdav.xml`**:
   - Change `NestedScrollView` height from `match_parent` to `wrap_content` (with bounded max height if appropriate) and align padding to `?attr/dialogPreferredPadding`.
3. **`dialog_subscription_import.xml`**:
   - Change `ScrollView` height from `match_parent` to `wrap_content` and remove the excessive `48dp` top/bottom margins on top of dialog chrome (use clean `?attr/dialogPreferredPadding`).

## TDD Slices (Red → Green)
1. `TestProgressDialogController.show` with 0 rows stays compact (not forced to `320dp`), and with many rows caps list height safely for short/landscape viewports.
2. `item_url_test_result` status colors meet readable contrast on light, dark, and AMOLED surfaces.
3. Password, WebDAV, and subscription-import layouts use `wrap_content` scroll roots, `?attr/dialogPreferredPadding`, and no `48dp` outer vertical margins.

## Comments

- Replaced the progress dialog's fixed `320dp` result list with `wrap_content`, and `TestProgressDialogController` now caps the list against remaining screen height so 0 rows stay compact and long lists scroll on short/landscape viewports.
- The read-only protocol chip stays vertically aligned with the ping label. Success/failure text no longer uses `colorPing` / `colorPingRed`: light success `#007A50`, night success `#3DDC97`, and failure `?attr/colorError`.
- Password, WebDAV, and subscription-import dialogs now use `CappedNestedScrollView` with `wrap_content`, `?attr/dialogPreferredPadding`, and no `48dp` outer vertical margins. `SubscriptionImportNameDialog.kt` did not need changes.
- Contrast on the default teal surfaces: light success `4.62:1` / `4.88:1`, light failure `5.55:1` / `5.85:1`, dark success `9.27:1` / `9.69:1`, dark failure `9.65:1` / `10.08:1`, AMOLED `#ff131313` success `10.51:1` and failure `10.94:1`.
- Red: `DialogScrollGeometryTest` failed 4/5 (`0-row list height=320px`, landscape list `320px` on a `320px` screen, light failure contrast `3.16:1`, password layout missing `dialogPreferredPadding`).
- Green: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.DialogScrollGeometryTest' --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest' --no-daemon --console=plain` → DialogScrollGeometryTest 5/5, UiFeedbackAndWeatherTest 21/21. `git diff --check` was clean.
