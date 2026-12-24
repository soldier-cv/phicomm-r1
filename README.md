# 斐讯 R1 音箱 —— 重做语音助手

<p align="center">
  给手里有一台原厂云服务已经停掉的斐讯 R1 的人：保留原厂唤醒与收音，换上本地可控的语音助手和 Web 控制台，让音箱重新能对话、点歌、设闹钟。
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT"></a>
  <img src="https://img.shields.io/badge/Android-5.1-3DDC84.svg" alt="Android 5.1">
  <img src="https://img.shields.io/badge/LAN-self--hosted-2ea44f.svg" alt="LAN self-hosted">
</p>

<p align="center">
  <a href="https://github.com/soldier-cv/phicomm-r1/releases"><strong>⬇️ GitHub Releases</strong></a>
  &nbsp;·&nbsp;
  <a href="https://gitee.com/huaxudong/phicomm-r1/releases"><strong>⬇️ Gitee 发行版（国内）</strong></a>
  &nbsp;·&nbsp;
  <a href="https://gitee.com/huaxudong/phicomm-r1"><strong>Gitee 镜像仓库</strong></a>
</p>

<table>
<tr><td><img src="src/docs/screenshots/desktop-home.png" alt="黑金主题 · 首页"></td><td><img src="src/docs/screenshots/desktop-music.png" alt="黑金主题 · 音乐"></td></tr>
<tr><td><img src="src/docs/screenshots/desktop-home-clear.png" alt="清透主题 · 首页"></td><td><img src="src/docs/screenshots/desktop-music-clear.png" alt="清透主题 · 音乐"></td></tr>
</table>

Web 控制台有黑金暗色 / 清透轻拟态两套外观，上图为真机截图，只展示局域网地址。

## 核心特性

- **语音唤醒对话**：喊原厂唤醒词，经 L1 桥把识别结果交给本地 L2，再用你配置的大模型回答并播报。
- **网页控制台**：电脑三栏、手机底栏两套布局，首页聚合播报、音量、蓝牙、睡眠定时、灯环与最近对话。
- **点歌与歌词**：网易云 / QQ / 自建曲库点歌，支持同步歌词。
- **生活助手**：天气、北京时间闹钟、本地硬件意图（音量、静音、播放控制、报时等）。
- **手机配网**：配网助手 App 复刻原厂本地配网协议，给全新或未联网的音箱配置 WiFi，不依赖斐讯云。
- **本地部署**：所有配置在局域网控制台里热加载，不需要 `.env` 文件。

## 是什么

本项目把斐讯 R1 拆成三层：L1 桥保留原厂唤醒、识别转发与灯环；L2 业务 App（`com.r1.brain`）承载全部业务逻辑并提供 8686 端口的 Web 控制台；控制台页面在构建时内联进 APK。

适用：原厂云服务不可用、希望在局域网内继续使用 R1 语音与播放能力的用户。
不做：刷写系统、升级 Android，也不替代原厂播放器的 DLNA / AirPlay 能力。架构与设计前提见 [src/docs/00-overview.md](src/docs/00-overview.md)。

仓库地址：GitHub <https://github.com/soldier-cv/phicomm-r1>，Gitee 镜像 <https://gitee.com/huaxudong/phicomm-r1>，两边代码保持同步。国内访问建议走 Gitee。

## 快速开始

### 前置条件

1. 一台 **Windows 电脑**（一键安装包内含 `adb.exe`）。
2. 斐讯 R1 已开机，并连入与电脑相同的局域网 Wi-Fi；音箱的 **ADB 调试端口 5555** 已开启。
3. 想用语音唤醒：音箱需要已安装 **L1 桥**。一键安装包只安装 L2 业务 App，L1 的准备、构建与安装见 [src/l1/README.md](src/l1/README.md)。只装 L2 时仍可使用网页控制台。
4. 想用大模型对话：准备一个 OpenAI 兼容接口的 **大模型 API Key**。
5. 想用语音识别：准备 **ASR 网关**地址与令牌，可用已开源的 [soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway)（默认端口 `8720`）。
6. 音箱还没连上 WiFi 时，先用配网助手 `r1provision.apk`（在 `一键安装包/apps/` 或发行版中）从安卓手机给它配网，用法见 [src/provision-app/README.md](src/provision-app/README.md)。

### 安装

1. 获取仓库（或下载源码包），进入 `一键安装包/`。
2. 双击运行 [`一键安装包/一键安装.bat`](一键安装包/一键安装.bat)。
3. 按提示输入音箱的局域网 IP，脚本通过电脑 adb 完成连接、推包、设备端安装并启动服务。
4. 浏览器访问控制台：
   - 电脑端：`http://<音箱IP>:8686/desktop/home.html`
   - 手机端：`http://<音箱IP>:8686/mobile/home.html`
   - 根路径 `http://<音箱IP>:8686/` 按 UA 自动分流。

**成功标志**：浏览器能打开控制台首页。之后在「设置」里填好大模型与 ASR 网关，即可开始对话。

## 部署

- 升级 L2：音箱端应用无法自行安装 APK，升级仍需在电脑上通过 adb 重新运行一键安装包或按开发者步骤推包，结论见 [src/docs/27-l2-upgrade.md](src/docs/27-l2-upgrade.md)。
- 部署、瘦身、回退、自检与排障命令（含期望输出）见 [src/docs/20-device-ops.md](src/docs/20-device-ops.md)。
- 体检可用 `pwsh src\tools\r1-doctor.ps1`。

## 配置

所有配置均为热加载，直接在 Web 控制台（`http://<音箱IP>:8686/desktop/settings.html`）或通过 `POST /api/v1/config` 修改即可生效，**不需要 `.env` 文件**。

| 配置项 | 控制台入口 | 必填 | 说明 |
|---|---|---|---|
| 大模型 Key / 端点 | 设置 → 大模型 | 是 | OpenAI 兼容接口（Base URL / API Key / 模型名） |
| ASR 网关地址与令牌 | 设置 → 语音识别 | 是 | 自建网关，端口 `8720`；引擎选「自建识别」 |
| TTS 语音合成 | 设置 → 语音播报 | 否 | 优先 HTTP TTS，原厂经 L1 兜底 |
| 天气 Key | 设置 → 家居与天气 | 否 | 和风专属 Host；留空走 wttr.in HTTP 兜底 |
| 自建曲库 | 音乐 → 云音乐 → 自建曲库 | 否 | 填服务地址与令牌后可直接浏览全量曲库 |
| 访问令牌 | 设置 → 安全 | 否 | 设置后 `/api/**` 强制校验，可用 `?token=` 传入 |

ASR 网关接入步骤：在网关控制台发放带 `short` scope 的令牌 → 在本项目设置页填地址/令牌 → 点「查看网关用量」验证连通 → 点「上传 WAV 识别测试」验证转写。该网关已开源：[soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway)（多厂商 ASR 网关，默认端口 `8720`），网关侧接口见 [docs/INTEGRATION.md](https://github.com/soldier-cv/asr-gateway/blob/main/docs/INTEGRATION.md)，本项目契约见 [src/docs/22-call-chains.md](src/docs/22-call-chains.md)。

## 已知限制

- 音箱端应用无法自行安装或升级 APK，安装与升级都需要电脑上的 adb。
- 一键安装包只安装 L2；语音唤醒依赖另行安装的 L1 桥。
- 麦克风被原厂 HAL 独占，L2 不自行采集，语音识别结果由 L1 转发。
- 不要升级 Android：麦克风阵列与唤醒链依赖斐讯定制 HAL。
- 设备内存很小，不要连续轰炸 `pm` 命令；部署统一用推包 + 设备端安装，不用 `adb install`。
- 控制台默认面向局域网，未设置访问令牌时同一局域网内可直接访问；不要把 8686 暴露到公网。

## 文档与开发

只保留与当前代码对应的最终文档；过程记录与历史证据已随收敛移出仓库，需要时查 Git 历史。

**使用者文档**

| 文档 | 内容 |
|---|---|
| [src/provision-app/README.md](src/provision-app/README.md) | 配网 App：使用向导、自动升级 |
| [src/docs/27-l2-upgrade.md](src/docs/27-l2-upgrade.md) | 音箱端无法自主升级的结论与手动升级方式 |
| [src/docs/20-device-ops.md](src/docs/20-device-ops.md) | 部署、回退、自检与排障 |
| [CHANGELOG.md](CHANGELOG.md) | 版本变更记录 |
| [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) | 许可与第三方声明 |

**开发者 / Agent 文档**

| 文档 | 内容 |
|---|---|
| [AGENTS.md](AGENTS.md) | 开发硬规则、验证命令、流程与已知坑（Agent 必读） |
| [src/docs/00-overview.md](src/docs/00-overview.md) | 三层架构、设计前提、目录约定与运维工具 |
| [src/docs/22-call-chains.md](src/docs/22-call-chains.md) | 运行时全链路：一句话或一次点击之后走了哪些链路 |
| [src/docs/01-architecture.md](src/docs/01-architecture.md) | 分层设计、L1↔L2 协议、设备档案、L1 构建、术语 |
| [src/docs/08-http-api.md](src/docs/08-http-api.md) | 8686 对外 HTTP 接口契约 |
| [src/docs/04-ui.md](src/docs/04-ui.md) | 界面结构、设计令牌与页面落点 |
| [src/docs/26-provision-app.md](src/docs/26-provision-app.md) | 配网助手设计与决策 |
| [src/l1/README.md](src/l1/README.md) | L1 桥：底包准备、构建、安装与回退 |
| [src/l2-app/README.md](src/l2-app/README.md) | L2 业务 App：功能、访问、编译与调试 |
| [src/web/README.md](src/web/README.md) | 控制台前端：目录、构建与双主题约定 |
| [src/tools/play-probe/README.md](src/tools/play-probe/README.md) | 出声 / 定时探针 |
| [src/tools/probe-app/README.md](src/tools/probe-app/README.md) | 麦克风探针（实验用） |
| [artifacts/README.md](artifacts/README.md) | 本地中间产物目录（不进 git） |
| [.agents/skills/r1-dev/SKILL.md](.agents/skills/r1-dev/SKILL.md) | 开发技能手册 |

[CLAUDE.md](CLAUDE.md) 只是指向 [AGENTS.md](AGENTS.md) 的入口。

## 许可

本项目自己的代码是 **MIT**（见 [LICENSE](LICENSE)），不包含任何第三方项目源代码。
原厂底包不随仓库分发，L1 构建需自行准备，说明只见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
