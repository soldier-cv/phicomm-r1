package com.r1.provision;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 移动端在线升级（参考 desk-alarm：Gitee 优先、GitHub 降级）。
 *
 * 说明：Android 端没有 Tauri 那种静默 updater，也拿不到系统权限静默安装；
 * 这里只做「检查 + 下载 APK + 交系统安装器」。签名一致性由正式 keystore 保证，
 * 换签名会导致已装用户 INSTALL_FAILED_UPDATE_INCOMPATIBLE。
 */
public final class Updater {

    // Gitee 仓库 / GitHub 仓库，二者都发布 latest.json
    private static final String GITEE_OWNER = "huaxudong";
    private static final String GITEE_REPO = "phicomm-r1";
    private static final String GITHUB_REPO = "soldier-cv/phicomm-r1";

    private static final int TIMEOUT_MS = 7000;

    public interface Callback {
        /** 有更新时回调；无更新时 latest=null 且 error=null；失败时 error 非空。 */
        void onResult(UpdateInfo info);
    }

    public static final class UpdateInfo {
        public boolean available;
        public String latestVersion;
        public String currentVersion;
        public String apkUrl;
        public String notes;
        public String error;
    }

    public static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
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
                    String manifest = fetchManifest();
                    if (manifest == null) {
                        info.error = "无法获取更新清单";
                        cb.onResult(info);
                        return;
                    }
                    JSONObject o = new JSONObject(manifest);
                    info.latestVersion = o.optString("version", "");
                    info.notes = o.optString("notes", "");
                    JSONObject platforms = o.optJSONObject("platforms");
                    if (platforms != null) {
                        JSONObject android = platforms.optJSONObject("android");
                        if (android != null) info.apkUrl = android.optString("url", "");
                    }
                    if (info.latestVersion.isEmpty()) {
                        info.error = "更新清单缺少版本号";
                    } else {
                        info.available = compareVersion(info.latestVersion, info.currentVersion) > 0
                                && info.apkUrl.startsWith("https://");
                    }
                } catch (Exception e) {
                    info.error = e.getMessage();
                }
                cb.onResult(info);
            }
        }).start();
    }

    /**
     * 下载 APK 到应用外部缓存目录，返回本地文件。调用方应在后台线程执行。
     * 下载完成后由 {@link #install} 拉起系统安装器。
     */
    public static File download(Context ctx, String apkUrl, String version) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(apkUrl).openConnection();
        try {
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("下载失败 HTTP " + code);

            File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = ctx.getCacheDir();
            if (!dir.exists()) dir.mkdirs();
            File apk = new File(dir, "r1provision-" + version + ".apk");

            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(apk);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            } finally {
                out.close();
                in.close();
            }
            if (apk.length() < 10000) throw new Exception("下载文件异常（" + apk.length() + " 字节）");
            return apk;
        } finally {
            conn.disconnect();
        }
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

    // ---------- latest.json 获取：Gitee API → GitHub 静态 ----------

    private static String fetchManifest() {
        // 1) Gitee：/releases/latest/download/latest.json 会 404，只能走 API 取最新 Release 的资产
        try {
            String api = "https://gitee.com/api/v5/repos/" + GITEE_OWNER + "/" + GITEE_REPO + "/releases/latest";
            String json = httpGet(api);
            JSONObject o = new JSONObject(json);
            org.json.JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if ("latest.json".equals(a.optString("name"))) {
                        String url = a.optString("browser_download_url");
                        if (isTrusted(url)) return httpGet(url);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // 2) GitHub：Release 的静态 latest.json
        try {
            String url = "https://github.com/" + GITHUB_REPO + "/releases/latest/download/latest.json";
            return httpGet(url);
        } catch (Exception e) {
            return null;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = conn.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    /** 下载地址硬闸门：必须是 https 且主机在受信域内。 */
    private static boolean isTrusted(String url) {
        if (url == null) return false;
        try {
            URL u = new URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String host = u.getHost().toLowerCase();
            return host.equals("gitee.com") || host.endsWith(".gitee.com")
                    || host.equals("github.com") || host.endsWith(".github.com")
                    || host.endsWith("githubusercontent.com");
        } catch (Exception e) {
            return false;
        }
    }

    static int compareVersion(String a, String b) {
        String[] pa = a.replaceAll("^[vV]", "").split("\\.");
        String[] pb = b.replaceAll("^[vV]", "").split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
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
}
