# MikuBox for Android

An Android universal proxy toolchain powered by **Mihomo**.  
*一款使用 Mihomo 的 Android 通用代理程式*


[![Platform](https://img.shields.io/badge/android-platform?style=flat&label=platform&labelColor=21262d&color=6e7681)](https://www.android.com) [![API](https://img.shields.io/badge/API-24%2B-brightgreen.svg?style=flat)](https://android-arsenal.com/api?level=24)  
[![Releases](https://img.shields.io/github/v/release/Yuk1Org/MikuBox)](https://github.com/Yuk1Org/MikuBox/releases) [![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0) 


---

[![Banner](https://raw.githubusercontent.com/HatsuneMikuUwU/MikuBoxForAndroid/main/image/uwu_banner.png)]()

## v0.2.16 全量界面打磨、滑条与横屏修复

- **代理组与双滑条彻底重修**：`TabStripSupport` + `TabPillMaskLayout` 改为按滑动胶囊边界双层裁剪绘制（胶囊内纯白 `6.50:1`、胶囊外深灰 `8.43:1`，徽章随弧线反色拆分），并移除 `requiresFadingEdge="horizontal"` 改为内层圆角裁剪之外的直边 `?attr/colorCard → 透明` 线性渐变，彻底消除滑条中途发灰与 `)` / `(` 黑弧残影；代理组 `AppBarLayout` 在竖/横屏展开及折叠态统一 `?attr/colorBg`、`elevation=0dp`、`liftOnScroll=false` 并禁用 `stateListAnimator`，消除滑槽背后的白色/泛白横条；修复 `fontScale 1.3–1.5` 裁剪、重复 listener、排序把失败排到最前、失败/测速中字色复用成功绿、`member_type` 空隙、空状态未居中、`48dp` 测速按钮与持久滚动条。
- **首页模式条与横屏停靠**：`RoutingModeView` 改用同心 `22dp` 圆角、精确三等分宽度与双层胶囊裁剪文字；移除主页列表 `-32dp` 留白缺口；新增横屏 `layout-land/activity_main.xml`，将底栏停靠在 `view_pager` 下方并修复右侧 FAB 裁切出框；补充 `btn_add_sub` 无障碍描述并去掉 `ViewPager2` 误开的垂直滚动条。
- **全量页面、多语言与细节清理**：修复 `TaskerActivity` 返回键压进状态栏并升级 M3 卡片开关；`RoutingSettingActivity` 迁至折叠顶栏与圆角卡片；`CheckUpdateActivity` 错误条移至底部不遮挡返回键；提升 `Logcat` 警告色浅色对比度至 `6.30:1`；补齐订阅列表底部与编辑页键盘 insets；清理中文 DNS/VPN 标题中 7 处泄漏的内部键名与印尼/俄语键名泄漏，将 `profile_editor_items` / `profile_editor_fields` 转为四语种 `<plurals>`；统一列表与搜索栏 `48dp` 触控区、约束订阅用量标签、清理死布局与 17 个分类头 `56dp` 空占位框，并新增 Welcome 横屏布局及天气/横幅弹性尺寸。

详见 [v0.2.16 更新说明](docs/releases/v0.2.16.md) 与 [v0.2.15 更新说明](docs/releases/v0.2.15.md)（历史发布记录见 [`docs/releases/`](docs/releases/)）。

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
