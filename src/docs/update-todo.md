# 配网应用升级待办

基于 `bc81bb5` 的静态核查，并在本轮落地镜像清单的权威源复核。范围仅限配网应用。音箱端沿用[现有手动安装路径](27-l2-upgrade.md)。

## 复核有效但落后的镜像清单

- [x] [Updater.fetchManifest()](../provision-app/src/com/r1/provision/Updater.java) 收到有效 Gitee 清单后不再直接返回：限时复核 GitHub（`STALE_PROBE_TIMEOUT_MS`）。两边都只比较 `provision-` 发布，保留 Tag 与清单一致性检查及 `blockedVersion` 保护。选择规则在 [UpdaterCore.preferAuthoritativeManifest](../provision-app/src/com/r1/provision/UpdaterCore.java)。
- [x] 区分权威源不可达（维持镜像结论）、已知新版缺失清单（`blockedVersion`，不把更旧镜像报成已最新）和确实已最新（清单版本不高于本机且复核无更高版）。

## 验收样本

- [x] 在[升级测试](../provision-app/tools/test/com/r1/provision/UpdaterCoreTest.java)补版本选择用例：镜像=本机而 GitHub 更高、镜像超前、主源超时、权威缺清单、混入更高 L2 Tag。本地 `javac`/`java` 已跑通。
- [ ] 覆盖附件损坏与换源不混用不同版本的 URL/大小/摘要（下载路径既有校验保留）。**真机覆盖安装未测**：当前环境无配网手机与正式签名安装流程。

### 本轮验收记录

| 项 | 结果 |
|---|---|
| `UpdaterCoreTest`（含 `testPreferAuthoritativeManifest`） | 通过 |
| 配网手机真实覆盖安装 / 上一公开版直升 | **未测** |
