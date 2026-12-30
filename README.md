# MikuBox for Android

An Android universal proxy toolchain powered by **Mihomo**.  
*一款使用 Mihomo 的 Android 通用代理程式*


[![Platform](https://img.shields.io/badge/android-platform?style=flat&label=platform&labelColor=21262d&color=6e7681)](https://www.android.com) [![API](https://img.shields.io/badge/API-24%2B-brightgreen.svg?style=flat)](https://android-arsenal.com/api?level=24)  
[![Releases](https://img.shields.io/github/v/release/Yuk1Org/MikuBox)](https://github.com/Yuk1Org/MikuBox/releases) [![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0) 


---

[![Banner](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_banner.png)]()

## v0.2.15 嵌入界面重构与后台更新检查修复

- **二维码导出与嵌入界面重构（P0/P1/P2）**：二维码导出改为与分享菜单一致的 `uwu_*` `BottomSheet`（`#FFFFFFFF` 静区卡片、`MARGIN=4`、自适应尺寸、横屏双栏）；升级自定义取色器（HEX 预览卡片、亮度条、限高与横屏双栏）；修复更多菜单分组圆角动态重算、程序化表单真 M3 OutlinedBox 与四语种多语言化、测速进度列表限高与对比度、滑块/粒子/雪花/模糊弹窗边距与滚动、字体/指示器弹层高度、扫码系统栏 insets、主题色块无障碍与 `ExitPickerPanel` `48dp` 点击区；清理死布局 `dialog_custom_color.xml` 与 `dialog_config_filter.xml`。
- **修复后台误触发自动检查更新**：将 `MikuApp` 的可选自动检查更新从 `onCreate()` 移至 `onActivityResumed()`（仅主进程且真实用户页面触发、每冷启动最多一次、结果返回仍在前景才弹提示），杜绝 WorkManager、小组件、磁贴或系统后台唤醒时频繁检查更新与弹窗。
- **CI 测试稳定性**：预加载 Robolectric SQLite 并等待 WorkManager 启动完成，同时在启动测试后恢复默认未捕获异常处理器，消除 `CrashHandler.System.exit(10)` 偶发杀掉 Gradle 测试进程的问题。

详见 [v0.2.15 更新说明](docs/releases/v0.2.15.md) 与 [v0.2.14 更新说明](docs/releases/v0.2.14.md)（历史发布记录见 [`docs/releases/`](docs/releases/)）。

## 配置与连接管理

- 主页「＋」可创建、管理配置组；删除组后配置移回 Miku。导入内容进入当前组，编辑页面可修改归属。
- 路由设置按配置文件、策略提供开关，独立保存覆盖项，不改写订阅原始规则；规则模式下可双击卡片或再次点击「规则」滑块进入独立代理组界面（详见 [v0.2.7 更新说明](docs/releases/v0.2.7.md)）。
- 配置编辑器以分区卡片呈现字段，提供分流规则表单和可视化 / 完整 YAML 切换；可视化修改会重新排版并移除注释。
- 通知与主页共享出口信息，VPN 设置提供始终开启与电池优化入口。

开启代理更新的订阅在首次无配置、未连接时先直连获取，后续保留代理更新设置。

详见 [v0.2.1 更新说明](docs/releases/v0.2.1.md)。

## Screenshots / 截圖預覽

A preview of MikuBox themes.  
*MikuBox 主題預覽*

<details>
  <summary><b>Light Theme / 淺色主題 (Click to view / 点击查看)</b></summary>

  <br>
  
![Screenshot1](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_1.png)

![Screenshot2](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_2.png)

![Screenshot3](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_3.png)

![Screenshot4](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_4.png)

![Screenshot5](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_5.png)

</details>

<details>
  <summary><b>Night Theme / 深色主題 (Click to view / 点击查看)</b></summary>

  <br>

![Screenshot6](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_6.png)

![Screenshot7](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_7.png)

![Screenshot8](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_8.png)

![Screenshot9](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_9.png)

![Screenshot10](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_screenshot_10.png)

</details>

---

## Supported Protocols / 支援的協議

MikuBox embeds [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) (`v1.19.32`, pinned in the `core/mihomo` Git submodule) through a JNI bridge. Android owns the VPN TUN interface while Mihomo receives its file descriptor and parses the complete YAML configuration.  
*MikuBox 整合了 Mihomo 的核心功能，支援多種代理協議*

| Protocol Category (協議分類) |Protocols Name (協議名稱) |
| :--- | :--- |
| **Standard/標準** | SOCKS5, HTTP(S), SSH |
| **Established/常見** | Shadowsocks, ShadowsocksR, VMess, VLESS, Trojan |
| **Advanced/擴展** | AnyTLS, ShadowTLS (Shadowsocks/Snell plugin), TUIC, Hysteria 1/2, WireGuard, Snell, Mieru |
| **Groups/策略組** | select, url-test, fallback, load-balance |

> [!NOTE]
> Protocol support tracks the bundled `MetaCubeX/mihomo` commit recorded in the `core/mihomo` Git submodule (`v1.19.32`). ShadowTLS is available as a Shadowsocks or Snell transport/plugin, not as its own `type: shadowtls` proxy node.
> Current Mihomo builds have removed the legacy `relay` proxy-group; use a node's `dialer-proxy` option for chaining instead.
> *協議支援以內建的 Mihomo 核心版本為準.*

---

## Supported Subscription Formats / 支援的訂閱格式

MikuBox natively consumes Mihomo (Clash) configuration — nodes, policy groups and rules included.  
*MikuBox 原生支援 Mihomo (Clash) 配置，節點、策略組與分流規則皆可用*

* **Native Format (原生格式):** Mihomo / ClashMeta (Clash YAML).
* **Import (匯入方式):** subscription URL or local config file.  *訂閱連結或本地配置檔.*

> [!NOTE]
> 
> Unlike the sing-box edition (which only resolved nodes), the Clash edition keeps the whole config —
> proxy-groups and routing rules are honored; the app only overrides a few fields (TUN / DNS / controller).  
> *有別於 sing-box 版 (只解析節點), Clash 版保留整份配置 — 策略組與分流規則皆生效, App 僅覆寫少數欄位 (TUN / DNS / 控制器).*

---

## Building from source / 自行構建

**Toolchain requirements:**
- **JDK 21** — required (`compileOptions` / `jvmTarget` = 21; CI uses Temurin JDK 21). The pinned Gradle wrapper (**8.14.4**) bundles an embedded Kotlin runtime that cannot parse newer JDKs (running on JDK 25 fails during settings script compilation with `IllegalArgumentException: 25`), and AGP 8.13.2 requires JDK 17+.
- **Android SDK** with platform **36** (`minSdk` 24, `compileSdk` / `targetSdk` 36), **build-tools 36.1.0**, **NDK 29.0.13599879**, and **CMake 3.22.1** (`sdkmanager --install "ndk;29.0.13599879" "cmake;3.22.1"`).
- **Go 1.25.0+** — declared in `core/mihomo-bridge/go.mod`; `buildMihomoBridge` compiles the `core/mihomo-bridge` JNI library (`-tags "with_gvisor cmfa"`) with the bundled `sing-tun` and core overlays once per ABI (`armeabi-v7a`, `arm64-v8a`, `x86_64`).

```bash
git clone --recursive https://github.com/Yuk1Org/MikuBox.git   # submodules carry the mihomo core
cd MikuBox
./gradlew :app:testDebugUnitTest :app:testMihomoBridge :app:lintDebug   # Kotlin unit tests, patched Go bridge tests, and Android Lint
./gradlew :app:assembleDebug          # debug APKs (armeabi-v7a, arm64-v8a, x86_64)
./gradlew :app:assembleRelease        # release APKs (unsigned without keystore secrets)
```

Release signing reads `KEYSTORE_PATH` / `KEYSTORE_PASS` / `ALIAS_NAME` / `ALIAS_PASS` from Gradle properties, `local.properties`, or the environment; without them release builds are left unsigned. Local builds read `appVersionName` / `appVersionCode` from `gradle.properties`, while CI tag builds override them via `-PversionNameOverride` / `-PversionCodeOverride`.

---

## Statistics & Community / 統計 & 社群

| Downloads | Commit Activity | Telegram Channel | Telegram 中文频道 |
| :---: | :---: | :---: | :---: |
| [![GitHub All Releases](https://img.shields.io/github/downloads/Yuk1Org/MikuBox/total?label=downloads-total&logo=github&style=flat-square)](https://github.com/Yuk1Org/MikuBox/releases) | [![GitHub commit activity](https://img.shields.io/github/commit-activity/m/Yuk1Org/MikuBox?style=flat&logo=Github)](https://github.com/Yuk1Org/MikuBox/commits/main) | [![Telegram](https://img.shields.io/badge/Hatsune-2CA5E0?style=flat&logo=telegram&logoColor=white)](https://t.me/uwuowoumuchannel) |[![Telegram](https://img.shields.io/badge/NPCN-2CA5E0?style=flat&logo=telegram&logoColor=white)](https://t.me/np_nbcn) |

---

## Credits / 致謝

This project is built upon the great work of the following open-source communities:  
*該項目建立在以下開源項目的出色工作之上:*

**Core:**
- [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo)
- [HSSkyBoy/Mihomo](https://github.com/HSSkyBoy/Mihomo/tree/Alpha)

**Upstream project:**
- [HatsuneMikuUwU/MikuBoxForAndroid](https://github.com/HatsuneMikuUwU/MikuBoxForAndroid)

**Android UI:**
- [HatsuneMikuUwU/MikuRay](https://github.com/HatsuneMikuUwU/MikuRay)
- [shadowsocks/shadowsocks-android](https://github.com/shadowsocks/shadowsocks-android)
- [2dust/v2rayNG](https://github.com/2dust/v2rayNG)

**Web Dashboard:**
- [MetaCubeX/Yacd-meta](https://github.com/MetaCubeX/Yacd-meta)
