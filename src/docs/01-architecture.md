# 斐讯 R1 架构说明（权威版）

> 本文是 R1 语音助手项目的**唯一权威架构说明**，只描述当前实装，不记载方案演进、待决事项或历史实验。
>
> **精确值以代码为准**（文档与代码不一致时一律信代码）：
> - 协议常量与字段：`src/l2-app/src/com/r1/brain/BridgeProtocol.java`、`src/l1/src/com/phicomm/speaker/device/bridge/Bridge.java`
> - 配置默认值与字段：`src/l2-app/src/com/r1/brain/Config.java`
> - L1 注入与构建：`src/l1/build.ps1`、`src/l1/tools/build_janus.py`
>
> 设备档案、v3 协议、L1 构建与术语均已并入本文；调用链路见 `src/docs/22-call-chains.md`，部署运维见 `src/docs/20-device-ops.md`。

---

## 1. 为什么是三层

### 1.1 起点：给原厂躯壳接新脑

原厂 App `com.phicomm.speaker.device` 的云端（云知声 NLU + 斐讯后端）已下线。它内部仍然活着的只有三样：本地唤醒「小讯小讯」、本地 ASR、四麦采集（ALSA 直开）。语义层原本全在云上，现在是空的；而三道闸门（未绑定 / 无网络 / 待升级）都要连已死的服务器才能放行，因此永远不放行——这就是原机「叫不动」的原因。要做的不是优化一个能用的 App，而是**给一具还在呼吸的躯壳接上新的脑子**。

### 1.2 麦克风独占（最硬的约束）

- 四麦采集只有一路 substream：`/proc/asound/card1/pcm0c/sub0/info` 显示 `subdevices_count: 1`、`subdevices_avail: 0`。
- 原厂唤醒链 100% 占着这一路；其它 App 的 `AudioRecord` 能初始化、能 `startRecording()`，但 `read()` 永远阻塞、拿不到一个采样。停掉原厂链后同一份代码立刻能录到真实数据。
- 这不是权限问题、不是 SELinux 问题、也不是硬件问题，是 **ALSA 独占**。
- 结论：采集权必须留在 L1；四麦波束算法在 HAL 里（`audio.primary.rk30board.so` 链了 `libuni4michal.so` / `libUniMicArray.so`），不需要我们实现，也不需要单独开 `AudioRecord`。
- 硬规则：`grep -rn "AudioRecord" src/l2-app/src/` 必须 0 命中。

### 1.3 内存与系统

- 物理内存标称 512MB，系统 `/proc/meminfo` 的 MemTotal 约 490 MB（501,444 kB），清理后空闲约 25 MB（平时仅 7~10 MB）。**任何「整段读进内存」的写法都可能直接 OOM**：音频边读边写盘、HTTP 响应体设上限。
- Android 5.1.1（API 22）、armv7 32 位；无 root（user 版 adbd，`adb root` 无效），禁止写 `/system`。
- 低版本 Android 根证书不认 Let's Encrypt，`wttr.in` 之类服务必须降级为 HTTP。

### 1.4 部署纪律

- `adb install` 在此机必卡死，必须用 `adb push` + 设备端 `pm install -r`；安装前显式 `am force-stop com.r1.brain`，避免旧进程内存镜像导致「假成功」。
- adbd 极易假死；但设备上的应用无法自己发起 `pm install`（见 `src/docs/27-l2-upgrade.md`），L2 升级仍需由电脑 adb 执行 `push` + 设备端 `pm install -r`。
- Janus 顶替改 manifest 会让 v1 签名摘要失配，所以 L1 的包名没有选择，只能是 `com.phicomm.speaker.device`。

### 1.5 三层结构

```
L3 控制面（PC/NAS/浏览器）：配置、日志、部署、升级；静态页面，不装设备上
     ▲ HTTP :8686（带鉴权）
L2 业务层 com.r1.brain（普通 APK）：对话/LLM/意图/音乐/闹钟/天气/记忆/TTS、
     自建 ASR 上传、配置原子存储、8686 控制台与应用管理；❌ 不碰麦克风
     ▲ 定向广播 com.r1.bridge / com.r1.bridge.cmd
L1 桥层 com.phicomm.speaker.device（Janus 顶替原厂包）：原厂唤醒/本地 ASR/
     录音 tee/灯环/系统模式；只取结果与转发，不做业务；唯一能拿麦的进程
```

| 关注点 | 分层的解法 |
|---|---|
| 空闲内存约 25 MB | L1 极薄、L2 单进程、L3 不在设备上 |
| 唤醒只有原厂包里有 | 唤醒留在 L1，只把「听到了什么」转出去 |
| 麦克风被原厂链独占 | 采集和识别留在 L1，L2 拿文本或 WAV |
| 灯环要 `PhicommLightController` | 只有 L1 有原厂身份，灯控命令必须过 L1 |
| 业务要能天天改 | 全在 L2，`pm install` 即可，不重打 Janus 包 |
| 怕搞坏 | L1 只用原厂已有能力、不加业务逻辑；坏了 `pm uninstall` 回落到 `/system/app/Unisound` |
| 唤醒质量 | 沿用出厂调好的本地唤醒 + 本地 ASR，不退化 |

---

## 2. 硬约束与设计前提

| 约束 | 要求 |
|---|---|
| 界面文本纪律 | 控制台 UI 只呈现状态、操作与错误说明，禁止堆砌开发叙述；`grep -rn "本功能实现\|为了满足需求" src/web/` 必须 0 命中 |
| 麦克风独占 | L2 严禁 `AudioRecord`；语音回复必须经喇叭发声，不可用网页文字替代播报 |
| 禁止破坏性生产操作 | 禁止 `adb install`（`grep -rn "adb install" src/tools/ 一键安装包/` 为 0）；禁止写 `/system` |
| 配置原子接口 | 一律走 `Config.update(ctx, mutator)` 进程锁内读改写；新增项必须在 `Config.applyJson` 与 `Config.toJson` 同步维护；`grep -rn "\.edit().*commit()" src/l2-app/src/com/r1/brain/` 仅允许出现在 `Config.java` |
| 禁止重型框架 | 禁止 Spring Boot / Netty / OkHttp / Jackson / Gson 等，保持纯原生 Java SDK |
| 测试音量安全 | 调试请求音量参数 `volume <= 20`（夜间 15%、白天 20% 封顶） |
| TTS 回调锁 | `ApiHelper.interceptTTS` 是 TTS 回调线程，在此同步等待会持有 audio 管线锁导致整机卡死；网络请求一律丢线程池，回调里只投递 |
| 单入口 | 所有外部请求只进 L2；L1 不监听端口 |
| 低内存 I/O | 音频边读边写盘，HTTP 响应体设上限；8 KB 缓冲直写，杜绝 OOM |

---

## 3. 设备现状

### 3.1 硬件 / 系统

| 项 | 值 |
|---|---|
| 型号 | `rk322x-box`（斐讯 R1） |
| 芯片 | Rockchip RK3229，armv7 32 位 |
| Android | 5.1.1（API 22），构建 `LMY49F release-keys` |
| ABI | 仅 `armeabi-v7a` |
| 内存 | 标称 512MB；`/proc/meminfo` 的 MemTotal 约 490 MB（501,444 kB），空闲 7~10 MB（清理后约 25 MB） |
| 存储 | `/data` 约 708 MB 可用；空间不是瓶颈，内存才是 |
| 四麦 | `ma4 codec`（card1），`/proc/asound/card1`，环形 4 麦阵列 |

### 3.2 现役包

| 包 | 角色 | 说明 |
|---|---|---|
| `com.phicomm.speaker.device` | **L1** | Janus 顶替原厂包，约 31 MB；唤醒、ASR、录音 tee、灯环，转发给 L2 |
| `com.r1.brain` | **L2** | 业务 App，约 290 KB；对话、TTS、音乐、闹钟、8686 控制台 |
| `com.phicomm.speaker.player` | 原厂播放器 | 未动；DLNA / AirPlay / 蓝牙播放仍归它 |
| `com.phicomm.speaker.launcher` / `netctl` / `airskill` | 原厂 | 桌面、配网、AirPlay 投屏 |
| `com.phicomm.speaker.ijetty` | 原厂 | 159 KB 小服务，未动 |

### 3.3 监听端口

| 端口 | 谁 | 说明 |
|---|---|---|
| **8686** | L2 | HTTP + REST 控制台，唯一对外入口；静态页面公开，令牌由用户设置后强制校验 |
| 5555 | adbd | 调试用，极易假死；部署不依赖它 |
| 8710 | 自建 ASR 识别服务 | 旧的裸 WAV 通路；当前主用整合网关 8720 |
| **8720** | 自建整合 ASR 网关 | 当前主通道：`POST /v1/asr/transcribe`（multipart `file` + `X-API-Key`）；`GET /usage` 读用量不计费；`Config.asrUrl` 默认 `http://192.168.1.100:8720`（示例，按实际网关修改）；网关已开源：[soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway) |
| 5002/tcp | 原厂 Shairport | AirPlay 接收端；不是 7000 |
| 5353/udp、1900/udp | 系统 | mDNS / SSDP（DLNA 发现） |

> 历史第三方 MOD 的 8080 配置页已不存在；设备侧只有 8686 一个入口。ASR 网关令牌属敏感信息，示例一律用 `<令牌>` 占位。

### 3.4 关键路径

| 东西 | 路径 |
|---|---|
| L2 数据目录 | `/data/data/com.r1.brain/`（配置存于其 `shared_prefs/r1brain.xml`，SP 名 `r1brain`） |
| L2 TTS 缓存 | `/data/data/com.r1.brain/cache/tts`（LRU 40 条） |
| 原厂底包 | `/system/app/Unisound/Unisound.apk`；构建底包需自行拉取到 `src/l1/vendor/Unisound_original.apk`（不入库），SHA-256 由 `src/l1/build.ps1` 校验 |
| 现役 L1 | `/data/app/com.phicomm.speaker.device-*/base.apk` |
| 现役 L2 | `/data/app/com.r1.brain-*/base.apk` |
| 四麦配置 | `/system/usr/uni_4mic_config/` |
| 临时目录 | `/data/local/tmp/`（勿留大文件） |
| 音乐目录 | `/sdcard/Music` |

### 3.5 不能碰的

| 禁止 | 原因 |
|---|---|
| 改 `/system` | 无 root，硬改会变砖；系统包只能用 `pm uninstall --user 0 -k` 卸载（可恢复） |
| 升级 Android / 刷固件 | ADB 是唯一入口，刷坏无法恢复 |
| `adb root` | 实测无效，`ro.secure=1` 挡回 |
| `adb install` | 本机必卡死，用 `push` + 设备端 `pm install -r` |
| 连续轰炸 `pm` 命令 | 会把 adbd 搞挂 |

---

## 4. L1 ↔ L2 桥协议（当前 v3）

### 4.1 参与方与传输

| 角色 | 包名 | 签名 |
|---|---|---|
| L1 | `com.phicomm.speaker.device` | 原厂 phicomm 证书（Janus 保留） |
| L2 | `com.r1.brain` | 自有证书 |

- 两条 action：`com.r1.bridge`（L1 → L2 事件）、`com.r1.bridge.cmd`（L2 → L1 命令）。
- extras 直传，不套 JSON 信封；所有广播用 `Intent.setPackage` 定向投递。
- 两边 uid、签名不同，用不了 `protectionLevel="signature"` 权限；无握手令牌、无证书校验，局域网内可投递广播的应用都能发——这是已知取舍。
- L1 接收器在 `Bridge.init()` 里运行时 `registerReceiver`，不改 AndroidManifest。
- extra 键名（两端逐字一致）：`v`、`type`、`text`、`ts`、`mode`、`ok`、`id`、`path`、`reason`、`listen`、`cmd`、`score`、`cap`、`on`、`action`、`method`、`t`、`s`。
- **版本说明**：文档称当前协议为 v3（`L1_VER_FOLLOW_UP = 3`，低于此版本不自动续听）；代码中心跳实际广播 `v=4`（增加 msgcenter 0x40 控制原厂 AirPlay）。各事件的 `v` 并不统一——以 `Bridge.java` 中 `send*()` 的 `EXTRA_VER` 为准。

### 4.2 事件表（L1 → L2，action `com.r1.bridge`）

| `type` | 关键 extra | 含义与 L2 处理 |
|---|---|---|
| `ASR_RESULT` | `v`、`type`、`text`、`ts` | 识别文本（已去唤醒词）；`text` 取自 `net_asr[].recognition_result`（`last_result:true`）或本地结果。L2 直接进 `say(text)`，不回 ACK |
| `ASR_WEAK` | `type`、`text`、`score` | 原厂本地语法低可信度硬套命令（`score < -20`）；原厂云端已停服，此通道产不出可用文本，`asrEngine=self` 时 L2 直接忽略 |
| `ASR_AUDIO` | `type`、`path` | 主通道：L1 从 `com.unisound.common.e.readData` tee 出 PCM 写成 16k/16bit/单声道 WAV；`path` 为已放开给 L2 可读的绝对路径。L2 读至 400 KB（约 10 秒）后整段上传网关 |
| `ASR_START` | `type`、`path`、`ts` | 录音开始，文件正在追加。L2 收到立即暂停音乐「让路」，不节流式会话，等 `ASR_AUDIO` 整段上传，每句只计一次 |
| `WAKE` | `type`、`ts` | 唤醒词刚命中、尚未开麦。L2 必须马上停音乐/TTS：播放中开麦拿到的是数字静音（rms≈3）。L1 在 `openAudioIn` 入口再等 250 ms 才开麦 |
| `ASR_CANCEL` | `type`、`reason`、`ts` | 本轮不成立；`reason` 仅日志：`tts-tail`、`wake-window`、`too-short:<字节数>`、`listen-dup`、`follow-silence`、`follow-timeout`、`wake-no-audio`、`write-fail`、`tee-fail` 等。L2 必须立刻释放会话，否则 30 秒内再唤醒无人接 |
| `TTS_DONE` | `type`、`id`、`ok`、`ts` | L2 托 L1 用原厂 TTS 念的那句播完；`id` 原样带回，`ok=false` 表示没念出（引擎未注入 / `playTTS` 异常）。L2 只认序号匹配的一条，据此续听或恢复音乐与常亮灯效；`id=0` 表示不要回执 |
| `L1_HELLO` | `v`、`type`、`ts` | 心跳，每 30 秒；L2 维护 `l1LastSeen`，`GET /api/v1/status` 的 `l1` 在 90 秒窗口内为 `true`，`l1Version` 即此 `v` |
| `LIGHT_RESULT` | `type`、`mode`、`ok`、`ts` | 灯环回执；`mode` 同灯环命令取值。存于 `L1Bridge`，`GET /api/v1/l1/light/state` 可读 |
| `AIRPLAY_RESULT` | `type`、`ok`、`text`、`ts` | L1 反射尝试 AirPlay 后的回执；`text` 为细节（≤1800 字符） |

> 录音文件权限是协议的一部分：L1 写在自身 `cacheDir`（目录 0700、文件 0600），L2 是另一个 UID，不做 `Bridge.shareForL2` 放开 `o+x` / `o+r` 就必然 `EACCES`，表现为每句都「没听清」。

### 4.3 命令表（L2 → L1，action `com.r1.bridge.cmd`）

| `cmd` | 关键 extra | 含义 |
|---|---|---|
| `light` | `mode` | 切换灯环预置效果，见 4.4 |
| `beep` | `cap` | 开机提示音音量上限（0~1 浮点）；取 `min(当前媒体音量比例, cap)`，存 L1 自身 `r1bridge` 偏好，重启生效。可 `adb` 广播调试，无需重打 L1 |
| `listen` | — | 续听一句：从唤醒态麦克风流录下一句，不调 `enterASR`（该路径实测为静音）；300 ms 后收音，说满 0.4 秒后静音 1 秒判停，6 秒无人说话取消，13 秒看门狗兜底 |
| `endpoint` | `on` | 唤醒轮提前判停开关；L2 设置为唯一真相，启动时及每 2 分钟心跳重发，L1 只放内存。默认关 |
| `mute` | `on` | 压制/恢复原厂播报，避免与 L2 的 TTS 双播；L2 配好 TTS 后打开 |
| `speak` | `text`、`listen`、`id` | 让 L1 用原厂 TTS 播一句话（未配 HTTP TTS 时的兜底）；播完回 `TTS_DONE` |
| `stop` | — | 立刻停掉原厂 TTS（语音「别说了」） |
| `media` | `action` | 暂停/恢复被唤醒暂停的原厂播放（投屏/蓝牙）；`action=pause\|resume` |
| `cast` | — | 旧指令：反射 + PLAYER/stop 路径，仅作排查，不再是 AirPlay 主开关 |
| `airplay` | `on` | 通过 msgcenter `type=0x40` 开关原厂 AirPlay 接收端，回 `AIRPLAY_RESULT` |
| `engine` | `method` | 直接反射原厂引擎方法（如 `enterWakeup`）；连续两轮唤醒零录音时做引擎软恢复，比重启进程温和 |
| `msg` | `t`、`s` | 直接给原厂播放器发 `msgcenter` 消息，仅用于排查 |

### 4.4 灯环模式

`mode` 只能是原厂 `PhicommLightController` 暴露的预置效果，无任意 RGB 接口。取值由 L2 的 `LightEffect` 枚举统一维护（`value()` 即协议值），新增/改名必须同步改 L1 的 `Bridge#applyLight` 并重打 L1。L1 用反射调用，失败只记日志并回 `LIGHT_RESULT{ok:false}`。

| `mode` | 原厂方法 | 效果 |
|---|---|---|
| `off` | `turnOffALLWakeupLight()` + `turnOffLoadingLight()` | 全灭 |
| `loading` | `turnOnLoadingLight()` | 呼吸/转圈（思考中） |
| `wakeup` | `turnOnWakeupLastLight()` | 回到最近一次唤醒的颜色 |
| `dormant` | `turnOnDormantLight()` | 休眠微光 |
| `net` | `turnOnNetDisconnectedLight()` | 断网提示 |
| `scan` | 逐段 `turnOnWakeupIndexLight(i)`（i=1..24） | 流光扫描 |

### 4.5 一轮语音的时序

```
WAKE       → L2 停音乐/TTS；灯：L2 下发 loading（2 秒保活）
听懂文本   → 灯：loading（思考中）
开始播报   → 灯：回到常亮效果
播完/取消  → 恢复被让路的音乐；灯：常亮效果（要续听则不恢复音乐，发 listen）
```

### 4.6 兼容原则

- 新增字段：老版本忽略即可，不得「字段缺失就报错」。
- 新增 `type` / `cmd`：老版本记一条日志后丢弃。
- `L1_VER_FOLLOW_UP = 3`：低于此版本 L2 不自动续听（老 L1 的续听录到静音）。

### 4.7 喇叭仲裁（`PlaybackArbiter`）

`STREAM_MUSIC` 只有一路物理输出，`MusicPlayer`（本机音乐）、自建 DLNA 的 `CastPlayer`、TTS 播报必须互斥。统一由 `PlaybackArbiter` 管三件事：

| 场景 | 行为 |
|---|---|
| 用户点本机播放 / 手机发起投屏 | 显式抢占：对方**停掉**，不记恢复；语音轮结束也不会把它放回来 |
| 唤醒开麦 / 播报要出声 | 临时让路：当前声源暂停并登记为 `suspended` |
| 一轮语音结束 / 播完 | 没有新声源抢占时恢复 `suspended`；有则不恢复 |

`owner` / `suspended` / `voiceActive` 通过 `/api/v1/playback`（及 `/api/v1/status.playback`）给页面，页面据此显示真正的声源与投屏曲目，并在投屏中点播放时提示会先停掉投屏。

### 4.8 已知限制（结论，不是待办）

| 限制 | 原因 |
|---|---|
| 广播无发送方 uid 校验 | Android 5.1 的 `BroadcastReceiver` 拿不到 `getCallingUid()`；真要拦只能靠签名级权限，但两端签名不同 |
| 灯环无任意 RGB | 原厂仅暴露预置效果 |
| `speak` 命令非主路 | L2 主路用 HTTP TTS + `MediaPlayer`；`speak` 只用于原厂 TTS 回执场景，误用会引发 audio 锁 |
| 播放进度不跨包 | 播放由 L2 自己的 `MediaPlayer` 负责；原厂/蓝牙/DLNA 播放不受 L2 控制 |
| 原厂/蓝牙 A2DP 不受仲裁 | 走 L1 与原厂播放器，L2 看不到它的曲目和进度；语音轮里只有没有 L2 声源要恢复时才让 L1 恢复原厂播放，避免两边一起响 |

---

## 5. 原厂运行逻辑与 L1 构建

### 5.1 原厂 pipeline

入口 `com.phicomm.speaker.device.ui.ExampleANTEngineInitializer.onEngineInitDone()` 按顺序装配：

```
本地 KWS「小讯小讯」 → DefaultANTLaunchHandler（播提示音 → enterASR）
 → 本地 ASR（云知声 JNI，独占麦克风） → NLUDispatcher（本地语法 + 云端语义，云已停服）
 → ANTPipeline 按优先级分发（数值大的先拿事件，300 为默认档）：
       310+ 自定义 Handler / 300 DefaultWeather·Music·Chat·Setting… / 兜底 DefaultUnSupportHandler
 → 命中者执行 → ctx.playTTS(text) → 原厂 TTS 出声 + 灯环变化
```

关键类：`ExampleApp`（应用入口）、`ExampleANTEngineInitializer`（pipeline 装配）、`DefaultANTLaunchHandler`（唤醒入口）、`NLUDispatcher`（语义分发）、`PhicommInterceptHandler.onWakeupResult()`（三道闸门）、`PhicommLightController`（灯环）、`ApiHelper.interceptTTS`（TTS 回调）。

### 5.2 三道闸门

`onWakeupResult()` 在唤醒成功后立即检查：没网 → 播提示音 + `enterWakeup(false)`；`isBinded=false` → 播「设备未绑定」；升级检查不过 → 播提示。三者原本都要连已下线服务器才能为真，所以永远不放行。做法：`Bridge.init()` 直接把原厂 SharedPreferences `defaultSp` 的 `isBinded` 置为 `true`，不改原厂逻辑，最小侵入。

### 5.3 audio 锁

`ApiHelper.interceptTTS` 跑在 TTS 回调线程；在其中同步等待会持住 audio 管线锁，导致整机卡死（叫不醒、没声音、只能断电）。所有网络请求必须丢线程池，回调里只投递。

### 5.4 注入补丁

L1 = 原厂 APK + 我们的 `Bridge` + 注入补丁。核心 5 处：

| # | 位置 | 改法 | 目的 |
|---|---|---|---|
| 1 | `ExampleApp.onCreate` | 追加 `Bridge.init(this)` | 桥入口（manifest 不可改，只能挂已有组件） |
| 2 | `NLUDispatcher.onASRResult(String)` / `(ASRResult)` | 先调 `Bridge.onAsrResult(...)` | 把识别文本转发给 L2 |
| 3 | `MqttTransportChannel.createChannel` | 方法体置空 | 原厂 MQTT 连不上已死服务器会崩溃，掐掉 |
| 4 | `DefaultChatHandler.eventReceived` | 改为只 `reset()`，不播音 | 抑制原厂闲聊播报，避免与 L2 TTS 双播 |
| 5 | `DefaultIlleageChatHandler.eventReceived` | 同上 | 同上 |

> 当前 `src/l1/build.ps1` 还包含更多注入点：`ExampleANTEngineInitializer.onEngineInitDone` → `Bridge.setEngine`（引擎实例）、`NLUDispatcher.onWakeupResult` → `Bridge.onWakeup`（录音起始）、`com.unisound.common.e` 的 `openAudioIn` / `readData` / `closeAudioIn` 三处 PCM tee、`UniMediaPlayer.playBeepSound` → `Bridge.beepGain`（提示音增益）、`NativeANTEngine.doPlayTTS` → `Bridge.allowEngineTts`（接管原厂播报）。**以 `src/l1/build.ps1` 为当前注入点的权威清单**；定位能力按用户要求保留，未做修改。

### 5.5 构建流程

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\src\l1\build.ps1
# 产物：src/l1/build/r1brain-l1.apk（约 31 MB）
```

| 步 | 动作 |
|---|---|
| 1 | 校验底包 `src/l1/vendor/Unisound_original.apk` 的 SHA-256（不匹配拒绝构建） |
| 2 | baksmali 反汇编原厂 `classes.dex` → smali 树 |
| 3 | javac → d8 → baksmali 编译我们的 `Bridge`（只依赖 `android.*`，不依赖厂商 jar） |
| 4 | 合并 smali + 执行上述注入补丁 |
| 5 | smali 组装完整 `payload.dex`（原厂全部类 + 我们的类） |
| 6 | `src/l1/tools/build_janus.py` Janus 套壳：前置 DEX + 原 zip 追加，重算偏移与校验 |
| 7 | `verify_janus.py` 五道自检：文件头 / file_size / Adler32+SHA-1 / zip 条目数 / 安装字节一致 |

### 5.6 Janus 原理与限制

- 文件头写 `dex\n035`：安装/运行时 ART 从 offset 0 读，执行我们的完整 DEX；
- 尾部仍是合法 zip：PackageManager 校验 v1 签名时读到原厂内容，签名有效，可覆盖系统应用；
- 关键是把 zip 中央目录偏移整体前推 dex 长度，并改写 DEX 头的 `file_size`、Adler32 与 SHA-1；
- 因此 zip 部分（原厂约 24.9 MB / 134 条目）**一个字节都不能动**。

| 限制 | 原因 |
|---|---|
| 不能加 `<receiver>` / `<service>` / `<permission>` | 改 manifest 导致 Janus v1 摘要失配 |
| 所有接收器只能运行时注册 | 同上；在 `Bridge.init()` 里 `registerReceiver` |
| 唤醒词不能改 | 原厂本地 KWS，词表在包内 |
| L1 改动成本高 | 每次重打包 31 MB + 推送约 110 秒 + 安装约 45 秒；**能放 L2 就别放 L1** |
| L1 不播 TTS（主路） | 播报统一由 L2 的 HTTP TTS 负责，避免两套声音打架 |

### 5.7 安装与回退

```powershell
# 安装（禁止 adb install）
adb -s <IP>:5555 push .\src\l1\build\r1brain-l1.apk /data/local/tmp/r1brain-l1.apk
adb -s <IP>:5555 shell "cd /data/local/tmp && nohup sh -c 'pm install -r /data/local/tmp/r1brain-l1.apk > l1.log 2>&1' >/dev/null 2>&1 &"
# 等待约 45 秒后：adb -s <IP>:5555 shell "cat /data/local/tmp/l1.log"  期望 Success
```

回退：`pm uninstall com.phicomm.speaker.device` → 系统自动回落到 `/system/app/Unisound`；回退后语音助手叫不动是原厂闸门状态，不是故障。未被动过的原厂机可能因签名不同报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，先 `pm uninstall` 再装。

---

## 6. 术语表

### 架构

| 词 | 含义 |
|---|---|
| **L1** | 桥层；Janus 顶替 `com.phicomm.speaker.device` 的包，持有原厂唤醒/ASR/TTS/灯环，很少改 |
| **L2** | 业务层；自有普通 App `com.r1.brain`，全部业务逻辑，随时 `pm install` |
| **L3** | 控制面；跑在 PC/NAS/浏览器，放配置、日志、部署工具，不装设备上 |
| **桥 / Bridge** | L1 与 L2 的通信通道（定向广播 + extras）；L1 中指取文本、发广播、调灯环的那个类，不含业务 |
| **单一入口** | 所有外部请求只进 L2，L1 不监听端口 |

### 设备与安装

| 词 | 含义 |
|---|---|
| **Janus** | CVE-2017-13156；APK 前贴 DEX，ART 从 offset 0 读我们的代码，PackageManager 从尾部读原厂签名——代码是我们的，身份是原厂的 |
| **顶替** | 用 Janus 把我们的代码塞进原厂包身份；包名必须是 `com.phicomm.speaker.device` |
| **前置 DEX** | Janus 文件前段（本机实测 8,128,580 字节） |
| **原厂壳** | Janus 文件尾部完整原厂 APK（24,936,387 字节） |
| **MOD** | 第三方改造包；当前装的是 `unisound_MOD_v1.0.4` |

### 系统与权限

| 词 | 含义 |
|---|---|
| **`ISysPrivate`** | R1 定制 Binder 服务（`FXSystemPrivate`），读属性、设系统模式；AOSP 没有 |
| **`MessageDispatchManager`** | R1 定制进程内消息总线，灯环靠它 |
| **`seinfo` / SELinux 域** | 决定进程权限；`untrusted_app` 最低、`platform_app` 较高、`system_app` 最高；由签名与 `sharedUserId` 决定 |
| **`subdevices_avail`** | ALSA PCM 剩余采集流数，`0` = 被占满 |

### 音频

| 词 | 含义 |
|---|---|
| **四麦 / 4mic** | R1 四麦克风环形阵列，半径 3.5 cm 十字排布 |
| **`ma4 codec`** | 四麦所在声卡（card1），`/proc/asound/card1` |
| **AudioFlinger** | 安卓音频服务（在 mediaserver），App 通过它录/放音 |
| **Audio HAL** | `audio.primary.rk30board.so`，链了四麦算法 |
| **`uni_4mic_pcm_open`** | 四麦 HAL 打开接口，最终调 `pcm_open(card1)` |

### 云知声相关

| 词 | 含义 |
|---|---|
| **云知声 / unisound** | R1 语音引擎供应商（`com.unisound.*`），唤醒与 ASR 均出自它 |
| **ANT SDK** | 云知声语音会话框架，用 pipeline（责任链）分发事件 |
| **pipeline Handler** | 责任链上的一环；优先级数字大的先拿事件（310 > 300） |
| **`ApiHelper.interceptTTS`** | 原厂 TTS 回调点；在此同步等待会让整机卡死 |
| **闸门 / bindgate** | 原厂三道人造检查：未绑定 / 无网络 / 待升级，均依赖已下线服务器 |

### 日常用语

| 词 | 含义 |
|---|---|
| **`error: closed`** | adb 连接被设备掐断；不是失败，是结果丢了 |
| **adbd 挂死** | 设备端 adb 守护进程卡住，TCP 能连但握手不回；只能断电恢复 |
| **体检** | 跑 `src/tools/r1-doctor.ps1` 看设备全貌 |
| **探针** | `src/tools/probe-app`，12 KB 录音测试 App |
