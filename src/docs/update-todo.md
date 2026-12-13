# 配网应用升级待办

基于 `bc81bb5` 的静态核查，尚未实施。范围仅限配网应用。音箱端沿用[现有手动安装路径](27-l2-upgrade.md)。

## 复核有效但落后的镜像清单

- [ ] [Updater.fetchManifest()](../provision-app/src/com/r1/provision/Updater.java) 收到有效 Gitee 清单后会直接返回。补充限时 GitHub 复核策略，至少覆盖镜像版本等于当前安装版本的情况。两边都只比较 `provision-` 发布，保留 Tag 与清单一致性检查及 `blockedVersion` 保护。
- [ ] 区分权威源不可达、已知新版缺失清单和确实已最新。复核失败时说明可确认的来源，不能把缺失的新清单当作旧版已最新。

## 验收样本

- [ ] 在[升级测试](../provision-app/tools/test/com/r1/provision/UpdaterCoreTest.java)补版本选择用例，另用模拟请求验证换源。当前与镜像同为 1.0.0、GitHub 为 1.1.0 时，应发现 1.1.0。混入更高版本的音箱端 Tag 不改变结果。
- [ ] 覆盖镜像超前、主源超时、双方清单缺失和附件损坏。换源不混用不同版本的 URL、大小和摘要，校验失败不调用安装器。记录配网手机上的真实覆盖安装结果。
