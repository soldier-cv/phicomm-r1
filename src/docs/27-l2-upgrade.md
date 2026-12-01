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

- `.github/workflows/l2-release.yml`：推 `l2-v*` 构建并发布 `r1brain.apk`（GitHub + Gitee）。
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
