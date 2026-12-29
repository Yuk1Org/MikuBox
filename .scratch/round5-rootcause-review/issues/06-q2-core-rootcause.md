# Ticket 06: Q2 Kotlin core/services/storage root-cause remediation

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q2_core_rootcause_tests.md` (17 findings)

## Root cause & required fixes (red → green, no covers/adapters)

1. **F1 [HIGH] MMKV profile-index lock incomplete**: make `SUB_IDS` and every `SUB_SERVERS_*` / `ORIGIN_*` mutation private behind one `withProfileIndexLock` transaction API. `removeSubscription` must delete subscription record, list entry, server payloads, origin snapshot, and selection inside one lock; `SettingsManager.saveSubscriptionsOrder`/`swapSubscriptions` and `initSubsList` must use the same transaction.
2. **F2 [HIGH] Group-file null-field checklist**: configure `JsonUtil` Gson with Kotlin-aware `InstanceCreator`/`JsonDeserializer` invoking real constructors and rejecting missing required fields; delete the `isNull` checklist in `MikuRayGroupFileManager.kt:129-141`.
3. **F3 [MEDIUM] Updater DTOs made nullable**: fix Gson construction centrally (F2); restore non-null `GitHubRelease`/`ReleaseVersionFile` fields with defaults, remove `orEmpty()`/`filterNotNull()` symptom guards in `UpdateCheckerManager`.
4. **F4 + F5 [MEDIUM] Process identity fails open**: `AngApplication` computes real process identity itself (`Application.getProcessName()` API 28+, `/proc/self/cmdline` or runningAppProcesses on API 24-27), fails closed when unresolved, and removes `protected open fun isMainProcess(): Boolean = true` + `MikuApp` override.
5. **F6 [HIGH] Row-delay single-flight drops refresh**: in `MikuRayProfileSync.kt:107-143`, record pending rerun when `refreshRowDetails` is called during flight; when probe finishes, if pending or captured revisions no longer match, start exactly one follow-up probe for current profile/revisions; publish delay only for current generation.
6. **F7 [MEDIUM] DNS fallback ipcidr silently drops whole override**: stop using `VpnRoutes.parse` as a side-effecting validator. Share only the delimiter splitter; validate DNS ipcidr with DNS/mihomo rules, reject/report bad tokens without erasing valid siblings.
7. **F8 [HIGH] `p01AndP06` never runs `Application.onCreate`**: start real `MikuApp` (or test app calling `super.onCreate`) under stubbed probe process name and package process name; assert public effects (WorkManager initialized only in main, no subscription scheduling in probe). No private field reflection.
8. **F9 [MEDIUM] `p03` bypasses `MikuVpnService` start**: drive connect/start through `MikuVpnService`/`VpnController`, supersede the start, assert public routing API. Do not invoke `onStarted` as test entrypoint.
9. **F10 [MEDIUM] CoreTestService active-batch spurious intents**: start real CoreTestService batch, deliver null/unknown intents, assert stays foreground, no `stopSelf`, finishes/cancels via public commands.
10. **F11 [HIGH] `p11` private VPN fields**: drive stats loop / notification exit line and `MSG_MEASURE_IP_SUCCESS`, force `ExitIpSnapshot` backoff, assert public exit line does not show unresponsive text; force real failures and assert change only after threshold. No private field reflection.
11. **F12 [HIGH] `n04` shadow lock counters**: replace with concurrent public mutators (`encodeSubscription`, `removeSubscription`, `encodeServerConfig`, `saveOriginServerList`, `restoreOriginServerList`, subscription reorder) and assert decoded consistency; no shadow lock counter assertions.
12. **F13 [MEDIUM] `p04N05N11` private `activeInstances`**: two instances, destroy one twice with throwing detach, assert no kill scheduled while second lives and exactly one kill after second destroyed (main looper).
13. **F14 [MEDIUM] `p07` private `saveCache` + prefs schema**: populate cache via public `state()` live path, go offline, assert `state().options`; change profile config and assert provider-only cached exits disappear. No private writer / prefs key assertions.
14. **F15 [MEDIUM] `o04` calls `evaluateRelease`**: stub `HttpUtil`/release URL, call `UpdateCheckerManager.checkForUpdate`, assert `CheckUpdateResult` for sparse release JSON, missing `version.json`, null asset entries.
15. **F16 [MEDIUM] `p08` in-flight flag never clears**: after first probe completes, change bridge delay and call `refreshRowDetails` again, assert public affiliation delay updates; also cover F6 pending rerun.
16. **F17 [MEDIUM] `n02` scalar edit only**: add aliased document cases for remove, list reorder, boolean/switch set, and add-entry; assert sibling alias/anchor unchanged.

Hidden acceptance cases authored outside the implementing worker.

## Exclusive file ownership

- `app/src/main/java/com/mikubox/mihomo/**/*.kt`
- `app/src/main/java/com/miku/ray/AngApplication.kt`, `handler/*.kt`, `service/*.kt`, `ui/server/{ConfigDocument,VisualConfigEditor}.kt`, `fmt/*.kt`, `dto/{GitHubRelease,ReleaseVersionFile}.kt`, `enums/*.kt`, `util/JsonUtil.kt`
- Tests: `app/src/test/java/com/mikubox/mihomo/Round5CoreServicesTest.kt`, `Round4ServicesStorageTest.kt`, `BackupAndThemeSafetyTest.kt` (core parts only)
- Do NOT touch `core/`, `WindowBlurUtils.kt`, `WeatherHelper.kt`, `MainViewModel.kt`, or slider dialogs.

## Verification

`ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5CoreServicesTest" --tests "com.mikubox.mihomo.Round4ServicesStorageTest" --tests "com.mikubox.mihomo.BackupAndThemeSafetyTest" --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. End with `worker_done` citing branch, commit hash, exact test counts, and revert-sensitivity check.

## Comments

### Verification against a880b9b

- F1 / F12. SettingsManager.saveSubscriptionsOrder and swapSubscriptions now transform the current index under MmkvManager.withProfileIndexLock. initSubsList rechecks under that lock. removeSubscription deletes records, payloads, selection, group totals and the entire origin snapshot in the same transaction. The raw SUB_IDS write is private. The locked encodeSubsList fixture entry remains @VisibleForTesting because eight calls in five existing test files seed their indexes through it. No production caller uses it. n04 pauses the input list at its first element, lets a second writer contend or finish, then asserts both decoded ids and the new record. Restoring SettingsManager alone lost the concurrent id, yielding [first] instead of [first, concurrent]. A second RED covered an origin snapshot left behind after the live list changed.
- F2 / F3 / F15. JsonUtil constructs group payloads, exported profiles, ProfileItem, subscriptions and release DTOs through explicit deserializers. Encrypted group import requires remarks and configType. Standalone ProfileItem retains its declared remarks default. checkForUpdate reads a loopback release endpoint, including sparse releases, null assets, missing asset responses and an absent versionCode. Removing the profile and release deserializers caused n14 and o04 to fail.
- F4 / F5 / F8. AngApplication and MikuApp use the same resolved process identity. NativeProfileProbe uses the shared resolver. p01AndP06 runs real application startup under unknown, probe and package names with an empty process list. WorkManager initialization, settings and seeding distinguish the paths. Subscription scheduling requires WorkManager and sits after the main-process gate. The test observes WorkManager availability, not an invocation count. Bypassing the gate initialized WorkManager in the unknown process.
- F6 / F16. refreshRowDetails coalesces overlapping requests and repeats on a stale generation even without another caller. Releasing ownership and checking for queued work share one critical section. p08 checks later refresh and pending rerun. revisionChangeAloneReplacesStaleDelay failed before the stale retry was added. Disabling the loop failed both tests.
- F7. AddressList shares delimiters. DNS validates individual IPv4/IPv6 prefixes and keeps valid siblings. Restoring all-or-nothing VPN parsing removed fallback-filter in p02.
- F9. p03 issues actual VPN start, stop and restart commands with native and tunnel operations stubbed. A public mode write holds routing contention. Removing the service generation predicate published a stale active profile.
- F10 / F13. p04 starts foreground batches, injects spurious intents and cancels through public commands. Reverting the active-batch guard stopped CoreTestService. Throwing detach and duplicate destruction exercise both instance orders. Destroying the newest instance first exposed a missing kill when the oldest instance exited last. Both services now capture the current generation as the count reaches zero. Independent removal of each one-shot guard scheduled a kill while another instance was alive. The main looper runs one pending task and then has no next task.
- F11. VPN stats beats exercise ExitIpSnapshot.getOutcome with actual backoff, failed probes and recovery. The test reads the posted notification, checks the third failure threshold and observes MSG_MEASURE_IP_SUCCESS. Counting suppression as failure changed the notification prematurely.
- F14. Live state() discovers provider exits, offline state() reuses them, and changed YAML invalidates them. The legacy fixture still checks old cache rejection. Ignoring the hash returned ProviderNode after a config change.
- F17. YAML editor UI tests cover scalar, switch, deletion, reorder and insertion. Disabling alias copy-on-write changed the anchor and failed both n02 tests.

### Test evidence

- Initial targeted RED for two additional cases produced 2 failures in 46 tests. The reverse-destruction RED produced 1 failure in 2 tests. Both passed after correction.
- Combined mutation run produced 13 failures in 46 tests. The original concurrent stress test survived that run. After adding the gated list, reverting only SettingsManager failed n04. Reverting only the CoreTestService or CountryCodeTestService destroy guard separately failed p04 in each run. All temporary mutations were restored.
- Exact targeted command above passed 46/46 with zero skipped, errors or failures. Round5CoreServicesTest 19, Round4ServicesStorageTest 16, BackupAndThemeSafetyTest 11.
- The coordinator authorized a scope extension in msg_276f49e7806c limited to NativeProfileLifecycleAuditTest.staleDelayFromPreviousExitDoesNotOverwriteLiveProfileRow and staleDelayFromPreviousSessionDoesNotOverwriteRestartedSameProfile plus required imports. The first full run had 458 passes and these two failures out of 460 across 54 suites. The old stubs returned the same value on every call, so an automatic retry could look like a stale write. Both tests now wait for the second probe to enter a bounded gate before the original assertNull, then release it, join the worker and verify exactly two calls and distinct current values (91 and 92). Finally blocks release both gates. Disabling automatic retry failed both tests at the gate. Publishing stale data before retry failed both original assertions (789 and 654). Restored run passed 2/2.
- The earlier handoff reported 458/458 and a previous failure. No retained failure record established the cause of that earlier run. The counts above come from fresh XML after adding two cases.
- Final :app:testDebugUnitTest --console=plain passed in 2m 44s. XML totals across 54 suites were 460 tests, 0 skipped, 0 errors and 0 failures. :app:lintDebug --console=plain passed with 0 errors and 256 warnings.

### Standards and Spec rework against 6800ff24

- F3 / F15. After fetching the asset, a temporary change discarded the parsed versionCode. Original o04 passed 1/1. Strengthened o04 failed 1/1 at “Higher versionCode must update without a tag”. The loopback GET returned HTTP 200 with installedCode + 1 after null, null-name and empty-name assets. checkForUpdate must return an update with empty version and notes and false pre-release. Tag, 404 and absent-code cases remain.
- F6 / F16. A separate mutation suppressed only same-generation pending probe publication. Original p08 passed 1/1. Strengthened p08 failed 1/1 with expected 66 but was 55. Four overlaps now produce one pending rerun. The second gate exposes 55, joining the worker establishes 66 and two calls, then a fresh refresh produces 77 and three calls. The routing change still checks 88. Both temporary edits were restored by finally blocks.
- F1. Coordinator extended ownership solely to MainViewModel.swapServer. A gated adapter snapshot lets a background MikuRayProfileSync.sync insert C during comparison. On unmodified production staleDragCannotOverwriteSyncedProfile failed 1/1. The C record existed, swap returned true and both the index and visible rows contained only the reversed original pair. The locked compare and swap now rejects stale order, then publishes current rows outside the lock. GREEN 1/1 includes a successful subsequent drag and moving C to another group. encodeServerConfig reads current membership and removes the old entry under the same lock as insertion. The remaining production encodeServerList caller seeds legacy migration in SettingsManager.
- F7. On unmodified production dnsPrefixesMatchMihomo failed 1/1. JSON omitted 64:ff9b::192.0.2.0/120 and ::ffff:192.0.2.1/120 and retained 10.0.0.0/+8, 10.0.0.0/08 and 10.0.0.0/-0. GREEN 1/1. Settings validation and JSON now share numeric parsing with strict decimal lengths and dotted IPv6 tails counted as two words. Mixed lists retain valid siblings in order.
- Restored targeted XML counts were 21 Round5CoreServicesTest, 16 Round4ServicesStorageTest and 11 BackupAndThemeSafetyTest. All 48 passed with zero skipped, errors or failures.
- Full :app:testDebugUnitTest and :app:lintDebug completed together in 2m 52s. XML across 54 suites showed 462 tests, 0 skipped, 0 errors and 0 failures. Lint reported 0 errors and 256 warnings. git diff --check passed.

## Answer

`c3c8f15` 补齐并发拖拽、混合地址前缀、无标签版本更新和同代补测写回。定向测试 48/48 通过。 Standards 与 Spec 复核通过，已纳入 [集成验收](../spec.md)。
