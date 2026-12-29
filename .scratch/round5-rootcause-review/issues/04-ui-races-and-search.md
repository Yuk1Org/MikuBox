# Ticket 04: UI concurrency, masking, and vertical test integrity

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — R-02, R-03, R-05, F-05, F-06, T-02, T-03, W-02..W-05

## Root cause & required fixes

1. **R-02** `MainViewModel.refreshAllGroupCaches()` publishes unlocked MMKV snapshots without re-checking `reloadGeneration.get() != generation` inside `synchronized(this)`; `reloadJob` is unsynchronized/non-volatile. Pass `generation` into `refreshAllGroupCaches(generation)` and guard inside the lock; guard `reloadJob` read/cancel/assign under the lock or via `AtomicReference<Job?>`.
2. **R-03** `SensorTextController.maskServer` treats any `host:port` as IPv6, leaking full hostname and port. Distinguish `count { it == ':' } >= 2` for IPv6 and mask the host via `maskHostOrIpv4(host)` for `host:port`.
3. **R-05** `SearchPreferenceActionView.removeFragment()` nulls `searchFragment` even when removal was skipped due to `isStateSaved()`. Move the null assignment inside `if (!fm.isStateSaved())`.
4. **F-05** Delete dead private overloads `SettingsActivity.saveCustomBannerCharacter(Uri)` and `UiSettingsActivity.queryDisplayName(Uri)`; apply shared `applicationContext` capture + `isAdded`/`context ?: return@launch` guards to `BannerSettingsActivity.kt` (and audit `AboutUpdateActivity.kt`).
5. **F-06** `SnowflakesView` swaps `animationGeneration` to `AtomicLong` without fixing the actual cross-thread mutable `lastFrameTime`/`windTimeMs`. Move both into local state owned by each animation `Runnable` created fresh per `startAnimation()`, keeping the existing attach/visibility guards.
6. **T-02** Replace `bannerColorExtractorCalculatesSafeInSampleSizeForLargeImages` with a real vertical test calling `BannerColorExtractor.extractAndSave(context, uri)` on a content-URI image (bounded sampling, `onDone(false)` on null/corrupt stream, `PREF_BANNER_COLOR` persistence, `bitmap.recycle()`).
7. **T-03** Add package-local Robolectric tests under `com.miku.ray.ui.preference.preferencesearch` (no reflection) covering valid vs `NO_POSITION` clicks via a laid-out `RecyclerView`, plus `SearchPreferenceFragment`/`SearchPreferenceActionView` state-saved and recreation paths.
8. **W-02** Replace private `BlurView.blurController` reflection with observable `ViewTreeObserver` teardown assertions (`OnPreDrawListener` stops firing after `destroy()`, `algorithm.destroy()` ran once); verify `BlurBottomStatusController.destroy` removes `BlobView` and `MainActivity.onDestroy()` leaves `bindingDelegate` uninitialized.
9. **W-03** Remove `AtomicLong` private field type assertion in `snowflakesViewDoesNotStartAnimationWhenVisibleWhileDetached`; drive `visibility = GONE` then `VISIBLE` while detached, then attach/detach and verify animation lifecycle.
10. **W-04** Use seeded `ParticleGenerator(Random(0))` in package `com.miku.ray.particlesdrawable.engine` instead of reflection; add `NaN`/`Infinity` `fontScale` cases to `BaseActivity` via Robolectric lifecycle.
11. **W-05** Trigger `viewModel.cancelCountryCodeTest()` inside `Round4ShadowMmkv.onDecodeString` instead of mutating private `activeCountryCodeTestId` by reflection, and assert `MSG_COUNTRY_CODE_START` is never sent.

Hidden acceptance cases authored outside the implementing worker.

## Exclusive file ownership

- `app/src/main/java/com/miku/ray/ui/main/MainViewModel.kt`
- `app/src/main/java/com/miku/ray/util/SensorTextController.kt`
- `app/src/main/java/com/miku/ray/widget/SnowflakesView.kt` (threading only; `configure()` clamp owned by Ticket 02)
- `app/src/main/java/com/miku/ray/ui/preference/preferencesearch/*.java` + new package-local test under `app/src/test/java/com/miku/ray/ui/preference/preferencesearch/`
- `app/src/main/java/com/miku/ray/ui/preference/activity/{SettingsActivity,UiSettingsActivity,BannerSettingsActivity,AboutUpdateActivity}.kt`
- `app/src/main/java/com/miku/ray/util/BannerColorExtractor.kt` (only if vertical test exposes a real bug)
- `app/src/test/java/com/mikubox/mihomo/Round5UiLifecycleTest.kt`
- `app/src/test/java/com/mikubox/mihomo/Round5ThemeWeatherTest.kt` (`snowflakesView...`, `particleGenerator...`, `baseActivity...` only)

Do not touch `WindowBlurUtils.kt`, `WeatherHelper.kt`, `WeatherForecastActivity.kt`, or slider dialogs.

## Verification

`ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5UiLifecycleTest" --tests "com.mikubox.mihomo.Round5ThemeWeatherTest" --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. Report `worker_done` with branch, commit, test counts, and revert-sensitivity note.

## Comments

- R-02 (high). Both asynchronous reload paths check generation and swap the job under the generation monitor. A stale caller cancels its own job. Synchronous subscription changes detach the previous job under that same lock. An inline isRefreshing observer starts the second refresh before the first publishes, and the test verifies job completion, cache and list contents.
- T-03. Removed the reflective search test. Package-local tests check null-safe history equality and hashing, then click a laid-out row before and immediately after dataset invalidation to exercise valid and NO_POSITION dispatch.
- T-03. After ActivityController.recreate(), a history click on the restored fragment must populate the new action view before focus or typing can repair the listener. The test also checks the resulting search list.
- W-02. Interrupt main layout inflation at its root, dispatch the missed AndroidX create event, and destroy through ActivityController. Assert one inflation attempt and a destroyed activity. Keep the observable blur cleanup checks.
- Negative controls. Restoring unconditional job swaps and wiring the test host with only the two activity assignments from setActivity caused exactly two failures in 17 tests. The newer job was cancelled and the restored query was empty instead of appearance.

## Answer

`39a61ca` 在同一把锁内校验代次并替换刷新任务。独立移除搜索历史重绑定后仅目标用例失败，恢复后 6/6 通过。 Standards 与 Spec 复核通过，已纳入 [集成验收](../spec.md)。
