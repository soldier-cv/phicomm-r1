# 斐讯 R1 音箱 —— 重做语音助手

给一台原厂云服务已死的斐讯 R1 重做一个能用的语音助手：保留原厂的唤醒与收音，换掉已经死掉的「大脑」。

> **仓库地址**
> - GitHub：https://github.com/soldier-cv/phicomm-r1
> - Gitee 镜像：https://gitee.com/huaxudong/phicomm-r1
>
> 两边代码保持同步。国内访问和 Release 下载建议走 Gitee；GitHub 上的部分截图在 Gitee 可能不可见，以仓库内文件为准。

控制台与业务逻辑已合入主干，当前 L2 发布版本 `l2-v0.7.4`（配网 App `provision-v0.1.7`）；版本变更见 `CHANGELOG.md`。

## 一眼看懂的三层架构

```
L3  控制面（电脑/NAS）—— 配置、日志、部署        【8 个静态页面，构建时内联进 APK】
L2  业务 App（com.r1.brain）—— 全部业务逻辑      【日常迭代都在这里，8686 端口】
L1  桥（Janus 顶替 device 包）—— 唤醒/ASR/灯环  【很少改，改一次要重打包】
```

核心思想：**把「能力」和「迭代」拆开** —— 能力留在 L1（不常变），业务放 L2（天天变）。

已落地：L1 桥（ASR 转发、原厂 MQTT 断开、闲聊抑制、灯环）、L2 本地意图与大模型兜底、网易云/QQ/自建曲库点歌、同步歌词、天气、闹钟、音箱运维、双主题控制台（桌面三栏 / 移动底栏）。详细链路见 `src/docs/22-call-chains.md`。

## 界面预览

Web 控制台有两套外观（黑金暗色 / 清透轻拟态），同一份 DOM 只换样式表，由右上角按钮切换。下面各截一屏首页与音乐页；截图来自真机，仅展示局域网地址，不含任何密钥或令牌。

| 黑金 · 首页 | 黑金 · 音乐 |
|---|---|
| ![黑金首页](src/docs/screenshots/desktop-home.png) | ![黑金音乐](src/docs/screenshots/desktop-music.png) |

| 清透 · 首页 | 清透 · 音乐 |
|---|---|
| ![清透首页](src/docs/screenshots/desktop-home-clear.png) | ![清透音乐](src/docs/screenshots/desktop-music-clear.png) |

首页聚合播报、音量、蓝牙、睡眠定时、灯环与最近对话；音乐页把在线搜歌、黑胶主控、同步歌词、自建曲库与点歌音源开关放在一屏。移动端另有紧凑单列 + 底部四宫格布局（入口 `http://<音箱IP>:8686/mobile/home.html`），不在预览图内。

## 文档

只保留与当前代码对应的最终文档；过程记录与历史证据已随收敛移出仓库，需要时查 Git 历史。

| 文档 | 内容 |
|---|---|
| `AGENTS.md` | 开发硬规则、验证命令、流程与已知坑（Agent 必读） |
| **`src/docs/22-call-chains.md`** | **运行时全链路：一句话/一次点击之后走了哪些链路、调了哪些接口、失败怎么办** |
| `src/docs/01-architecture.md` | 分层设计、L1↔L2 v3 协议、设备档案、L1 构建、术语 |
| `src/docs/08-http-api.md` | 8686 对外 HTTP 接口契约（请求/响应字段、鉴权） |
| **`src/docs/20-device-ops.md`** | **部署、瘦身、回退、自检矩阵与排障（命令带期望输出）** |
| `src/docs/04-ui.md` | 界面结构、设计令牌与页面落点（实现以 `src/web/` 为准） |
| `CHANGELOG.md` | 版本变更记录 |
| `THIRD-PARTY-NOTICES.md` | 许可与第三方声明 |
| `src/docs/26-provision-app.md` | 配网助手（手机 App）设计、原厂配网协议逆向证据与决策 |
| `src/docs/27-l2-upgrade.md` | 音箱端无法自主升级的评估与结论、手动升级方式，以及配网 App 升级的验收记录 |
| `src/l1/README.md` | L1 桥：底包准备、构建工具、打包原理、安装与回退入口 |
| `src/l2-app/README.md` | L2 业务 App：功能、访问、编译、调试广播与文件职责（接口以 `08-http-api.md` 为准） |
| `src/provision-app/README.md` | 配网 App：构建、使用向导、自动升级、发布与签名配置 |
| `src/web/README.md` | 控制台前端：目录、构建 / 自检、双主题约定 |
| `src/tools/play-probe/README.md` | 出声 / 定时探针的结论与用法 |
| `src/tools/probe-app/README.md` | 麦克风探针（实验用，装完即卸）的结论、构建与运行 |
| `artifacts/README.md` | 本地中间产物目录的用途（不进 git） |

`CLAUDE.md` 只是指向 `AGENTS.md` 的入口；`.agents/skills/r1-dev/SKILL.md` 是开发技能手册。

## 快速开始（一键安装）

1. 确保斐讯 R1 音箱已开机并与电脑处于同一局域网 Wi-Fi。
2. 双击运行 **`一键安装包/一键安装.bat`**。
3. 按提示输入音箱的局域网 IP，脚本自动完成连接、上传、静默安装并启动服务。
4. 浏览器访问控制台：
   - 电脑端：`http://<音箱IP>:8686/desktop/home.html`
   - 手机端：`http://<音箱IP>:8686/mobile/home.html`
   - 根路径 `http://<音箱IP>:8686/` 按 UA 自动分流。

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

ASR 网关接入步骤：在网关控制台发放带 `short` scope 的令牌 → 在本项目设置页填地址/令牌 → 点「查看网关用量」验证连通 → 点「上传 WAV 识别测试」验证转写。该网关已开源：[soldier-cv/asr-gateway](https://github.com/soldier-cv/asr-gateway)（多厂商 ASR 网关，默认端口 `8720`），网关侧接口见 [docs/INTEGRATION.md](https://github.com/soldier-cv/asr-gateway/blob/main/docs/INTEGRATION.md)，本项目契约见 `src/docs/22-call-chains.md`。

## 工具与运维

```powershell
一键安装包\一键安装.bat                                # 客户一键包（交互式输入 IP）
pwsh src\tools\r1-doctor.ps1                               # 设备体检
python src\tools\verify-mic-exclusive.py <IP>              # 验证麦克风独占性
src\tools\probe-app\                                       # 录音探针（装完即卸）
```

部署与排障命令（含期望输出）见 `src/docs/20-device-ops.md`。

## 设计前提

1. **麦克风只有一个，被原厂 HAL 独占** → L2 不自行采集，由 L1 转发 ASR 结果。
2. **Janus 可以顶替原厂包** → L1 就是这么做的。
3. **控制面是自己的 8686** → 原厂固件没有 HTTP 控制服务。
4. **灯环走原厂 `PhicommLightController`，需要进程身份** → 灯控留在 L1。
5. **清理后可用内存约 25MB** → 不引入重型框架，L2 保持原生 Java SDK。
6. **adbd 不稳定** → 部署用 `adb push` + 设备端 `pm install -r`，不用 `adb install`。

## 许可

本项目自己的代码是 **MIT**（见 `LICENSE`），不包含任何第三方项目源代码。
原厂底包 `src/l1/vendor/Unisound_original.apk` 不随仓库分发（已在 `.gitignore`），L1 构建需自行准备，说明见 `THIRD-PARTY-NOTICES.md`。

## 目录约定

```
phicomm-r1/
├── README.md / AGENTS.md / CLAUDE.md / CHANGELOG.md
├── src/                       所有源码（统一收拢于此）
│   ├── l1/                    L1 桥源码与构建脚本
│   ├── l2-app/                L2 业务服务源码与极速构建脚本
│   ├── provision-app/         手机端配网 App（独立安卓工程）
│   ├── web/                   控制台前端源码与构建脚本
│   ├── sysapps/               原厂空壳替换工程（留作证据）
│   ├── tools/                 运维脚本与探针
│   └── docs/                  规范手册 + screenshots/
├── 一键安装包/             免环境交付包（含 adb.exe、r1brain.apk、r1provision.apk）
└── artifacts/             样本与备份（不进 git）
```
