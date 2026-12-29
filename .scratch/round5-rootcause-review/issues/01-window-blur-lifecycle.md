# Ticket 01: WindowBlurUtils attach-driven lifecycle

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-01, R-01, W-01

## Root cause

`WindowBlurUtils.applyWindowBlur(window)` eagerly adds the overlay `BlurView` to the host Activity `decorView` before the dialog's `window.decorView` is attached to WindowManager. Because `onViewDetachedFromWindow` never fires for a view that was never attached, Round-5 bolted on three fragile adapters: `unwrapDialog` reflection (`getWrapped`), private `Dialog.mDismissMessage` reflection, and a single-shot `decorView.post` poll. These silently clobber caller `OnDismissListener`s (e.g. `TestProgressDialogController.kt:69-74`), skip cleanup on `setDismissMessage`, double-wrap on `DialogFragment`s via `BaseActivity.onFragmentStarted()`, and drop blur on delayed `show()`.

## Required root-cause design

1. Register a single idempotent `View.OnAttachStateChangeListener` on `dialogDecor = window.decorView`, replacing any previously installed listener via a view tag/keyed map so repeat calls do not stack.
2. Add the overlay to `activity.window.decorView` **inside `onViewAttachedToWindow(v)`** (or immediately if `dialogDecor.isAttachedToWindow` is already true at call time, e.g. `onStart()`), and remove it **inside `onViewDetachedFromWindow(v)`**, self-removing the listener.
3. Represent active overlays with tagged/ref-counted tokens on the Activity `decorView` so stacked dialogs do not delete each other's overlay on close.
4. Delete `unwrapDialog`, `attachDismissCleanup`, `mDismissMessage` reflection, `decorView.post` polling, and the `applyWindowBlurWithCleanup` closure plumbing. Verify all callers still compile (`showBlur()` currently uses the closure — route it to `applyWindowBlur`).
5. Never touch callers' `OnDismissListener` or `setDismissMessage`.

## Agreed seams & vertical tests (red → green)

Replace `Round5UiLifecycleTest.kt:455-510` (`windowBlurUtilsRemovesOverlayWhenDismissedBeforeAttach`, which currently locks in eager attach) with tests that:
- call `applyWindowBlur(dialog.window)` before `show()`, assert overlay **absent**;
- call `dialog.show()`, assert overlay **present**;
- call `dialog.dismiss()`, assert overlay **removed**;
- install a caller `OnDismissListener` / `setDismissMessage` and assert both survive `applyWindowBlur` + dismissal;
- cover `dismiss()` before `show()`, delayed `show()` after >1 looper turn, and stacked dialogs with attach-driven lifecycle.

Hidden acceptance cases will be authored by a non-implementing reviewer.

## Exclusive file ownership

- `app/src/main/java/com/miku/ray/util/WindowBlurUtils.kt`
- `app/src/main/java/com/miku/ray/util/TestProgressDialogController.kt` (only if needed to remove now-unnecessary caller workaround)
- `app/src/test/java/com/mikubox/mihomo/Round5UiLifecycleTest.kt` (only the `windowBlurUtils...` test)

Do not touch any other files.

## Verification

`ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5UiLifecycleTest" --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. Report `worker_done` with branch, commit, test counts, and revert-sensitivity note.

## Comments

Acceptance re-review of 1aa7161 found regressions and test gaps; redo addresses:

1. **Fallback blur dim flag regression** — `activateSession` now clears `FLAG_DIM_BEHIND` once the fallback overlay is actually added (remembering whether the window owned the flag), and `deactivateSession`/`restoreDimFlag` adds it back when the session releases its token/overlay. Observable assertions added in `windowBlurUtilsFallbackOverlayClearsAndRestoresDimBehindFlag`, `windowBlurUtilsAlreadyAttachedDialogAppliesOverlay` and `windowBlurUtilsShowBlurKeepsCallerListenerAndAttachLifecycle` on `window.attributes.flags`.
2. **System-blur fallback removal dropped shared overlay while leaving sessions active** — `removeFallbackBlurOverlay` now walks all fallback sessions on the host decor: active sessions lose `active`, restore their dim flag, and still-attached dialogs are migrated to native blur (`FLAG_BLUR_BEHIND` + `blurBehindRadius`); if native blur cannot apply they are reactivated onto the fallback overlay. Attached sessions stay registered inactive so a later `applyWindowBlur()` can recover fallback blur; detached sessions are removed. Vertical test `windowBlurUtilsSystemBlurFallbackRemovalMigratesAttachedSession` covers A showing with fallback, B applying native blur, then A re-applying/attached.
3. **WeakHashMap value strongly held dialogDecor key** — `BlurSession` now stores only `WeakReference`s for dialog decor, host decor and dialog window, so an unshown dialog dropped by the caller can be collected. Observable weak-reference GC test `windowBlurUtilsUnshownDialogDoesNotRetainDecor`.
4. **Already-attached branch untested** — added `windowBlurUtilsAlreadyAttachedDialogAppliesOverlay` with real `dialog.show(); applyWindowBlur(dialog.window)`, verifies immediate overlay attach, overlay reuse on re-apply, dim flag clear/restore, caller listener preservation and detach cleanup.
5. **Revert sensitivity** — `windowBlurUtilsPreservesCallerOnDismissListener` now installs its listener after `applyWindowBlur` (mirroring `TestProgressDialogController`); pre-show overlay-absence assertions were added to the dismiss-message, dismiss-before-show, repeated-apply and listener tests so they lock in the attach-driven lifecycle. Reverting `WindowBlurUtils.kt` to `a880b9b` fails all 12 `windowBlurUtils*` tests; reverting only to `1aa7161` fails the 3 new regression tests (dim flag, leak, system-blur migration).
6. **Scope** — only `WindowBlurUtils.kt`, `Round5UiLifecycleTest.kt`, and this ticket were modified.
7. **Final acceptance redo (on 05418e3) — pending pre-show session lost to native-blur takeover** — `BlurSession` now tracks `everAttached` (set in `onViewAttachedToWindow` or when `decorView.isAttachedToWindow` at registration) so `removeFallbackBlurOverlay` only purges sessions that were attached and have since detached; pre-show sessions keep their attach listener and session, attach-triggered activation still works, and a session still awaiting its first attach is skipped by migration (and `continue`d if `isAttachedToWindow` flips before the callback runs). Observable test `windowBlurUtilsPreShowPendingSessionSurvivesNativeBlurTakeover`: `applyWindowBlur(A.window)` before show, then B applies native blur, then `A.show()` asserts A has fallback overlay or `FLAG_BLUR_BEHIND`. Reverting only `WindowBlurUtils.kt` fails this test with `fallbackOverlay=false, nativeBlur=false`.
8. **Final acceptance redo (on 05418e3) — `FLAG_BLUR_BEHIND` left set when recovering fallback blur** — `activateSession` now clears `FLAG_BLUR_BEHIND` when it activates the fallback overlay (remembering whether the window owned it as `clearedBlurFlag`), and `deactivateSession` restores it via `restoreWindowFlags` alongside `FLAG_DIM_BEHIND`. Recovery assertion added to `windowBlurUtilsSystemBlurFallbackRemovalMigratesAttachedSession`; reverting only `WindowBlurUtils.kt` fails it with `Restoring fallback blur must clear FLAG_BLUR_BEHIND left by system blur`.
9. **Verification (redo)** — `:app:testDebugUnitTest --tests "com.mikubox.mihomo.Round5UiLifecycleTest"`: 20 tests, 0 failures. Revert-sensitivity: with the production fix reverted the 2 new tests fail (18 pass, 2 fail), with the fix restored all 20 pass. Scope: only `WindowBlurUtils.kt`, `Round5UiLifecycleTest.kt`, and this ticket modified.
10. **Final acceptance fix — pending pre-show session not cancelled when the same window later chooses a non-fallback mode** — `applyWindowBlur` now calls `cancelPendingFallbackSession(window)` in both the blur-disabled branch and the native-blur success branch. It looks up `sessions[window.decorView]` only, and if that session is still pending (`!everAttached`) removes it and its attach listener. Pending sessions for other windows are untouched, so `windowBlurUtilsPreShowPendingSessionSurvivesNativeBlurTakeover` still passes. Tests: `windowBlurUtilsPreShowSessionDroppedWhenLaterCallDisablesBlur` and `windowBlurUtilsPreShowSessionDroppedWhenLaterCallUsesNativeBlur`. Verification on this branch: 22 tests, 0 failures; with `WindowBlurUtils.kt` reverted to 7dce4f0, the 2 new tests fail (20 pass, 2 fail).
11. **Cancellation during attach dispatch (0c33862)** — A caller registered before fallback disables blur and reapplies it once during attach. View still dispatches the removed listener from its snapshot. The callback now checks session identity before marking it attached or activating it, covering cancellation and replacement. In windowBlurUtilsCancellationDuringAttachSkipsQueuedFallback, both show and dismiss yielded (overlay, DIM, BLUR) = (true, false, false) before the fix and (false, true, false) after. Full Round5UiLifecycleTest passed 22/23 initially, 23/23 fixed, 22/23 with only the production change reverted (same failure), and 23/23 restored with build cache disabled.

## Answer

窗口模糊会话按附着状态管理。首次附着期间取消会话后，旧回调无法重新创建浮层。最终修复 `9344276`，定向测试 23/23 通过。 Standards 与 Spec 复核通过，已纳入 [集成验收](../spec.md)。
