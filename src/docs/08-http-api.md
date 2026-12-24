# HTTP API 接口契约（L2 · 8686）

> 权威来源：`src/l2-app/src/com/r1/brain/HttpServer.java` 的 `route()` 与各 handler。本文只描述线上契约，不记设计取舍与阶段复盘。

## 基础约定

- 基址 `http://<音箱IP>:8686`，全部 JSON（UTF-8）；时间统一北京时间（UTC+8）。
- 静态页面公开；一切 `/api/**` 需令牌（见「鉴权」）。未知路径返回 404，方法不符返回 405。
- 请求体支持 `Content-Length` 与 `Transfer-Encoding: chunked`；畸形 JSON 返回 400，不会静默断连。
- `/api/**` 响应 `Cache-Control: no-store`；静态页面/资源 `public, max-age=300`。
- 工作队列 8 线程 + 32 排队，满返回 503；网页 `/chat` 与语音共用执行锁，5 秒内拿不到锁返回 503。
- 配置写入是「合并」语义：请求里没出现的字段保持不变；密钥字段收到 `***` 时跳过。
- 单条 `/chat` 文本 ≤ 500 字；请求体上限 64KB（`/api/v1/asr/test` 为 768KB；APK 走分块流式上传，单块 ≤ 8MB）。
- 错误统一为 `{"error":"<中文说明>"}`；状态语义：400 参数/JSON 非法、401 未授权、404 无此接口、405 方法不符、409 前置条件不满足（如 TTS 未配置、设备不支持蓝牙）、413 请求体过大、500/502 服务端或上游故障、503 队列满/执行锁超时。
- `OPTIONS` 预检返回 204，带 `Access-Control-Allow-Origin: *`、`Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS`、`Access-Control-Allow-Headers: Content-Type, X-Token, Authorization`、`Access-Control-Max-Age: 600`。

## 鉴权（令牌）

- 首次使用（用户尚未设置令牌）控制台开放访问；设置后强制校验。令牌 4~64 位，留空即关闭鉴权。
- 五种传递方式，按 `checkToken()` 顺序：`X-Token` 头 → `Authorization: Bearer <token>` → `?token=` 查询参数 → `r1_token` Cookie → JSON body 的 `token` 字段。
- 用 `http://<ip>:8686/?token=<令牌>` 打开首页时，302 里下发 `r1_token` Cookie（`HttpOnly; SameSite=Lax; Max-Age=31536000`），后续页面内 API 自动带鉴权；静态页本身公开，便于先打开页面再补令牌。
- 未授权返回 401；`POST /api/v1/token` 在已设令牌后修改也必须先通过现有令牌校验，返回 `{ok, authRequired}`。
- L1 不监听端口、不做网络鉴权，只接受 L2 的桥消息（并校验发送方包名/签名）。

## 远程访问拓扑

- **局域网（现役）**：手机/电脑浏览器 → `http://<音箱IP>:8686/api/v1/...` → L2；需要 L1 能力时 L2 再经桥消息调用 L1。IP 由 DHCP 分配，可能变化；在路由器按 MAC 绑定固定 IP 后，断电重启地址才不变。
- **远程（延后，未实现）**：在家用一台同时接入 ZeroTier 与局域网的跳板机做反向代理 + 二次鉴权，转发到 L2:8686；音箱不装 ZeroTier（Android 5.1 / armv7，内存不足）。L2 不感知远程入口，只认本地 8686。

## 静态页面路由

静态页面与资源不需要令牌。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/`、`/index.html` | 按 UA 302 跳转到 `/desktop/home.html` 或 `/mobile/home.html`，保留查询串（如 `?token=`） |
| GET | `/desktop/*.html` | 桌面端 4 个控制台页面（home / chat / music / settings）；手机 UA 访问时 302 跳到同名移动页，带 `?view=desktop` 可强制留在桌面页 |
| GET | `/mobile/*.html` | 移动端 4 个控制台页面 |
| GET | `/assets/*` | 字体、样式与前端引擎脚本 |
| GET | `/favicon.ico` | 站点图标；根路径没有时回落到 `assets/favicon.ico` |

不带目录的 `/<页面>.html` 按 UA 取 `desktop/` 或 `mobile/` 下的同名页面。

## 接口清单（`/api/v1/*`）

| 方法 | 路径 | 作用 |
|---|---|---|
| GET | `/api/v1/status` | 硬件遥测、音量、蓝牙、网络、L1 在线状态 |
| GET / DELETE / POST | `/api/v1/history` | 读取最近 50 条对话 / 清空（POST 带 `{"clear":true}` 亦可） |
| POST | `/api/v1/chat` | 发送文本指令 / 问答，按配置自动播报 |
| GET / POST | `/api/v1/config` | 读取 / 合并保存配置（密钥自动脱敏） |
| POST | `/api/v1/token` | 设置访问令牌（设置后强制校验） |
| GET | `/api/v1/config/export` | 导出完整配置（含密钥、Cookie、ASR、自建曲库令牌、JWT，用于换机） |
| POST | `/api/v1/config/import` | 合并导入配置（令牌不导入；字段与 export 对称） |
| GET | `/api/v1/music/list` | 扫描本机 `/sdcard/Music` 曲库（5 秒缓存） |
| GET | `/api/v1/music/lyrics` | `?path=` 读同名 `.lrc`；`?source=songloft&id=<曲库id>` 读自建曲库 LRC（播放器拿到的是 HTTP 直链，无本地 `.lrc`） |
| GET | `/api/v1/music/songloft/list` | 自建曲库全量列表；未配置返回错误与空表；服务端 10 分钟缓存，网页切到「自建曲库」即拉取 |
| POST | `/api/v1/music/songloft/test` | 测试自建曲库连通性（地址 + 令牌），区分「地址错」与「令牌错」 |
| GET | `/api/v1/music/search` | 云音乐搜索（`source=netease\|qq\|songloft`） |
| POST | `/api/v1/music/play` | 取直链并播放（`source=netease\|qq\|songloft`） |
| POST | `/api/v1/music/cookie` | 保存网易云 / QQ 音乐登录 Cookie |
| GET | `/api/v1/player` | 播放器状态 |
| POST | `/api/v1/player/{play,toggle,pause,stop,next,prev,seek,mode,sleep}` | 播放控制 |
| GET / POST | `/api/v1/receivers` | 统一接收端开关（DLNA / AirPlay / 蓝牙含可发现）。这是开关，不是推流 |
| GET | `/api/v1/playback` | 统一播放状态：喇叭仲裁结果（`owner` = `none\|music\|cast\|speech`、`suspended`、`voiceActive`）+ 本机音乐与 DLNA 投屏各自的曲目/进度/错误。`/api/v1/status` 也带 `playback` 片段 |
| GET / POST | `/api/v1/cast` | 自建 DLNA 开关（`POST {on}`），与 `/api/v1/receivers` 的 `dlna` 同一实现 |
| POST | `/api/v1/cast/control` | 控制台控制投屏播放 `{action:"play\|pause\|stop"}`；响应是统一播放状态，暂停不关接收端 |
| POST | `/api/v1/bluetooth` | 开 / 关蓝牙适配器，可带 `{enabled,discoverable}`，走同一套 `Receivers` 实现 |
| GET / POST | `/api/v1/volume` | 读取 / 设置 STREAM_MUSIC 主音量 |
| POST | `/api/v1/tts` | 触发一次语音播报（等同首帧播放后返回） |
| POST | `/api/v1/tts/stop` | 停止播报（同时停原厂兜底） |
| GET | `/api/v1/tts/status` | TTS 引擎状态 |
| GET | `/api/v1/weather` | 城市天气（和风 → wttr.in 兜底） |
| GET | `/api/v1/l1/light` | 灯环效果（`mode=off\|loading\|wakeup\|dormant\|net\|scan`，未知值 400）；点选即生效并记为待机灯效，旧 `preview=1` 按正常设置处理 |
| GET | `/api/v1/l1/light/state` | 最近一次灯环指令与回执 |
| GET | `/api/v1/logs` | 本应用 logcat（`?lines=20~400`，默认 200 行，单条 ≤ 1500 字） |
| GET | `/api/v1/apps` | 已安装应用与运行状态 |
| POST | `/api/v1/apps/install` | 分块上传 APK（上传/落盘可用；随后的设备端安装受限制，见 `src/docs/27-l2-upgrade.md`） |
| POST | `/api/v1/apps/uninstall` | 静默卸载（禁止卸载本核心服务） |
| POST | `/api/v1/apps/stop` | 强行停止指定应用 |
| POST | `/api/v1/system/reboot` | 重启音箱 |
| POST | `/api/v1/system/clean` | 清理临时包与音频缓存 |

## 测试 / 诊断接口

都用「页面上还没保存」的值，便于设置页先测后存；不写回配置（明确带 `save` 的除外）。

| 方法 | 路径 | 作用 |
|---|---|---|
| GET | `/api/v1/llm/models?baseUrl=&apiKey=` | 拉取 OpenAI 兼容模型列表 |
| POST | `/api/v1/llm/test` | 发一条极短请求测「地址 + Key + 模型」 |
| POST | `/api/v1/tts/test` | 真播一句，回报首音耗时与所用引擎/端点 |
| POST | `/api/v1/ha/test` | Home Assistant 连通性 |
| POST | `/api/v1/weather/test` | 天气双源测试（可覆盖 Key/Host/JWT） |
| POST | `/api/v1/weather/keygen` | 生成和风 Ed25519 密钥对 |
| POST | `/api/v1/weather/pubkey` | 由私钥推导公钥 |
| POST | `/api/v1/weather/jwt` | 只签发不请求，确认凭据配套 |
| GET | `/api/v1/asr/health?url=&token=` | 整合 ASR 网关用量（GET `/usage`，不算次数；token 可省略则用已保存的） |
| POST | `/api/v1/asr/test` | 整合网关转写测试（可带 WAV base64） |
| GET | `/api/v1/asr/quota` | 显示「本月已用 / 剩余 / 上限 / 重置日」 |
| GET | `/api/v1/cast/status` | 仅探测端口是否在听（兼容旧控制台）；新逻辑请用 `/api/v1/receivers` |
| POST | `/api/v1/cast/wake` | 唤醒原厂播放器主服务后探测（不含开关） |

## 请求 / 响应字段

| 方法 | 路径 | 请求 | 响应 |
|---|---|---|---|
| GET | `/status` | — | `{ok,online,version,hardware,deviceModel,androidRelease,ip,serverTime,timezone,btSupported,btEnabled,btName,receivers,playback,btDiscoverable,uptimeMs,memFreeKb,memTotalKb,pid,tts,ttsConfigured,autoSpeak,l1,l1Version,port,authRequired,model,echoMode,volume,volumeMax,volumePct}` |
| GET / DELETE | `/history` | DELETE 清空 | `{ok,history:[…最近 50 条]}` |
| POST | `/chat` | `{text,source?}` | `{ok,reply,costMs,model,engine,echoMode,time}`；`engine=local\|echo\|llm`，`model` 本地命中显示 **本地意图**、echo 显示「回显模式」、否则配置模型名；`source` 缺省「Web 控制台」且 ≤ 40 字 |
| GET | `/config` | — | `Config.toJson(false)`，见「配置字段」 |
| POST | `/config` | 配置字段（合并；同名别名 `llmBaseUrl/llmModel/llmApiKey/llmSystemPrompt`） | 同上；`***` 值跳过 |
| POST | `/token` | `{token}` | `{ok,authRequired}` |
| GET | `/config/export` | — | `Config.toJson(true)` + `{version:1,exportedAt}` |
| POST | `/config/import` | export 的 JSON | `{ok}`；令牌不导入 |
| GET | `/music/list` | — | `{ok,tracks:[{id,title,subTitle,artist,album,format,spec,source,path,hasLrc}]}` |
| GET | `/music/lyrics` | `?path=` 或 `?source=songloft&id=` | `{ok,lrc}`；本地读同名 `.lrc`，songloft 走曲库 `/songs/{id}/lyric` |
| GET | `/music/songloft/list` | — | `{ok,total,list}`；未配置 `{ok:false,error,list:[]}` |
| POST | `/music/songloft/test` | — | `{ok,total}` 或 `{ok:false,error}`（一律 200） |
| GET | `/music/search` | `?source=&q=` | `{ok,source,list}` |
| POST | `/music/play` | `{source,id,title?}` | `{ok,url}` 或 `{ok:false,error}`（需登录/无版权提示） |
| POST | `/music/cookie` | `{source,cookie}` | `{ok}` |
| GET / POST | `/player` | POST 走子路径 | `{ok,hasTrack,source,title,playing,prepared,positionMs,durationMs,loop,sleepRemainSec,error}` |
| POST | `/player/play` | `{source,title?}` | 播放器状态；非法播放源 400 |
| POST | `/player/seek` | `{ms}` | 播放器状态 |
| POST | `/player/mode` | `{loop:list\|single\|shuffle}` | 播放器状态 |
| POST | `/player/sleep` | `{minutes:0-1440}` | 播放器状态 |
| GET / POST | `/receivers` | POST `{dlna?,airplay?,bluetooth?,discoverable?}` | `Receivers.status/apply`；失败 502 |
| GET / POST | `/cast` | POST `{on}` | `DlnaRenderer.status()` |
| POST | `/bluetooth` | `{enabled?,discoverable?}` | `{ok,btEnabled,discoverable,scanMode,btName,error}`；不支持 409 |
| GET / POST | `/volume` | POST `{pct}` 或 `{value}` | `{ok,value,max,pct}`；越界 400 |
| POST | `/tts` | `{text}`（或 `{input}`） | `{ok,firstAudioMs,state,pending?,note?,error?}`；未配置 409；失败 502 |
| POST | `/tts/stop` | — | `{ok,state}` |
| GET | `/tts/status` | — | `speech.stateJson()` 或 `{configured:false}` |
| GET | `/weather` | `?city=&provider=` | `{ok,city,report,provider,degraded,detail,fallback,hasWeatherKey,host}` |
| GET | `/l1/light` | `?mode=` | `{ok,mode,l1,receiptOk?,ambient}`；未知值 400 |
| GET | `/l1/light/state` | — | `L1Bridge.stateJson(ambient)` |
| GET | `/logs` | `?lines=` | `{ok,logs:[{time,level,tag,msg}],busy?}` |
| GET | `/apps` | — | `{ok,apps:[{packageName,name,versionName,versionCode,isSystem,isRunning,sizeBytes,sizeMb}]}` |
| POST | `/apps/install` | 二进制分块 `?offset=&total=`（单块 ≤ 8MB） | `{ok,offset,total,install?}`；写到应用可写目录（非 `/data/local/tmp`），最后一块落盘后会尝试回环 ADB `pm install -r`，但设备自身发起的连接不能执行 `pm install`（`create_subproc not support`），安装会失败并返回 500；上传/落盘可用，安装仍需电脑 adb 执行，见 `src/docs/27-l2-upgrade.md`；单块中断可重传 |
| POST | `/apps/uninstall` | `{package}` | `{ok,package,error?}` |
| POST | `/apps/stop` | `{package}` | `{ok,package}` |
| POST | `/system/reboot` | — | `{ok,message}`；延迟 800ms 执行 |
| POST | `/system/clean` | — | `{ok,success,deletedFiles,freedMb}` |
| GET | `/llm/models` | `?baseUrl=&apiKey=` | `{ok,models,endpoint}` / `{ok:false,error}` |
| POST | `/llm/test` | `{baseUrl?,apiKey?,model?}` | `{ok,reply,model,endpoint,costMs}` / `{ok:false,error}` |
| POST | `/tts/test` | `{text?}` | `{endpoint,model,voice,ok,engine?,firstAudioMs,note?,error?}`；原厂语音 `firstAudioMs=-1` |
| POST | `/ha/test` | `{haUrl?,haToken?}` | `{ok,entities,controllable}` / error |
| POST | `/weather/test` | `{weatherKey?,weatherHost?,weatherAuth?,weatherJwt*,city?,provider?}` | 同 `/weather` + `{testedKey}` |
| POST | `/weather/keygen` | `{save?}` | `{ok,privateKey,publicKeyPem,publicKeyBase64,saved}` / error |
| POST | `/weather/pubkey` | `{weatherJwtKey?}` | `{ok,publicKeyPem,publicKeyBase64}` / error |
| POST | `/weather/jwt` | `{weatherJwtIss?,weatherJwtProjectId?,weatherJwtKeyId?,weatherJwtKey?}` | `{ok,token,header,payload,expiresIn:900}` / error |
| GET | `/asr/health` | `?url=&token=` | `{endpoint,ok,billingMonth,resetDate,hasToken,raw}` / error |
| POST | `/asr/test` | `{url?,audio?(base64 WAV)}` | `{endpoint,ok,billingMonth,note}` 或 `{text,durationMs,engine,via}` / error |
| GET | `/asr/quota` | — | `{endpoint,hasToken,ok,billingMonth,resetDate,used,remaining,limit,unlimited,raw}` / error |
| GET | `/cast/status` | — | `{ok,woke:false,dlna,airplay,controllable:false}` |
| POST | `/cast/wake` | — | 同上，`woke` 表示主服务唤醒结果 |

## 配置字段

- `GET /api/v1/config` 返回（`Config.toJson(false)`）：`ok, llmProvider, baseUrl, model, systemPrompt, temperature, maxTokens, reasoningEffort, echoMode, ttsEngine, ttsActive, ttsProfiles, asrEngine, asrActive, asrProfiles, asrUrl, hasAsrToken, ttsUrl, ttsModel, ttsVoice, ttsSpeed, autoSpeak, continuousChat, llmTools, castEnabled, airplayEnabled, bluetoothEnabled, reclaimAirskill, earlyEndpoint, haUrl, weatherCity, weatherHost, weatherAuth, weatherJwtIss, weatherJwtProjectId, weatherJwtKeyId, weatherJwtPub, songloftUrl, musicProviders, lightEffect, alarms, weatherJwtKey`，以及掩码位 `hasKey, hasTtsKey, hasHaToken, hasWeatherKey, hasWeatherJwtKey, hasNeteaseCookie, hasQQCookie, hasSongloftToken`。
- `GET /api/v1/config/export` 额外带明文：`apiKey, ttsKey, haToken, weatherKey, neteaseCookie, qqCookie, songloftToken`。
- `POST /api/v1/config` / `/config/import` 接受上述字段；密钥收到 `***` 跳过，`token` 不走配置接口（只用 `/api/v1/token` 修改）。

## TTS 语义

`POST /tts` 等到**首帧开始播放**（上限 15 秒）后返回，故能拿到 `firstAudioMs`；播报本体在后台继续，同一时刻只有一路，新的打断旧的。返回 409 表示未配 TTS 端点。15 秒内没拿到首帧但无错误时返回 `{ok:true,pending:true}`——后台仍在合成/播放，**不要按失败重试**（会重复播报）。

## 音源优先级

`MusicSource.SEARCH_CHAIN` 为 `本地曲库 → 网易云 → QQ`。本地曲库由 `/api/v1/config` 的 `songloftUrl` + `songloftToken` 激活，任一为空即跳过；某个音源命中但取不到播放地址时继续问下一个（如本地文件被删、24bit FLAC 本机放不了）。
