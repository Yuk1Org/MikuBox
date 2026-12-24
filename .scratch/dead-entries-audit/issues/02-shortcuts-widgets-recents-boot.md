# Batch 02: Recents Hide, Static Shortcuts, Home Widgets, BootReceiver, and Unreachable Server Activities

Type: bug
Status: resolved
Resolution: Integrated as `444b0ab` (from child commit `a6b16a2c`); `ServerGroupActivity.kt` and `ServerProxyChainActivity.kt` deleted in the follow-up integration commit after Batch 03 rerouted `GroupServerFragment.kt`. Worker RED→GREEN 18/18 passed; full integrated suite `317/317` passed.
Owner: Orca worker `fix-shortcuts-widgets-recents-boot`

## What to fix (root cause only)
1. **Restore `hide_from_recent_apps` (`MikuApp.kt:125`)**:
   - Call `super.onActivityResumed(activity)` (or remove the empty override) in `MikuApp.kt` so `AngApplication.onActivityResumed()` applies `PREF_HIDE_FROM_RECENT_APPS` (`setExcludeFromRecents`). Also check `onActivityCreated` if calling `super` is safe/appropriate.
2. **Publish all 4 static app shortcuts (`shortcuts.xml`)**:
   - Attach `<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />` onto the launcher `activity-alias` declarations targeting `WelcomeActivity` in `mikuray-ui/src/main/AndroidManifest.xml` (and verify the XML is clean and Android doesn't ignore it on `MainActivity` — remove the useless meta-data from non-launcher `MainActivity` so there's one source of truth!). Note: check carefully how many `activity-alias` entries exist (all 182 launcher aliases need it, OR check if `activity-alias` `<meta-data>` is cleanly generated/scripted!). Verify the merged manifest resolves `android.app.shortcuts` on the default enabled launcher alias (`LauncherDefaultDefault`).
3. **Register both Home-Screen Widgets in `AndroidManifest.xml`**:
   - Inspect `WidgetProvider.kt` and `TrafficDetailWidgetProvider.kt` completely first!
   - Register both `<receiver>` entries in `app/src/main/AndroidManifest.xml` (or `mikuray-ui/src/main/AndroidManifest.xml` — check which matches `file_paths.xml`/app receivers) with `android:exported="true"` (required for `APPWIDGET_UPDATE`) and their exact `<intent-filter>` actions (including `APPWIDGET_UPDATE`, `BROADCAST_ACTION_ACTIVITY`/`BROADCAST_ACTION_WIDGET_CLICK` for `WidgetProvider`, and `BROADCAST_ACTION_TRAFFIC_WIDGET_REFRESH` for `TrafficDetailWidgetProvider` — check `exported` security carefully: internal custom broadcasts should check package or use non-exported vs exported appropriately! Read both provider `.kt` files thoroughly!).
4. **Fix `BootReceiver.kt`**:
   - Replace dead legacy `SubscriptionUpdater.sync()` with `com.mikubox.mihomo.profile.MihomoSubscriptionUpdater.reconfigure(context)`. (Do NOT edit `MainActivity.kt`; another worker removes the dead call there.)
5. **Remove unreachable legacy Xray activities (`ServerGroupActivity`, `ServerProxyChainActivity`)**:
   - Verify zero remaining callers across `app/`, `mikuray-ui/`, and tests, then delete `ServerGroupActivity.kt`, `ServerProxyChainActivity.kt`, and their `<activity>` declarations in `mikuray-ui/src/main/AndroidManifest.xml`.

## Strict file ownership (do NOT touch files outside this list)
- `app/src/main/java/com/mikubox/mihomo/MikuApp.kt`
- `app/src/main/java/com/miku/ray/receiver/BootReceiver.kt`
- `app/src/main/java/com/miku/ray/receiver/WidgetProvider.kt` (only if needed for widget refresh/security)
- `app/src/main/java/com/miku/ray/receiver/TrafficDetailWidgetProvider.kt` (only if needed for widget refresh/security)
- `app/src/main/AndroidManifest.xml`
- `mikuray-ui/src/main/AndroidManifest.xml`
- Delete `app/src/main/java/com/miku/ray/ui/server/ServerGroupActivity.kt` & `ServerProxyChainActivity.kt` (after confirming zero callers)
- NEW test file: `app/src/test/java/com/mikubox/mihomo/ShortcutsWidgetsAndRecentsTest.kt` (unique `instrumentedPackages`!)

## Verification & commit
- Write RED→GREEN vertical tests in `ShortcutsWidgetsAndRecentsTest.kt` covering:
  - `MikuApp.onActivityResumed` actually forwards `PREF_HIDE_FROM_RECENT_APPS` to `setExcludeFromRecents`
  - Merged manifest attaches `@xml/shortcuts` to launcher aliases (`LauncherDefaultDefault` and switched alias) and NOT non-launcher `MainActivity`
  - Merged manifest registers `WidgetProvider` and `TrafficDetailWidgetProvider` with `APPWIDGET_UPDATE` and provider XML metadata
  - `ServerGroupActivity` / `ServerProxyChainActivity` absent from merged manifest
  - `BootReceiver` triggers `MihomoSubscriptionUpdater.reconfigure` (not legacy `SubscriptionUpdater.sync`)
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ShortcutsWidgetsAndRecentsTest" --tests "com.mikubox.mihomo.NavigationAndSearchTest" --tests "com.mikubox.mihomo.FileImportAndThemeTest" --console=plain`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test results, and summary of each fix.

Placement: this machine (local), the user requested Orca orchestration for scanning and fixing all dead entries.
