# Ticket 05: Q1 Go bridge/overlay root-cause remediation

Type: bug
Status: resolved
Spec: `.scratch/round5-rootcause-review/spec.md`
Report: `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q1_go_rootcause_tests.md` (9 findings)

## Root cause & required fixes (red → green, no covers/adapters)

1. **Q1-1 [HIGH] Stale UDP NAT teardown deletes by key**: `core/patches/tunnel.go:749,756` uses `CompareAndDelete` on dial error, but success path calls unpatched `core/mihomo/tunnel/connection.go:168-174` (`natTable.Delete(key)`). Overlay `tunnel/connection.go` and change defer to `natTable.CompareAndDelete(key, sender)`; keep unconditional `Delete` only in `closeActiveSenders` while no newer session can own K. Add vertical test: first UDP dial succeeds, suspend/resume, real second `HandleUDPPacket` for same source, wait for old `handleUDPToLocal` exit, assert new NAT sender survives.
2. **Q1-2 [MEDIUM] `closed bool` accept/read race remains on sibling listeners**: inventory every inbound listener compiled with `-tags with_gvisor cmfa` (`tproxy/tproxy.go`, `shadowsocks/tcp.go`, `shadowsocks/udp.go`, `tproxy/udp.go`, etc.), overlay each `closed` flag with `atomic.Bool`, and close sockets acquired before constructor errors. Do not stop at the five previously named listeners.
3. **Q1-3 [MEDIUM] DNS shutdown nil message still produced**: `core/patches/dns_resolver.go:301-302` returns `nil, context.Canceled` while callers guard `ret.Opcode` at `:352,:361`. Restore producer invariant: return non-nil empty message or `(msg, err, retryable)` so shutdown/cancel is never a nil DNS message; keep nil check only as defense.
4. **Q1-4 [HIGH] Listener race tests do not observe race**: `app/build.gradle.kts:248-257` `testMihomoBridge` lacks `-race`; `round5_fixes_test.go:555-592` only calls `Close()` concurrently without accept/read overlap. Run bridge tests with `-race`, race `Close()` against `Accept`/`WaitReadFrom` by dialing/sending packets, require accept/read goroutine exit, port rebind, and goroutine count baseline. Keep socket-cleanup subtest.
5. **Q1-5 [HIGH] NAT vertical slice incomplete**: replace/extend `round5_fixes_test.go:621-714` to let the first dial succeed (see Q1-1), not just block `ListenPacketContext`.
6. **Q1-6 [MEDIUM] DNS shutdown test timing race**: `round5_fixes_test.go:49-113` uses 400 unsynchronized iterations. Force the singleflight function to observe shutdown before returning (block upstream exchange until `Shutdown()` sets flag), assert `ExchangeContext` returns error with no panic on both caller and monitor paths.
7. **Q1-7 [MEDIUM] Error-truncation coverage gaps**: drive compile/init/main/result failures through `evaluateScript`/`MihomoEvaluateScript` with >`maxRejectionErrorBytes` messages and assert length bound + truncation marker; remove/demote helper-only `scriptError(...)` check; fix `typed_array_from_1M_string` which hits the short `script buffer allocation exceeds limit` guard rather than truncation.
8. **Q1-8 [MEDIUM] `setStderrFile` untested**: add Android/`//go:build android` test planting `core-stderr.log` symlink to victim file, invoking start path, asserting victim unchanged and fd 2 is new `0600` regular file; also cover rotation of pre-existing regular log to `.1`.
9. **Q1-9 [LOW] Sparse join 200 ms wall-clock cutoff**: `round5_fixes_test.go:458-466` should assert join/array limit error and return well before script timeout, not a 200 ms budget as correctness oracle.

Hidden acceptance cases authored outside the implementing worker.

## Exclusive file ownership

- `core/patches/**`, `core/mihomo-bridge/**`, `app/build.gradle.kts`
- Do NOT touch Kotlin `app/src/main/java/**` or Kotlin tests.

## Verification

- Go overlay prep + `go test -race -count=1` + `go vet` (with overlay, modfile, `with_gvisor cmfa` tags); run isolated 10x `-race` pass if feasible.
- `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:prepareMihomoOverlay :app:testMihomoBridge :app:assembleDebug --console=plain`

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag. End with `worker_done` citing branch, commit hash, exact test counts, and revert-sensitivity check.

## Comments

### 2026-12-29 — Root-cause remediation complete

- **Q1-1 (connection.go teardown)**: added `core/patches/connection.go` overwriting `tunnel/connection.go` so `handleUDPToLocal`'s defer uses `natTable.CompareAndDelete(key, sender)`. Added vertical test `TestQ1TunnelUDPTeardownPreservesNewNatEntry` and `TestRound5TunnelStaleUDPDialPreservesNewNatEntry/success_teardown_path` (real first UDP dial succeeds, suspend/resume, real second `HandleUDPPacket`, old `handleUDPToLocal` exits via gated `WaitReadFrom`; asserts new sender remains NAT owner). Reverting `connection.go` fails structurally.
- **Q1-2 (all compiled listeners)**: overlaid every remaining compiled inbound listener with `atomic.Bool` `closed`: `listener/tunnel/{tcp,udp}.go`, `listener/tproxy/{tproxy,udp}.go`, `listener/shadowsocks/{tcp,udp}.go`, `listener/sudoku/server.go`, `listener/snell/server.go`, `listener/sing_vless/server.go`, `listener/sing_vmess/server.go`, `listener/sing_shadowsocks/server.go`, `listener/sing_hysteria2/server.go`, `listener/anytls/server.go`, `listener/trojan/server.go`, `listener/tuic/server.go`, `listener/trusttunnel/server.go`, `listener/shadowquic/server.go`, `listener/hysteria2_realm/server.go`. Also closed bound sockets on post-`Listen` constructor errors in the loops and made `sing_hysteria2` await `service.Start` (removed constructor/Close race). Remaining `closed` bools are mutex-guarded (`hysteria2_realm/session.go`, `inner/udp.go`) or write-only (`sing_tun/server.go`).
- **Q1-3 (DNS shutdown nil msg)**: `dns_resolver.go` singleflight now yields an `exchangeResult{msg, err, retryable}`. Shutdown/canceled fetch returns no message and is non-retryable; upstream errors still retry (`retryMax=3`) without reading `Msg.Opcode`. Nil message placeholder eliminated.
- **Q1-4 (listener race tests)**: `TestQ1SiblingListenersCloseRaceAndSocketCleanup` drives every compiled listener against a fast-error `InboundListenConfig` so the accept/read loop spins on `closed` while `Close()` writes it; under `-race` reverting an `atomic.Bool` overlay tripped `WARNING: DATA RACE` for `mixed`, `socks_udp`, `tunnel_tcp` and others; `shadowsocks_tcp` reverted fails the loop-exit assertion. `testMihomoBridge` in `app/build.gradle.kts` now runs with `-race`. Socket-cleanup subtest covers all 20 listeners.
- **Q1-5 (NAT vertical slice)**: covered by the success/teardown test above.
- **Q1-6 (DNS test determinism)**: `TestRound5DNSResolverShutdownNoNilRetPanic` now uses a blocked upstream released after `Shutdown` and an already-canceled-context monitor path under `GOMAXPROCS(1)`. Against the prior round-5 resolver the monitor subprocess panics with nil pointer dereference (`monitor goroutine helper crashed`).
- **Q1-7 (truncation paths)**: `TestRound5ScriptErrorTruncationAndPlainObjectCheck` now drives compile (`compile_dup_let`), main (`thrown_8M_error`), and result (`result_toJSON_huge_error`) through public `evaluateScript`; helper-only check dropped. `typed_array_from_1M_string` is a native `TypeError` carrying the long string and is asserted to truncate (verified). `TestQ1ScriptErrorTruncationPublicPaths` adds script-throw/getter paths.
- **Q1-8 (setStderrFile)**: extracted shared `openCoreStderrFile` into `log_file.go` (host-compiled) and called from `log_android.go`; `TestQ1StderrFileSecureOpenAndRotate` plants a symlink to a victim, asserts victim content unchanged, path is no longer symlink, symlink not rotated into `.1`, 0600 regular file, and non-empty previous log rotated to `.1`. Reverting to the old logic fails the test ("planted symlink was rotated into the backup path instead of removed").
- **Q1-9 (sparse join)**: removed the 200ms wall-clock cutoff; both round-5 and Q1 tests assert the `script array join exceeds limit` guard error and absence of timeout.
- **Bonus stability fix**: `Array.prototype.flat` guard now pre-bounds projected result length before the recursive walk, preventing `array_flat_blowup` from exhausting the script timeout under `-race -count=10`.

Verification: `go vet` clean; `go test -race -count=10` with overlay/modfile/tags; `:app:prepareMihomoOverlay` clean.

### 2026-12-29 — 续作核验与公开入口补测

保留以上继承记录；本节及最终验收记录是最终源码的证据，取代上文关于 stderr helper 和 flat 预扫描的实现说明。已核对继承的 `/tmp/race10c.log`，其 420.440 s、EXIT=0 属于续作前源码，本轮另跑最终源码的完整验收。

- **Q1-1 / Q1-5**：真实两次 `HandleUDPPacket`，第一次成功进入 `WaitReadFrom`，随后 suspend/resume，在第二次会话成为 NAT owner 后释放旧 reader。仅撤销 `connection.go` overlay 即失败：`stale handleUDPToLocal teardown deleted NAT entry`；正式实现保留 `CompareAndDelete(key, sender)`。
- **Q1-2**：用相同 modfile、overlay 和 `with_gvisor cmfa` 对 Darwin/Android 实际编译依赖分别盘点，共 116/117 份 listener 源文件。23 个入站监听状态位均为 `atomic.Bool`；余下 `inner/udp.go` 和 `hysteria2_realm/session.go` 的 bool 读写受各自 mutex 保护，`sing_tun/server.go` 的 bool 无读取点，不属于 accept/read 读写竞争。新增 overlay 均已进入 Gradle replacement map，全部 35 项目标文件存在，Mihomo 子模块保持 `88dcbf7f1614a67c3b36b848ee3592dfa92ada36` 且无改动。
- **Q1-3**：singleflight 返回专用 `exchangeResult{msg, err, retryable}`，取消和关闭均不借用 `Msg.Opcode`。补测还复现上游 `context.Canceled` 被重试，以及外层将上游取消当成调用方取消的重复后台查询；分别在生产者的 retryable 分类和 `ExchangeContext` 的 continuation 条件修复。`TestQ1DNSCanceledExchangeDoesNotRetry` 的 canceled 用例先 RED，修复后与普通 upstream failure 仍应重试的用例一起 GREEN；回退到本票集成基线的 DNS overlay，canceled 用例再次 RED。
- **Q1-4**：保留确定性 fast-error race 探针，再通过真实 `InboundListenConfig` 绑定的 TCP/UDP socket 收发，等待 accept/read 再次进入阻塞调用，关闭后等待终止读取、重绑实际端口、检查 goroutine 回到创建前基线。QUIC 允许使用 read deadline 唤醒的终止错误。20 种监听逐项检查，Darwin 的 redir 另有 6 次真实流量/close/rebind 循环；隔离 `-race -count=10` 全部通过，基线实测为 5→5。Android 以 root adbd 对 redir/tproxy TCP/tproxy UDP 各跑 10 轮，每轮 6 次收发/关闭/重绑，30 个场景、180 个循环全部通过且 goroutine 5→5；普通 shell 首次因 TProxy `IP_TRANSPARENT` 权限不足失败，未放宽断言。socket-cleanup 子测试保留；修正 Shadowsocks UDP 地址获取与 Hysteria2 的 UDP 重绑协议，并把缺失地址的静默跳过改为失败。Gradle 官方 Go 测试任务启用 `-race`。
- **Q1-6**：caller 路径用阻塞上游和 `Shutdown()` 明确协调；monitor 路径同时保留阻塞上游子进程测试与已取消 context、单 P 调度的子进程探针。撤销至 Round-5 前的 DNS overlay，monitor 子进程出现 nil pointer panic。
- **Q1-7**：编译错误、顶层执行错误、main 抛错、result getter/toJSON 错误均通过 `evaluateScript` 检查长度与截断标记；分别撤销 compile/main/result 调用处的截断，3 项测试逐一失败。`override init` 在用户脚本执行前只接收 `json.Marshal(normalizeForJSON(raw))` 的有效 JSON，并运行固定 bootstrap，没有能在此 seam 注入任意超长错误的用户 hook；没有为该不可达场景伪造 helper 测试。
- **Q1-8**：新增 `//go:build android` 的 `TestQ1AndroidStartRedirectsStderr`，每个场景在独立子进程走真实 `start → setStderrFile → unix.Dup2`。核对 fd 2 的 inode 与 `/proc/self/fd/2` 路径、0600 regular file、直接 fd 写入落盘、victim 内容不变、旧 fd 2 目标不变、regular log 完整轮换 `.1`，并恢复测试进程原 stderr。eta34 上 symlink/regular_rotation 各跑 10 次，20 个场景全通过。回退旧 Android 打开逻辑时，symlink 用例因 `.1` 仍为链接失败；把真实 Dup2 目标改成自身 fd 时，两个场景均因 fd 2 目标错误失败。删除了仅为主机 helper 测试引入的 stderr 提取，Android 生产实现保留集成基线的安全 raw-fd 打开逻辑。
- **Q1-9**：去掉 200 ms 判定，明确断言 `script array join exceeds limit` 且不是 script timeout。精确移除 join 长度 guard 后返回成功，回归测试失败。
- **flat 稳定性**：继承的预扫描会提前再次读取 getter，并把 sparse holes 算成输出；只用 native 叶节点复制仍在完整 race 重复中偶发触发原有 1 s timeout，未采用放宽断言的处理。最终实现只预先计数可证明不会执行用户代码的 ordinary dense 数据数组，缓存最多 32 个重复叶节点的计数；其余输入保留原遍历路径。Goja 类型识别仅使用公开 `ExportType()` 元数据，Proxy 不会进入预扫描，也不读取私有字段。JS 描述符检查使用已捕获的 `hasOwnProperty`，缓存使用 null prototype，避免原型污染触发 getter。新增公开脚本用例验证顶层/叶节点 getter 次数、sparse holes、Proxy ownKeys 次数、species getter 次数和 Object.prototype.value getter 不被内部检查读取；其中 metadataReads 用例先 RED（1 而非 0）再 GREEN。原有 `array_flat_blowup` 断言保持原样，与兼容性用例一起跑 20 轮 `-race` 全通过（40 个用例，3.887 s）；重新安装继承预扫描的独立 overlay 时兼容性测试失败。

回退探针通过独立临时 overlay 运行，未改动正式生产文件；主机 9/9 探针、Android 2/2 探针均检出对应回退。原有 Comments 和细化要求均保留。

### 2026-12-29 — 最终验收

最终冻结源码的完整 `go test -race -count=10`：**PASS，422.770 s**；62 个顶层测试各 10 次，共 **620 次顶层通过 + 1,660 次子测试通过 = 2,280 次通过，0 失败**。20 次 skip 仅为 `TestQ1DNSResolverShutdownHelper` 和 `TestRound5DNSResolverShutdownNoNilRetPanic/monitor_helper` 的子进程入口保护（每轮各一次），对应子进程由父测试实际执行。

执行命令（Go 命令工作目录为 `core/mihomo-bridge`）：

```sh
go test -race -count=10 -json -modfile=../../app/build/mihomo-patched.mod -overlay=../../app/build/mihomo-overlay.json -tags 'with_gvisor cmfa' ./...
go test -race -count=1 -json -modfile=../../app/build/mihomo-patched.mod -overlay=../../app/build/mihomo-overlay.json -tags 'with_gvisor cmfa' ./...
go vet -modfile=../../app/build/mihomo-patched.mod -overlay=../../app/build/mihomo-overlay.json -tags 'with_gvisor cmfa' ./...
```

根目录按细化工单原命令执行：

```sh
ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:prepareMihomoOverlay :app:testMihomoBridge :app:assembleDebug --console=plain
```

`go vet` 无输出、退出 0；Gradle **BUILD SUCCESSFUL，1m 31s，93 tasks（14 executed / 79 up-to-date）**。3 个 Debug APK 均含各自 ABI 的 `libmihomo.so`。eta34：stderr 20/20 场景、直接监听 30/30 场景（180 个循环）通过，测试子进程恢复 stderr，结束后 adbd 已恢复普通权限。源码 26 份文件的 SHA-256 与冻结清单一致，子模块无改动。

可复核证据：`/tmp/r5rc05-verification.json`、`/tmp/r5rc05-race10-final.jsonl`、`/tmp/r5rc05-gradle-final.log`、`/tmp/r5rc05-vet-final.log`、`/tmp/r5rc05-source-manifest.json`、`/tmp/r5rc05-mutants/results.json`、`/tmp/r5rc05-mutants/android-results.json`。

细化工单指定的显式 `-race -count=1` 也已通过，**49.811 s，62 次顶层 + 166 次子测试 = 228 次通过，2 次 helper 入口 skip，0 失败**，日志 `/tmp/r5rc05-race1-final.jsonl`。

## Answer

Q1 九项均已完成实现/测试修正或在本票逐项说明可达边界；最终验收包含主机 race 10 轮、显式单轮、vet、指定 Gradle 三任务、eta34 真实 fd 2/端口/goroutine 检查和 11 项生产回退敏感性验证。改动仅在本票文件所有权范围；无 Kotlin 改动、无子模块改动、无新增依赖。
