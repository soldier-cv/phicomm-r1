package com.r1.provision;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 移动端在线升级（Gitee 优先、GitHub 降级）。
 *
 * <p>设计约束（2026-12 补）：
 * <ul>
 *   <li>不缓存「最新版本号 / 下载地址」：每次检查都重新取清单，清单里选版本最高的发行版，
 *       不用 Gitee 的 {@code /releases/latest}（它按最后更新时间排序）。</li>
 *   <li>下载前不信任清单里的一次性地址：Gitee 旧附件会被配额清理，
 *       主源 404 时按版本号重新找同名附件，再回退 GitHub 清单。</li>
 *   <li>本地安装包只按「版本号 + 大小 + SHA-256」校验通过才复用，
 *       不会把昨天下载的旧包当成今天的新包装回去。</li>
 * </ul>
 *
 * <p>说明：Android 端没有 Tauri 那种静默 updater，也拿不到系统权限静默安装；
 * 这里只做「检查 + 下载 APK + 交系统安装器」。签名一致性由正式密钥保证，
 * 换签名会导致已装用户 INSTALL_FAILED_UPDATE_INCOMPATIBLE。
 */
public final class Updater {

    // Gitee 仓库 / GitHub 仓库，二者都发布 latest.json
    private static final String GITEE_OWNER = "huaxudong";
    private static final String GITEE_REPO = "phicomm-r1";
    private static final String GITHUB_REPO = "soldier-cv/phicomm-r1";

    private static final String MANIFEST_NAME = "latest.json";
    private static final String APK_PREFIX = "r1provision-";
    private static final String TAG_PREFIX = "provision-";

    private static final int TIMEOUT_MS = 7000;
    private static final int STALE_PROBE_TIMEOUT_MS = 3000;
    private static final int MAX_RELEASE_PROBES = 3;

    public interface Callback {
        /** 有更新时回调；无更新时 latest=null 且 error=null；失败时 error 非空。 */
        void onResult(UpdateInfo info);
    }

    public static final class UpdateInfo {
        public boolean available;
        public String latestVersion;
        public String currentVersion;
        public String apkUrl;
        public long size;
        public String sha256;
        public String notes;
        public String error;

        boolean verifiable() {
            return size > 0 || (sha256 != null && !sha256.trim().isEmpty());
        }
    }

    /** 清单获取结果：拿到 json 才算成功；blockedVersion 表示「最新发行版存在但清单不可用」。 */
    private static final class ManifestResult {
        String json;
        String blockedVersion;
    }

    public static String currentVersion(Context ctx) {
        try {
            android.content.pm.PackageInfo pi =
                    ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0.0.0" : pi.versionName;
        } catch (Exception e) {
            return "0.0.0";
        }
    }

    /** 后台线程执行检查。 */
    public static void check(Context ctx, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                UpdateInfo info = new UpdateInfo();
                info.currentVersion = currentVersion(app);
                try {
                    ManifestResult result = fetchManifest();
                    if (result.json == null) {
                        info.error = result.blockedVersion == null
                                ? "无法获取更新清单"
                                : "最新版本 v" + result.blockedVersion + " 的更新清单暂不可用，请稍后重试";
                        cb.onResult(info);
                        return;
                    }
                    UpdaterCore.Manifest m = UpdaterCore.parseManifest(result.json);
                    info.latestVersion = m.version;
                    info.notes = m.notes;
                    info.apkUrl = m.apkUrl;
                    info.size = m.size;
                    info.sha256 = m.sha256;
                    if (info.latestVersion.isEmpty()) {
                        info.error = "更新清单缺少版本号";
                    } else if (UpdaterCore.compareVersion(info.latestVersion, info.currentVersion) > 0) {
                        if (UpdaterCore.isTrustedUrl(info.apkUrl)) {
                            info.available = true;
                        } else {
                            info.error = "更新清单里的下载地址不可用";
                        }
                    }
                } catch (Exception e) {
                    info.error = brief(e);
                }
                cb.onResult(info);
            }
        }).start();
    }

    /**
     * 下载/复用 APK，返回已校验的本地文件。调用方应在后台线程执行。
     *
     * <p>顺序：本地已校验的文件 → 清单地址 → Gitee 同版本附件 → GitHub 清单。
     * 任何一步失败都继续尝试下一条路，最后统一抛错。
     */
    public static File download(Context ctx, UpdateInfo info) throws Exception {
        File dir = downloadDir(ctx);
        File cached = new File(dir, APK_PREFIX + info.latestVersion + ".apk");
        // 没有大小/哈希的旧清单不认本地缓存，宁可重下，避免复用半截文件。
        if (info.verifiable() && UpdaterCore.verify(cached, info.size, info.sha256)
                && packageVersionMatches(ctx, cached, info.latestVersion)) {
            return cached;
        }

        List<String> errors = new ArrayList<>();

        if (UpdaterCore.isTrustedUrl(info.apkUrl)) {
            try {
                return save(ctx, info.apkUrl, info.latestVersion, info.size, info.sha256);
            } catch (Exception e) {
                errors.add("主源 " + brief(e));
            }
        } else {
            errors.add("主源地址不可用");
        }

        // Gitee 的旧附件可能已被 1GB 配额策略清理，按版本号重新在该发行版里找同名附件。
        if (UpdaterCore.isGiteeUrl(info.apkUrl)) {
            String alt = resolveGiteeApkUrl(info.latestVersion);
            if (alt != null && !alt.equals(info.apkUrl)) {
                try {
                    return save(ctx, alt, info.latestVersion, info.size, info.sha256);
                } catch (Exception e) {
                    errors.add("Gitee 附件 " + brief(e));
                }
            }
        }

        UpdaterCore.Manifest gh = fetchGithubManifestForVersion(info.latestVersion);
        if (gh == null || gh.version.isEmpty()) {
            errors.add("备用源不可用");
        } else if (UpdaterCore.compareVersion(gh.version, info.latestVersion) != 0) {
            errors.add("备用源版本为 " + gh.version);
        } else if (!UpdaterCore.isTrustedUrl(gh.apkUrl)) {
            errors.add("备用源地址不可用");
        } else {
            try {
                return save(ctx, gh.apkUrl, gh.version, gh.size, gh.sha256);
            } catch (Exception e) {
                errors.add("备用源 " + brief(e));
            }
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < errors.size(); i++) {
            if (i > 0) sb.append("；");
            sb.append(errors.get(i));
        }
        throw new Exception(sb.toString());
    }

    /** 本地文件是否就是该版本的安装包（只比文件名，不联网）。 */
    public static boolean isDownloadedFor(File apk, String version) {
        return UpdaterCore.isDownloadedFor(apk, version, APK_PREFIX);
    }

    /**
     * 本地文件能否直接安装：版本号必须对得上；清单带大小/哈希时还要校验通过。
     * 缺大小/哈希的旧清单只认版本号，至少不会把旧版本装回去。
     */
    public static boolean verifyDownloaded(Context ctx, File apk, UpdateInfo info) {
        if (!UpdaterCore.verifyDownloaded(apk, info.latestVersion, APK_PREFIX,
                info.size, info.sha256)) {
            return false;
        }
        return packageVersionMatches(ctx, apk, info.latestVersion);
    }

    /** 拉起系统安装器（需 REQUEST_INSTALL_PACKAGES）。 */
    public static void install(Context ctx, File apk) {
        Uri uri;
        if (Build.VERSION.SDK_INT >= 24) {
            uri = ApkFileProvider.getUriForFile(ctx, apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } else {
            uri = Uri.fromFile(apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        }
    }

    // ---------- latest.json 获取：Gitee 发行版 → GitHub 发行版 ----------

    private static ManifestResult fetchManifest() {
        ManifestResult out = new ManifestResult();
        ManifestResult gitee = null;
        // 1) Gitee：按 tag 版本号挑最新发行版（不依赖 /releases/latest 的「最后更新」语义）
        try {
            gitee = fetchGiteeManifest();
            if (gitee.json == null) {
                out.blockedVersion = gitee.blockedVersion;
            }
        } catch (Exception ignored) {
            gitee = null;
        }

        // 2) GitHub：Gitee 有效时也限时复核（镜像可能落后但仍高于本机）；
        //    Gitee 失败时作为主通道。/releases/latest 是仓库级的，会被 L2 顶掉，
        //    所以按 provision- tag 版本挑。
        boolean probeUnreachable = false;
        ManifestResult github = null;
        try {
            // 镜像已有清单时用更短超时：只用来证伪「已最新 / 镜像就是最高」
            int timeout = (gitee != null && gitee.json != null) ? STALE_PROBE_TIMEOUT_MS : TIMEOUT_MS;
            github = fetchGithubManifestResult(timeout);
        } catch (Exception e) {
            probeUnreachable = true;
            github = null;
        }

        if (gitee != null && gitee.json != null) {
            String[] chosen = UpdaterCore.preferAuthoritativeManifest(
                    gitee.json,
                    github == null ? null : github.json,
                    github == null ? null : github.blockedVersion,
                    probeUnreachable || github == null);
            out.json = chosen[0];
            out.blockedVersion = chosen[1];
            return out;
        }

        if (github != null && github.json != null) {
            if (out.blockedVersion == null) return github;
            // Gitee 最新版清单缺失时，只有 GitHub 也拿到同版本或更高清单才接受；
            // 版本更低的清单不能拿来用，否则会静默退到旧版本。
            try {
                String ghVersion = UpdaterCore.parseManifest(github.json).version;
                if (UpdaterCore.compareVersion(ghVersion, out.blockedVersion) >= 0) return github;
            } catch (Exception ignored) {
            }
            return out;
        }

        if (github != null && github.blockedVersion != null
                && (out.blockedVersion == null
                || UpdaterCore.compareVersion(github.blockedVersion, out.blockedVersion) > 0)) {
            out.blockedVersion = github.blockedVersion;
        }
        return out;
    }

    private static ManifestResult fetchGiteeManifest() throws Exception {
        ManifestResult r = new ManifestResult();
        String api = giteeApi();
        String list = httpGet(api + "/releases?per_page=100&direction=desc");
        String highest = UpdaterCore.highestTagVersion(list, TAG_PREFIX);
        if (highest == null) return r; // 没有配网发行版：交给 GitHub，不算失败
        long[] ids = UpdaterCore.releaseIdsByVersionDesc(list, 1, TAG_PREFIX);
        if (ids.length == 0) return r;
        try {
            JSONArray assets = UpdaterCore.assets(
                    httpGet(api + "/releases/" + ids[0] + "/attach_files?per_page=100"));
            String url = UpdaterCore.findAssetUrl(assets, MANIFEST_NAME);
            if (url == null) {
                // 最新版清单缺失：宁可报错，也不要拿上一版清单冒充最新
                r.blockedVersion = highest;
                return r;
            }
            String json = httpGet(url);
            if (!UpdaterCore.manifestMatchesTag(
                    UpdaterCore.parseManifest(json).version, highest)) {
                r.blockedVersion = highest;
                return r;
            }
            r.json = json;
        } catch (Exception e) {
            r.blockedVersion = highest;
        }
        return r;
    }

    private static ManifestResult fetchGithubManifestResult(int totalTimeoutMs) throws Exception {
        ManifestResult r = new ManifestResult();
        long deadline = System.currentTimeMillis() + totalTimeoutMs;
        String list = httpGet(GITHUB_API + "/releases?per_page=100", remainingTimeout(deadline));
        String highest = UpdaterCore.highestTagVersion(list, TAG_PREFIX);
        if (highest == null) return r;
        String url = UpdaterCore.findReleaseAssetUrl(list, TAG_PREFIX, MANIFEST_NAME, 1);
        if (url == null) {
            r.blockedVersion = highest;
            return r;
        }
        String json = httpGet(url, remainingTimeout(deadline));
        try {
            if (!UpdaterCore.manifestMatchesTag(
                    UpdaterCore.parseManifest(json).version, highest)) {
                r.blockedVersion = highest;
                return r;
            }
        } catch (Exception e) {
            // 清单内容损坏属于权威源清单不可用，不能当成网络不可达回退到旧镜像。
            r.blockedVersion = highest;
            return r;
        }
        r.json = json;
        return r;
    }

    private static int remainingTimeout(long deadlineMs) throws SocketTimeoutException {
        long left = deadlineMs - System.currentTimeMillis();
        if (left <= 0) throw new SocketTimeoutException("复核超时");
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    /** 下载回退专用：锁定清单里的版本，不受「更新仓库里有更高残缺发行版」影响。 */
    private static UpdaterCore.Manifest fetchGithubManifestForVersion(String version) {
        try {
            String list = httpGet(GITHUB_API + "/releases?per_page=100");
            String url = UpdaterCore.findReleaseAssetUrlForVersion(
                    list, TAG_PREFIX, version, MANIFEST_NAME);
            if (url == null) return null;
            UpdaterCore.Manifest m = UpdaterCore.parseManifest(httpGet(url));
            return UpdaterCore.manifestMatchesTag(m.version, version) ? m : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 在 Gitee 发行版里按版本号找 APK 附件的当前地址（附件名带 v：r1provision-v<ver>.apk）。 */
    private static String resolveGiteeApkUrl(String version) {
        String name = UpdaterCore.apkAssetName(version);
        try {
            String api = giteeApi();
            String list = httpGet(api + "/releases?per_page=100&direction=desc");
            // 发行版列表通常已带 assets，先按精确版本找，省掉逐版本请求。
            String direct = UpdaterCore.findReleaseAssetUrlForVersion(list, TAG_PREFIX, version, name);
            if (direct != null) return direct;
            long[] ids = UpdaterCore.releaseIdsByVersionDesc(list, MAX_RELEASE_PROBES, TAG_PREFIX);
            for (long id : ids) {
                try {
                    JSONArray assets = UpdaterCore.assets(
                            httpGet(api + "/releases/" + id + "/attach_files?per_page=100"));
                    String url = UpdaterCore.findAssetUrl(assets, name);
                    if (url != null) return url;
                } catch (Exception ignored) {
                    // 单个发行版查询失败不影响继续找下一版
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String giteeApi() {
        return "https://gitee.com/api/v5/repos/" + GITEE_OWNER + "/" + GITEE_REPO;
    }

    private static final String GITHUB_API = "https://api.github.com/repos/" + GITHUB_REPO;

    // ---------- HTTP ----------

    private static String httpGet(String url) throws Exception {
        return httpGet(url, TIMEOUT_MS);
    }

    private static String httpGet(String url, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "r1provision-updater");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            } finally {
                in.close();
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    /** 下载到 .part，校验通过后才改名成正式文件；任何失败都不留半截包。 */
    private static File save(Context ctx, String url, String version, long size, String sha256)
            throws Exception {
        if (!UpdaterCore.isTrustedUrl(url)) throw new Exception("地址不可信");
        File dir = downloadDir(ctx);
        final File tmp = new File(dir, APK_PREFIX + version + ".apk.part");
        if (tmp.exists() && !tmp.delete()) throw new Exception("无法清理临时文件");

        boolean moved = false;
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            try {
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "r1provision-updater");
                int code = conn.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code);

                InputStream in = conn.getInputStream();
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                } finally {
                    out.close();
                    in.close();
                }
            } finally {
                conn.disconnect();
            }

            if (!UpdaterCore.verify(tmp, size, sha256)) throw new Exception("文件校验失败");
            if (!packageVersionMatches(ctx, tmp, version)) {
                throw new Exception("安装包版本不符（" + apkVersionName(ctx, tmp) + "）");
            }

            File target = new File(dir, APK_PREFIX + version + ".apk");
            if (target.exists() && !target.delete()) throw new Exception("无法替换旧安装包");
            if (!tmp.renameTo(target)) throw new Exception("无法保存安装包");
            moved = true;
            pruneDownloads(dir, target.getName());
            return target;
        } finally {
            if (!moved) tmp.delete();
        }
    }

    private static File downloadDir(Context ctx) {
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = ctx.getCacheDir();
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 只保留刚下好的这一版，其余旧包/半截包清掉，避免缓存越积越多。 */
    private static void pruneDownloads(File dir, String keepName) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.equals(keepName)) continue;
            if (n.startsWith(APK_PREFIX) && (n.endsWith(".apk") || n.endsWith(".apk.part"))) {
                f.delete();
            }
        }
    }

    private static String brief(Exception e) {
        String msg = e == null ? null : e.getMessage();
        return msg == null || msg.trim().isEmpty() ? "网络错误" : msg;
    }

    /** 读 APK 里的 versionName；读不到返回 null（老设备/异常时不做额外阻断）。 */
    private static String apkVersionName(Context ctx, File apk) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            return pi == null || pi.versionName == null ? null : pi.versionName;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean packageVersionMatches(Context ctx, File apk, String version) {
        String actual = apkVersionName(ctx, apk);
        return actual == null || UpdaterCore.compareVersion(actual, version) == 0;
    }
}
