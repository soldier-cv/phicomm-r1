# 更新日志 (CHANGELOG)

本项目遵循 [Semantic Versioning (SemVer)](https://semver.org/lang/zh-CN/) 语义化版本规范。
格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [Unreleased]

### Fixed
- **页面构建会丢掉 favicon.svg 引用**：`feat(brand)` 只把 SVG 图标链接补进了生成后的页面，桌面端与移动端布局模板没有同步，`build-pages.js` 重新生成（L2 打包时会执行）后 8 个页面的 `favicon.svg` 链接都会消失。现已补进 `layout-desktop.js` 与 `layout-mobile.js`，重新生成后链接保留，且桌面首页原先指向 `/favicon.svg` 的写法统一为 `../assets/favicon.svg`。

## [L2 v0.7.4] - 2026-12-13

### Changed
- **闹钟本地识别常见中文时段词**：「晚上九点」「下午3点」「早上八点半」「凌晨1点」等由本地 `applyPeriod()` 直接换算成 24 小时制（晚上9点=21:00），不再依赖模型、更不会识别成 09:00。参考 desk-alarm 的规则但修正其两处缺口（早上12点归零、「中午3点」两版冲突），并覆盖边界：已是 13~23 点保持、晚上12点=0、下午/中午12点=12、无时段词原值。
- **输出预算统一到一个上限**：此前 `Config`（32~2048）、`Brain`（`MAX_TOKENS_CAP`+`REASONING_HEADROOM`）、`LlmClient.ping`（768/256）、错误文案各管一段上限。现在只认 `Config.MAX_TOKENS_LIMIT`（默认 1M），`clampMaxTokens`、真对话、连通性测试、断言全部引用它；删掉 headroom 与「顶格重试」补丁——预算给到 1M，推理模型的思考 token 再长也吃不光正文。
- **系统提示词重写，说人话**：旧版把音箱写成「没有对应工具就说做不到」的机器人口吻，连「讲个笑话」都被拒答。新版把能力分成两类讲清楚——控制音箱（有工具就直接做）+ 聊天/问答/讲笑话（用文字正常答，绝不说做不到）；语气要求像朋友聊天、口语化、不念 markdown。内置规则始终附加在用户人设之后，改设置也不会弄丢。

### Fixed
- **问了话却播报「null」，看起来像没走模型**：根因是推理模型（`plan/hy-flash`）把 `max_tokens` 预算全用在 `reasoning_content` 上，正文 `content` 返回 JSON `null`；旧代码 `optString` 把 JSON null 变成字符串 `"null"` 播了出去。现在 `requestOnce` 显式识别 JSON null 当空回复处理，并保留占位符兜底（真返回 `"null"` 字面量时低温度重试、仍无效给口语化文案），绝不把「null」念出来。
- 推理过程（`reasoning_content`）全链路从不读取、绝不进播报，`reasoningTokens` 只用于诊断日志。
- **13 个工具能力逐项核对修正**（独立复核后）：
  - `set_alarm` 补齐周期/定点能力：新增 `time`(HH:mm)、`daily` 参数，支持「每天/周期重复」「某时间点」「N 分钟后」三种；本地意图同步把「周期/定期/每日/天天」纳入重复词表。此前工具只有 `after_minutes`，模型对「周期提醒」只能劝退说做不到。
  - 闹钟 label 只存真正的提醒内容（剥掉「每天7:30提醒我」这类指令词），到点播报不再重复整句；定点时间优先于「N 分钟」判定，避免 label 里的「运动30分钟」被误判成相对时间。
  - `get_time` 补上日期（与本地报时一致）；`set_receiver` 的 `on` 统一用 `optBoolean` 解析；提示词写明闹钟三用法。
  - 兜底/占位回复不再写进对话历史，避免留垃圾上下文把模型带偏成「动不动就答不上来」。
- **1M 默认预算的兼容性**：默认 `max_tokens` 给到 1M（喂饱混元等长上下文模型），但 `requestOnce` 遇 400 会按 98304→8192→2048 阶梯降额重试，低上限模型（如智谱 96K）不会整条链路瘫痪；连通性 `ping` 改用保守的 512，避免误判 Key 失效。

### Version
- L2 版本 0.7.4（CI 由 `l2-v0.7.4` tag 注入 versionName 0.7.4 / versionCode 704，与本地上机安装包一致）。

## [配网 v0.1.7] - 2026-12-13

### Fixed
- 配网应用：Gitee 清单有效时限时复核 GitHub（`STALE_PROBE_TIMEOUT_MS = 3000ms` 总预算），避免镜像落后仍高于本机时停在镜像版本；权威源更高版缺清单或清单损坏时记 `blockedVersion`，不把更旧镜像报成已最新。
- Gitee Release 同步：修正 `sync-phicomm-release.ps1` 调用 `../.github/scripts/gitee-release.ps1` 路径缺 `.`、上传前将 `latest*.json` 内 `platforms.android.url` 改写为 Gitee 附件直链、修复 `Read-EnvFile`（BOM/行尾注释/单引号）与 `GITEE_KEEP_RELEASES` 溢出保护、修复新发 `provision-`/`l2-` tag 遇 404 秒退跳过等待问题，并在 `gitee-release.ps1` 异常日志中对 `GITEE_TOKEN` 脱敏。

### Version
- 配网 App 版本 0.1.7（CI 由 `provision-v0.1.7` tag 注入 versionName 0.1.7 / versionCode 107）。

## [配网 v0.1.6] - 2026-12-05

### Changed
- **升级入口前置**：启动检查到新版后，欢迎页直接显示「发现新版，立即升级」按钮，用户无需再进入高级设置。
- **升级流程简化**：点击升级后自动检查、下载并打开系统安装器，不再要求下载完成后再次点击「检查更新」；高级设置仍保留「检查并升级」入口。

### Fixed
- 升级检查、下载和安装过程增加忙碌状态保护，避免重复点击触发多个并发下载。

### Version
- 配网 App 版本 0.1.6（manifest 0.1.6 / 106）。

## [配网 v0.1.5] - 2026-12-05

### Fixed
- **Gitee 镜像同步失败导致发版流水线变红**：`actions/checkout` 默认不 fetch tags，
  tag 触发时 `github.sha` 是「tag 对象」的 SHA 而非 commit SHA，`git rev-parse "$SHA^{tree}"`
  取不到 tree，于是构造出错误的镜像 commit、推 tag 到 Gitee 时冲突失败。
  两个发版 workflow 的 Checkout 都补上 `fetch-tags: true`，并统一改用
  `${tag}^{commit}` 解析后再取 tree，取不到时显式报错而不是带着空值继续。
- **Release 说明串版**：说明回退逻辑用的是 `git log -1`（最后一次提交），
  0.1.4 因此把「提交钩子修复」当成了发版说明。改为取 tag 指向的提交
  `git log -1 "${tag}^{commit}"`。
- L2 发版 workflow 有同样两处问题，一并修复。

### Changed
- 配网 App 版本 0.1.5（manifest 0.1.5 / 105）。APK 内容与 0.1.4 一致，
  本版只用于修正 0.1.4 的发版说明并补齐 Gitee 镜像。

## [配网 v0.1.4] - 2026-12-05

### Fixed
- **配网时系统连接框无限重弹，用户无法操作**：`scanAp()` 的 `SCAN_RESULTS_AVAILABLE_ACTION`
  接收器里无条件调 `connectAp()`，而它走 `WifiNetworkSpecifier.requestNetwork()` ——
  该 API 每次调用都拉起一次系统设备选择框，扫描一刷新就再弹一次，关掉又弹、取消又弹。
  现在加 `connecting` 闸门 + `requestedSsids` 记录，同一 SSID 只自动请求一次；手动点列表才重试。
- **取消后弹「该应用已取消选择设备的请求」**：不再为 `requestNetwork` 加超时兜底取消，
  系统框还开着时取消请求会立刻触发该错误框。
- **连接热点优先走不弹窗路径**：先 `WifiManager.addNetwork()`（App `targetSdk=28`，
  AOSP `isTargetSdkLessThanQOrPrivileged()` 仍放行，全程无系统框），被拒才回退 specifier。
- **死配置导致连不上**：`forgetStaleConfig()` 清掉同名且 `Status.DISABLED` 的残留
  （即上次反复失败留下的「不可上网已保存 + NETWORK_SELECTION_PERMANENTLY_DISABLED」）。
- **重复配置**：`findExistingConfig()` 先复用已有同名配置，避免 `addNetwork` 遇重复返回 -1 而被迫回退弹窗。
- **配完网手机粘着音箱热点**：`onDestroy` 里删掉临时配置并 `reconnect()` 回原网络。

### Changed
- 选 WiFi 页补一句中性说明：2.4G / 5G 都支持，同名双频时 5G 连不上就换 2.4G。
  实测音箱芯片为 BCM43455（AP6255）双频 802.11ac，`nvram_ap6255.txt` 含 `aa5g=1` 与完整 5G
  功放参数，真机扫描能扫到 5220/5180/5805 MHz 的 5G BSSID —— **不应提示「仅支持 2.4G」**。
- 配网 App 版本 0.1.4（manifest 0.1.4 / 104）。

## [v0.7.1] - 2026-12-01

### Fixed
- 仓库内 `AndroidManifest.xml` 的版本信息与构建产物对齐：`versionCode` 由 11 改为 701、`versionName` 0.7.1，避免本地/手动构建与 CI 从 tag 推导出的版本号不一致。

### Changed
- L2 版本 0.7.1。

## [配网 v0.1.3] - 2026-12-01

### Fixed
- **Gitee 附件同步失败不再被吞**：发布步骤去掉 `continue-on-error`。当前发行版同名附件删除后若上传失败，job 直接变红，避免 Gitee 缺清单/APK 而 CI 仍显示成功（GitHub Release 已先发布，不受影响）。
- **上传后资产门禁**：`gitee-release.ps1` 复核每个附件必须恰好存在 1 份、大小一致、下载地址属于 gitee.com；缺失/重复/大小不符/地址异常都会让发布失败。

### Changed
- 配网 App 版本 0.1.3（manifest 0.1.3 / 103）。

## [v0.7.0] - 2026-12-01

### Added
- **语音配置支持多份、由系统自动选**：TTS / ASR 各自保存一份配置列表（名称 + 地址 + 密钥/令牌 + 模型 + 音色），设置页「使用配置」可选「自动选择 / 原厂 / 某一份」。自动模式按列表顺序逐个尝试，整段失败才换下一份，全部失败才回落原厂；桌面端与移动端共用同一套实现（`web/assets/voice-profiles.js`）。新增与编辑走弹出层（桌面居中卡片、移动底部抽屉），页面只保留清单，避免设置页越堆越长；草稿可直接在弹出层里试听，不必先保存。
- 新增 `VoiceProfiles`（L2）统一解析与选择语音配置；旧单端点参数自动迁移成列表第一条，`ttsUrl`/`asrUrl` 等变成当前选中项的镜像，导出、导入与旧页面继续可用。

### Fixed
- **试听不必先保存**：`POST /api/v1/tts/test` 支持带上页面里尚未保存的配置（`engine` + `profile`），并回报实际出声的那一份（自动模式会说明「从 N 份里选中」）。此前试听读的是已保存配置，页面选了自建语音却照样用原厂播报，看起来就是「选了没用」。
- **下拉框改为主题自绘**：语音引擎选择不再用原生 `<select>`；原生弹层由浏览器绘制，深色主题下选项与系统高亮撞色，表现为「下拉选不了」。
- 语音试听与网关测试如实显示用的哪一份配置、端点与失败原因（如 `ECONNREFUSED`），不再一律显示「已用原厂语音播报」。
- **音乐页三处**：自建曲库曲目改为走 `/music/play` 取带令牌直链并同步歌词（新增 `SongloftProvider.lyric()` 与 `/music/lyrics?source=songloft&id=`）；「曲库」面板铺入自建曲库全量列表（322 首）并加「自建曲库」筛选页签，不再是 0 首；移动端勾选框改为主题色 `.r1-checkbox`，桌面/移动歌词窗补当前行自动回中。
- **移动端布局走查**：闹钟新增区四控件挤一行把备注压成 21px 空胶囊，拆成两行； ASR 自定义区撑宽文档 451px 导致固定底栏第 4 格出屏，改成两段布局，两主题 × 360/375/412px 实测 4 格齐全无横向溢出。
- **浏览器默认控件**：去掉 textarea 白色 resize 手柄、数字框上下箭头、autofill 浅黄底，selection 跟随主题色。
- **意图标注与日志降噪**：`Brain.request` 返回 `Result{text,engine}`，报时等本地命中标「本地意图」而非大模型名（语音/网页共用）；客户端断连 ECONNRESET 不再刷 WARN，系统 TTS 初始化失败降为 WARN。
- **README 补真机截图**（桌面/移动首页与音乐页，无密钥），文档收敛为 5 篇最终文档。

### Changed
- 配置统一走原子接口：自建曲库歌词走 `Config` 读地址/令牌，未手写字段映射。

## [配网 v0.1.2] - 2026-12-01

### Added
- 升级链路桌面回归测试：`src/provision-app/tools/test-updater.ps1`（版本挑选、清单解析、地址可信性、大小/SHA-256 校验、旧包复用拦截），新增 `verify-release.yml` 在 CI 上跑。
- Gitee 发布统一脚本 `.github/scripts/gitee-release.ps1`：同产品线只保留当前 + 上一版附件（按 tag 版本号判定）、跳过源码包、先小后大上传、单附件失败继续、最后统一报错，并复核附件与 1GB 配额；配套本地 mock 测试 `test-gitee-release.ps1`。

### Fixed
- **升级会装回旧版本 / 卡在 404**：手动检查更新先看本地 `pendingApk` 直接安装，跳过了版本检查；昨天下载的 v0.1.0 在今天发布 v0.1.2 后仍会被装回去。现在每次都重新取清单，本地包必须版本号、大小、SHA-256 与 APK 内 `versionName` 全部对得上才复用。
- **Gitee 旧附件被清后无法升级**：下载只试清单里那一个地址，404 就结束，且 Gitee 清单里的 `url` 指向 GitHub（国内常常下不动）。现在 Gitee 清单指向 Gitee 附件，下载失败会按版本号重找 Gitee 同名附件（`r1provision-v<版本>.apk`）、再回退 GitHub 清单；主备都失败才报错。
- **Gitee「最新发行版」按最后更新排序**：清理旧附件可能把旧发行版顶成 latest，客户端会拿到旧清单。改为按 tag 版本号挑最新发行版，并按产品线（`provision-` / `l2-`）隔离。
- **GitHub 降级被 L2 发版顶掉**：`/releases/latest/download/latest.json` 是仓库级的，最近的 L2 发行版会让配网的降级清单 404。改为按 `provision-v*` 版本挑发行版再取附件。
- **最新发行版缺清单不再静默降级**：`latest.json` 缺失或与 tag 版本不一致时明确提示「更新清单暂不可用」，不会拿上一版清单显示「已是最新」。
- **下载地址白名单收紧**：`githubusercontent.com` 必须带前导点匹配，避免 `evilgithubusercontent.com` 被判为可信。
- 下载不再直接覆盖正式文件：先写 `.part` 并校验，失败不留半截包；成功后清理其它旧包。

### Changed
- 配网 App 版本升到 `0.1.2`（manifest 同步；CI 仍以 tag 版本为准）。
- Gitee 清理只按显式产品线前缀（配网 `provision-`、L2 `l2-`）执行，不再把裸 `v0.x` 历史 tag 归到 L2 线；「上一版」按 tag 版本号而非创建时间判定。

## [v0.6.0] - 2026-11-29

### Changed
- **灯环改为一步操作**：点选灯效即生效并记住为待机灯效，删除「设为常亮」两步流程；界面「常亮」改称「待机」，当前效果显示选中态，并说明语音对话时会临时让位、结束后回到待机。
- **自建曲库可直接浏览**：音乐页选中「自建曲库」即拉取全量歌曲列表，空关键词点搜索即刷新；新增 `GET /api/v1/music/songloft/list`，复用服务端 10 分钟缓存。
- 移除「可将音频放入音箱 /sdcard/Music」引导：设备存储极小，不再引导用户往音箱塞音频，改为引导添加网络音频流或在线选歌。

## [v0.5.5] - 2026-11-29

### Changed
- 模型列表改为可搜索下拉框：点击输入框即展开选项，输入关键字实时过滤，选中即回填；不再需要单独的「选择」按钮，样式与全站一致。

## [v0.5.4] - 2026-11-29

### Fixed
- 模型列表改用可点击展开的主题下拉，修复「共获取到 N 个模型」后点输入框不弹列表的问题；列表支持按输入过滤，样式与全站下拉一致。

## [v0.5.3] - 2026-11-29

### Changed
- **音乐页语义整理**：「本地库」统一改称「自建曲库 (Songloft)」，与「本机文件」区分；状态徽标标明「凭据」，按钮文案随音源变化；灯环点击改为预览，新增「设为常亮」。

### Fixed
- 修复切换音源后自建曲库反复显示「未配置」：前端凭据状态改为单一真源，不再被 10 秒轮询覆盖。
- 修复空闲时灯环持续 loading：L1 增加唤醒轮 5 秒无开麦看门狗与重复 WAKE 去抖，L2 增加 9 秒无录音兜底，幽灵会话不再空亮 90 秒。
- 修复流光切回其他效果时 24 段灯残留；灯环常亮偏好写入配置并可跨重启保留；重复 loading 不再刷屏 INFO 日志。

## [v0.5.2] - 2026-11-29

### Changed
- **语音设置页结构重排**：桌面端与移动端把「合成 / 识别 / 交互配置」拆成独立分组，试听（含试听文本、立即试听）归入合成，不再混在识别区块里；分组标题只用文字与主题色竖线，不用 emoji。

### Fixed
- 统一全站下拉框样式：去掉浏览器原生箭头与亮色弹出层，改用主题色箭头、深色选项面板，并让两套主题（黑金 / 清透）都保持一致。

## [v0.5.1] - 2026-11-28

### Changed
- **ASR 网关接入定稿**：对接文档指向 `asr-gateway/docs/INTEGRATION.md`（网关 v0.7.0），补充「控制台发放令牌 → 设置页填地址/令牌 → 用量与 WAV 测试」的完整接入步骤；设置页网关地址占位从旧 `8710` 修正为 `8720`。

### Fixed
- 重新生成桌面/移动控制台页面产物并同步进 L2 APK，确保用户拿到的安装包与源码一致（含修正后的 ASR 地址提示）。

## [v0.5.0] - 2026-11-27

### Added
- **桌面端 Material Design 3 全面重构**：引入双主题语义 Design Token（`src/web/src/design-system.css`），统一五级按钮层级、M3 Switch 开关、可拖拽 Range Slider 滑块及全局键盘快捷键（`/` 聚焦、`Esc` 清空、`Ctrl+S` 审查配置）。
- **原生 `<dialog>` 模态组件引擎**：`r1-engine.js` 封装 `openModal` / `confirmModal`，全面替换连接音箱、访问令牌、云音乐 Cookie、Songloft 配置、添加音频流及危险操作的原生 `prompt()` / `confirm()`。
- **自适应桌面壳层**：支持 240px 侧栏抽屉与 76px 图标轨道（Drawer ↔ Rail）自适应与手动折叠，主内容区限宽 `1360px` 并精简顶栏冗余状态。
- 补齐控制台黑金微光风格 `favicon.ico` 与相关 Web 图标链（桌面端与移动端多路径支持）。
- 建立 GitHub Actions 静态页面与样式验证流水线。
- 新增 `.gitattributes` 与 `.editorconfig` 统一跨平台换行与缩进。

### Changed
- **桌面端四大页面布局重构**：首页收拢为单屏 7:5 工作台 + 底部单行遥测带；对话页改为全视口自适应流式布局；音乐页改为左播控歌词 / 右统一媒体库双栏；设置页改为左侧 6 组二级粘性目录 + 右侧限宽单列结构化表单（和风 JWT 凭据收纳至折叠区）。
- **清透新拟态主题修复与升级**：修复主卡片未命中浮雕规则导致的灰脏渐变、弹窗遮罩过淡、浅色白边隐身与按钮反向光源问题，为卡片与控件补充冷灰发丝兜底边界。
- **字体与可读性优化**：废弃 8px/9px 微缩中文与中文等宽滥用，补齐中文字体回退栈与 `:focus-visible` 焦点环；修复日志 `ERR`/`WARN`/`INFO` 语义分级配色。
- 强化 `.gitignore` 凭据拦截与图标例外规则。
- 按项目规范重构 `AGENTS.md`，清除模板注入并为每条硬规则增加可执行验证命令。

## [v0.4.0] - 2026-11-16

### Added
- **控制台多端重构**：分离桌面机架式（`/desktop/*.html`）与移动紧凑底栏（`/mobile/*.html`）双布局，支持 User-Agent 自动分流重定向。
- **黑金主题与清晰主题**：落地 Luxury Gold Glow 视觉设计，支持动态换肤与无损切换。
- **整合 ASR 网关**：对接自建 ASR 语音识别网关，增加令牌与配额状态提示。
- **客户一键安装包**：提供 `一键安装包/一键安装.bat` 免环境全自动交付工具。

### Changed
- 音量调节指令安全化：超出 0~100 的音量指令直接拒绝，不再强制夹断到 100。
- 优化 ASR 代码结构，彻底清除旧版 8710 流式与置信度遗留实现。

### Fixed
- 修复控制台核心脚本两处缺陷，恢复离线与局域网页面展示稳定性。
- 修复隔空播放 (AirPlay) 开关后蓝牙扫描模式未自动恢复的问题。

## [v0.3.0] - 2026-11-06

### Added
- 引入 LLM Tools 工具机制（`Tools.java`），支持大模型意图调用并在设备端固定文案播报。
- 城市天气双源链路：和风天气专属 Host + `wttr.in` HTTP 免 Key 兜底。

## [v0.1.0] - 2026-10-31

### Added
- 初始落地 L1 硬件桥（Janus 顶替原厂包）+ L2 业务 App（`com.r1.brain`）+ L3 网页控制台三层架构。
- 麦克风唤醒转发、灯环私有协议桥接与 HTTP 8686 REST 服务。
