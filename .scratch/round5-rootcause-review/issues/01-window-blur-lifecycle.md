# Ticket 01: WindowBlurUtils attach-driven lifecycle

Type: bug
Status: ready-for-agent
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md` — F-01, R-01, W-01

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
