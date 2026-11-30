# R1 配网助手

给全新/未配置的斐讯 R1 音箱配 WiFi 的独立安卓手机 App。复刻原厂 `netctl` 的本地配网协议，不依赖斐讯云，新音箱零改动。

## 构建

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\src\provision-app\build.ps1
```

可选参数：

```powershell
# 指定版本（不传则读 AndroidManifest 的 versionName）
pwsh -File .\src\provision-app\build.ps1 -Version 0.2.0
# 指定 签名密钥（CI 用）
pwsh -File .\src\provision-app\build.ps1 -签名密钥 <path> -StorePass <pwd> -KeyAlias <alias> -KeyPass <pwd>
```

产物：`src/provision-app/build/r1provision.apk`，并自动同步到 `一键安装包/apps/r1provision.apk`。

依赖本机 Android SDK（`LOCALAPPDATA\Android\Sdk`；CI 自动识别 `ANDROID_SDK_ROOT`/`ANDROID_HOME`），无需 Gradle。

## 使用（单步向导）

1. 音箱长按配网键 3 秒，进入配网模式（5 分钟超时）。
2. 打开 App →「开始配网」→ 按提示确认音箱已进入配网模式。
3. App 自动扫描并连接 `phicomm` 热点（Android 10+ 会弹系统确认框）。
4. 从音箱返回的列表里选家里 WiFi，填密码，点「连接到音箱」。
5. 结果页显示成功/失败。端口 `8989` 已收进「高级设置」，普通用户无需关心。

> 密码以明文 `password` 字段提交——原厂 `WifiHelper$3` 在 `pwd`/`pwd_v2` 为空时直接使用明文，无需复刻 AES 加密。

## 自动升级

App 内置检查更新（`Updater.java`）：

- 启动时静默检查一次；「高级设置 → 检查更新」可手动触发。
- 清单来源 **Gitee 优先、GitHub 降级**：读取 Release 附件 `latest.json`，取 `platforms.android.url`。
- 有新版本时下载 APK，再拉起系统安装器（需用户确认；Android 不允许非 root 静默安装）。
- 下载地址硬校验：必须 `https://` 且主机属于 gitee.com / github.com / githubusercontent.com。

`latest.json` 结构（由 CI 生成）：

```json
{
  "version": "0.2.0",
  "notes": "...",
  "pub_date": "2026-11-30T00:00:00Z",
  "platforms": { "android": { "url": "https://.../r1provision-v0.2.0.apk", "signature": "" } }
}
```

## 发布（GitHub Actions）

推 `v*` tag 触发 `.github/workflows/provision-release.yml`：构建 APK → 验签 → 发 GitHub Release（含 `latest.json`）→ 可选同步 Gitee。

### ⚠️ 签名一致性（升级的命门）

CI 必须与本地用**同一把** 签名密钥。换签名 = 已装用户 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，且无法自动恢复。因此：

- 本地：`signing.properties` + `provision.jks`（均 `.gitignore`，**绝不入库**）。
- CI：从 GitHub Secrets 恢复同一把 签名密钥；缺 Secret 时流水线**直接失败**，绝不回退 debug 签名。

需要在 GitHub 仓库配置以下 Secrets / Variables（值只放仓库设置，**不要提交到 git**）：

| 名称 | 类型 | 说明 |
|---|---|---|
| `R1_SIGN` | Secret | `provision.jks` 的 Base64（单行） |
| `PROVISION_签名密钥_PASSWORD` | Secret | 密钥库密码 |
| `PROVISION_KEY_PASSWORD` | Secret | key 密码（通常与上面相同） |
| `PROVISION_KEY_ALIAS` | Variable | 密钥别名（`r1provision`） |
| `PROVISION_CERT_SHA256` | Secret | 证书 SHA-256 指纹（CI 验签用） |
| `GITEE_TOKEN` | Secret（可选） | Gitee 私人令牌，配了才同步 Gitee 镜像 |

在本地运行 `pwsh -File .\src\provision-app\tools\print-secrets.ps1` 会打印上述各项的真实值（并从本地签名文件读取，密钥不进 git）。

## 协议与逆向依据

见 `src/docs/26-provision-app.md`。

## v2 待办

BLE 通道（Service `8235a8e8-c6cb-48ea-bae2-3d2431384478`，写 `ea8229fd-92ed-49aa-8c9c-1aca5c989d73` 送同样 JSON），UUID 与字段已记录在设计中。
