# 设备部署、验收与运维 Runbook

> 唯一权威操作手册。每条命令后附期望输出——照做能对上即为正确。
> 原则：本地/构建期能发现的问题绝不留到设备；上机只查必须上机才能看到的东西。
> 安全红线见 `AGENTS.md` §2，开工/收工见 `AGENTS.md` §10。本文只保留可执行事实。

## 0. 环境与路径事实

| 项 | 值 |
|---|---|
| 硬件 / 系统 | RK3229，armv7；Android 5.1.1（API 22），内存 512MB，可用约 10~25MB |
| L2 业务 App | `com.r1.brain`，数据 `/data/data/com.r1.brain/`，配置 `shared_prefs/r1_config.xml` |
| 端口 | L2 HTTP/控制台 `8686`；adbd 调试 `5555` |
| 控制台 | 桌面 `http://<IP>:8686/desktop/home.html`；移动 `http://<IP>:8686/mobile/home.html` |
| 原厂底包 | `/system/app/Unisound/Unisound.apk`（只读，禁止修改） |
| 现役 L1 | `/data/app/com.phicomm.speaker.device-*/base.apk`（Janus 桥，约 31MB） |
| 关键路径 | 播放器 `/system/app/EchoService/EchoService.apk`；四麦配置 `/system/usr/uni_4mic_config/` |
| 临时目录 | `/data/local/tmp/`（用完即清，勿留大文件） |
| 语音链数据 | `/data/data/com.phicomm.speaker.device/files/`（`run-as` 可读） |
| 依赖真源 | ASR 自建网关 `http://<网关IP>:8710`（原厂云知声已下线；网关已开源：[soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway)）；天气和风 Host 优先、`wttr.in` HTTP 兜底 |
| 客户交付 | `一键安装包/一键安装.bat` |

**禁止事项**

- 改 `/system`；`adb root`（user 版 adbd 未编 `ALLOW_ADBD_ROOT`）；刷固件 / 动 recovery。
- `adb install`（见 §1.2）；连续轰炸 `pm` 命令；裸 `pm uninstall` 删系统包（用 `--user 0 -k`，见 §2）。
- `/data/local/tmp` 留大文件（`/data` 仅余约 708MB）；测试音量 100%（夜间 ≤15%、白天 ≤20% 封顶）。
- 不要升级 Android：麦克风阵列与唤醒链依赖斐讯定制 HAL（`libuni4michal.so`、`ISysPrivate`），无通用 ROM、无刷机通道。

## 1. 安装

### 1.1 客户路径：一键安装包

双击 `一键安装包/一键安装.bat`，自动完成连接、推包与安装。只装业务 App（L2 必需），L1 可选（装了才有语音唤醒）；风险低，随时可 `pm uninstall` 退回。

### 1.2 开发者路径：push + 设备端 pm install（绝不用 adb install）

`adb install` 是「推送+安装+等结果」长连接，这台机器 adbd 在长连接上会挂，宿主机进入无限 `waiting for device`（文件其实已传完）。统一用两步法。

```powershell
adb connect <IP>:5555
adb devices                      # 期望：<IP>:5555    device
```

IP 由 DHCP 分配会变；找不到就按 MAC 查路由器，或扫 8686 端口（§8.3）。

安装 L2：

```powershell
adb -s <IP>:5555 shell "am force-stop com.r1.brain"          # ① 进程活着时报 Success 却可能没换包
adb -s <IP>:5555 push r1brain.apk /data/local/tmp/r1brain.apk # ② 推包
adb -s <IP>:5555 shell "cd /data/local/tmp && nohup sh -c 'pm install -r /data/local/tmp/r1brain.apk > /data/local/tmp/i.log 2>&1' >/dev/null 2>&1 &" # ③ 设备端后台安装
# 等 15 秒
adb -s <IP>:5555 shell "cat /data/local/tmp/i.log"          # 期望：pkg: ... + Success
adb -s <IP>:5555 shell "ls -l /data/app/com.r1.brain-*/base.apk" # 期望：时间戳是刚才，大小与构建产物一致
```

安装 L1（约 31MB，等 45 秒）：

```powershell
adb -s <IP>:5555 shell "am force-stop com.phicomm.speaker.device"
adb -s <IP>:5555 push r1brain-l1.apk /data/local/tmp/r1brain-l1.apk
adb -s <IP>:5555 shell "cd /data/local/tmp && nohup sh -c 'pm install -r /data/local/tmp/r1brain-l1.apk > /data/local/tmp/l1.log 2>&1' >/dev/null 2>&1 &"
adb -s <IP>:5555 shell "cat /data/local/tmp/l1.log"          # 期望：Success
adb -s <IP>:5555 shell "am start -n com.phicomm.speaker.device/.ui.MainActivity" # 装完进程有时不自启，补一条
```

再确认 `R1BRIDGE` 出现 `engine attached:` 且 `/api/v1/status` 返回 `l1:true`。

> 链路抖动/跨网段大文件传不动时用分片重传：`pwsh -File .\tools\upload-apk.ps1 -Apk .\l1\build\r1brain-l1.apk -Target <IP> -Token <控制台令牌>`（1MB 分块、每块重试）；L1 另有 `src/l1/tools/deploy.ps1`（4MB 分片 + 设备端 md5 校验）。

### 1.3 构建

```powershell
node src/web/build-pages.js                                       # 8 页 + CSS，同步至 src/l2-app/assets
node src/web/verify-pages.js
node src/web/verify-css.js
pwsh -NoProfile -ExecutionPolicy Bypass -File .\l2-app\build.ps1
pwsh -NoProfile -ExecutionPolicy Bypass -File .\l1\build.ps1
```

L2 流水线：`javac → d8 → aapt2 link → 资源条目名规范化 → 塞 classes.dex → zipalign → apksigner`。期望末尾：

```
[6/6] 签名
产物: ...\l2-app\build\r1brain.apk  (约 260~273 KB)
已同步至一键安装包: ...\apps\r1brain.apk
```

工具版本 `build-tools/36.0.0`、`platforms/android-36/android.jar`。L1 五项自检全过：dex 头 `dex\n035`、`file_size` 一致、Adler32+SHA-1、zip 可解包 134 条目、条目与底包逐字节一致。

### 1.4 启动与首次配置

```powershell
adb -s <IP>:5555 shell "am startservice -n com.r1.brain/.MainService"
adb -s <IP>:5555 shell "am start -n com.phicomm.speaker.device/.ui.MainActivity"
```

浏览器打开 `http://<IP>:8686/`，首次访问不需要令牌。按需填写：

| 配置 | 字段 | 约束 |
|---|---|---|
| 大模型 | 地址 / Key / 模型 | OpenAI 兼容 `/chat/completions`；避免高延迟模型 |
| 语音合成 | 端点 / Key / 模型 / 音色 | OpenAI 兼容 `/v1/audio/speech`；端点为 `grok-tts` 非 `x/grok-tts` |
| 天气 | 城市 / 和风 Key / Host | 不填 Key 走免 Key；新账号必须填自己的 Host |

暴露公网前到「设置 → 访问令牌」设令牌；设置页可「导出配置 JSON」备份，换机导入。

## 2. 设备瘦身与恢复

判据：`MemFree` 低不是内存紧张（Android 当缓存用），真判据是有无 `am_kill`。

可卸载（对原厂 smali 全量搜索，主程序引用数 0）：

| 包 | 占用 | 作用 |
|---|---:|---|
| `com.phicomm.speaker.otaservice` | 30MB | 固件轮询/安装，服务器已 NXDOMAIN，可覆盖 L1 |
| `com.phicomm.speaker.systemtool` | 64MB | 定位+MQTT+下载+监控，服务器已下线 |
| `com.phicomm.speaker.bugreport` | 31MB | 遥测 |
| `com.phicomm.speaker.exceptionreporter` | 24MB | 异常上报 |
| `com.phicomm.speaker.productiontest` | 25MB | 产测，正常用不到 |

不能卸载：`com.phicomm.speaker.device`（唤醒/ASR/TTS/灯环）、`com.phicomm.speaker.player`（DLNA+AirPlay）、`com.phicomm.speaker.airskill`（AirPlay 辅助）、`com.phicomm.speaker.netctl`（配网）、`com.android.bluetooth`（蓝牙音箱）。

卸载：

```powershell
adb -s <IP>:5555 shell "cd /data/local/tmp && nohup sh -c 'pm uninstall --user 0 -k com.phicomm.speaker.otaservice > u.log 2>&1' >/dev/null 2>&1 &"
adb -s <IP>:5555 shell "cat /data/local/tmp/u.log"                                  # 期望：Success
adb -s <IP>:5555 shell "dumpsys package com.phicomm.speaker.otaservice | grep 'User 0'" # 期望：installed=false
```

`-k` 保留数据；这些包带 `PERSISTENT`，重启后进程才真正消失。

恢复：

```powershell
adb -s <IP>:5555 shell "pm install -r /system/app/OtaService/OtaService.apk"
```

包名 → 路径：`otaservice`→`/system/app/OtaService/OtaService.apk`，`systemtool`→`/system/app/SystemTool/SystemTool.apk`，`bugreport`→`/system/app/BugReport/BugReport.apk`，`exceptionreporter`→`/system/app/ExceptionReporter/ExceptionReporter.apk`，`productiontest`→`/system/app/ProductionTest/ProductionTest.apk`。

**期望 `INSTALL_FAILED_DEXOPT`——正常，不是失败**：这些系统包是「清单在 APK、代码在 `arm/*.odex`」预编译形态，`pm install` 找不到 `classes.dex` 故报 DEXOPT，但包状态恢复。验证：

```powershell
adb -s <IP>:5555 shell "dumpsys package com.phicomm.speaker.productiontest | grep 'User 0'"
# 期望：installed=true，codePath=/system/app/ProductionTest（沿用原 odex）
```

> 不要把这些包「替换成空壳」：无 `classes.dex`→Janus 前置报 DEXOPT，往 zip 加 `classes.dex`→UNEXPECTED_EXCEPTION，重签缺平台私钥。只有卸载或不动。
> `home.phicomm.com`、`dev.home.phiwifi.com`、`r1feedback.phicomm.com` 均 NXDOMAIN，改 DNS 无收益且需常开服务；唯一风险是域名被抢注，彻底消除只能卸载。

## 3. 回退原厂包

```powershell
adb -s <IP>:5555 shell pm uninstall com.r1.brain               # 只退 L2，不影响原厂语音
adb -s <IP>:5555 shell "cd /data/local/tmp && nohup sh -c 'pm uninstall com.phicomm.speaker.device > /data/local/tmp/u.log 2>&1' >/dev/null 2>&1 &"
sleep 10; adb -s <IP>:5555 shell "cat /data/local/tmp/u.log"   # 期望：Success
adb -s <IP>:5555 shell reboot
```

卸载 data 分区覆盖版本后自动回落到 `/system/app/Unisound`。**回退后语音助手叫不动了**——原厂三道闸门（未绑定/无网络/待升级）都要连已下线服务器，属原厂状态非损坏。

> 未被动过的原厂机上，重签 L1 与出厂签名不同，直接 `pm install -r` 报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：先卸载 data 分区覆盖版本回落到 `/system` 原厂包，再装 L1。L2 怎么坏都不影响原厂语音——这是分层的意义。

## 4. 验收清单与冒烟测试

部署后应全部成立：

- [ ] `adb devices` 有 `<IP>:5555  device`
- [ ] `pm install` 日志是 `Success`
- [ ] `curl -s http://<IP>:8686/api/v1/status` 返回 `"ok":true`、`"l1":true`（装了 L1 才有）
- [ ] `curl -sI http://<IP>:8686/favicon.ico` 返回 200
- [ ] `http://<IP>:8686/desktop/home.html` 返回 200
- [ ] `logcat -d -s R1BRIDGE:V` 有 `L1 bridge ready, ver=2`
- [ ] `logcat -d` 无 `FATAL EXCEPTION`
- [ ] 说「小讯小讯」有唤醒反应
- [ ] 配好大模型后输入文字能得回复

每次部署后必跑：

```powershell
curl -s http://<IP>:8686/api/v1/status
curl -sI http://<IP>:8686/favicon.ico
curl -s -X POST http://<IP>:8686/api/v1/chat -d '{"text":"现在几点"}' -H "Content-Type: application/json"
```

功能验收（装完一次验完新功能）：

```powershell
curl "http://<IP>:8686/api/v1/music/search?source=netease&q=%E5%91%A8%E6%9D%B0%E4%BC%A6"
curl "http://<IP>:8686/api/v1/music/search?source=qq&q=jay"          # 搜索：ok=true，list 4~20 条含 id/name/artist
curl -X POST "http://<IP>:8686/api/v1/music/play" -H "Content-Type: application/json" -d '{"source":"netease","id":"5257138","title":"稻香"}'
curl "http://<IP>:8686/api/v1/player"                                 # 播放：首条带 url，/player 为 playing
curl "http://<IP>:8686/api/v1/l1/light?mode=loading"                  # 灯环：{"ok":true,"mode":"loading","l1":true}，顶部呼吸
curl "http://<IP>:8686/api/v1/l1/light?mode=off"                      # 熄灭，日志有 light -> loading
curl -X POST "http://<IP>:8686/api/v1/chat" -H "Content-Type: application/json" -d '{"text":"二十分钟后提醒我喝水"}'
curl -X POST "http://<IP>:8686/api/v1/chat" -H "Content-Type: application/json" -d '{"text":"放一首七里香"}'
```

期望：提醒意图回「好的，20 分钟后提醒你。」且 `GET /api/v1/config` 的 `alarms` 多一条 `once:true`；点歌意图回「正在为你播放…」并交给播放器。VIP 曲拿不到地址时贴 `music.163.com` Cookie；QQ 音乐 Cookie 必须含 `uin` 和 `qm_keyst`（否则 `result=104003`）。

## 5. 四层自检矩阵

| 层 | 跑什么 | 耗时 | 能发现什么 |
|---|---|---|---|
| ① 静态 | `node src/web/verify-css.js`、`node src/web/verify-pages.js`、`src/tools/HttpProbe.java` | 1~2s | 页面结构 + 纯函数（状态行/分块解码/分句/播放源/配置收口） |
| ② 构建 | `src/l2-app/build.ps1`、`src/l1/build.ps1` | 10s/90s | 编译错误、dex 打包失败、签名/对齐；L1 五项自检 |
| ③ 接口 | `curl` 打 8686 关键接口 | 10s | 路由、鉴权、JSON 结构、外网连通、灯环广播 |
| ④ 设备 | `logcat` + `/api/v1/status` + 安装后核对 | 30s | 崩溃、L1 心跳、内存、包是否真换上 |

不需上机：JSON 拼装、路由分支、意图正则、协议常量（③ 即可）。必须上机：唤醒+识别、TTS 出声/打断、灯环、蓝牙、内存保活、安装/OTA。

**① 静态**

```powershell
node src/web/build-pages.js
node src/web/verify-css.js      # OK
node src/web/verify-pages.js    # verify-pages: OK (8 pages)
```

`verify-pages.js` 拦四类：不存在的 id、重复 id、本地资源缺失/外链（零 CDN）、内联脚本语法错与多转义反引号。纯函数（不依赖设备/org.json）：

```powershell
$sdk = "$env:LOCALAPPDATA\Android\Sdk"; $dir = "$env:TEMP\r1probe"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$sdk\platforms\android-36\android.jar" -cp src\l2-app\build\classes -d $dir src\tools\HttpProbe.java
java -cp "src\l2-app\build\classes;$dir;$sdk\platforms\android-36\android.jar" com.r1.brain.HttpProbe "$dir\http.txt"
Get-Content "$dir\http.txt" -Encoding UTF8   # 期望：通过 20 / 20
```

> `android.jar` 的 `org.json` 是 stub（抛 `Stub!`），`Config.toJson/applyJson` 不上机验，改用 ③ 的 `curl -i` + `config/export` 查字段。

**② 构建**：命令见 §1.3。L1 五项自检少一项不算成功。

**③ 接口冒烟（改了就测对应条）**

```powershell
$base = "http://<IP>:8686"
(Invoke-WebRequest "$base/api/v1/status").Content                       # l1=true，version 与本次一致
Invoke-WebRequest "$base/api/v1/chat" -Method POST -ContentType "application/json" -Body '{"text":"现在几点"}'
Invoke-WebRequest "$base/api/v1/music/search?source=netease&q=晴天"
Invoke-WebRequest "$base/api/v1/music/search?source=qq&q=jay"
Invoke-WebRequest "$base/api/v1/weather?city=杭州"
Invoke-WebRequest "$base/api/v1/l1/light?mode=loading"
```

期望见 §4 与 `src/docs/22-call-chains.md` §12。

**④ 设备**

```powershell
adb -s <IP>:5555 logcat -d | Select-String "FATAL EXCEPTION"     # 期望 0
adb -s <IP>:5555 logcat -d -s R1BRIDGE:V                          # L1 bridge ready, ver=2
adb -s <IP>:5555 shell "ls -l /data/app/com.r1.brain-*/base.apk"  # 时间戳是刚才
```

## 6. 常见「假绿」（看着通过，其实没生效）

| 现象 | 真相 | 怎么破 |
|---|---|---|
| `pm install` 打印 `Success` | 进程活着时包可能没换掉 | 先 `am force-stop`；看 `base.apk` 时间戳或 `curl` 新页面 |
| 页面 200 但按钮全没反应 | 内联脚本 `SyntaxError`，HTML 只是能看 | 看浏览器控制台；跑 `verify-pages.js` |
| 改完样式没变 | 浏览器缓存旧 HTML/CSS | 加 `?v=日期` 或强刷 |
| 刚装完 `l1=false` | L1 心跳 30s、有 90s 窗口 | 等半分钟再看 |
| 对话「成功」但复读 | 没配大模型 Key，回显模式 | 看返回 `echoMode:true` |
| JSON 对但状态行 `500 OK` / 响应头缺失 | 只看了 body | `curl.exe -i` 看第一行与响应头；`HttpProbe` 也拦 |
| 刷新慢 | 静态资源每次约 300KB | 已带 `Cache-Control: public, max-age=300`；强刷 |
| 天气回「网络较忙」 | 两源都失败的兜底话术，非真天气 | 看 `logcat -s R1BRAIN:V` 的 `wttr`/`qweather` 原因 |
| 点歌成功但翻唱 | 未登录时搜索结果被翻唱占满 | 核对歌手名；要原版贴 Cookie |
| `curl` 正常但没声音 | TTS 未配退回系统 TTS（本机没有） | 配 TTS 端点；看 `/api/v1/tts/status` |

## 7. 改动类型 → 必跑项

| 改了什么 | 至少跑 |
|---|---|
| `src/web/src/*`（页面/引擎） | ① 全部 + 打开页面看控制台 + ③ 相关接口 |
| `l2-app` 意图/播报 | ② + ③ `chat` 两条（本地+外网） + ④ FATAL |
| 音乐源 / 天气 | ② + ③ 对应接口（两音源、两天气源都要） |
| 灯环 / 桥协议 | ② + **L1 五项自检** + ④ `R1BRIDGE` + ③ `src/l1/light` |
| `HttpServer.send()`/静态路由/缓存头 | ② + `curl.exe -i` 看状态行与 `Cache-Control` + 强刷 |
| 部署脚本 / 文档 | 不涉及设备；文档链接过一遍引用检查（见 `README.md` 文档表） |

## 8. 排障 Runbook

**adb 连不上 / adbd 挂死**：`failed to connect`、`device offline`，但 5555 端口能连、网页能开。

```powershell
curl.exe -s -o NUL -w "%{http_code}`n" http://<IP>:8080/   # 200 → 设备活着，只是 adb 挂了
Test-NetConnection <IP> -Port 5555                          # True → 端口通但无握手 = adbd 卡死
```

**恢复：断电重插，无其它办法。** 预防：一次一条 `adb shell`；脚本加 `disconnect → connect → 重试`；别连续跑 `pm` 或长连接大传输。

**`error: closed`**：命令发出但连接被掐断、结果丢了——不是失败，是不知道成功没。常见于 push 后第一条 shell、任何 `pm` 命令。绕法：丢设备端后台写文件再读。

```bash
adb shell "cd /data/local/tmp && nohup sh -c 'pm install -r /data/local/tmp/x.apk > /data/local/tmp/i.log 2>&1' >/dev/null 2>&1 &"
sleep 12 && adb shell "cat /data/local/tmp/i.log"
adb shell "cd /data/local/tmp && nohup sh -c 'pm list packages > /data/local/tmp/p.txt 2>&1' >/dev/null 2>&1 &"
sleep 8 && adb shell "grep 关键字 /data/local/tmp/p.txt"
```

`cd /data/local/tmp &&` 不能省否则 nohup 起不来；报 `error: closed` 统一先 `adb disconnect` → `adb connect` 再重试。

**IP 变了**：DHCP 租约会变。扫网段 `1..254 | ForEach-Object { $ip="<网段>.$_"; $c=New-Object Net.Sockets.TcpClient; $c.ConnectAsync($ip,8686) }`，或看路由器 `Phicomm_R1`。根治：路由器按 MAC 绑定固定 IP。

**pm install 假成功 / adb install 卡死**：假成功→先 `am force-stop`、装完核对 `base.apk` 时间戳（§1.2）；`adb install` 无限 `waiting for device`→永远用两步法；`adb push` 中途 EOF→用 `src/tools/upload-apk.ps1` 分片重传，电脑与音箱同网段。

**`l1=false`**：心跳 30s、90s 窗口，先等半分钟。持续 false：

```powershell
adb -s <IP>:5555 shell "ps | grep speaker.device"
adb -s <IP>:5555 logcat -d -s R1BRIDGE:V
adb -s <IP>:5555 shell "am start -n com.phicomm.speaker.device/.ui.MainActivity"
curl -s http://<IP>:8686/api/v1/status
```

期望：进程在、`L1 bridge ready, ver=2` 与 `engine attached:`、`l1:true`。

**叫不醒 / 语音无反应**：

```powershell
adb -s <IP>:5555 shell "ps | grep speaker.device"
adb -s <IP>:5555 shell "am start -n com.phicomm.speaker.device/.ui.MainActivity"
adb -s <IP>:5555 shell "cat /proc/asound/card1/pcm0c/sub0/status"
adb -s <IP>:5555 shell "cat /proc/asound/card1/pcm0c/sub0/info | grep subdevices_avail"
```

麦克风正常：`owner_pid` 在、`avail=0`（原厂 HAL 独占，L2 严禁自行 `AudioRecord`）。刚回退原厂叫不醒属三道闸门，见 §3。

**日志定位**：第一步永远 `logcat -d > r1-logcat.txt`。关注 tag：`R1PROBE`（探针）、`R1BRIDGE`（桥）、`ExampleApp`（MOD 主进程）、`AndroidRuntime`（崩溃）、`UNI_4MIC`（四麦 HAL）、`R1BRAIN`（业务）。辅助：`dumpsys package <包名>`；`dmesg | busybox tail -50`（无 tail）。

**音乐**：搜索空/翻唱→免登录结果被翻唱占满，核对歌手名、贴 Cookie；VIP 拿不到地址→贴 `music.163.com` Cookie，QQ 须含 `uin`+`qm_keyst`；点歌成功没声音→TTS 未配，配端点看 `/api/v1/tts/status`。

**天气**：回「网络较忙」是两源失败兜底、非真天气→看 `logcat -s R1BRAIN:V` 的 `wttr`/`qweather` 原因；Android 5.1 根证书不认 Let's Encrypt，`wttr.in` 必须走 HTTP。

**闹钟**：本地意图「二十分钟后提醒我喝水」不花 token，回「好的，20 分钟后提醒你。」并写入 `GET /api/v1/config` 的 `alarms`（`once:true`）；测试数据用完清掉（§9）。

**免 ADB 日常运维（Web 控制台「05 运维与应用」）**：adbd 极易挂死，优先用控制台——空中 OTA（拖入 `src/l2-app/build/r1brain.apk`，8KB 流式直写 `/data/local/tmp/upload_install.apk`，经回环 ADB `127.0.0.1:5555` 执行 `pm install -r`，自我升级后自动重启 `MainService`，约 2s 刷新）；应用管理强停/卸载（特权 `pm uninstall --user 0 -k`）；深度清理（清 `/data/local/tmp`+`System.gc()`）与特权 `reboot`。

## 9. 测试数据卫生

验证完 `DELETE /api/v1/history` 清 probe 记录；一次性闹钟 `POST /api/v1/config {"alarms":[]}` 清掉；`/data/local/tmp/*.apk` 用完删；改过音量/灯环的恢复原值（音量、灯环 `off`）。

## 10. 开工 / 收工

```bash
git fetch origin main && git pull --ff-only origin main && git status   # 开工同步
git rev-list --left-right --count HEAD...origin/main                     # 收工：期望 0 0
```
