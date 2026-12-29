# Round-5 Root-Cause & Test-Validity Remediation

Type: spec
Status: resolved

## Problem

Round-5 fixes landed 52 defect fixes across Go bridge/overlays, Kotlin core/services, and Kotlin UI/theme/weather. Audits Q1, Q2 and Q3 found that a subset of those fixes are **cover/adapter patches** or **weak/fake tests** rather than root-cause resolutions with real vertical slices. Project principle: always fix root causes, never cover or adapt around symptoms; every test must exercise observable behavior through public interfaces and fail when the production fix is reverted.

## Non-goals

- Do not re-litigate Round-5 findings already verified root-cause clean.
- Do not change public interfaces undeclared in this spec.
- Do not add dependencies.
- Coordinator must not edit production or test code directly; code changes happen only inside claimed tickets by worker agents.

## Source of truth

- Q3 report: `~/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q3_ui_rootcause_tests.md`
- Q1 report (9 findings): `.../scratch/round5/audit_q1_go_rootcause_tests.md`
- Q2 report (17 findings): `.../scratch/round5/audit_q2_core_rootcause_tests.md`

Tickets carry pointers to these reports, never pasted report bodies.

## Seam policy (agreed before ticketing)

Tests must use real public entrypoints and observable outcomes:
- Android window/dialog blur: `WindowBlurUtils.applyWindowBlur(window)` plus real `Dialog.show()`/`dismiss()` and view attachment state; assert overlay presence/absence and caller listener preservation — no reflection on `Window.Callback.getWrapped`, `Dialog.mDismissMessage`, or private fields.
- Preferences / theme import: MMKV preferences + real Material `Slider` dialog creation with off-step stored values, asserting no `IllegalStateException` and resulting preference values.
- Weather: real `WeatherHelper.getBody(url)` and a local HTTP/CONNECT server; assert HTTPS-only, dynamic proxy port, 407 challenge, and absence of `Proxy-Authorization` on HTTPS hops.
- Banner color extraction: real `BannerColorExtractor.extractAndSave(context, uri)` with content-URI images; assert persistence, bounded sampling, and cleanup on corrupt input.
- Search preferences: real `RecyclerView` click with attached + `NO_POSITION` positions and `SearchPreferenceFragment`/`SearchPreferenceActionView` state-saved paths.
- Go bridge/overlays: public bridge functions and overlay-applied behavior under `go test -race`; no private helper tautologies.

## Acceptance criteria

1. Every `NON_ROOT_FIX`, `REAL_BUG_OR_REGRESSION`, `BROKEN_VERTICAL_SLICE`, and `WEAK_OR_FAKE_TEST` item from Q1/Q2/Q3 is either fixed at its root or explicitly ruled out with evidence in the ticket's comments.
2. Every new/strengthened test fails when its production fix is reverted (revert-sensitivity demonstrated).
3. `go test -race -count=10`, full `:app:testDebugUnitTest`, `:app:lintDebug`, APK assembly, `tools/locale-coverage.py --ci`, and `eta34` CheckJNI device smoke all pass.
4. All commits use `Yuk1Org <admin@yuk1.org>` for author and committer, no personal identifiers.

## Ticket graph

- `01-window-blur-lifecycle` — Q3 F-01, R-01, W-01
- `02-slider-specs` — Q3 F-02, R-04, T-04 slider half
- `03-weather-cache-timezone` — Q3 F-03, F-07, T-01, T-04 forecast half
- `04-ui-races-and-search` — Q3 R-02, R-03, R-05, F-05, F-06, T-02, T-03, W-02..W-05
- `05-q1-go-rootcause` — Q1 findings
- `06-q2-core-rootcause` — Q2 findings
- [07-eta34-library](issues/07-eta34-library.md) — integrated device smoke readiness and per-round results

Parallelism = graph width. One ticket per worktree/branch/fresh context. Claim before editing. Hidden acceptance cases are authored outside the implementing worker.

## 集成验收记录

2026-12-29，Yuk1Org 在本地分支 `integration/round5-rootcause` 完成验收。01–06 通过 Standards 与 Spec 复核，集成于 `fe5d1fb`。设备验收修正 `622a42d` 合入 `37de620`。

- 主机在 `fe5d1fb` 实跑 Go race 十轮，通过 640 个顶层测试和 2,060 个子测试，30 次子进程入口保护跳过，零失败、零数据竞争。Go vet、语言资源检查和三个 ABI 的调试包构建通过。JVM 单测 56 套共 497 项全部通过。
- 07 只涉及设备测试和工单。复查 lint 为 0 错误、257 警告，测试包构建通过。eta34 连续十次 library 和随后八种模式均通过，18 次运行均在应用进程启用 CheckJNI。47 轮共核对 188 笔载荷和 96 条 TUN 连接。
- [设备验收记录](issues/07-eta34-library.md) 保留了原始失败、修复前对照、七组反例和生产状态语义的核查范围。
