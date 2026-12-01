package com.r1.provision;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.ViewFlipper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 向导式配网：一屏只做一件事，做完自动推进。
 * 屏序：0 欢迎 | 1 按键引导 | 2 扫描连接热点 | 3 选 WiFi+密码 | 4 进度/结果 | 5 高级设置
 */
public class MainActivity extends Activity implements View.OnClickListener {

    // 屏幕索引
    private static final int S_WELCOME = 0, S_GUIDE = 1, S_SCAN = 2,
            S_WIFI = 3, S_RESULT = 4, S_SETTINGS = 5;

    private ViewFlipper flipper;
    private WifiManager wifi;
    private ConnectivityManager connectivity;

    private ListView apList;
    private ListView wifiList;
    private ArrayAdapter<String> apAdapter;
    private ArrayAdapter<String> wifiAdapter;
    private final List<ScanResult> apResults = new ArrayList<>();
    private final List<WifiItem> wifiItems = new ArrayList<>();

    private EditText edtPort;
    private EditText edtPassword;
    private TextView scanStatus, resultTitle, resultDetail, tvVersion;
    private ProgressBar scanProgress, resultProgress;

    // 待安装的更新（设置页下载完成后保持）
    private File pendingApk;

    private BroadcastReceiver scanReceiver;
    private int selectedAp = -1;
    private int selectedWifi = -1;
    private String gateway;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        flipper = (ViewFlipper) findViewById(R.id.flipper);
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        connectivity = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        apList = (ListView) findViewById(R.id.apList);
        wifiList = (ListView) findViewById(R.id.wifiList);
        edtPort = (EditText) findViewById(R.id.edtPort);
        edtPassword = (EditText) findViewById(R.id.edtPassword);
        scanStatus = (TextView) findViewById(R.id.scanStatus);
        resultTitle = (TextView) findViewById(R.id.resultTitle);
        resultDetail = (TextView) findViewById(R.id.resultDetail);
        scanProgress = (ProgressBar) findViewById(R.id.scanProgress);
        resultProgress = (ProgressBar) findViewById(R.id.resultProgress);

        apAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        wifiAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        apList.setAdapter(apAdapter);
        wifiList.setAdapter(wifiAdapter);

        apList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                selectedAp = pos;
                connectAp(pos);
            }
        });
        wifiList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                selectedWifi = pos;
                for (int i = 0; i < wifiItems.size(); i++) {
                    TextView tv = (TextView) wifiList.getChildAt(i);
                    if (tv != null) tv.setTextColor(getResources().getColor(
                            i == pos ? R.color.r1_primary : R.color.r1_fg));
                }
            }
        });

        int[] ids = {
                R.id.btnStart, R.id.btnSettings, R.id.btnGuideNext, R.id.btnGuideBack,
                R.id.btnScanRetry, R.id.btnScanNext, R.id.btnConfig, R.id.btnWifiBack,
                R.id.btnResultDone, R.id.btnSettingsBack, R.id.btnCheckUpdate
        };
        for (int id : ids) findViewById(id).setOnClickListener(this);

        tvVersion = (TextView) findViewById(R.id.tvVersion);
        tvVersion.setText("版本 " + Updater.currentVersion(this));

        requestPermissions();
        // 启动时静默检查一次更新（不打扰：只在有新版本时提示）
        new Handler().postDelayed(new Runnable() {
            public void run() {
                silentCheckUpdate();
            }
        }, 1500);
    }

    private void requestPermissions() {
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, 100);
        }
    }

    private void show(int screen) {
        flipper.setDisplayedChild(screen);
    }

    private int port() {
        try {
            int p = Integer.parseInt(edtPort.getText().toString().trim());
            return p > 0 && p < 65536 ? p : 8989;
        } catch (Exception e) {
            return 8989;
        }
    }

    private ApiClient client() {
        return new ApiClient(gateway == null ? "192.168.1.1" : gateway, port());
    }

    public void onClick(View v) {
        switch (v.getId()) {
            case R.id.btnStart:
                show(S_GUIDE);
                break;
            case R.id.btnSettings:
                show(S_SETTINGS);
                break;
            case R.id.btnGuideNext:
                show(S_SCAN);
                scanAp();
                break;
            case R.id.btnGuideBack:
                show(S_WELCOME);
                break;
            case R.id.btnScanRetry:
                scanAp();
                break;
            case R.id.btnScanNext:
                if (gateway == null) {
                    scanStatus.setText("请先选中并连接音箱热点");
                    scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                } else {
                    show(S_WIFI);
                    fetchWifiList();
                }
                break;
            case R.id.btnConfig:
                submitConfig();
                break;
            case R.id.btnWifiBack:
                show(S_SCAN);
                break;
            case R.id.btnResultDone:
                show(S_WELCOME);
                break;
            case R.id.btnSettingsBack:
                show(S_WELCOME);
                break;
            case R.id.btnCheckUpdate:
                checkUpdateManual();
                break;
            default:
                break;
        }
    }

    // ---------- 扫描并连接音箱热点 ----------

    private void scanAp() {
        try {
            if (!wifi.isWifiEnabled()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    scanStatus.setText("请先到系统设置打开 WiFi");
                    scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                    return;
                }
                wifi.setWifiEnabled(true);
            }
        } catch (SecurityException e) {
            scanStatus.setText("无法打开 WiFi，请到系统设置手动开启");
            scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
            return;
        }

        if (scanReceiver == null) {
            scanReceiver = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    List<ScanResult> all = wifi.getScanResults();
                    apResults.clear();
                    if (all != null) {
                        for (ScanResult r : all) {
                            if (r.SSID != null && !r.SSID.isEmpty()) apResults.add(r);
                        }
                    }
                    Collections.sort(apResults, new Comparator<ScanResult>() {
                        public int compare(ScanResult a, ScanResult b) {
                            boolean pa = a.SSID.toLowerCase().contains("phicomm");
                            boolean pb = b.SSID.toLowerCase().contains("phicomm");
                            if (pa != pb) return pa ? -1 : 1;
                            return b.level - a.level;
                        }
                    });
                    apAdapter.clear();
                    for (ScanResult r : apResults) {
                        apAdapter.add((r.SSID.toLowerCase().contains("phicomm") ? "★ " : "  ") + r.SSID);
                    }
                    apAdapter.notifyDataSetChanged();
                    scanProgress.setVisibility(View.GONE);

                    // 自动选中第一个疑似音箱热点
                    for (int k = 0; k < apResults.size(); k++) {
                        if (apResults.get(k).SSID.toLowerCase().contains("phicomm")) {
                            selectedAp = k;
                            scanStatus.setText("已找到音箱热点：" + apResults.get(k).SSID + "，正在连接…");
                            scanStatus.setTextColor(getResources().getColor(R.color.r1_primary));
                            connectAp(k);
                            return;
                        }
                    }
                    scanStatus.setText("未发现 phicomm 热点，请确认音箱已进入配网模式");
                    scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                }
            };
            registerReceiver(scanReceiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        }
        scanStatus.setText("正在搜索音箱热点…");
        scanStatus.setTextColor(getResources().getColor(R.color.r1_fg_muted));
        scanProgress.setVisibility(View.VISIBLE);
        wifi.startScan();
    }

    private void connectAp(int pos) {
        if (pos < 0 || pos >= apResults.size()) return;
        final String ssid = apResults.get(pos).SSID;
        if (Build.VERSION.SDK_INT >= 29) {
            WifiNetworkSpecifier spec = new WifiNetworkSpecifier.Builder().setSsid(ssid).build();
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .setNetworkSpecifier(spec)
                    .build();
            connectivity.requestNetwork(req, new ConnectivityManager.NetworkCallback() {
                public void onAvailable(Network network) {
                    connectivity.bindProcessToNetwork(network);
                    gateway = gatewayOf(network);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            scanStatus.setText("已连接 " + ssid + "，可以下一步了");
                            scanStatus.setTextColor(getResources().getColor(R.color.r1_success));
                            scanProgress.setVisibility(View.GONE);
                        }
                    });
                }

                public void onUnavailable() {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            scanStatus.setText("连接失败，请在系统弹窗中确认或重试");
                            scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                        }
                    });
                }
            });
            scanStatus.setText("正在连接 " + ssid + "，请在弹窗中确认…");
            scanStatus.setTextColor(getResources().getColor(R.color.r1_primary));
        } else {
            WifiConfiguration cfg = new WifiConfiguration();
            cfg.SSID = "\"" + ssid + "\"";
            cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            int id = wifi.addNetwork(cfg);
            wifi.disableNetwork(id);
            wifi.enableNetwork(id, true);
            new Handler().postDelayed(new Runnable() {
                public void run() {
                    gateway = intToIp(wifi.getDhcpInfo().gateway);
                    scanStatus.setText("已连接 " + ssid + "，可以下一步了");
                    scanStatus.setTextColor(getResources().getColor(R.color.r1_success));
                    scanProgress.setVisibility(View.GONE);
                }
            }, 2000);
        }
    }

    private String gatewayOf(Network network) {
        LinkProperties lp = connectivity.getLinkProperties(network);
        if (lp != null) {
            for (RouteInfo r : lp.getRoutes()) {
                InetAddress gw = r.getGateway();
                if (gw == null) continue;
                if (r.getDestination().getPrefixLength() == 0) return gw.getHostAddress();
            }
        }
        return intToIp(wifi.getDhcpInfo().gateway);
    }

    private static String intToIp(int v) {
        return (v & 0xff) + "." + ((v >> 8) & 0xff) + "." + ((v >> 16) & 0xff) + "." + ((v >> 24) & 0xff);
    }

    // ---------- 读取音箱返回的 WiFi 列表 ----------

    private void fetchWifiList() {
        if (gateway == null) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    String body;
                    try {
                        body = client().get("/api/wifilist");
                    } catch (Exception e) {
                        body = client().get("/api/getwifilist");
                    }
                    final List<WifiItem> parsed = parseWifiList(body);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            wifiItems.clear();
                            wifiItems.addAll(parsed);
                            wifiAdapter.clear();
                            for (WifiItem w : wifiItems) {
                                wifiAdapter.add("  " + w.ssid + "  [" + w.secure + "]");
                            }
                            wifiAdapter.notifyDataSetChanged();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            resultTitle.setText("读取 WiFi 列表失败");
                            resultDetail.setText(e.getMessage());
                            show(S_RESULT);
                        }
                    });
                }
            }
        }).start();
    }

    private List<WifiItem> parseWifiList(String body) throws Exception {
        List<WifiItem> out = new ArrayList<>();
        JSONArray arr;
        String t = body == null ? "" : body.trim();
        if (t.startsWith("[")) {
            arr = new JSONArray(t);
        } else {
            JSONObject o = new JSONObject(t);
            arr = null;
            String[] keys = {"list", "data", "wifiList", "wifilist", "result", "items", "wifiListInfo"};
            for (String k : keys) {
                if (o.has(k) && o.get(k) instanceof JSONArray) {
                    arr = o.getJSONArray(k);
                    break;
                }
            }
            if (arr == null) throw new Exception("无法识别的列表格式");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject x = arr.getJSONObject(i);
            String ssid = first(x, "ssid", "SSID", "ssidStr", "name", "ssidName");
            String secure = first(x, "secure", "security", "encryption", "type", "authType");
            if (ssid == null || ssid.isEmpty()) continue;
            out.add(new WifiItem(ssid, normalizeSecure(secure)));
        }
        return out;
    }

    private static String first(JSONObject o, String... keys) {
        for (String k : keys) {
            try {
                if (o.has(k) && !o.isNull(k)) return String.valueOf(o.get(k));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String normalizeSecure(String s) {
        if (s == null || s.isEmpty()) return "WPA";
        String u = s.toUpperCase();
        if (u.contains("WEP")) return "WEP";
        if (u.contains("WPA")) return "WPA";
        return "INSECURE";
    }

    // ---------- 提交配网 ----------

    private void submitConfig() {
        if (selectedWifi < 0 || selectedWifi >= wifiItems.size()) {
            resultTitle.setText("请先选择一个 WiFi");
            resultDetail.setText("点击列表中的 WiFi 名称即可选中");
            show(S_RESULT);
            return;
        }
        if (gateway == null) {
            resultTitle.setText("尚未连接音箱");
            resultDetail.setText("请返回上一步重新连接音箱热点");
            show(S_RESULT);
            return;
        }

        final WifiItem item = wifiItems.get(selectedWifi);
        final String password = edtPassword.getText().toString();

        show(S_RESULT);
        resultTitle.setText("正在配置音箱…");
        resultDetail.setText("正在把 " + item.ssid + " 的密码发送给音箱");
        resultTitle.setTextColor(getResources().getColor(R.color.r1_primary));
        resultProgress.setVisibility(View.VISIBLE);

        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject j = new JSONObject();
                    j.put("ssid", item.ssid);
                    j.put("password", password);
                    j.put("secure", item.secure);
                    j.put("pwd", "");
                    j.put("pwd_v2", "");
                    j.put("mac", "");
                    client().postJson("/api/configwifi", j.toString());
                    try {
                        client().get("/api/quit");
                    } catch (Exception ignored) {
                    }
                    runOnUiThread(new Runnable() {
                        public void run() {
                            resultProgress.setVisibility(View.GONE);
                            resultTitle.setText("配网成功");
                            resultTitle.setTextColor(getResources().getColor(R.color.r1_success));
                            resultDetail.setText("音箱正在连接 " + item.ssid + "\n请等待语音提示后即可正常说话");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            resultProgress.setVisibility(View.GONE);
                            resultTitle.setText("配网失败");
                            resultTitle.setTextColor(getResources().getColor(R.color.r1_danger));
                            resultDetail.setText(e.getMessage() + "\n请确认密码正确并重试");
                        }
                    });
                }
            }
        }).start();
    }

    // ---------- 在线更新 ----------

    private void silentCheckUpdate() {
        Updater.check(this, new Updater.Callback() {
            public void onResult(final Updater.UpdateInfo info) {
                if (!info.available) return; // 静默：无更新/失败都不打扰
                runOnUiThread(new Runnable() {
                    public void run() {
                        tvVersion.setText("版本 " + info.currentVersion + "（发现新版 v" + info.latestVersion + "）");
                        tvVersion.setTextColor(getResources().getColor(R.color.r1_primary));
                    }
                });
            }
        });
    }

    private void checkUpdateManual() {
        tvVersion.setText("正在检查更新…");
        tvVersion.setTextColor(getResources().getColor(R.color.r1_fg_muted));
        Updater.check(this, new Updater.Callback() {
            public void onResult(final Updater.UpdateInfo info) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (info.error != null) {
                            tvVersion.setText("检查失败：" + info.error);
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                            return;
                        }
                        if (!info.available) {
                            // 已是最新：昨天下载的旧包不再复用
                            pendingApk = null;
                            tvVersion.setText("已是最新版本 v" + info.currentVersion);
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_success));
                            return;
                        }
                        // 只有「版本号对得上 + 校验通过」的本地包才直接安装。
                        // 否则（比如昨天下的旧版本、或文件被截断）一律重新下载。
                        if (Updater.verifyDownloaded(MainActivity.this, pendingApk, info)) {
                            Updater.install(MainActivity.this, pendingApk);
                            return;
                        }
                        pendingApk = null;
                        startDownload(info);
                    }
                });
            }
        });
    }

    private void startDownload(final Updater.UpdateInfo info) {
        tvVersion.setText("正在下载 v" + info.latestVersion + "…");
        tvVersion.setTextColor(getResources().getColor(R.color.r1_primary));
        new Thread(new Runnable() {
            public void run() {
                try {
                    final File apk = Updater.download(MainActivity.this, info);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (!Updater.verifyDownloaded(MainActivity.this, apk, info)) {
                                pendingApk = null;
                                tvVersion.setText("下载的文件未通过校验，请稍后重试");
                                tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                                return;
                            }
                            pendingApk = apk;
                            tvVersion.setText("已下载 v" + info.latestVersion + "，点击「检查更新」安装");
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_success));
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            tvVersion.setText("下载失败：" + e.getMessage());
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                        }
                    });
                }
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        if (scanReceiver != null) {
            unregisterReceiver(scanReceiver);
            scanReceiver = null;
        }
        super.onDestroy();
    }

    private static final class WifiItem {
        final String ssid;
        final String secure;

        WifiItem(String ssid, String secure) {
            this.ssid = ssid;
            this.secure = secure;
        }
    }
}
