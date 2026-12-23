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
pwsh -File .\src\provision-app\build.ps1 -Keystore <path> -StorePass <pwd> -KeyAlias <alias> -KeyPass <pwd>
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
- 清单来源 **Gitee 优先、GitHub 降级**：Gitee 侧按 tag 版本号挑最新发行版
  （不用 `/releases/latest` 的「最后更新」语义），读取该发行版的 `latest.json`；
  Gitee 不可用时回退 GitHub 发行版列表里版本最高的 `provision-v*`（GitHub 的
  `/releases/latest` 是仓库级的，最新 L2 发行版会把配网清单顶成 404）。
- 下载同样主备两路：清单地址 404（例如旧附件已被 Gitee 配额清理）时，
  先按版本号重新找 Gitee 同名附件 `r1provision-v<版本>.apk`，再回退 GitHub 清单；
  下载地址必须 `https://` 且主机属于 gitee.com / github.com / githubusercontent.com。
- 最新发行版的 `latest.json` 缺失或与 tag 版本不一致时直接提示「清单暂不可用」，
  不会拿上一版清单冒充最新，也不会静默显示「已是最新」。
- 本地安装包按 **版本号 + 大小 + SHA-256** 校验后才复用，并读取 APK 内的 `versionName`
  再核对一次；昨天下载的旧版本不会被当成今天的新版本安装（`Updater.verifyDownloaded`）。
- 下载先写 `.part`，校验通过才改名落盘；成功后清理其它旧包/半截包。
- 有新版本时下载 APK，再拉起系统安装器（需用户确认；Android 不允许非 root 静默安装）。

`latest.json` 结构（由 CI 生成；Gitee 上的清单会把 `url` 改写成 Gitee 附件地址）：

```json
{
  "version": "0.2.0",
  "notes": "...",
  "pub_date": "2026-11-30T00:00:00Z",
  "platforms": {
    "android": {
      "url": "https://.../r1provision-v0.2.0.apk",
      "sha256": "…64 位小写十六进制…",
      "size": 67890,
      "signature": ""
    }
  }
}
```

升级逻辑的桌面回归测试（不连设备、不联网）：

```powershell
pwsh -NoProfile -File .\src\provision-app\tools\test-updater.ps1
```

镜像清单权威源复核的改动与验收记录（含尚未测试的真机覆盖安装）见 [`src/docs/27-l2-upgrade.md`](../docs/27-l2-upgrade.md#配网应用升级镜像清单权威源复核)。

## 发布（GitHub Actions）

推 `provision-v*` tag 触发 `.github/workflows/provision-release.yml`：跑升级逻辑测试 →
构建 APK → 验签 → 发 GitHub Release（含 `latest.json`）；Gitee Release 由 Woodpecker（`.woodpecker/gitee-sync.yaml`）同步。

### Gitee 镜像与 1GB 附件配额

Gitee 免费仓库 **附件单文件 100MB、单仓库附件总容量 1GB**。`.github/scripts/gitee-release.ps1`
统一处理：

- 发版前删除同产品线更早发行版的附件，**只保留当前 + 上一版**，源码 zip/tar.gz 不删；
- 先上传小文件（`latest.json`）再上传大文件（APK），单个附件失败不中断其余，最后统一报错；
- 上传后复核附件名/大小，并检查总容量（默认 900MB 告警线）；
- 同一 tag 重跑会先删同名旧附件，不会留下重复附件。

本仓库当前只发布 APK（配网约 70KB、L2 约 0.4MB/版），1GB 配额足够保留很久；真正决定能否长期发版的是
**保留策略**而不是配额本身。若以后发布几十 MB 的固件包，`-KeepReleases` 可降到 1（只留当前版）。

### ⚠️ 签名一致性（升级的命门）

CI 必须与本地用**同一把** 签名密钥。换签名 = 已装用户 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，且无法自动恢复。因此：

- 本地：`signing.properties` + `provision.jks`（均 `.gitignore`，**绝不入库**）。
- CI：从 GitHub Secrets 恢复同一把 签名密钥；缺 Secret 时流水线**直接失败**，绝不回退 debug 签名。

需要在 GitHub 仓库配置以下 Secrets / Variables（值只放仓库设置，**不要提交到 git**）：

| 名称 | 类型 | 说明 |
|---|---|---|
| `R1_SIGN` | Secret | `provision.jks` 的 Base64（单行） |
| `PROVISION_KEYSTORE_PASSWORD` | Secret | 密钥库密码 |
| `PROVISION_KEY_PASSWORD` | Secret | key 密码（通常与上面相同） |
| `PROVISION_KEY_ALIAS` | Variable | 密钥别名（`r1provision`） |
| `PROVISION_CERT_SHA256` | Secret | 证书 SHA-256 指纹（CI 验签用） |
| `GITEE_TOKEN` | Secret（可选） | Gitee 私人令牌，配了才同步 Gitee 镜像 |

在本地运行 `pwsh -File .\src\provision-app\tools\print-secrets.ps1` 会打印上述各项的真实值（并从本地签名文件读取，密钥不进 git）。

## 协议与逆向依据

见 `src/docs/26-provision-app.md`。

## v2 待办

BLE 通道（Service `8235a8e8-c6cb-48ea-bae2-3d2431384478`，写 `ea8229fd-92ed-49aa-8c9c-1aca5c989d73` 送同样 JSON），UUID 与字段已记录在设计中。
