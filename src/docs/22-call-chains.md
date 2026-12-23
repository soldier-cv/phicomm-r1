# 调用链路（当前运行时行为）

> 目的：看图就知道每一步调了谁、走不走外网、调哪个接口、失败会怎样。
> **本文描述当前运行时行为，以 `src/l2-app/src/com/r1/brain/` 代码为准**；配置默认值见 `Config.java`，接口清单见 `08-http-api.md`。
> 图例：`──` 设备内调用；`╌╌` 外网请求；`[接口]` HTTP 路径；`{广播}` 跨进程广播。

---

## 0. 总览

```mermaid
flowchart LR
  subgraph 设备内
    U[用户说话] --> L1[L1 唤醒 + 录音 tee<br/>PCM → WAV]
    L1 -- {ASR_AUDIO path} --> L2[MainService.onVoiceAudio]
    L2 --> ASR[AsrClient.transcribe]
    L2 --> IR[IntentRouter 本地意图]
    IR -- 命中 --> LOCAL[本地动作<br/>音量/闹钟/灯环/点歌/天气]
    IR -- 未命中 --> BRAIN[Brain.callLlm + Tools]
    L2 --> TTS[SpeechEngine<br/>分句 + 有序播放]
    W[网页 / 手机 :8686] --> HS[HttpServer]
    HS --> BRAIN
    HS --> PLAY[MusicPlayer]
    L1 -- 反射 --> LED[灯环 IPC]
  end
  ASR ╌╌ ▶|POST /v1/asr/transcribe| AG[(自建 ASR 网关 :8720)]
  BRAIN ╌╌ ▶|POST /chat/completions| LLM[(大模型服务)]
  TTS ╌╌ ▶|POST /v1/audio/speech| TS[(HTTP TTS 服务)]
  PLAY ╌╌ ▶|取直链 / 中转取字节| MU[(songloft / 网易云 / QQ)]
  IR ╌╌ ▶|天气 / 智能家居| WE[(和风 / wttr.in / HA)]
```

一句话：**语音只能从 L1 进来，网页只能从 8686 进来；两条路最终都汇到 `IntentRouter`（未命中再走 `Brain` 的大模型）。**

- 唤醒词与麦克风归原厂链路，L2 不自采麦克风。
- 本地意图命中就不调大模型；模型只在本地未命中时介入。
- 语音回复一定经喇叭播报；网页只在 `autoSpeak` 打开时才念。

---

## 1. 语音主链路：说一句话

```
用户：「小讯小讯，播放一首周杰伦的歌」
  │ ① 唤醒（原厂链路）
  ▼
[L1] 原厂 com.phicomm.speaker.device（Janus 顶替原厂包）
  │ ② openAudioIn → readData 上 tee PCM（16k/16bit/单声道）
  │ ③ 边读边写 WAV（≤10 秒），closeAudioIn 封口
  │ ④ sendBroadcast {com.r1.bridge} type=ASR_AUDIO, path=…
  ▼  （定向广播，只发给 com.r1.brain）
[L2] MainService
  │ ⑤ BridgeReceiver.onReceive → noteL1() 刷新 L1 在线时间戳
  │ ⑥ onVoiceAudio(path) 读文件 → AsrClient.transcribe()
  │     └─ POST {asrUrl}/v1/asr/transcribe（见 §9）→ text
  │ ⑦ say(text) → Brain.handle() → 单线程池串行，同一时刻只处理一句
  │ ⑧ IntentRouter.handle(text) 逐组匹配（见 §3）
  │     └─ 命中「点歌」→ playSong() → 直链 → MusicPlayer.play()
  │ ⑨ Brain.recordTurn() 落历史；MainService.speak(reply)
  ▼
[L2] SpeechEngine
  │ ⑩ 分句 → 首句立即合成、其余最多 3 路并发 → 落盘缓存
  │ ⑪ 严格按原顺序 MediaPlayer 播放（播第 N 句时第 N+1 句已在合成）
  ▼
喇叭出声 → 灯环回到常亮效果
```

关键点：

- `Brain` 用单线程池 + 公平锁 `requestLock`，语音与网页同一时刻只跑一条指令。
- 文本进 `IntentRouter` 前先归一：剥句首唤醒词/口头语（`stripLead`）、修近音错（`fixNearMiss`，如「连续兑换」→「连续对话」）、去句尾标点。
- 语音轮由 `VoiceSession` 统一收尾：唤醒时音乐 `pauseForVoice()` 暂停并记标记；听懂后灯环转 `loading`；开口时灯回常亮效果；播完 / 取消 / 没听清 → `end()` 恢复音乐、灯回常亮；90 秒兜底强制收尾。用户在这一轮里说了「暂停 / 停止 / 点歌」会清掉标记，不再自作主张恢复。
- 播报期间 `onAudioData` 只算能量不写盘，持续高于自适应底噪阈值即 `stopOriginalTts()` 转录音；播报可被「别说了」/新一轮唤醒打断。
- 没听清有次数上限（`MAX_CLARIFY_STREAK`），连续对话里最多静默续听 3 次；填充词（嗯/啊/哦）不当指令。
- 一轮的状态流转：

```
待唤醒 ──唤醒──► 聆听（音乐让路、灯呼吸） ──ASR 出文本──► 思考（灯 loading）
   ▲                                                    │
   └──────── 播完/没听清 → end() 恢复音乐、灯回常亮 ◄────┘
                    播完且需续听 → continueListening()（再听一句）

任意时刻：唤醒 /「别说了」→ 打断播报；整轮 90 秒兜底强制收尾。
```

- 续听只有 L1 v3 支持（`MainService.canFollowUp()`）：不走 `enterASR`，从唤醒态麦克风流直接录、自己判停，6 秒没人说话就收场；续听前等 300ms 再收音，避免录进 TTS 尾音。

### 1.1 未命中本地意图：交给大模型 + 工具

```
ASR 文本 → IntentRouter 未命中
        → Brain.callLlm：带 systemPrompt + tools（音量/音乐/灯环/闹钟/天气/状态/时间/停止播报）
        → 模型返回 tool_calls（finish_reason=tool_calls）
        → Tools.call() 拼一句本地意图听得懂的话，交给 IntentRouter 执行
        → 把工具返回的固定文案直接当播报内容（不再二次请求模型改写）
```

- 工具执行复用本地意图，保证「模型调的」和「用户说的」行为一致。
- 上游不认 `tools`（400）时自动去掉重发，退回纯对话。
- 打开 `llmTools` 时 prompt 追加「能用工具就直接做」，且明确「没调用工具就不能说『已为你开启/已设置/已完成』」；关闭时追加「你没有直接操作设备的能力」硬规则。
- 工具清单与参数在 `Tools.schema()`；新增工具同时补 schema 与 `Tools.call` 分支。

---

## 2. Web/HTTP 链路与 8686 服务

```
浏览器 R1.sendCommand(text)
  │ POST /api/v1/chat  {text, source, autoSpeak}
  ▼
HttpServer（:8686，固定 8 线程池）
  │ ① checkToken()：X-Token / Bearer / ?token= / Cookie / body.token
  │ ② Brain.request(cfg, text) ← 与语音同一条路（IntentRouter → LLM）
  │ ③ 若 autoSpeak=true → MainService.announce(reply)（跟随「合成」设置）
  ▼
返回 JSON：{ok, reply, engine, echoMode, costMs, time}
```

`engine` 取值：`local`（本地意图）/ `echo`（回显模式）/ `llm`（真调用了大模型）；网页据此显示「本地意图 / 回显模式 / 模型名」。

常用接口（均带令牌校验，`X-Token` / `Bearer` / `?token=` / `Cookie` / `body.token`）：

| 方法 | 路径 | 用途 |
|---|---|---|
| `GET` | `/api/v1/status` | 在线状态、运行时长、内存、L1 在线、版本 |
| `GET/POST` | `/api/v1/config` | 读 / 写配置（含闹钟、ASR、TTS、音乐、天气、HA） |
| `POST` | `/api/v1/chat` | 发指令，返回 `{ok,reply,engine,echoMode,costMs,time}` |
| `GET` | `/api/v1/history` | 最近 50 条对话历史 |
| `GET` | `/api/v1/player` | 播放器状态（进度、曲目、睡眠定时） |
| `GET` | `/api/v1/music/list` | 本地曲库列表 |
| `GET` | `/api/v1/music/lyrics` | 歌词（同名 `.lrc` 或 songloft LRC） |
| `GET` | `/api/v1/weather` | 天气查询 |
| `POST` | `/api/v1/tts` / `/tts/stop` | 合成播报 / 停止 |
| `GET` | `/api/v1/l1/light` | 灯环控制与状态 |
| `GET` | `/api/v1/asr/quota` | ASR 本月用量 |

**回显模式（echoMode）**：未配置大模型 API Key 时 `Config.isEchoMode()` 为真，本地意图仍未命中时不调模型，直接回「收到指令：「…」。（当前尚未配置大模型 API Key，处于回显验证模式…）」，并在 `/api/v1/chat` 响应里带 `echoMode=true`。

页面轮询频率：

| 页面行为 | 接口 | 频率 |
|---|---|---|
| 所有页面（引擎） | `GET /api/v1/status` + `GET /api/v1/config` | 每 **10 秒**（`visibilitychange` 隐藏时停，回前台补一次） |
| 播放器状态 | `GET /api/v1/player` | 每 **3 秒**，另加本地每秒插值进度 |
| 对话页 | `GET /api/v1/history` | 页面加载 + 每次发消息后 |
| 发指令 | `POST /api/v1/chat` | 手动 |
| 音乐搜索 / 点播 | `GET /api/v1/music/search` / `POST /api/v1/music/play` | 手动 |
| 歌词 | `GET /api/v1/music/lyrics` | 播放后按当前曲目请求 |
| 设置页保存 | `POST /api/v1/config` | 手动 |
| 日志页 | `GET /api/v1/logs` | 手动刷新 |

拉不到状态时页面顶部变红但不清空上一次数据。

---

## 3. 意图路由与本地语音指令表

`IntentRouter.handle()` 顺序即优先级，命中即返回（归一后匹配）：

```
interrupt → chatMode → receivers → phone → alarm → music → scene
         → timeAndWeather → systemOps → volume → light → HomeAssistant → null
```

| 顺序 | 分类 | 触发示例 | 实际动作 | 外网？ |
|---|---|---|---|---|
| 1 | 打断播报 | 别说了 / 安静点 / 闭嘴 | `SpeechEngine.stop()` + `L1Bridge.stopSpeak()` | 否 |
| 2 | 连续对话 | 开启连续对话 / 电话模式 / 免唤醒 / 结束对话 | 改 `Config.continuousChat` | 否 |
| 3 | 接收端开关 | 打开蓝牙 / 隔空播放 / 投屏 / 进入配对 | `Receivers` | 否 |
| 4 | 打电话 | 打给 / 拨打 / 呼叫 | 直接答「我没法打电话」 | 否 |
| 5 | 闹钟 | 二十分钟后提醒我 / 明天七点叫我 / 取消闹钟 | 写 `Config.alarms` | 否 |
| 6 | 音乐播控 | 暂停 / 下一首 / 30 分钟后停止 | `MusicPlayer` | 否 |
| 6 | 点歌 | 放一首七里香 / 播放一首周杰伦的歌 / 换一首 | 见 §4 | 是 |
| 7 | 场景 | 晚安 / 早上好 | 定时 + 音量 + 天气 | 早上好查天气 |
| 8 | 报时/日期/天气 | 现在几点 / 今天几号 / 杭州天气 | 本地时间或 `WeatherService` | 天气是 |
| 9 | 运维 | 重启音箱 / 清理垃圾 / 系统体检 | `DeviceOps` | 否 |
| 10 | 音量 | 音量调到 40% / 大声点 / 静音 | `AudioManager` | 否 |
| 11 | 灯环 | 开灯 / 关灯 / 呼吸灯 / 休眠灯 | 经 L1（见 §6） | 否（跨进程） |
| 12 | 智能家居 | 打开客厅灯（需配 HA） | Home Assistant REST | 是（局域网） |
| 13 | 其余 | 随便聊点什么 | `Brain.callLlm()` | 是 |

### 3.1 语音指令表（当前实装，完整）

| 说什么 | 做什么 | 走本地？ |
|---|---|---|
| 声音大一点 / 小一点 / 音量调到 40 | 音量 ±2 或指定百分比（>100 拒绝，不夹到 100） | ✅ |
| 下一首 / 上一首 / 暂停 / 继续播放 | 播放控制 | ✅ |
| 放一首七里香 / 播放一首周杰伦的歌 / 换一首 | 云音乐搜索并播放 | ✅ |
| 明天七点叫我 / 二十分钟后提醒我 | 加闹钟（一次性/每天） | ✅ |
| 取消闹钟 | 关闭全部闹钟 | ✅ |
| 现在几点 / 今天几号 | 本地时间（北京时间） | ✅ |
| 今天天气 / 杭州天气 | 和风天气或免 Key 开放源 | ✅ |
| 晚安 / 早上好 | 睡眠定时 + 音量 + 天气 | ✅ |
| 开灯 / 关灯 / 呼吸灯 / 休眠灯 / 流光 | 灯环（经 L1） | ✅ |
| 打开客厅灯 / 关闭客厅灯 | Home Assistant（需配置） | ✅ |
| 别说了 / 安静点 | 打断当前播报 | ✅ |
| 清理垃圾 / 系统体检 / 重启音箱 | 运维 | ✅ |
| 开启连续对话 / 电话模式 / 结束对话 | 连续对话开关 | ✅ |
| 打开蓝牙 / 隔空播放 / 投屏 / 进入配对 | 接收端开关 | ✅ |
| 30 分钟后停止 / 取消睡眠定时 | 播放睡眠定时 | ✅ |
| 放点音乐 / 随便放一首 | 从曲库随机放 | ✅ |
| 打给 / 拨打 / 呼叫 | 明确答「我没法打电话」 | ✅ |
| （其它） | LLM | ❌ |

> 天气/灯环/点歌都带「失败样子」：取不到就明说原因，不静默。

---

## 4. 音乐链路

### 4.1 点歌（语音「放一首 X」）

```
IntentRouter.playSong(keyword, artistMode)
  │
  ├─ 本地纠错：MusicSource.localEnabled 时 SongloftProvider.fuzzyMatch 修正歌名
  ├─ MusicSource.allWithResults(cfg, keyword)
  │     └─ 按「点歌音源」顺序（默认 songloft → netease → qq）搜出所有有结果的音源
  │        · songloft：GET {songloftUrl}/api/v1/songs?keyword=X&limit=20
  │        · 网易云：GET music.163.com/api/search/get?s=…&type=1
  │        · QQ：GET c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=…
  │
  ├─ 选哪一首
  │     ├─ 按歌手：只认「第一顺位主唱」匹配（leadArtistMatches），再随机取
  │     └─ 按歌名：原名 > 带版本后缀 > 翻唱/现场（titleScore 打分排序）
  │
  ├─ 逐个候选取直链（最多 8 首，试听片段/取不到就换下一首）
  │     ├─ songloft：GET /api/v1/songs/{id}/play?access_token=<本地令牌>
  │     ├─ 网易云：GET /api/song/enhance/player/url?ids=[id]&br=320000
  │     └─ QQ：POST u.y.qq.com/cgi-bin/musics.fcg（zzc 签名，vkey.GetVkeyServer）
  │
  └─ 拿到直链 → MusicPlayer.play(url, title)
        └─ MusicRelay.localUrlFor(url) → http://127.0.0.1:<port>/audio.mp3?u=…
              └─ MediaPlayer.setDataSource(回环地址) → prepareAsync → start
```

音源优先级：`MusicSource.SEARCH_CHAIN = {SONGLOFT, NETEASE, QQ}`，设置页「点歌音源」（`musicProviders`）可过滤/重排；本地库靠 `songloftUrl` + `songloftToken` 同时非空激活（任一为空自动跳过）。某源命中但取不到播放地址时继续降级到下一个源，全失败才提示。

**MusicRelay**：远端音频不直接交给 `MediaPlayer`（本机 mediaserver 的老 HTTP 栈拉不动 CDN），改为 L2 起一个**只监听回环**的最小 HTTP 服务：单连接、支持 `Range` 透传（拖动进度）、8KB 流式转发、用完即断。本地文件与中转未起来时直连原地址。

**网页点歌**走同一套能力：

```
GET  /api/v1/music/search?source=netease&q=晴天   → MusicSource.search()
POST /api/v1/music/play    {source, id, title}   → MusicSource.songUrl() → MusicPlayer.play()
GET  /api/v1/music/songloft/list                 → 自建曲库全量列表（网页「自建曲库」页）
POST /api/v1/music/cookie  {source, cookie}      → 写进 Config（只存设备本地）
```

未登录时热门曲目多为翻唱、会员曲目取不到直链——这是数据源行为。网易云需 `MUSIC_U`，QQ 需 `uin` + `qm_*` + `keyst`。

| 音源 | id | 搜索 | 取直链 | 登录态 |
|---|---|---|---|---|
| 本地曲库 | `songloft` | `/api/v1/songs?keyword=` | `/api/v1/songs/{id}/play?access_token=` | `songloftUrl`+`songloftToken` 非空才启用 |
| 网易云 | `netease` | `/api/search/get?s=&type=1` | `/api/song/enhance/player/url?ids=&br=320000` | `neteaseCookie`（需 `MUSIC_U`） |
| QQ 音乐 | `qq` | `splcloud/fcgi-bin/smartbox_new.fcg?key=` | `musics.fcg`（`zzcSign` 自实现，仅用 `MessageDigest`+`Base64`） | `qqCookie`（`uin`+`qm_*`+`keyst`） |

`MusicSource` 枚举把协议值（`id()`）与展示名（`label()`）分开：`netease`/`qq`/`songloft` 只出现在 HTTP 参数与前端状态里，改名等于改协议。加新音源只需加枚举常量并实现 `search`/`songUrl`/`hasLogin`/`saveCookie`。

### 4.2 歌词与曲库

- 本地音频：读**与音频同目录同名**的 `.lrc`（`GET /api/v1/music/lyrics?path=`）。
- 自建曲库：播放器拿到的是 HTTP 直链、无本地 `.lrc`，网页按 `source=songloft&id=` 请求，`SongloftProvider.lyric()` 调 `GET {songloftUrl}/api/v1/songs/{id}/lyric` 取回 LRC 原文。
- 曲库规模：约 **322 首**（设置页「测试」回 `{ok:true,total:322}`）；列表走 `/api/v1/songs?limit=5000` 预取缓存，本地模糊匹配毫秒级。

---

## 5. 天气链路

```
WeatherService.query(cfg, city, day)
  │ CHAIN = [QWeatherProvider, FreeWeatherProvider]，顺序即降级顺序
  │ ① QWeatherProvider（cfg.weatherKey 非空才启用）
  │     ├─ GET {weatherHost}/geo/v2/city/lookup → location id（失败回落公共 geoapi）
  │     └─ GET {weatherHost}/v7/weather/now 或 /v7/weather/3d（day=1/2）→ 播报词
  │ ② FreeWeatherProvider → GET wttr.in/{city}?format=…（HTTPS 握手失败降级 HTTP）
  └─ 全部失败 → 「【城市天气】当前网络较忙，暂时无法获取实时天气数据，请稍后再试。」
```

- 城市来源：话里「XX 天气」→ 配置城市 → 默认「北京」。明天/后天走预报接口。
- 入口：语音「杭州天气」、网页「测试天气」、`GET /api/v1/weather?city=`；网页可用 `only=qweather|wttr` 单测某个源。
- 和风 Key 未配或调用失败时平滑降级到免 Key 开放源，不报错弹窗。

## 6. Home Assistant（智能家居）

配了 `haUrl` + `haToken` 才生效。`GET /api/states` 把中文设备名匹配到 entity_id（域优先级 light/switch/fan/media_player/scene/script/input_boolean），再 `POST /api/services/homeassistant/turn_on|turn_off` 开关。找不到设备 / 连不上都回明确话术；走局域网 HTTP。

## 7. 灯环链路（唯一一条 L2 → L1 的命令）

```
语音「开灯」/ R1.setLight('wakeup') / GET /api/v1/l1/light?mode=wakeup
  ▼
[L2] IntentRouter.light() 或 HttpServer
  │ ① MainService.l1Alive()？90 秒内收到过 L1 心跳才继续
  │ ② 记为常亮效果 → L1Bridge.sendLight(ctx, LightEffect)
  │     └─ sendBroadcast {com.r1.bridge.cmd} cmd=light, mode=…
  ▼
[L1] Bridge.LightCommandReceiver → 反射 PhicommLightController → 原厂 IPC → 灯环变化
  │ 回广播 {com.r1.bridge} type=LIGHT_RESULT, mode, ok
  ▼
[L2] BridgeReceiver → L1Bridge.onLightResult()（GET /api/v1/l1/light/state 可查）
```

预置效果：`wakeup`（唤醒色）/ `loading`（呼吸）/ `dormant`（休眠微光）/ `net`（断网）/ `scan`（流光）/ `off`（全灭）；无任意 RGB 接口。HTTP 接口发广播后就返回 `{"ok":true}`，不等灯环真正亮，真实结果看回执或 `light/state`。

---

## 8. 定时 / 闹钟链路

```
设置：语音「二十分钟后提醒我」/ 网页设置页新增闹钟
  │ → IntentRouter.addAlarm() 或 POST /api/v1/config {alarms:[…]}
  │ → 写 Config.alarms（JSON 数组，最多 50 条）
  ▼
[L2] AlarmScheduler：Handler 每 15 秒 tick
  │ ① 取北京时间 HH:mm（GMT+08:00）；时钟未同步（早于 2024）时不触发
  │ ② 遍历启用的闹钟，与 time 比对（同一分钟只触发一次，去重状态落盘）
  │ ③ 一次性闹钟（once=true）触发后置 enabled=false 并落盘
  │ ④ 同一分钟多个闹钟合并成一条播报
  │ ⑤ action=weather：在后台线程查天气再播（主线程查会抛 NetworkOnMainThreadException）
  │ ⑥ MainService.announce("北京时间 08:00，闹钟时间到。……")
  ▼
SpeechEngine → 喇叭
```

`action` 决定播什么，建闹钟时必须写进去：

| action | 触发时念什么 |
|---|---|
| `speak`（缺省） | 备注文本，例如「北京时间 07:55，闹钟时间到。播报天气」 |
| `weather` | 先查天气，再念「…闹钟时间到。【城市天气】当前…」 |

不用 `AlarmManager`：设备常驻前台服务、常年通电，15 秒轮询更简单可靠且不受省电策略影响，代价是最多晚 15 秒响。语音设闹钟走本地中文数字解析，不调大模型。

---

## 9. 自建 ASR 网关契约（当前状态）

> **原厂云知声云端识别已下线**：云端 `aios-home.hivoice.cn` 域名不解析、恒回 `609`，本地语法只会硬套命令词。语音识别唯一通道是自建 ASR 网关。L2 在 `asrEngine=self` 时忽略原厂的 `ASR_RESULT` / `ASR_WEAK`。

网关源码已开源：[soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway)；网关侧完整对接说明见 [docs/INTEGRATION.md](https://github.com/soldier-cv/asr-gateway/blob/main/docs/INTEGRATION.md)。

| 项 | 当前值 |
|---|---|
| 服务地址 | `http://<网关IP>:8720`（局域网；设备走局域网） |
| 配置 | `asrActive`（`auto` 自动 / `native` 原厂 / `<配置 id>` 指定）+ `asrProfiles` 列表（每项含地址与令牌）；`asrUrl`、`asrToken` 只是当前选中的镜像，供旧页面与导出使用 |
| 鉴权 | 请求头 `X-API-Key: <asrToken>`，令牌明文只存本机，页面只回 `hasAsrToken` |
| 转写接口 | `POST /v1/asr/transcribe`，multipart 字段 `file`，body 为 16k/16bit/单声道 WAV（1~10 秒） |
| 返回 | `{text, duration_seconds, provider_type, ...}`；`duration_seconds` 为秒，`provider_type` 为引擎名 |
| 用量 | `GET /usage`（同令牌，**不计调用次数**），供设置页「测试/用量」展示 |
| 错误体 | `{error:{code,message}}`；`QUOTA_EXCEEDED` 为 HTTP 429 |
| 计费 | 按次数计费，**不用流式**：整段上传每句只计一次 |
| 配额 | 按时长/按次数、上限可配、按月重置由网关侧负责，L2 不重复实现 |

失败处理：自动模式按 `asrProfiles` 顺序逐个尝试，前一个不可达就换下一个；全部失败 → 语音「没听清」。`QUOTA_EXCEEDED`（429 或 200 body 里的 `error.code`）→ 语音「本月语音识别额度已用完」并停止，不重试、不换网关（换过去只是把另一份额度烧掉）。

测试入口：`GET /api/v1/asr/health?url=&token=`、`POST /api/v1/asr/test {url, token, audio(base64 WAV)}`、`GET /api/v1/asr/quota`；三个接口默认都取当前选中（或自动首选）的那一份配置。

---

## 10. TTS 播报引擎

播报走三级兜底，顺序固定：

```
MainService.speak/announce(text)
  │ ① VoiceProfiles.ttsChain(cfg) 有候选？（auto = 整份列表；指定 id = 只用它）
  │     └─ SpeechEngine.speakTo(chain, text, cb)
  │           ├─ split()：按 。！？；\n 切句，单句 >60 字按 ，、 再切；整段上限 2000 字
  │           ├─ 首句立即合成，其余最多 3 路并发
  │           │     └─ POST {配置.url}/v1/audio/speech {model, voice, input, speed, response_format:mp3}
  │           │           └─ 音频落盘 cacheDir/tts（LRU 40 条 / 8MB，MD5 key）
  │           ├─ 严格按原顺序播放，播第 N 句时第 N+1 句已在合成
  │           ├─ 整段没出声 → 换下一份配置重来（自动模式）
  │           └─ 新播报 generation 递增，旧任务自动放弃；单句合成失败跳过继续
  │  全部配置失败 onError（非 STOPPED）→ ②
  │ ② 原厂 TTS（经 L1Bridge.speak）
  │     └─ v3 回 TTS_DONE 对序号收尾；否则按字数估时兜底
  │  没念出来 / L1 不在线 → ③
  │ ③ 系统 TTS（tts.speak，本机通常不可用）
  ▼
MediaPlayer 逐句播放
```

- HTTP TTS 无论是否续听都挂回调；被新播报打断（`STOPPED`）不算失败，不去走原厂兜底。
- 语音轮超 80 字按句号截断（语音场景取舍）；整段播报上限 2000 字。
- 合成校验音频魔数（ID3 / MPEG 帧头）与 Content-Type，防止错误 JSON 落盘成坏缓存（缓存 key 为 `配置id|url|model|voice|keyHash|text` 的 MD5）。
- 自动模式记住「最近一次成功的配置」，下次先试它；前端试听返回的 `engineName` 就是实际出声的那一份。

TTS 相关配置项：

| 配置 | 含义 |
|---|---|
| `ttsActive` | `auto`（默认，按列表顺序自动选）/ `native`（原厂 TTS）/ `<配置 id>`（固定用某一份） |
| `ttsProfiles` | 配置列表：`{id, name, url, model, voice, key}`，可多份；单条只填地址也能用 |
| `ttsEngine` / `ttsUrl` / `ttsKey` / `ttsModel` / `ttsVoice` | 旧版单端点字段，现在是 `ttsProfiles` 里当前选中那份的镜像（落盘时自动同步） |
| `ttsSpeed` | 全局播报语速（对所有配置生效） |
| `response_format` | 固定 `mp3`（MediaPlayer 原生解码，体积约为 PCM 的 1/3） |

首句延迟地板来自 TTS 固定开销（连接 + 模型预热），短文本压不下去；常用短语靠缓存命中可做到 0.15 秒出声。

---

## 11. 线程与超时

| 执行体 | 线程模型 | 超时 / 上限 |
|---|---|---|
| HTTP 服务（`HttpServer`） | 固定 8 线程池 | body ≤ 64KB |
| `Brain`（对话） | 单线程池 + 公平锁（5s 抢锁） | 大模型 连接 5s / 读 20s，响应 ≤ 2MB |
| `SpeechEngine` 播放 | 单线程（保证顺序） | 单句播放最长 20s |
| `SpeechEngine` 合成 | 固定 3 线程 | 连接 5s / 读 30s |
| `AlarmScheduler` | 主线程 Handler，15s tick | —— |
| `MusicPlayer` | 主线程播放 + 单线程 IO 扫盘 | 由 MediaPlayer 决定 |
| `MusicRelay` | 回环 ServerSocket + 每连接一守护线程 | 连接 8s / 读 20s |
| `AsrClient` | 同步 HTTP | 连接 3s / 读 30s，响应 ≤ 256KB |
| L1 心跳 | 独立守护线程 | 90 秒判离线 |

---

## 12. 失败时发生什么

| 环节 | 失败表现 | 用户看到/听到 |
|---|---|---|
| L1 未运行 | `/status` 的 `l1=false`，90 秒无心跳 | 语音没反应（唤醒本身由原厂负责） |
| ASR 没出文本 | 网关不可达 / 空文本 | 语音「没听清」，有次数上限 |
| ASR 额度用尽 | 429 / `QUOTA_EXCEEDED` | 语音「本月语音识别额度已用完」，停止 |
| 大模型不通 | `Brain` 抛错 | 播「抱歉，我这边出错了」；网页显示原始错误 |
| 未配 Key | `echoMode=true` | 回显模式：复述并提示去配 Key |
| 三级 TTS 全挂 | 系统 TTS 也不可用 | 只有网页文字，没有声音 |
| 直链取不到 | 逐个换候选音源/曲目 | 「这几首需要登录，去网页贴 Cookie」/「取不到地址，换一首」 |
| 天气两源都挂 | 门面吞异常并降级 | 「网络较忙，稍后再试」 |
| L1 不在线时点灯环 | 发广播前被拦下 | 「灯环没连上 L1」 |
| 网页令牌错 | 401 | 页面提示补令牌 |

---

## 13. 快速自检

```powershell
$base = "http://<IP>:8686"

# 主链路（不用嘴，直接打接口）
Invoke-WebRequest "$base/api/v1/chat" -Method POST -ContentType "application/json" `
  -Body '{"text":"现在几点"}'                      # 期望：本地意图，engine=local，costMs 个位数

# 外部链路
Invoke-WebRequest "$base/api/v1/music/search?source=netease&q=晴天"
Invoke-WebRequest "$base/api/v1/weather?city=杭州"
Invoke-WebRequest "$base/api/v1/l1/light?mode=loading"
Invoke-WebRequest "$base/api/v1/asr/quota"

# 看每一步的日志
adb -s <IP>:5555 logcat -s R1BRAIN:V R1BRIDGE:V
```
