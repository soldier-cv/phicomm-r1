package com.r1.provision;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 升级链路的桌面 JVM 回归测试（不需要 Android 设备，也不发网络请求）：
 *   pwsh -File src/provision-app/tools/test-updater.ps1
 *
 * 覆盖 2026-12 审计里的真实事故链：
 *   昨天检查到 v0.1.0、今天发布 v0.4.0，且 Gitee 上 v0.1.0 附件已被清理。
 */
public final class UpdaterCoreTest {

    private static int checks = 0;

    public static void main(String[] args) throws Exception {
        testCompareVersion();
        testTrustedUrl();
        testParseManifest();
        testReleaseSelection();
        testAssetLookup();
        testGithubListPicksProvisionRelease();
        testManifestTagConsistency();
        testFileVerification();
        testStaleCacheIsNotReused();
        testPreferAuthoritativeManifest();
        System.out.println("UpdaterCoreTest: OK (" + checks + " checks)");
    }

    private static void testCompareVersion() {
        check(UpdaterCore.compareVersion("0.4.0", "0.1.0") > 0, "0.4.0 > 0.1.0");
        check(UpdaterCore.compareVersion("v0.4.0", "0.4.0") == 0, "忽略 v 前缀");
        check(UpdaterCore.compareVersion("0.10.0", "0.9.9") > 0, "按数字而非字典序");
        check(UpdaterCore.compareVersion("0.4", "0.4.0") == 0, "缺省段按 0");
    }

    private static void testTrustedUrl() {
        check(UpdaterCore.isTrustedUrl(
                "https://gitee.com/huaxudong/phicomm-r1/releases/download/t/a.apk"), "Gitee 可信");
        check(UpdaterCore.isTrustedUrl(
                "https://github.com/soldier-cv/phicomm-r1/releases/download/t/a.apk"), "GitHub 可信");
        check(UpdaterCore.isTrustedUrl(
                "https://objects.githubusercontent.com/x/a.apk"), "GitHub 静态资源可信");
        check(!UpdaterCore.isTrustedUrl("http://gitee.com/a.apk"), "拒绝 http");
        check(!UpdaterCore.isTrustedUrl("https://gitee.com.evil.example/a.apk"), "拒绝仿冒域名");
        check(!UpdaterCore.isTrustedUrl("https://gitee.com@evil.example/a.apk"), "拒绝 userinfo 伪装");
        check(!UpdaterCore.isTrustedUrl("https://evilgithubusercontent.com/a.apk"),
                "拒绝无前导点的 githubusercontent 仿冒域名");
        check(!UpdaterCore.isTrustedUrl(""), "空地址不可信");
        check(UpdaterCore.isGiteeUrl("https://gitee.com/a"), "识别 Gitee");
        check(!UpdaterCore.isGiteeUrl("https://github.com/a"), "GitHub 不是 Gitee");
    }

    private static void testParseManifest() throws Exception {
        String json = "{"
                + "\"version\":\"0.4.0\",\"notes\":\"修复\",\"platforms\":{\"android\":{"
                + "\"url\":\"https://gitee.com/huaxudong/phicomm-r1/releases/download/provision-v0.4.0/r1provision-v0.4.0.apk\","
                + "\"sha256\":\"ABCDEF0123\",\"size\":12345}}}";
        UpdaterCore.Manifest m = UpdaterCore.parseManifest(json);
        check("0.4.0".equals(m.version), "解析版本号");
        check("修复".equals(m.notes), "解析更新说明");
        check(m.size == 12345L, "解析大小");
        check("ABCDEF0123".equals(m.sha256), "解析哈希");
        check(UpdaterCore.isTrustedUrl(m.apkUrl), "清单地址可信");

        String noAndroid = "{\"version\":\"0.4.0\"}";
        UpdaterCore.Manifest empty = UpdaterCore.parseManifest(noAndroid);
        check(empty.apkUrl.isEmpty(), "缺 android 平台时地址为空");
        check(empty.size == 0L, "缺大小时为 0");
    }

    private static void testReleaseSelection() throws Exception {
        String list = "["
                + "{\"id\":10,\"tag_name\":\"provision-v0.1.0\",\"prerelease\":false},"
                + "{\"id\":12,\"tag_name\":\"provision-v0.4.0\",\"prerelease\":false},"
                + "{\"id\":11,\"tag_name\":\"provision-v0.2.0\",\"prerelease\":false},"
                + "{\"id\":13,\"tag_name\":\"provision-v0.9.0\",\"prerelease\":true},"
                + "{\"id\":14,\"tag_name\":\"nightly\",\"prerelease\":false},"
                + "{\"id\":15,\"tag_name\":\"provision-v0.3.0\",\"prerelease\":false},"
                + "{\"id\":16,\"tag_name\":\"l2-v0.8.0\",\"prerelease\":false}]";
        long[] ids = UpdaterCore.releaseIdsByVersionDesc(list, 3, "provision-");
        check(ids.length == 3, "只探测前 N 个发行版");
        check(ids[0] == 12L, "最高版本优先（0.4.0）");
        check(ids[1] == 15L, "其次 0.3.0");
        check(ids[2] == 11L, "再次 0.2.0");
        check(UpdaterCore.releaseIdsByVersionDesc(list, 10, "provision-").length == 4,
                "L2 的 l2-v0.8.0 不能混进配网升级列表");
        check(UpdaterCore.releaseIdsByVersionDesc(list, 10, "l2-")[0] == 16L,
                "按前缀挑对应产品线");
        check(UpdaterCore.releaseIdsByVersionDesc("[]", 3).length == 0, "空列表");
        check(UpdaterCore.releaseIdsByVersionDesc(
                "[{\"id\":1,\"tag_name\":\"latest\"}]", 3).length == 0, "非版本 tag 忽略");
    }

    private static void testAssetLookup() throws Exception {
        String attached = "["
                + "{\"id\":1,\"name\":\"latest.json\",\"browser_download_url\":\"https://gitee.com/o/r/releases/download/t/latest.json\"},"
                + "{\"id\":2,\"name\":\"r1provision-v0.4.0.apk\",\"browser_download_url\":\"http://evil.example/a.apk\"}]";
        JSONArray assets = UpdaterCore.assets(attached);
        check(UpdaterCore.findAssetUrl(assets, "latest.json") != null, "找到清单附件");
        check(UpdaterCore.findAssetUrl(assets, "LATEST.JSON") != null, "附件名忽略大小写");
        check(UpdaterCore.findAssetUrl(assets, "r1provision-v0.4.0.apk") == null,
                "不信 http 附件地址");

        // 线上附件名是 r1provision-v<ver>.apk；用错名字这一级回退就是死代码。
        check("r1provision-v0.4.0.apk".equals(UpdaterCore.apkAssetName("0.4.0")),
                "附件名带 v 前缀");
        String apkAssets = "[{\"id\":4,\"name\":\"r1provision-v0.4.0.apk\","
                + "\"browser_download_url\":\"https://gitee.com/o/r/releases/download/provision-v0.4.0/r1provision-v0.4.0.apk\"}]";
        check(UpdaterCore.findAssetUrl(UpdaterCore.assets(apkAssets),
                UpdaterCore.apkAssetName("0.4.0")) != null, "按正确附件名找到 APK");
        check(UpdaterCore.findAssetUrl(UpdaterCore.assets(apkAssets),
                "r1provision-0.4.0.apk") == null, "旧拼法（不带 v）匹配不到");

        String releaseObject = "{\"id\":3,\"assets\":["
                + "{\"id\":9,\"name\":\"r1provision-v0.4.0.apk\","
                + "\"browser_download_url\":\"https://gitee.com/o/r/releases/download/t/r1provision-v0.4.0.apk\"}]}";
        check(UpdaterCore.findAssetUrl(UpdaterCore.assets(releaseObject), "r1provision-v0.4.0.apk") != null,
                "兼容发行版对象里的 assets");
    }

    /**
     * GitHub 的 /releases/latest 是仓库级的：最新 L2 发行版会把配网的 latest.json 顶掉。
     * 必须按 provision-v* 版本挑，而不是看谁最新。
     */
    private static void testGithubListPicksProvisionRelease() throws Exception {
        String list = "["
                + "{\"id\":30,\"tag_name\":\"l2-v0.9.0\",\"prerelease\":false,\"assets\":["
                + "{\"name\":\"latest-l2.json\",\"browser_download_url\":\"https://github.com/o/r/releases/download/l2-v0.9.0/latest-l2.json\"}]},"
                + "{\"id\":20,\"tag_name\":\"provision-v0.4.0\",\"prerelease\":false,\"assets\":["
                + "{\"name\":\"latest.json\",\"browser_download_url\":\"https://github.com/o/r/releases/download/provision-v0.4.0/latest.json\"}]},"
                + "{\"id\":10,\"tag_name\":\"provision-v0.3.0\",\"prerelease\":false,\"assets\":["
                + "{\"name\":\"latest.json\",\"browser_download_url\":\"https://github.com/o/r/releases/download/provision-v0.3.0/latest.json\"}]}]";
        String url = UpdaterCore.findReleaseAssetUrl(list, "provision-", "latest.json", 3);
        check(url != null && url.contains("provision-v0.4.0"),
                "GitHub 列表里挑最高配网版本，而不是最新的 L2");
        check(UpdaterCore.findReleaseAssetUrl(
                "[{\"id\":30,\"tag_name\":\"l2-v0.9.0\",\"assets\":[]}]",
                "provision-", "latest.json", 3) == null,
                "没有配网发行版时返回空，而不是拿 L2 清单");

        // 最新是 v0.4.0 但缺清单：只探测 1 个发行版时必须返回空（由调用方报错），
        // 不能退到 v0.3.0 的清单，否则客户端会以为「已是最新」。
        String missingTop = "["
                + "{\"id\":20,\"tag_name\":\"provision-v0.4.0\",\"assets\":[]},"
                + "{\"id\":10,\"tag_name\":\"provision-v0.3.0\",\"assets\":["
                + "{\"name\":\"latest.json\",\"browser_download_url\":\"https://github.com/o/r/releases/download/provision-v0.3.0/latest.json\"}]}]";
        check(UpdaterCore.findReleaseAssetUrl(missingTop, "provision-", "latest.json", 1) == null,
                "最新版缺清单时不降级到上一版");
        check(UpdaterCore.findReleaseAssetUrl(missingTop, "provision-", "latest.json", 2) != null,
                "多版本探测仍能找到旧清单（供诊断/兼容使用）");
        check(UpdaterCore.findReleaseAssetUrlForVersion(
                missingTop, "provision-", "0.4.0", "latest.json") == null,
                "按版本找：目标版本自身缺清单时不拿别的版本");
        check(UpdaterCore.findReleaseAssetUrlForVersion(
                missingTop, "provision-", "0.3.0", "latest.json") != null,
                "按版本找：即使仓库里有更高的残缺版本，也能回退到目标版本");
    }

    private static void testManifestTagConsistency() throws Exception {
        String list = "["
                + "{\"id\":20,\"tag_name\":\"provision-v0.4.0\",\"prerelease\":false},"
                + "{\"id\":10,\"tag_name\":\"provision-v0.3.0\",\"prerelease\":false}]";
        check("0.4.0".equals(UpdaterCore.highestTagVersion(list, "provision-")),
                "最高发行版版本号");
        check(UpdaterCore.highestTagVersion(
                "[{\"id\":30,\"tag_name\":\"l2-v0.9.0\"}]", "provision-") == null,
                "没有对应产品线时返回空");

        check(UpdaterCore.manifestMatchesTag("0.4.0", "0.4.0"), "清单与 tag 一致");
        check(UpdaterCore.manifestMatchesTag("v0.4.0", "0.4.0"), "容忍 v 前缀");
        check(UpdaterCore.manifestMatchesTag("0.1.3", "0.1.3"), "配网 v0.1.3 清单与 tag 一致");
        check(UpdaterCore.manifestMatchesTag("0.7.1", "0.7.1"), "L2 v0.7.1 清单与 tag 一致");
        check(!UpdaterCore.manifestMatchesTag("0.3.0", "0.4.0"), "清单比 tag 旧时拒绝");
        check(!UpdaterCore.manifestMatchesTag("", "0.4.0"), "空清单版本拒绝");
    }

    private static void testFileVerification() throws Exception {
        File dir = tempDir();
        File apk = write(new File(dir, "r1provision-0.4.0.apk"), 20000);
        String sha = UpdaterCore.sha256(apk);
        check(UpdaterCore.verify(apk, 20000, sha), "大小+哈希正确");
        check(UpdaterCore.verify(apk, 0, sha.toUpperCase()), "哈希忽略大小写");
        check(!UpdaterCore.verify(apk, 19999, sha), "大小不符拒绝");
        check(!UpdaterCore.verify(apk, 20000, "deadbeef"), "哈希不符拒绝");
        File tiny = write(new File(dir, "r1provision-0.5.0.apk"), 512);
        check(!UpdaterCore.verify(tiny, 0, ""), "小于 10KB 视为半截包");
        check(!UpdaterCore.verify(new File(dir, "missing.apk"), 0, ""), "文件不存在拒绝");
        deleteTree(dir);
    }

    /**
     * 真实场景：本地还躺着昨天下的 v0.1.0，今天清单是 v0.4.0。
     * 必须拒绝复用旧包；同名新包校验通过才允许直接安装。
     */
    private static void testStaleCacheIsNotReused() throws Exception {
        File dir = tempDir();
        File old = write(new File(dir, "r1provision-0.1.0.apk"), 20000);
        File fresh = write(new File(dir, "r1provision-0.4.0.apk"), 30000);
        String freshSha = UpdaterCore.sha256(fresh);

        check(!UpdaterCore.verifyDownloaded(old, "0.4.0", "r1provision-", 30000, freshSha),
                "旧版本文件不能当新版本安装");
        check(UpdaterCore.verifyDownloaded(fresh, "0.4.0", "r1provision-", 30000, freshSha),
                "同名且校验通过才复用");
        check(!UpdaterCore.verifyDownloaded(fresh, "0.4.0", "r1provision-", 30000, "deadbeef"),
                "哈希不符不复用");
        check(UpdaterCore.verifyDownloaded(fresh, "0.4.0", "r1provision-", 0, ""),
                "旧清单无哈希时仍按版本号复用");
        check(!UpdaterCore.isDownloadedFor(old, "0.4.0", "r1provision-"), "版本号不同即不匹配");
        deleteTree(dir);
    }


    /**
     * 镜像有效但可能落后：必须限时对照权威源。
     * 覆盖：镜像=本机但权威更高、镜像高于本机仍落后权威、同版本留镜像、镜像超前、
     * 权威超时、权威缺清单（高于/不高于镜像）、权威清单损坏、镜像缺失、混入更高 L2 Tag。
     */
    private static void testPreferAuthoritativeManifest() throws Exception {
        String gitee100 = manifestJson("1.0.0", "gitee",
                "https://gitee.com/huaxudong/phicomm-r1/releases/download/provision-v1.0.0/r1provision-v1.0.0.apk",
                100L, "aaa100");
        String github100 = manifestJson("1.0.0", "github",
                "https://github.com/soldier-cv/phicomm-r1/releases/download/provision-v1.0.0/r1provision-v1.0.0.apk",
                100L, "aaa100");
        String gitee105 = manifestJson("1.0.5", "gitee-mid",
                "https://gitee.com/huaxudong/phicomm-r1/releases/download/provision-v1.0.5/r1provision-v1.0.5.apk",
                105L, "bbb105");
        String github110 = manifestJson("1.1.0", "github",
                "https://github.com/soldier-cv/phicomm-r1/releases/download/provision-v1.1.0/r1provision-v1.1.0.apk",
                110L, "ddd110");
        String gitee120 = manifestJson("1.2.0", "gitee-ahead",
                "https://gitee.com/huaxudong/phicomm-r1/releases/download/provision-v1.2.0/r1provision-v1.2.0.apk",
                120L, "ggg120");

        String[] pick = UpdaterCore.preferAuthoritativeManifest(gitee100, github110, null, false);
        check(pick[0] != null && pick[1] == null, "镜像=本机时采用更高的 GitHub 清单且无 blocked");
        UpdaterCore.Manifest m = UpdaterCore.parseManifest(pick[0]);
        check("1.1.0".equals(m.version), "换源后版本号为 1.1.0");
        check(m.apkUrl.contains("github.com") && m.apkUrl.contains("provision-v1.1.0"),
                "换源后 URL 来自 GitHub 1.1.0");
        check(m.size == 110L && "ddd110".equals(m.sha256), "换源后大小与哈希同源一致");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee105, github110, null, false);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.1.0".equals(m.version) && m.apkUrl.contains("github.com")
                && m.size == 110L && "ddd110".equals(m.sha256),
                "镜像高于本机但仍落后权威源时切到权威源全套字段");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee100, github100, null, false);
        m = UpdaterCore.parseManifest(pick[0]);
        check(pick[1] == null && "1.0.0".equals(m.version) && UpdaterCore.isGiteeUrl(m.apkUrl),
                "版本相同时保留国内镜像清单");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee120, github110, null, false);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.2.0".equals(m.version) && UpdaterCore.isGiteeUrl(m.apkUrl),
                "镜像版本更高时保留镜像");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee100, null, null, true);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.0.0".equals(m.version) && UpdaterCore.isGiteeUrl(m.apkUrl) && pick[1] == null,
                "权威源超时维持镜像且不伪造 blocked");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee100, null, "1.1.0", false);
        check(pick[0] == null && "1.1.0".equals(pick[1]),
                "权威源已知更高版缺清单时不把旧镜像报最新");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee120, null, "1.1.0", false);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.2.0".equals(m.version) && pick[1] == null,
                "权威源 blocked 版本低于镜像时不误拦镜像");

        pick = UpdaterCore.preferAuthoritativeManifest(gitee100, "{broken json", null, false);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.0.0".equals(m.version) && pick[1] == null, "权威源清单损坏时回落镜像");

        pick = UpdaterCore.preferAuthoritativeManifest(null, github110, null, false);
        m = UpdaterCore.parseManifest(pick[0]);
        check("1.1.0".equals(m.version) && pick[1] == null, "镜像空时直接用权威清单");

        pick = UpdaterCore.preferAuthoritativeManifest(null, null, "1.1.0", false);
        check(pick[0] == null && "1.1.0".equals(pick[1]), "镜像空且权威缺清单时透传 blocked");

        String mixed = "["
                + "{\"id\":1,\"tag_name\":\"l2-v9.9.9\",\"prerelease\":false},"
                + "{\"id\":2,\"tag_name\":\"provision-v1.0.0\",\"prerelease\":false}]";
        check("1.0.0".equals(UpdaterCore.highestTagVersion(mixed, "provision-")),
                "混入更高 L2 Tag 不影响配网最高版");
    }

    private static String manifestJson(String version, String notes, String url, long size, String sha256) {
        return "{"
                + "\"version\":\"" + version + "\","
                + "\"notes\":\"" + notes + "\","
                + "\"platforms\":{\"android\":{"
                + "\"url\":\"" + url + "\","
                + "\"size\":" + size + ","
                + "\"sha256\":\"" + sha256 + "\""
                + "}}}";
    }


    // ---------- 辅助 ----------

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAIL: " + what);
    }

    private static File tempDir() throws Exception {
        File dir = File.createTempFile("r1-updater-test", "");
        if (!dir.delete() || !dir.mkdirs()) throw new IllegalStateException("无法建临时目录");
        return dir;
    }

    private static File write(File f, int bytes) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            byte[] buf = new byte[bytes];
            for (int i = 0; i < bytes; i++) buf[i] = (byte) (i * 31);
            out.write(buf);
        } finally {
            out.close();
        }
        return f;
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteTree(c);
        }
        f.delete();
    }
}
