package com.r1.provision;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 升级链路的纯逻辑：版本比较、清单解析、下载地址校验、发行版挑选、文件校验。
 *
 * <p>刻意不依赖 Android API，桌面 JVM 可以直接编译运行
 * （{@code src/provision-app/tools/test-updater.ps1}），这样「清单解析 / 版本挑选 /
 * 下载地址可信性 / 哈希校验」这些决定升级成败的分支才有回归测试。
 */
final class UpdaterCore {

    /** 清单中 android 平台那一份的信息。 */
    static final class Manifest {
        String version = "";
        String notes = "";
        String apkUrl = "";
        String sha256 = "";
        long size = 0L;
    }

    private static final Pattern TAG_VERSION =
            Pattern.compile("(?:^|[-_])[vV]?(\\d+)\\.(\\d+)\\.(\\d+)$");

    private UpdaterCore() {
    }

    // ---------- 清单 ----------

    static Manifest parseManifest(String json) throws Exception {
        Manifest m = new Manifest();
        JSONObject o = new JSONObject(json);
        m.version = o.optString("version", "").trim();
        m.notes = o.optString("notes", "");
        JSONObject platforms = o.optJSONObject("platforms");
        JSONObject android = platforms == null ? null : platforms.optJSONObject("android");
        if (android != null) {
            m.apkUrl = android.optString("url", "").trim();
            m.sha256 = android.optString("sha256", "").trim();
            m.size = android.optLong("size", 0L);
        }
        if (m.size < 0) m.size = 0L;
        return m;
    }

    /** 兼容两种响应：附件列表接口直接返回数组，发行版对象里则是 {@code assets}。 */
    static JSONArray assets(String json) throws Exception {
        String t = json == null ? "" : json.trim();
        if (t.startsWith("[")) return new JSONArray(t);
        JSONObject o = new JSONObject(t);
        JSONArray arr = o.optJSONArray("assets");
        return arr == null ? new JSONArray() : arr;
    }

    static String findAssetUrl(JSONArray assets, String exactName) {
        if (assets == null || exactName == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            if (!exactName.equalsIgnoreCase(a.optString("name", "").trim())) continue;
            String url = a.optString("browser_download_url", "").trim();
            if (isTrustedUrl(url)) return url;
        }
        return null;
    }

    // ---------- 版本 ----------

    /**
     * 从发行版列表里按 tag 版本号从高到低返回前 {@code limit} 个发行版 id。
     *
     * <p>不用 Gitee 的 {@code /releases/latest}：它按「最后更新」排序，
     * 清理旧附件、补传资料都可能把旧发行版顶成 latest，客户端就会拿到旧清单。
     */
    static long[] releaseIdsByVersionDesc(String releasesJson, int limit) throws Exception {
        return releaseIdsByVersionDesc(releasesJson, limit, null);
    }

    /**
     * 同 {@link #releaseIdsByVersionDesc(String, int)}，但只挑 tag 前缀匹配的发行版。
     * 同一仓库里 L2（l2-v*）与配网（provision-v*）共用发行版列表，不能混着挑。
     */
    static long[] releaseIdsByVersionDesc(String releasesJson, int limit, String tagPrefix)
            throws Exception {
        List<Release> list = parseReleases(releasesJson, tagPrefix);
        int n = Math.min(Math.max(limit, 0), list.size());
        long[] ids = new long[n];
        for (int i = 0; i < n; i++) ids[i] = list.get(i).id;
        return ids;
    }

    /**
     * 在发行版列表（GitHub API 的 list 响应自带 {@code assets}）里，按 tag 版本从高到低
     * 找到第一个带指定附件的发行版，返回附件地址。
     *
     * <p>GitHub 的 {@code /releases/latest} 是仓库级的：L2 和配网共用一个仓库时，
     * 最新的 L2 发行版会把配网的 {@code latest.json} 顶掉（404）。所以这里也按版本挑。
     */
    static String findReleaseAssetUrl(String releasesJson, String tagPrefix,
                                      String assetName, int limit) throws Exception {
        List<Release> list = parseReleases(releasesJson, tagPrefix);
        int n = Math.min(Math.max(limit, 0), list.size());
        for (int i = 0; i < n; i++) {
            String url = findAssetUrl(list.get(i).assets, assetName);
            if (url != null) return url;
        }
        return null;
    }

    /**
     * 按「指定版本」找发行版附件：下载回退只认清单里那个版本，
     * 不能因为仓库里出现了更高的残缺发行版就放弃这个版本。
     */
    static String findReleaseAssetUrlForVersion(String releasesJson, String tagPrefix,
                                                String version, String assetName) throws Exception {
        List<Release> list = parseReleases(releasesJson, tagPrefix);
        for (Release r : list) {
            if (compareVersion(versionString(r.version), version) != 0) continue;
            String url = findAssetUrl(r.assets, assetName);
            if (url != null) return url;
        }
        return null;
    }

    private static List<Release> parseReleases(String releasesJson, String tagPrefix)
            throws Exception {
        JSONArray arr = new JSONArray(releasesJson == null ? "[]" : releasesJson.trim());
        List<Release> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            long id = o.optLong("id", 0L);
            if (id <= 0) continue;
            if (o.optBoolean("prerelease", false) || o.optBoolean("draft", false)) continue;
            String tag = o.optString("tag_name", "").trim();
            if (tagPrefix != null && !tagPrefix.isEmpty()
                    && !tag.regionMatches(true, 0, tagPrefix, 0, tagPrefix.length())) {
                continue;
            }
            int[] v = tagVersion(tag);
            if (v == null) continue;
            list.add(new Release(id, v, i, o.optJSONArray("assets")));
        }
        Collections.sort(list, new Comparator<Release>() {
            public int compare(Release a, Release b) {
                int c = compareParts(b.version, a.version);
                if (c != 0) return c;
                return a.order - b.order;
            }
        });
        return list;
    }

    private static int[] tagVersion(String tag) {
        if (tag == null || tag.isEmpty()) return null;
        Matcher m = TAG_VERSION.matcher(tag);
        if (!m.find()) return null;
        return new int[]{Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
    }

    /** 该产品线里版本号最高的发行版 tag 版本（如 "0.4.0"）；没有返回 null。 */
    static String highestTagVersion(String releasesJson, String tagPrefix) throws Exception {
        List<Release> list = parseReleases(releasesJson, tagPrefix);
        return list.isEmpty() ? null : versionString(list.get(0).version);
    }

    private static String versionString(int[] v) {
        return v[0] + "." + v[1] + "." + v[2];
    }

    /**
     * Gitee 已拿到有效清单后，如何对待 GitHub 复核结果。
     *
     * <p>规则（与 app-update / release-sources 对齐）：
     * <ul>
     *   <li>复核拿到更高版本清单 → 采用权威源；</li>
     *   <li>复核失败（超时/不可达）→ 维持镜像清单，不能凭空提示有新版；</li>
     *   <li>权威源最高版已知但缺清单，且高于镜像清单版本 → 记为 blocked，
     *       不得把更旧的镜像清单报成「已最新」。</li>
     * </ul>
     *
     * @return length-2 array: [jsonOrNull, blockedVersionOrNull]
     */
    static String[] preferAuthoritativeManifest(
            String mirrorJson,
            String authoritativeJson,
            String authoritativeBlocked,
            boolean authoritativeUnreachable) {
        if (mirrorJson == null || mirrorJson.trim().isEmpty()) {
            if (authoritativeJson != null && !authoritativeJson.trim().isEmpty()) {
                return new String[] { authoritativeJson, null };
            }
            return new String[] { null, authoritativeBlocked };
        }
        String mirrorVersion;
        try {
            mirrorVersion = parseManifest(mirrorJson).version;
        } catch (Exception e) {
            mirrorVersion = "";
        }

        if (authoritativeJson != null && !authoritativeJson.trim().isEmpty()) {
            try {
                String authVersion = parseManifest(authoritativeJson).version;
                if (!authVersion.isEmpty()
                        && compareVersion(authVersion, mirrorVersion) > 0) {
                    return new String[] { authoritativeJson, null };
                }
            } catch (Exception ignored) {
                // 权威清单坏了：维持镜像
            }
            return new String[] { mirrorJson, null };
        }

        if (authoritativeUnreachable) {
            return new String[] { mirrorJson, null };
        }

        if (authoritativeBlocked != null && !authoritativeBlocked.trim().isEmpty()
                && compareVersion(authoritativeBlocked, mirrorVersion) > 0) {
            return new String[] { null, authoritativeBlocked };
        }

        return new String[] { mirrorJson, null };
    }

    /**
     * 最新发行版的 tag 与清单版本必须一致，避免「v0.4.0 的发行版挂着 0.3.0 的清单」
     * 把用户静默降级到旧版本。
     */
    static boolean manifestMatchesTag(String manifestVersion, String tagVersion) {
        if (manifestVersion == null || manifestVersion.trim().isEmpty()) return false;
        if (tagVersion == null || tagVersion.trim().isEmpty()) return false;
        return compareVersion(manifestVersion, tagVersion) == 0;
    }

    /** Release 附件里 APK 的正式命名（CI 产物 `r1provision-v<ver>.apk`）。 */
    static String apkAssetName(String version) {
        return "r1provision-v" + version + ".apk";
    }

    static int compareVersion(String a, String b) {
        String[] pa = a == null ? new String[0] : a.replaceAll("^[vV]", "").split("\\.");
        String[] pb = b == null ? new String[0] : b.replaceAll("^[vV]", "").split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private static int compareParts(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) return a[i] > b[i] ? 1 : -1;
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- 下载地址 ----------

    /** 下载地址硬闸门：必须是 https 且主机在受信域内。 */
    static boolean isTrustedUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            java.net.URL u = new java.net.URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase();
            return host.equals("gitee.com") || host.endsWith(".gitee.com")
                    || host.equals("github.com") || host.endsWith(".github.com")
                    || host.endsWith(".githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isGiteeUrl(String url) {
        if (!isTrustedUrl(url)) return false;
        try {
            String host = new java.net.URL(url).getHost().toLowerCase();
            return host.equals("gitee.com") || host.endsWith(".gitee.com");
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- 本地文件校验 ----------

    /** 本地文件是否就是该版本的安装包（只比文件名，不联网）。 */
    static boolean isDownloadedFor(File apk, String version, String namePrefix) {
        return apk != null && apk.isFile()
                && apk.getName().equals(namePrefix + version + ".apk");
    }

    /**
     * 本地文件能否直接安装：版本号必须对得上；清单带大小/哈希时还要校验通过。
     * 缺大小/哈希的旧清单只认版本号，至少不会把旧版本装回去。
     */
    static boolean verifyDownloaded(File apk, String version, String namePrefix,
                                    long expectedSize, String expectedSha256) {
        if (!isDownloadedFor(apk, version, namePrefix)) return false;
        if (expectedSize <= 0 && (expectedSha256 == null || expectedSha256.trim().isEmpty())) {
            return true;
        }
        return verify(apk, expectedSize, expectedSha256);
    }

    static boolean verify(File f, long expectedSize, String expectedSha256) {
        if (f == null || !f.isFile() || f.length() < 10000) return false;
        if (expectedSize > 0 && f.length() != expectedSize) return false;
        if (expectedSha256 != null && !expectedSha256.trim().isEmpty()) {
            String actual;
            try {
                actual = sha256(f);
            } catch (Exception e) {
                return false;
            }
            if (!actual.equalsIgnoreCase(expectedSha256.trim())) return false;
        }
        return true;
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            String h = Integer.toHexString(b & 0xff);
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }

    private static final class Release {
        final long id;
        final int[] version;
        final int order;
        final JSONArray assets;

        Release(long id, int[] version, int order, JSONArray assets) {
            this.id = id;
            this.version = version;
            this.order = order;
            this.assets = assets;
        }
    }
}
