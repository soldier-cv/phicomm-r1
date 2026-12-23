# l2-app —— L2 业务 App

> 不碰麦克风、不碰音频采集；L1 能力经桥广播调用。负责网页控制台、LLM 对话、TTS 播报、
> 本地音乐播放、北京时间闹钟与设备状态遥测。

## 现在能做什么

- **网页控制台**：桌面端 / 移动端各 4 页（首页、对话、音乐、设置），黑金 / 清透双主题，零外链。
- **对话**：`/api/v1/chat`，没配 Key 走回显模式；配了走 OpenAI 兼容接口。
- **本地硬件意图**：音量、静音、播放/暂停、上一首/下一首、睡眠定时、报时、系统体检。
- **TTS**：OpenAI 兼容 `/v1/audio/speech`，音频落盘缓存，`MediaPlayer` 播报；HTTP TTS 不可用时依次回退原厂 TTS（经 L1）、系统 TTS。
- **音乐**：扫描 `/sdcard/Music`、`/sdcard/Download`（最多两层），也支持 HTTP(S) 音频流与同名 `.lrc` 歌词。
- **闹钟**：每 15 秒按北京时间检查，到点通过音箱播报；同一分钟多个闹钟合并播报。
- **遥测 / 日志**：`/api/v1/status`、`/api/v1/logs`（本应用 logcat，默认 200 行，`?lines=` 可取 20~400 行）。
- **开机自启**：`BootReceiver` → 前台服务 `MainService`。

## 访问

浏览器直接打开：

```
http://<音箱IP>:8686/
```

首次使用**不需要令牌**——启动日志会打印「控制台未设令牌：首次使用开放访问」。
如需鉴权，到控制台设置页「访问令牌」自行设置（至少 4 位，留空即关闭鉴权）。
设置后所有 `/api/**` 未带令牌返回 **401**；用
`http://<音箱IP>:8686/?token=<你设置的令牌>` 打开一次，服务端下发 `r1_token`
Cookie，之后页面内的 API 请求自动带鉴权。

## 接口

8686 的静态页面路由、`/api/v1/*` 接口清单、请求 / 响应字段与鉴权方式，统一以 [`src/docs/08-http-api.md`](../docs/08-http-api.md) 为唯一权威契约，本文不再单独维护接口清单。

```bash
curl "http://<音箱IP>:8686/api/v1/status?token=xxx"
curl -X POST "http://<音箱IP>:8686/api/v1/chat?token=xxx" \
     -H "Content-Type: application/json" --data-raw '{"text":"你好"}'
```

## 编译

不依赖 Gradle（设备 API 22，本机没有 AGP）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\src\l2-app\build.ps1   # 生成网页 → 编译 → 签名
```

流水线：`src/web/build-pages.js → javac → d8 → aapt2 link → 塞 classes.dex → zipalign → apksigner`
产物：`build/r1brain.apk`。

网页源码在 `../web/`；`src/l2-app/assets/` 是构建时生成的 APK 资源副本，**不进 git**。
`build.ps1` 在有 Node 时会先跑 `src/web/build-pages.js`，没有 Node 时使用 `src/web/` 下已有产物。

> ⚠️ 签名密钥 `r1brain.jks`（或 `signing.properties` 指定的密钥）不进 git，需自行放置，缺失时构建直接失败。别删；换钥匙重装会报
> `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。

## 调试广播

| 广播 | 作用 |
|---|---|
| `am broadcast -a com.r1.debug.START` | 拉起服务 |
| `am broadcast -a com.r1.debug.PING` | 打印 pid / TTS 状态 / 配置 |
| `am broadcast -a com.r1.debug.SAY --es text "…"` | 模拟听到一句话 |
| `am broadcast -a com.r1.debug.CONFIG --es apiKey xxx --es ttsUrl …` | 写配置 |

## 文件

| 文件 | 职责 |
|---|---|
| `MainService.java` | 前台常驻；持有 Brain / Tts / SpeechEngine / HttpServer / AlarmScheduler |
| `HttpServer.java` | 8686 HTTP 服务：静态页 + REST API + 鉴权 + 错误日志 |
| `Brain.java` | 本地意图 → 回显 / LLM；单线程池 |
| `Config.java` | SharedPreferences 配置；没 Key 就回显 |
| `SpeechEngine.java` | HTTP TTS：缓存、打断旧播报、首帧计时 |
| `Tts.java` | 系统 TTS 兜底（本机无引擎，仅报告状态） |
| `MusicPlayer.java` | MediaPlayer 播放本地/网络音频；扫盘在 io 线程 |
| `AlarmScheduler.java` | 北京时区闹钟，15 秒 tick |
| `DebugReceiver.java` | adb 广播入口（调试用） |
| `BootReceiver.java` | 开机自启 |

## 已知限制

- 设备没有系统 TTS 引擎；HTTP TTS 不可用时回退原厂 TTS（经 L1），都不可用时只能看文字。
- `/status` 的 `l1` 取决于 L1 心跳：90 秒内收到过 L1 心跳才为 `true`。
- 天气：和风优先，未配 Key 或失败时走 wttr.in 兜底；Home Assistant 需配置 `haUrl` + `haToken` 才响应语音开关设备。
- `DebugReceiver` 是 `exported=true`；用户设置过访问令牌后，`SAY` / `CONFIG` 广播必须带同一令牌（`--es token <令牌>`），未设令牌时保持开放。
