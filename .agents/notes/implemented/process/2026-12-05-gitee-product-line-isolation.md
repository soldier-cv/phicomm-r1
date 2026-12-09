# Agent Note: Gitee 双产品线独立同步与附件保留

Status: implemented

## Problem

`phicomm-r1` 同时包含 `provision-*` 配网 App 和 `l2-*` 音箱 App。两条产品线可以独立打 tag 和发布。如果 Gitee 清理逻辑按整个仓库的最新 Release 统一保留当前/上一版，发布其中一条产品线时可能误删另一条产品线仍被用户需要的更新附件。

## Decision

每个 tag 只同步该 tag 对应的产品线，不要求另一条产品线重复发布。Woodpecker 根据 tag 前缀选择产品线：`provision-*` 使用 `latest.json` 与 `r1provision-*`，`l2-*` 使用 `latest-l2.json` 与 `r1brain-*`。同步步骤从 GitHub Release 下载当前产品线的 manifest 和 APK，然后调用仓库内 `.github/scripts/gitee-release.ps1`，分别传入 `TagPrefixes provision-` 或 `TagPrefixes l2-`。

清理范围由仓库内脚本按 `TagPrefixes` 隔离，默认每条产品线各保留当前 + 上一版；另一条产品线的 Release 和附件不会被删除。若 tag 没有对应 GitHub Release，则 Woodpecker 跳过，不创建空的 Gitee Release。

## Alternatives considered

- 每个 tag 同时重发两个产品线：放弃。会制造无变化产品线的重复 Release 和重复上传，增加失败窗口与 Gitee 配额消耗。
- 继续使用跨项目通用同步脚本并按全仓 Release 清理：放弃。无法安全表达双产品线独立保留边界。
- 发布后只保留当前版本、不保留上一版：放弃。旧客户端可能仍在使用上一版清单或 APK，保留一个回滚版本更安全。

## Consequences

- 单独发布配网 App 或 L2 App 都能独立更新 Gitee，不需要等待另一个 App。
- Gitee 附件清理边界由 tag 前缀决定，避免跨产品线误删。
- Woodpecker 容器需要 PowerShell 运行时，以复用仓库内经过 mock 测试的 Gitee 脚本。
- Gitee 同步失败不会影响 GitHub Release，但该 Woodpecker 任务会失败并保留可诊断日志。
