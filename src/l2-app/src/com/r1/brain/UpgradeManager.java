package com.r1.brain;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * 音箱端 L2 在线自升级（语音触发）。
 *
 * <p>链路：Gitee 优先 / GitHub 降级读 latest-l2.json → 版本较新则流式下载 APK →
 * {@link DeviceOps#installApk} 经回环 ADB 静默安装（当前应用会自动重启）。
 * 播报走 {@link MainService#get()} 的 speak，异步线程里也能出声。
 *
 * <p>TLS：设备是 Android 5.1，GitHub 证书链可能不被信任；Gitee 走 Let's Encrypt，
 * {@link Tls} 已内置 ISRG X1，所以国内镜像优先更稳。
 */
public final class UpgradeManager {

    private static final String TAG = Brain.TAG;
    private static final String GITEE_OWNER = "huaxudong";
    private static final String GITEE_REPO = "phicomm-r1";
    private static final String GITHUB_REPO = "soldier-cv/phicomm-r1";

    private static volatile boolean running = false;

    private UpgradeManager() {
    }

    public static boolean isRunning() {
        return running;
    }

    /** 语音入口：后台检查并升级。立即返回，结果通过播报反馈。 */
    public static void trigger(final Context ctx) {
        if (running) {
            say("正在升级中，请稍候");
            return;
        }
        running = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String manifest = fetchManifest();
                    if (manifest == null) {
                        running = false;
                        say("检查更新失败，请检查网络");
                        return;
                    }
                    JSONObject o = new JSONObject(manifest);
                    String ver = o.optString("version", "");
                    String url = "";
                    JSONObject p = o.optJSONObject("platforms");
                    if (p != null) {
                        JSONObject a = p.optJSONObject("android");
                        if (a != null) url = a.optString("url", "");
                    }
                    int remote = versionCodeOf(ver);
                    int cur = currentVersionCode(ctx);
                    if (remote <= cur || remote <= 0) {
                        running = false;
                        say("当前已是最新版本");
                        return;
                    }
                    if (url.isEmpty() || !url.startsWith("https://")) {
                        running = false;
                        say("更新地址无效");
                        return;
                    }
                    say("发现新版本 " + ver + "，正在下载");
                    File apk = download(ctx, url);
                    say("下载完成，正在安装");
                    JSONObject r = DeviceOps.installApk(ctx, apk);
                    Log.i(TAG, "upgrade install result: " + r);
                    if (!r.optBoolean("success")) {
                        running = false;
                        // 这台设备 adbd 拒绝本机执行 pm install（create_subproc not support），
                        // 普通 App 也没有 INSTALL_PACKAGES；安装只能由电脑/一键安装包完成。
                        say("新版本已下载，请用一键安装包完成安装");
                    }
                    // 成功时 DeviceOps 会自重启 MainService，不再复位 running
                } catch (Throwable e) {
                    running = false;
                    Log.w(TAG, "upgrade failed: " + e);
                    say("升级失败");
                }
            }
        }, "r1-upgrade").start();
    }

    private static void say(String text) {
        Log.i(TAG, "upgrade: " + text);
        try {
            MainService ms = MainService.get();
            if (ms != null) ms.speak(text);
        } catch (Throwable ignored) {
        }
    }

    /** 清单获取：Gitee API → GitHub 静态，均读最新 Release 的 latest-l2.json。 */
    private static String fetchManifest() {
        try {
            String api = "https://gitee.com/api/v5/repos/" + GITEE_OWNER + "/" + GITEE_REPO + "/releases/latest";
            String json = httpGet(api, 64 * 1024);
            JSONObject o = new JSONObject(json);
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if ("latest-l2.json".equals(a.optString("name"))) {
                        String u = a.optString("browser_download_url");
                        if (u.startsWith("https://") && u.contains("gitee.com")) {
                            return httpGet(u, 64 * 1024);
                        }
                    }
                }
            }
        } catch (Throwable e) {
            Log.i(TAG, "gitee manifest failed: " + e);
        }
        try {
            return httpGet("https://github.com/" + GITHUB_REPO + "/releases/latest/download/latest-l2.json", 64 * 1024);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String httpGet(String url, int maxBytes) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            applyTls(conn);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) break;
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private static File download(Context ctx, String url) throws IOException {
        // SSL 握手在这台老设备上偶发超时（网络慢/证书链协商），重试 3 次。
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return downloadOnce(ctx, url);
            } catch (IOException e) {
                last = e;
                Log.w(TAG, "download attempt " + attempt + " failed: " + e);
                try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
            }
        }
        throw last != null ? last : new IOException("下载失败");
    }

    private static File downloadOnce(Context ctx, String url) throws IOException {
        // 必须落在 shell 可读的外部存储：pm install 经回环 ADB 以 shell 身份执行，
        // 读不到 app 私有 cache；/data/local/tmp 又是 shell 专属（0771）不可写。
        // 与 HttpServer OTA 用同一思路（getExternalFilesDir）。
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getCacheDir();
        if (!dir.exists()) dir.mkdirs();
        File apk = new File(dir, "upgrade.apk");
        if (apk.exists() && !apk.delete()) {
            throw new IOException("无法清理旧安装包");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            applyTls(conn);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(120000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("下载失败 HTTP " + code);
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
            if (apk.length() < 100 * 1024) {
                throw new IOException("安装包异常（" + apk.length() + " 字节）");
            }
            return apk;
        } finally {
            conn.disconnect();
        }
    }

    /** Android 5.1 对部分新证书链不信任，复用 Tls 的「系统根 + 额外根」工厂。 */
    private static void applyTls(HttpURLConnection conn) {
        if (conn instanceof HttpsURLConnection) {
            SSLSocketFactory sf = Tls.socketFactory();
            if (sf != null) {
                ((HttpsURLConnection) conn).setSSLSocketFactory(sf);
            }
        }
    }

    private static int currentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable e) {
            return 0;
        }
    }

    private static int versionCodeOf(String ver) {
        if (ver == null) return 0;
        String[] p = ver.replaceAll("^[vV]", "").split("\\.");
        int a = p.length > 0 ? parseInt(p[0]) : 0;
        int b = p.length > 1 ? parseInt(p[1]) : 0;
        int c = p.length > 2 ? parseInt(p[2]) : 0;
        return a * 10000 + b * 100 + c;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable e) {
            return 0;
        }
    }
}
