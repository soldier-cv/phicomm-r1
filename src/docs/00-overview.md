# 架构概览、设计前提与目录约定

> 从主 README 移出的开发者背景说明，细节以本目录其它文档为准。

## 一眼看懂的三层架构

```
L3  控制面（电脑/NAS）—— 配置、日志、部署        【8 个静态页面，构建时内联进 APK】
L2  业务 App（com.r1.brain）—— 全部业务逻辑      【日常迭代都在这里，8686 端口】
L1  桥（Janus 顶替 device 包）—— 唤醒/ASR/灯环  【很少改，改一次要重打包】
```

核心思想：**把「能力」和「迭代」拆开** —— 能力留在 L1（不常变），业务放 L2（天天变）。

已落地：L1 桥（ASR 转发、原厂 MQTT 断开、闲聊抑制、灯环）、L2 本地意图与大模型兜底、网易云/QQ/自建曲库点歌、同步歌词、天气、闹钟、音箱运维、双主题控制台（桌面三栏 / 移动底栏）。详细链路见 `src/docs/22-call-chains.md`。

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
