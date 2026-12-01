# L2 音箱端语音升级：设计、验证与设备限制

## 目标

对音箱说「升级 / 检查更新」，它自己下载新版本并完成安装。

## 已实现（可工作）

- `UpgradeManager`：Gitee 优先 / GitHub 降级读取 `latest-l2.json`，比较 versionCode。
- 有新版本 → 流式下载 APK 到 `getExternalFilesDir`（shell 可读）→ 调用 `DeviceOps.installApk`。
- 播报走 `MainService.get().speak()`，异步线程也能出声。
- 触发词收窄：含「升级/更新」且不含「音量/亮度/灯/声音/音效/歌/天气/闹钟」。
- 发布流水线：`.github/workflows/l2-release.yml`，推 `l2-v*` 构建 `r1brain.apk` 并发 GitHub + Gitee。

## 实测发现（2026-12-01，设备 192.168.124.19）

**下载可以成功，但安装无法在设备内完成**：

| 尝试 | 结果 |
|---|---|
| `DeviceOps` 连 `127.0.0.1:5555` 执行 `id` | 回退本地 exec（`uid=10014`，app） |
| 改连本机 WiFi IP（`192.168.124.19:5555`）执行 `id` | 成功，`uid=2000(shell)` |
| 同连接执行 `pm install` | **`create_subproc not support`**（adbd 拒绝） |
| `shell,pty:` 服务 | adbd 直接关闭连接 |
| `su` / root | 不存在 |
| L1 / L2 UID | 10008 / 10014，均无 `INSTALL_PACKAGES` |
| `com.phicomm.speaker.otaservice` | system UID，但只暴露开机广播，无安装接口 |

结论：**设备自己发起的 ADB 连接被 adbd 视为 local transport，不允许创建子进程**；普通 App 没有安装权限。只有外部 host（电脑的 adb）能执行 `pm install`。

## 因此的升级路径

1. **一键安装包 / 电脑 adb**（当前设备唯一可行）：语音提示「新版本已下载」，用电脑运行一键安装包（或 `src/tools/install-apk.ps1`）完成安装。注意安装前先 `adb kill-server`，避免 PC adb 占用 adbd 的唯一 host 槽位。
2. **Root 设备**：获得 shell/root 后，`DeviceOps` 的 `pm install` 链路即可工作，语音升级可全自动。
3. 不建议改 adbd / 重打系统镜像：风险高且影响唤醒链路。

## 版本号注意

- `aapt2 link` 必须带 `--replace-version`，否则 `--version-code` 只在 manifest 缺失时生效。
- 当前版本线：L2 用 `l2-v*`，配网 App 用 `provision-v*`，互不干扰。

## 发布 tag

```bash
git tag l2-v0.6.2 && git push origin l2-v0.6.2
```
