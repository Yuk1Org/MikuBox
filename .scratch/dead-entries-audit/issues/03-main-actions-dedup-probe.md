# Batch 03: Main Actions, Canonical Dedup, Export All, All-Tab Scope, Share URI, Offline Probe, Dead Hooks

Type: bug
Status: resolved
Resolution: Integrated as `2d1088c` (from child commit `457e640a`), plus `hop-interval`/`up`/`down` mapped in `AngConfigManager.shareUriOrNull()` and tested in `MainActionsAndDedupTest` in the follow-up integration commit. Worker RED→GREEN 50/50 + 19/19 passed; full integrated suite `317/317` passed.
Owner: Orca worker `fix-main-actions-dedup-probe`

## What to fix (root cause only)
1. **`pref_confirm_remove` default & `ServerCustomConfigActivity` (`GroupServerFragment.kt`, `ServerCustomConfigActivity.kt`)**:
   - Pass `defaultValue = true` in `GroupServerFragment.kt` where `PREF_CONFIRM_REMOVE` is decoded (matching `pref_ui_home.xml` `defaultValue="true"`).
   - Honor `MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, true)` inside `ServerCustomConfigActivity.deleteServer()` (skip confirm dialog and delete immediately when `false`).
2. **Canonical Mihomo deduplication (`MainViewModel.removeDuplicateServer()`)**:
   - Stop comparing incomplete mirrored `ProfileItem`s (which skipped `CUSTOM` multi-node profiles and falsely deleted distinct single-node profiles sharing `server:port+network+security`).
   - Deduplicate using the canonical `MikuProfiles.impl?.get(guid)?.config` (trimmed/normalized YAML content key) when `MikuProfiles.impl != null` (keeping `ProfileItem` fallback only when `MikuProfiles.impl == null`, and fixing `ProfileItem.equals()` to include `configType` if needed!).
3. **`export_all` YAML separator & exact count (`AngConfigManager.shareNonCustomConfigsToClipboard()`)**:
   - Join multiple exported Mihomo YAML documents with `\n---\n` (valid multi-document YAML!) and return the **exact number of exported configs** (NOT `sb.lines().count() - 1`!).
   - Also check `export_all` when single-node URIs exist vs Mihomo YAML configs — keep format consistent and accurate!
4. **`share_clipboard` vs `share_full_clipboard` (`AngConfigManager.kt`, `ShareConfigBottomSheet.kt`)**:
   - Read `MikuProfiles.impl?.get(guid)` and `MikuRayProfileDescription` / `*Fmt.toUri()`: if `guid` is a single-node config with a real URI (or subscription URL), `shareConfig` should return that URI/URL (Wait: check `share2QRCode` too — preserve Ticket QR behavior! Add `shareUriOrNull(guid): String?` or handle single-node vs full YAML explicitly without breaking `QrCodeExportTest`!).
   - Hide `R.id.share_clipboard` in `ShareConfigBottomSheet` whenever no single-node share URI / subscription URL is available (so `share_clipboard` NEVER duplicates `share_full_clipboard`!).
   - Check `MainActivity.share_clipboard` uses the real URI/URL (never raw YAML!).
5. **`"All"` tab (`subscriptionId == ""`) coercion bugs**:
   - `MikuRayGroupFileManager.buildGroupExportPayload(subscriptionId, groupName)`: when `subscriptionId.isBlank()`, export ALL profiles (across all groups), NOT just `DEFAULT_SUBSCRIPTION_ID`!
   - `MainViewModel.resetGroupTraffic()`: when `subscriptionId.isBlank()`, reset ALL groups/profiles (delegate to `resetAllTraffic()` or iterate all groups — wait: check `resetAllTraffic()` vs clearing only profiles without clearing unrelated daily history? Inspect `resetGroupTraffic()` and `MmkvManager.resetGroupTraffic()` carefully before deciding!).
   - `MainViewModel.clearTestResultsForGroup()` & `clearCountryCodesForGroup()`: when `subscriptionId.isBlank()`, iterate `MmkvManager.decodeAllServerList()` instead of `MmkvManager.decodeServerList("")` (which coerced `""` → `DEFAULT_SUBSCRIPTION_ID`!).
6. **`ProxyGroupsActivity` & `ProxyMemberAdapter` offline/non-live probe guard**:
   - Hide/disable `binding.memberTest` in `ProxyMemberAdapter` when `!live`, and guard `ProxyGroupsActivity.probe()` with `if (!live) return` so tapping a row offline or on a non-active profile never probes the wrong active profile.
7. **Remove confirmed dead hooks in owned files**:
   - `MainActivity.kt`: remove dead `SubscriptionUpdater.sync()` call and empty `applyTabSelectedStyle` / dead listener.
   - `ServerCustomConfigActivity.kt`: remove unreachable `0x6d02` / `0x6d03` cases in `onOptionsItemSelected`.
   - `GroupServerFragment.kt` & `MainAdapterListener.kt`: remove dead `onPinToggle` & `togglePinServer` (confirm zero callers first!).

## Strict file ownership (do NOT touch files outside this list)
- `app/src/main/java/com/miku/ray/ui/main/MainViewModel.kt`
- `app/src/main/java/com/miku/ray/ui/main/MainActivity.kt`
- `app/src/main/java/com/miku/ray/ui/main/GroupServerFragment.kt`
- `app/src/main/java/com/miku/ray/contracts/MainAdapterListener.kt`
- `app/src/main/java/com/miku/ray/ui/server/ServerCustomConfigActivity.kt`
- `app/src/main/java/com/miku/ray/handler/AngConfigManager.kt`
- `app/src/main/java/com/miku/ray/handler/MikuRayGroupFileManager.kt`
- `app/src/main/java/com/miku/ray/handler/MmkvManager.kt` (ONLY if needed for `"All"` tab scope)
- `app/src/main/java/com/miku/ray/ui/bottomsheet/ShareConfigBottomSheet.kt`
- `app/src/main/java/com/miku/ray/ui/main/ProxyGroupsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/main/ProxyMemberAdapter.kt`
- `app/src/main/java/com/miku/ray/dto/entities/ProfileItem.kt` (only if adding `configType` to `equals`)
- NEW test file: `app/src/test/java/com/mikubox/mihomo/MainActionsAndDedupTest.kt` (unique `instrumentedPackages`!)

## Verification & commit
- Write RED→GREEN vertical tests in `MainActionsAndDedupTest.kt` covering all fixes above.
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.MainActionsAndDedupTest" --tests "com.mikubox.mihomo.QrCodeExportTest" --tests "com.mikubox.mihomo.NativeProfileLifecycleAuditTest" --tests "com.mikubox.mihomo.UiFeedbackAndWeatherTest" --console=plain`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test results, and summary of each fix.

Placement: this machine (local), the user requested Orca orchestration for scanning and fixing all dead entries.
