# L2 音箱端升级能力评估与决策

## 结论

**设备不支持自主安装 APK，因此不实现语音升级**（`UpgradeManager` 已移除）。
发布流水线保留，用于构建 `r1brain.apk` 供一键安装包 / 电脑手动安装。

## 验证证据（2026-12-01，设备 192.168.124.19）

| 方式 | 结果 |
|---|---|
| 语音升级（回环 127.0.0.1 ADB） | 回退本地 exec（app UID，无 INSTALL_PACKAGES） |
| 改连本机 WiFi IP 后执行 `id` | 成功，`uid=2000(shell)` |
| 同连接执行 `pm install` | **`create_subproc not support`** |
| 8686 控制台 web 上传 OTA（`/api/v1/apps/install`） | 同样 `create_subproc not support` |
| `adb root` | 返回 restarting，但实际仍 `uid=2000`（`ro.secure=1`） |
| `su` / L1 / L2 UID | 无 su；10008 / 10014，均无 `INSTALL_PACKAGES` |
| `com.phicomm.speaker.otaservice` | system UID，但只暴露开机广播，无安装接口 |

## 原因

设备是 user 版系统（`ro.secure=1`），adbd 把**设备自身发起的连接**视为 local transport，
不允许创建 shell 子进程（`create_subproc not support`）；普通 App 也没有 `INSTALL_PACKAGES`。
只有外部 host（电脑的 adb）能执行 `pm install`。

## 保留

- `.github/workflows/l2-release.yml`：推 `l2-v*` 构建 `r1brain.apk` 并发布到 GitHub Release；Gitee Release 由 Woodpecker（`.woodpecker/gitee-sync.yaml`）同步。
- `DeviceOps.deviceIp()`：`execShell` 连本机 WiFi IP 而非 127.0.0.1，简单命令（重启、清理等）更可靠。
- 8686 控制台的 web 上传按钮：保留（上传/落盘可用），但安装受上述限制。

## 发版与 Gitee 镜像

- 两条产品线（`l2-` / `provision-`）共用 Gitee 仓库与 1GB 附件配额。
  `.github/scripts/gitee-release.ps1` 按 tag 前缀分线清理：只保留当前 + 上一版，
  源码 zip/tar.gz 不删，先上传小文件再传 APK，单个附件失败不中断其余、最后统一报错。
- 当前 APK 约 0.4MB（r1brain 实测约 405KB），1GB 配额足够；若以后发布几十 MB 的固件包，把 `-KeepReleases` 降到 1。

## 升级方式（当前唯一可行）

```powershell
# 电脑执行；安装前先释放 adb 连接，避免占用 adbd 唯一 host
adb kill-server
pwsh -File .\src\tools\install-apk.ps1 -Ip <音箱IP> -Apk .\src\l2-app\build\r1brain.apk
```

## 版本号注意

`aapt2 link` 必须带 `--replace-version`，否则 `--version-code` 只在 manifest 缺失时生效。
L2 用 `l2-v*`，配网 App 用 `provision-v*`，互不干扰。

## 配网应用升级（镜像清单权威源复核）

基于 `bc81bb5` 的静态核查，并在本轮落地镜像清单的权威源复核。范围仅限配网应用。音箱端沿用上文「升级方式（当前唯一可行）」。

### 复核有效但落后的镜像清单

- [x] [Updater.fetchManifest()](../provision-app/src/com/r1/provision/Updater.java) 收到有效 Gitee 清单后不再直接返回：限时复核 GitHub（`STALE_PROBE_TIMEOUT_MS = 3000ms` 总预算）。两边都只比较 `provision-` 发布，保留 Tag 与清单一致性检查及 `blockedVersion` 保护（含清单 JSON 损坏场景）。选择规则在 [UpdaterCore.preferAuthoritativeManifest](../provision-app/src/com/r1/provision/UpdaterCore.java)。
- [x] 区分权威源不可达（维持镜像结论）、已知新版缺失或损坏清单（`blockedVersion`，不把更旧镜像报成已最新）和确实已最新（清单版本不高于本机且复核无更高版）。

### 验收样本

- [x] 在[升级测试](../provision-app/tools/test/com/r1/provision/UpdaterCoreTest.java)补版本选择用例（真实 `platforms.android` 结构，校验换源后 URL/大小/摘要同源一致）：镜像=本机而 GitHub 更高、镜像高于本机仍落后权威源、同版本留镜像、镜像超前、主源超时、权威缺清单（高于/不高于镜像）、权威清单损坏、镜像空且权威缺清单、混入更高 L2 Tag。本地 `javac`/`java` 与 `Updater.java` 全量编译已跑通。
- [ ] 覆盖模拟 HTTP 换源/超时集成测试与真机覆盖安装。**真机覆盖安装未测**：当前环境无配网手机与正式签名安装流程。

#### 本轮验收记录

| 项 | 结果 |
|---|---|
| `UpdaterCoreTest`（75 checks） | 通过 |
| `javac` 编译 `Updater.java`（基于 `android.jar`） | 通过 |
| `.github/scripts/test-gitee-release.ps1`（20 checks） | 通过 |
| 配网手机真实覆盖安装 / 上一公开版直升 / 模拟 HTTP 换源 | **未测** |
