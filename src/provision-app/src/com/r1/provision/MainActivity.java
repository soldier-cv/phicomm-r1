package com.r1.provision;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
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
    private Button btnUpgrade;
    private ProgressBar scanProgress, resultProgress;

    // 待安装的更新（设置页下载完成后保持）
    private File pendingApk;
    private boolean updateBusy;

    private BroadcastReceiver scanReceiver;
    private int selectedAp = -1;
    private int selectedWifi = -1;
    private String gateway;

    // 已请求过系统连接框的热点 SSID（每个 SSID 只请求一次，避免反复弹窗）
    private final List<String> requestedSsids = new ArrayList<>();
    // 当前是否有一个进行中的连接请求
    private boolean connecting = false;
    // 热点连接结果回调（用于取消上一次 requestNetwork）
    private ConnectivityManager.NetworkCallback apCallback;
    // 我们自己加进去的音箱热点配置，配网完成后要删掉，避免手机以后自动回连
    private int apNetId = -1;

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
                if (pos < 0 || pos >= apResults.size()) return;
                // 手动点击 = 明确要求重试，清掉「已请求过」记录
                requestedSsids.remove(apResults.get(pos).SSID);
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
                R.id.btnResultDone, R.id.btnSettingsBack, R.id.btnCheckUpdate, R.id.btnUpgrade
        };
        for (int id : ids) findViewById(id).setOnClickListener(this);

        tvVersion = (TextView) findViewById(R.id.tvVersion);
        btnUpgrade = (Button) findViewById(R.id.btnUpgrade);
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
            case R.id.btnUpgrade:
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

                    // 自动选中第一个疑似音箱热点；只自动连一次，避免扫描广播反复弹系统框
                    for (int k = 0; k < apResults.size(); k++) {
                        String ssid = apResults.get(k).SSID;
                        if (!ssid.toLowerCase().contains("phicomm")) continue;
                        if (gateway != null && !gateway.isEmpty()) return; // 已连上就不再打扰
                        if (connecting) return;
                        selectedAp = k;
                        if (requestedSsids.contains(ssid)) {
                            scanStatus.setText("已找到音箱热点：" + ssid + "，请点列表中该热点重试连接");
                            scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                            return;
                        }
                        requestedSsids.add(ssid);
                        scanStatus.setText("已找到音箱热点：" + ssid + "，正在连接…");
                        scanStatus.setTextColor(getResources().getColor(R.color.r1_primary));
                        connectAp(k);
                        return;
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
        selectedAp = pos;
        connecting = true;
        gateway = null;

        // 1) 首选：targetSdk < Q 时 WifiManager.addNetwork() 仍可用且不弹任何系统框。
        //    AOSP WifiServiceImpl#addOrUpdateNetwork 里是 isTargetSdkLessThanQOrPrivileged()
        //    才放行，本 App targetSdk=28，所以这条路在 Android 10+ 依然有效。
        //
        //    注意：系统里已有同名配置时 addNetwork 会返回 -1，所以先复用已有配置，
        //    否则用户之前配网留下的记录会让每次连接都退回弹窗路径。
        forgetStaleConfig(ssid);
        int netId = findExistingConfig(ssid);
        if (netId < 0) {
            WifiConfiguration cfg = new WifiConfiguration();
            cfg.SSID = "\"" + ssid + "\"";
            cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            cfg.priority = 100000; // 高优先级，压过手机已存的同名/邻近网络
            try {
                netId = wifi.addNetwork(cfg);
            } catch (SecurityException ignored) {
            }
        }
        if (netId >= 0) {
            apNetId = netId;
            wifi.enableNetwork(netId, true);
            wifi.reconnect();
            scanStatus.setText("正在连接 " + ssid + "…");
            scanStatus.setTextColor(getResources().getColor(R.color.r1_primary));
            scanProgress.setVisibility(View.VISIBLE);
            pollApConnected(ssid, 0);
            return;
        }

        // 2) 兜底：addNetwork 被拒（部分 OEM 改过策略）才走系统连接框。
        //    这条路径每个 SSID 只走一次，绝不因扫描广播重复弹窗。
        if (Build.VERSION.SDK_INT >= 29) {
            requestApViaSpecifier(ssid);
        } else {
            connecting = false;
            scanStatus.setText("连接失败，请在系统设置中手动连接 " + ssid);
            scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
            scanProgress.setVisibility(View.GONE);
        }
    }

    /**
     * 清掉手机里同名、且已被系统永久禁用的旧热点配置。
     * 上次反复弹系统连接框会在系统里留下「不可上网已保存 + NETWORK_SELECTION_PERMANENTLY_DISABLED」
     * 的死配置，不清掉的话新连接会一直命中它。只删 DISABLED 的，不动用户正常保存的网络。
     */
    private void forgetStaleConfig(String ssid) {
        try {
            List<WifiConfiguration> configured = wifi.getConfiguredNetworks();
            if (configured == null) return;
            String quoted = "\"" + ssid + "\"";
            for (WifiConfiguration c : configured) {
                if (c == null || c.SSID == null) continue;
                if (!quoted.equals(c.SSID)) continue;
                if (c.status == WifiConfiguration.Status.DISABLED) {
                    wifi.removeNetwork(c.networkId);
                }
            }
        } catch (Exception ignored) {
            // 个别机型不给读配置表，静默跳过
        }
    }

    /** 在已保存配置里找同名的，找到就复用（避免 addNetwork 因重复返回 -1）。 */
    private int findExistingConfig(String ssid) {
        try {
            List<WifiConfiguration> configured = wifi.getConfiguredNetworks();
            if (configured == null) return -1;
            String quoted = "\"" + ssid + "\"";
            for (WifiConfiguration c : configured) {
                if (c == null || c.SSID == null) continue;
                if (quoted.equals(c.SSID) && c.status != WifiConfiguration.Status.DISABLED) {
                    return c.networkId;
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /** 轮询确认热点是否真的连上（addNetwork 路径没有回调）。 */
    private void pollApConnected(final String ssid, final int attempt) {
        new Handler().postDelayed(new Runnable() {
            public void run() {
                if (!connecting) return;
                String cur = currentSsid();
                if (cur != null && cur.equals(ssid)) {
                    onApConnected(ssid, gatewayFromDhcp());
                    return;
                }
                if (attempt >= 15) { // ~7.5s 还没连上
                    connecting = false;
                    scanProgress.setVisibility(View.GONE);
                    scanStatus.setText("连接 " + ssid + " 超时，请点列表中该热点重试");
                    scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
                    return;
                }
                pollApConnected(ssid, attempt + 1);
            }
        }, 500);
    }

    /** 兜底路径：系统连接框。只在 addNetwork 失败时调用。 */
    private void requestApViaSpecifier(final String ssid) {
        WifiNetworkSpecifier spec = new WifiNetworkSpecifier.Builder().setSsid(ssid).build();
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .setNetworkSpecifier(spec)
                .build();
        releaseApCallback();
        apCallback = new ConnectivityManager.NetworkCallback() {
            public void onAvailable(final Network network) {
                connectivity.bindProcessToNetwork(network);
                runOnUiThread(new Runnable() {
                    public void run() {
                        onApConnected(ssid, gatewayOf(network));
                    }
                });
            }

            public void onUnavailable() {
                runOnUiThread(new Runnable() {
                    public void run() {
                        onApRequestEnded("连接失败，请到系统设置手动连接 " + ssid);
                    }
                });
            }
        };
        connectivity.requestNetwork(req, apCallback);
        scanStatus.setText("正在连接 " + ssid + "，请在系统弹窗中点「连接」");
        scanStatus.setTextColor(getResources().getColor(R.color.r1_primary));
    }

    /** 一次连接请求结束但没连上：清理状态并给出提示。 */
    private void onApRequestEnded(String message) {
        connecting = false;
        scanProgress.setVisibility(View.GONE);
        scanStatus.setText(message);
        scanStatus.setTextColor(getResources().getColor(R.color.r1_warn));
    }

    private void onApConnected(String ssid, String gw) {
        connecting = false;
        gateway = gw;
        scanProgress.setVisibility(View.GONE);
        scanStatus.setText("已连接 " + ssid + "，可以下一步了");
        scanStatus.setTextColor(getResources().getColor(R.color.r1_success));
    }

    private void releaseApCallback() {
        if (apCallback != null) {
            try {
                connectivity.unregisterNetworkCallback(apCallback);
            } catch (Exception ignored) {
            }
            apCallback = null;
        }
    }

    private String currentSsid() {
        try {
            WifiInfo info = wifi.getConnectionInfo();
            if (info == null || info.getSSID() == null) return null;
            String s = info.getSSID();
            return s.startsWith("\"") && s.endsWith("\"") && s.length() > 1
                    ? s.substring(1, s.length() - 1) : s;
        } catch (Exception e) {
            return null;
        }
    }

    private String gatewayFromDhcp() {
        try {
            return intToIp(wifi.getDhcpInfo().gateway);
        } catch (Exception e) {
            return null;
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
        return gatewayFromDhcp();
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
                        showUpgradeEntry(info.latestVersion);
                    }
                });
            }
        });
    }

    private void checkUpdateManual() {
        if (updateBusy) return;
        updateBusy = true;
        tvVersion.setText("正在检查更新…");
        tvVersion.setTextColor(getResources().getColor(R.color.r1_fg_muted));
        Updater.check(this, new Updater.Callback() {
            public void onResult(final Updater.UpdateInfo info) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (info.error != null) {
                            updateBusy = false;
                            tvVersion.setText("检查失败：" + info.error);
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                            return;
                        }
                        if (!info.available) {
                            // 已是最新：昨天下载的旧包不再复用
                            updateBusy = false;
                            pendingApk = null;
                            tvVersion.setText("已是最新版本 v" + info.currentVersion);
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_success));
                            return;
                        }
                        // 只有「版本号对得上 + 校验通过」的本地包才直接安装。
                        // 否则（比如昨天下的旧版本、或文件被截断）一律重新下载。
                        if (Updater.verifyDownloaded(MainActivity.this, pendingApk, info)) {
                            installDownloaded(pendingApk, info.latestVersion);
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
                                updateBusy = false;
                                pendingApk = null;
                                tvVersion.setText("下载的文件未通过校验，请稍后重试");
                                tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                                return;
                            }
                            pendingApk = apk;
                            installDownloaded(apk, info.latestVersion);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            updateBusy = false;
                            tvVersion.setText("下载失败：" + e.getMessage());
                            tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
                        }
                    });
                }
            }
        }).start();
    }

    private void showUpgradeEntry(String version) {
        tvVersion.setText("版本 " + Updater.currentVersion(this) + "（发现新版 v" + version + "）");
        tvVersion.setTextColor(getResources().getColor(R.color.r1_primary));
        if (btnUpgrade != null) {
            btnUpgrade.setText("发现新版 v" + version + "，立即升级");
            btnUpgrade.setVisibility(View.VISIBLE);
        }
    }

    private void installDownloaded(File apk, String version) {
        try {
            updateBusy = false;
            tvVersion.setText("正在打开 v" + version + " 安装器…");
            tvVersion.setTextColor(getResources().getColor(R.color.r1_primary));
            Updater.install(MainActivity.this, apk);
        } catch (final Exception e) {
            updateBusy = false;
            tvVersion.setText("无法打开安装器：" + e.getMessage());
            tvVersion.setTextColor(getResources().getColor(R.color.r1_warn));
        }
    }

    @Override
    protected void onDestroy() {
        if (scanReceiver != null) {
            unregisterReceiver(scanReceiver);
            scanReceiver = null;
        }
        releaseApCallback();
        // 配网结束就断开音箱热点并删掉临时配置，否则手机以后会自动回连这个不能上网的热点
        try {
            if (apNetId >= 0) {
                wifi.removeNetwork(apNetId);
                apNetId = -1;
            }
            wifi.reconnect();
        } catch (Exception ignored) {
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
