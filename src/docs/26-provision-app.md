# R1 配网助手（独立手机端 App）设计 · 2026-11-30

## 1. 目标与定位

给**全新、未配置的斐讯 R1 音箱**配 WiFi 的独立安卓手机 App。

- 新音箱上只有原厂固件，没有我们的 L1/L2，也没有 8686 控制台——设备端方案是「先有鸡先有蛋」，故定位为**手机端**。
- 不依赖斐讯云（相关域名已全部 NXDOMAIN）。
- 复刻原厂 `com.phicomm.speaker.netctl` 的本地配网协议，新音箱零改动。
- UI 沿用项目黑金微光风格（与 `src/web/assets/blackgold.css` 同色板）。

## 2. 逆向证据（2026-11-30 从真机 192.168.124.19 取得）

只读拉取，未改设备配置：

```
/system/app/NetControl/NetControl.apk          174,748 B
/system/app/NetControl/arm/NetControl.odex   4,826,372 B
```

`NetControl` 清单要点：

- `sharedUserId="android.uid.system"`（系统 UID，高权限）
- `MainService` 响应 `smartsound.intent.action.ESTABLISH_WIFI_CONNECTION` 等动作
- 内嵌 `org.mortbay.ijetty.IJettyService`（Android 版 Jetty）
- 权限含 `CHANGE_WIFI_STATE` / `WRITE_SECURE_SETTINGS` / `CONNECTIVITY_INTERNAL`

反编译 odex（提取 DEX 后重算 Adler32 + SHA-1 修复头部，用 `dexdump -d`）得到：

### 2.1 HTTP 通道（v1 主通道）

- i-Jetty 默认 HTTP 端口 **`8989`**，SSL 端口 `8443`（资源字符串池 `#79=8989` / 键 `org.mortbay.ijetty.pref.port`）
- `ResourcesServlet` 挂载在 `/api/*`，接口：
  - `/api/getwifilist` 与 `/api/wifilist` — 扫网
  - `/api/configwifi` — 提交 WiFi 配置
  - `/api/quit` — 退出配网模式
- 提交体是 JSON，模型 `WifiConfigurationModel` 字段：
  | 字段 | 含义 |
  |---|---|
  | `ssid` | 目标 WiFi 名 |
  | `password` | **明文密码**（v1 只用这个） |
  | `pwd` / `pwd_v2` | 可选 AES 密文，留空即可 |
  | `secure` | `WPA` / `WEP` / `INSECURE` |
  | `mac` | 可选 |
- `WifiHelper$3.run()` 的密码选择逻辑：`pwd_v2` 非空→解密 v2；否则 `pwd` 非空→解密；**否则直接用 `password` 明文**。
- 配网模式超时 `WIFI_CONFIG_TIMEOUT_MILLS = 300000`（5 分钟）。

### 2.2 BLE 通道（v2 备选）

`BleConstants` 静态常量：

| 用途 | UUID |
|---|---|
| Service | `8235a8e8-c6cb-48ea-bae2-3d2431384478` |
| 获取 WiFi 列表 | `c0df6540-40d1-4bbe-8a8a-1dde7b26d639` |
| 获取列表（deprecated） | `b356962b-8a0f-4b3f-81d6-111d61fd105c` |
| 配置 WiFi（写） | `ea8229fd-92ed-49aa-8c9c-1aca5c989d73` |
| 网络状态 | `c5816f6f-4b00-47ad-8fd6-8915ffe262b3` |
| 退出配网 | `163456bd-0f5a-80f2-ec0a-b6e04a9e7b4d` |
| 起始信号 | 单字节 `0x53` |

`DefaultBleRequestProcessor.processRequest()` 对 `CONFIG_WIFI` 特征写入的 JSON 同样用 Gson 反序列化成 `WifiConfigurationModel`，明文 `password` 可用。

## 3. 决策日志

| 决策 | 备选 | 理由 |
|---|---|---|
| 手机端 App，非设备端 | 在音箱上装配置程序 | 新音箱没有我们的程序，设备端访问不到 |
| 复刻原厂协议 | 自造配网通道 / 走已死的斐讯云 | 新音箱零改动；配网是设备本地行为，与云无关 |
| v1 走 AP/HTTP | BLE 首发 | 与用户记忆一致（先连 phicomm 热点）；HTTP + org.json 无依赖，端口/接口已确认 |
| 明文 `password` | 复刻 AES 加密 | `WifiHelper$3` 在密文字段为空时直接用明文，省去 JNI 密钥逆向 |
| 端口 8989 可覆盖 | 写死 | 不同固件可能改端口；App 保留手动输入 |

## 4. v1 实现范围

- 单 Activity + `ViewFlipper` 六屏向导，黑金主题，取代项目现有 `blackgold.css` 色板。
- 屏序：0 欢迎 → 1 按键引导 → 2 扫描连接热点 → 3 选 WiFi+密码 → 4 进度/结果 → 5 高级设置。
  - 一屏只做一件事，做完自动推进；普通用户全程看不到协议细节。
  - 端口 `8989` 收进「高级设置」，默认自动探测/默认 8989。
  - 自动扫描 phicomm 热点并自动选中，扫描进度条与结果转圈均为金色（`progress_gold.xml` / `spinner_gold.xml`）。
- 底层协议：扫描连接 AP → 读 `/api/wifilist` → 选 WiFi 填密码 → POST `/api/configwifi` → `/api/quit`。
- 兼容 Android 5.1（API 22）至现代 Android：连接音箱热点优先用 `WifiManager.addNetwork()`
  （App `targetSdk=28`，AOSP `WifiServiceImpl#addOrUpdateNetwork` 的
  `isTargetSdkLessThanQOrPrivileged()` 会放行，全程不弹系统框）；只有该调用被拒时才回退
  `WifiNetworkSpecifier` 系统连接框。**同一 SSID 只请求一次**，绝不在扫描广播里重复触发，
  否则系统连接框会无限重弹、用户无法操作（v0.1.4 修复）。
- 目标 SDK 28，避免 Android 12+ 的 `BLUETOOTH_SCAN/CONNECT` 与 `exported` 约束；HTTP 明文通过 `usesCleartextTraffic` 放行。
- 不引入任何第三方库（OkHttp/Gson 等），只用 `HttpURLConnection` + `org.json`。

### 为什么改成向导式（2026-11-30）

v1 最初把所有 API 调试步骤（端口输入框、空列表框、日志式状态条）平铺在一屏，本质上是内部调试面板，不是面向用户的 App。
重构为单步向导：首屏只有品牌 + 一个主按钮；按键引导用文字+图示；扫描自动完成；端口藏进设置。均在模拟器真机截图验证。

## 5. UI 规范（与 web 黑金对齐）

按钮严格对齐 `src/web/assets/blackgold.css` 的 `.r1-btn` 体系：

| 属性 | web 规范 | App 实现 |
|---|---|---|
| 圆角 | `--r1-radius-pill: 999px` | drawable `corners: 999dp`（胶囊） |
| 字体 | `--r1-font-sans`（Manrope / Noto Sans SC 系） | `android:fontFamily="sans"` |
| 字号 / 字重 | 13px / 600 | 13sp / bold |
| 高度 | 36px | 36dp |
| Filled 按钮 | `--r1-btn-primary-bg` 金渐变 + `--r1-on-primary` 深字 | `bg_primary.xml` + `R1Btn.Primary` |
| Tonal 按钮 | `--r1-btn-tonal-bg` 深灰渐变 + `--r1-primary` 金字 + 描边 | `bg_tonal.xml` + `R1Btn.Tonal` |

### 验收铁律（2026-11-30 教训）

App 的 UI **必须在 Android 模拟器里装真 APK 截图验收**，禁止用 HTML mockup 代替。
HTML 模拟曾出现两个真机不会暴露的假象：按钮 `calc(50% - 5px)` + 默认 `content-box` 溢出、
以及无法反映系统 Button 的 textColor state / 字体族 / 圆角渲染。
验收方式：`adb -s emulator-5554 install -r <apk>` → `am start` → `exec-out screencap -p`。

## 6. 非目标

- 不改设备 `/system`，不重装 L1/L2。
- 不实现 BLE 通道（v2 再做，UUID 已记录于此）。
- 不做常驻后台、不做 WiFi 密码保存。

## 7. 系统连接框死循环（v0.1.4 修复）

### 现象

Android 10+ 上点「开始配网」后系统「要与 R1 配网搭配使用的设备」框反复弹出，
关掉又弹、取消又弹，用户根本无法点完流程；取消时还会跟一个
「出了点问题。该应用已取消选择设备的请求。」

### 根因

`scanAp()` 注册的 `SCAN_RESULTS_AVAILABLE_ACTION` 接收器里**无条件**调 `connectAp()`，
而 `connectAp()` 走 `WifiNetworkSpecifier.requestNetwork()` —— 该 API 每次调用都会拉起一次
系统设备选择框。扫描结果每次刷新（系统会周期性重扫）就再弹一次，形成死循环。

反复失败的请求还会在系统里留下 `NETWORK_SELECTION_PERMANENTLY_DISABLED`
的「不可上网已保存」死配置，之后每次连接都命中它，进一步恶化。

### 修复

| 问题 | 做法 |
|---|---|
| 反复弹窗 | 接收器里加 `connecting` 闸门 + `requestedSsids` 记录；同一 SSID 只自动请求一次 |
| 优先不弹窗 | 先用 `WifiManager.addNetwork()`（targetSdk=28 时 AOSP 仍放行且不弹框），失败才回退 specifier |
| 死配置 | `forgetStaleConfig()` 只删同名且 `Status.DISABLED` 的残留，不动用户正常网络 |
| 重复配置 | `findExistingConfig()` 先复用已有同名配置（`addNetwork` 遇重复会返回 -1） |
| 手机粘热点 | `onDestroy` 里 `removeNetwork(apNetId)` 并 `reconnect()` 回原网络 |

### 关键约束（勿回退）

- **不要在扫描广播里无条件连接热点**。任何自动连接都必须有「只做一次」的闸门。
- **不要为取消 `requestNetwork` 加超时兜底**：系统设备选择框还开着时取消请求，
  Android 会立刻弹「该应用已取消选择设备的请求」错误框，等于把 bug 换个样子还回来。

### 频段支持（实测）

音箱无线芯片为 **BCM43455（AP6255 模组）**，双频 802.11ac：

```
/sys/class/net/wlan0/device/uevent  → SDIO_ID=02D0:A9BF
dmesg → Final fw_path=/system/etc/firmware/fw_bcm43455c0_ag.bin
/system/etc/firmware/nvram_ap6255.txt → aa5g=1, pa5ga0=...（5G 功放参数齐全）
```

真机 `dumpsys wifi` 扫描结果里能扫到 5220/5180/5805 MHz 的 5G BSSID，
说明 **2.4G 与 5G 都支持**，不应提示「仅支持 2.4G」。
选网页只给一句中性提示：2.4G/5G 都支持，同名双频时 5G 连不上就换 2.4G 那个。
