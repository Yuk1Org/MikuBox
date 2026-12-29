# R5RC eta34 library 集成设备验收返工

Type: task
Status: resolved
Owner: Yuk1Org
Base: fe5d1fbc2cb4d0133c17777de19315016b8c966c
Branch: fix/r5rc-eta34-library

## 范围

修复 RuntimeSmokeInstrumentation 的逐轮结果可靠性，诊断专用 eta34 上的间歇网络失败，并用最终测试 APK 完成连续设备验收。仅允许修改本票、RuntimeSmokeInstrumentation.kt，以及证据确需的 NetworkProbeActivity.java 或 tools/runtime-network-fixture.py。生产代码、已有六票、原集成引用不变；不推送、不打标签、不清数据、不派发 worker。

## 已知事实

- 原始验收共 13 次有效执行，library 六次四过两败；05 首次重连 direct_393216 读超时，11 第二次重连 direct_65536 reset。后二轮同时重启 fixture 并强停探针，不能归因。
- 11 的实际 MikuNetworkProbe Bundle 在 direct_65536 失败后 break，未执行 direct_393216；instrumentation 使用 output.putAll 后保留旧轮 PASS。11 的两轮重连只有 QA-RELAY 新连接，无 10.10.14.1 到 18081 的新 DIRECT；05 失败轮有一条新 DIRECT，不能判为相同原因。
- 原始设备证据：系统临时目录 r5rc-eta34-checkjni-jvlyi19u；主机门禁：r5rc-integration-283houng/integration-summary.json。
- 应用 APK 固定 SHA-256：66e75fde10a7fbd8be3c97483bdf61cb5cf1796355bc522f630838349392822d。基线测试 APK 已独立保存在本轮证据目录 baseline/app-debug-androidTest.apk，核验 SHA-256 为 2d5f5ced7fbffff5be53d78e48285eefe5cecbbfef4ce945aa01aab91a070f0b。

## 验收

- [x] 当前广播独立 Bundle；逐项验证 4096/65536/393216 DIRECT 与 18082 双向有效载荷；拒绝缺失、过期、延迟结果；错误包含轮次、实际阶段及原错误。
- [x] 用受控反例或原始记录重放证明缺字段不能绿，保留输出协议、脚本切换、三次重连及原负载/超时/断言强度。
- [x] 单变量诊断，记录外部 UID/PID、连接新建/复用、请求回显实际字节和时间顺序；仅修复经证实的测试/fixture 根因，生产问题提交协调者。
- [x] 最终源码构建 androidTest APK；安装前后应用哈希相同；CheckJNI 实际启用；固定十次 library 连续验证后运行原八模式，保留全部成败和独立逐轮网络证据。
- [x] 恢复自有临时环境，保留日志；git diff --check，双身份前后核验并仅提交允许文件（提交核验记录在独立报告目录）。

## Comments

- 2026-12-29：建立并认领。工作区初始干净，原 integration/round5-rootcause 位于基线提交。证据目录：/var/folders/mw/tk4nbqr949v8s1mygn_ndnz40000gn/T/r5rc-eta34-rework-24llm9yj。

### 结果可靠性与反例

- 每轮 UUID、独立 Bundle、只接收一次当前结果；忽略旧标识广播。新轮启动前清除上一轮顶层字段，历史结果带轮次。严格验证测试 UID、有效 PID、三种 DIRECT 的 PASS 和 18082 的精确双向 PASS；错误包含轮次、实际失败阶段及原 failure。
- 原 11 重放复现旧 direct_393216 残留。受控缺字段时旧 instrumentation CODE=-1，新版 CODE=0，明确 initial/direct_393216=MISSING。
- 七组反例均按预期 CODE=0：分别缺 4096/65536/393216/18082、原 11 的 65536 reset 与缺失 393216、18082 返回字符串 0、旧标识完整 PASS 夹带后当轮缺字段。最后一组在 reconnect_1 失败，忽略两条旧标识广播，顶层无旧 direct_393216。见 counterexamples/expected-errors.json、对应源码差异、APK 和日志。

### 单变量定位

- 基线原 APK 三次、仅增加观测的 APK 三次 library 都通过，未据此宣称故障消失。仓库 fixture 未改；临时副本仅记录连接号、请求号、长度、实际字节及 SHA-256，所有阶段使用同一自有 fixture 进程。
- 原网络语义固定十次对照 isolation-before-ready-10：9 次 CODE=-1、1 次 CODE=0；逐请求实际路径仅 7 次合格，异常为第 4、6、8 次。
- 第 4 次 reconnect_2：guest 8987.133 已读 active=172 VPN，.135 建 socket，netd .180 才安装 172 的 IPv4 默认路由，.211 在 direct_4096/read reset，仅收 2767/4096。外部 UID 10196 新 socket 源 10.0.2.16、fwmark=0xac；fixture 连接 318 仅一笔 POST，完整收发 4096 且哈希一致，排除该例跨轮 HTTP 连接复用。
- 第 6 次 reconnect_2：三笔 DIRECT 均 active=101/wlan0，UID socket 源 10.0.2.16、fwmark=0x65，fixture 366 处理三笔。9004.527 才安装 VPN 183 默认路由，只有随后 relay 经过当次 TUN；CODE=-1 不能算有效通过。
- 第 8 次 reconnect_3：9026.900 在 wlan0 发 4096；9027.023 已读 active=196 VPN，但 65536 仍复用物理连接；.051 才装默认路由，.113 才有第三笔 393216 的 TUN DIRECT。fixture 427 处理前两笔、428 处理第三笔。不能凭整轮出现一条 DIRECT 判全过。
- 就绪缺陷在于测试将服务 CONNECTED/activeNetwork 查询视作外部 UID 路由可用。最终用系统 VPN 发布回调取得当次 ID，再由独立 UID 等待对应默认 VPN capabilities 与默认路由 LinkProperties 回调，并逐笔核对期望 VPN。没有绑定网络、固定延时或重试 HTTP；发布等待与广播共用原 75 秒总预算，连接/读取仍各 8 秒，负载、脚本切换和三次重连不变。
- 中间 ready-v1 的同步 allNetworks 断言五次遇到未发布的空列表，完整保留其十次 5 过 5 败及随后八模式。最终改用同一预算内的发布事件等待，中间失败未计作最终成功。
- 协调者补充授权测试清单 ACCESS_NETWORK_STATE 普通权限，供独立 UID 网络观测与等待；生产清单未改。生产 CONNECTED 语义由协调者另行核查，本票不改生产。
- 宿主与 guest 时钟有偏移；因果时序仅用同一 guest 的 netd、探针和 socket，fixture 以连接号、请求顺序和负载交叉核验。详见 rootcause-cases.json、netd-readiness-rootcause.txt、08-library-readiness-timeline.txt、reset-and-bypass-sockets.txt。原始 05/11 不据本轮复现倒推为同一根因。

### 最终产物

- androidTest APK SHA-256：3795176409ea4c5ff9fe0c0e040dcc2a0bebf2fc7945edbad62530012b3ebdc1。final-install.json 保存最终源码哈希与本地/安装 APK 哈希；安装前后 debug 应用匹配指定固定哈希。
- 最终固定十次 library 连续完成 10/10 CODE=-1，40/40 轮完整网络证据合格。期间没有重启 fixture、强停探针或清数据挑绿；八模式随后在同一自有模拟器会话执行。

### 最终验收与边界

- 最终八模式 deep_audit、lifecycle、profile_features、script、library、quick_actions、MIXED、GVISOR 全部 CODE=-1；耗时分别为 13.736、5.369、2.888、3.946、9.654、17.408、2.087、2.503 秒。
- 最终 18 次运行覆盖 47 轮 VPN 探针、188 笔载荷请求、49 条 TUN DIRECT 和 47 条 QA-RELAY 连接。逐笔 fixture 请求及回显长度/哈希符合原负载，fixture 新 POST 连接数与当轮 TUN 路径吻合，无跨 VPN 轮次载荷连接复用。每轮首笔请求在 netd 安装当次 IPv4 默认路由之后，实测相差 106–503ms；这是测量值，不是固定延时。
- 外部 UID/PID 和各 leg 默认网络记录完整；47/47 轮另采到独立 UID 的 TUN 源 socket。生命周期阶段留下的四条旧物理 socket 虽继续显示 ESTAB，其 inode 早于当前轮，当前 POST 使用新 fixture 连接，未把旧闲置 socket 误算为当前载荷。
- 18/18 次实际应用 PID 均有 Late-enabling -Xcheck:jni；dalvik.vm.checkjni=true、debug.checkjni=1。相关应用/探针/辅助进程的 JNI、FATAL、native signal、Go panic、ANR 扫描为 0；core-stderr.log 为 0 字节，轮转 679 字节仅 GL 诊断。
- 所有 61 次调用按阶段保留，包括预期反例、中间失败和最终 18 次；详见 report.md、stage-counts.json、final-validation.json、final-round-evidence.json、final-socket-evidence.json、fatal-jni-anr-scan.json。
- cleanup.json：自有模拟器、fixture、logcat/socket 观测进程均退出；adb 无设备，自有 5556/5557/18081/18082/18083/18091 无监听；自有临时目录及 overlay 移除，AVD config 哈希不变。启动元数据 mtime 等变化明确保留，不声称整个 AVD 目录逐字节不变。
- 本轮未复跑既有主机 Go/JVM/lint 门禁；原始 05/11 不能逐一倒推相同内核原因，有限样本不能保证所有模拟器瞬态消失。生产 CONNECTED 语义已提交协调者另行核查；票保持 claimed，供协调者最终复核。

## Answer

Yuk1Org 将 `622a42d` 合入 `37de620`。外部探针等待当轮 VPN 成为默认网络并收到路由信息，每轮只采用对应标识的广播。七组反例全部按预期拒绝。固定十次 library 和随后八种模式均通过。仅设备测试发生变化，应用 APK 哈希与 `fe5d1fb` 一致。

原始执行 05 的读取超时和 11 的连接重置缺少逐请求时序，无法分别确认根因。生产路径静态复核显示，`MikuVpnService` 在 TUN 附着后发布 `CONNECTED`，外部 UID 的默认路由可能稍后生效。`CoreServiceManager.announceTunnelStarted` 通知界面后启动测量，`MikuRayCoreBridge.currentNodeDelay` 与 `SpeedtestManager` 的默认出口 IP 探测均使用本机代理。普通用户操作下的实际影响仍待独立复现。生产状态语义未在本票调整。
