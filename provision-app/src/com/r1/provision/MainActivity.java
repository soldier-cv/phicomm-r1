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
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class MainActivity extends Activity implements View.OnClickListener {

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
    private TextView status;
    private BroadcastReceiver scanReceiver;
    private int selectedAp = -1;
    private int selectedWifi = -1;
    private String gateway;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        connectivity = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        apList = (ListView) findViewById(R.id.apList);
        wifiList = (ListView) findViewById(R.id.wifiList);
        edtPort = (EditText) findViewById(R.id.edtPort);
        edtPassword = (EditText) findViewById(R.id.edtPassword);
        status = (TextView) findViewById(R.id.status);

        apAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        wifiAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        apList.setAdapter(apAdapter);
        wifiList.setAdapter(wifiAdapter);

        apList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                selectedAp = pos;
                log("已选音箱热点: " + apResults.get(pos).SSID, true);
            }
        });
        wifiList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                selectedWifi = pos;
                log("已选 WiFi: " + wifiItems.get(pos).ssid, true);
            }
        });

        findViewById(R.id.btnScanAp).setOnClickListener(this);
        findViewById(R.id.btnConnectAp).setOnClickListener(this);
        findViewById(R.id.btnFetchWifi).setOnClickListener(this);
        findViewById(R.id.btnConfig).setOnClickListener(this);
        findViewById(R.id.btnQuit).setOnClickListener(this);

        requestPermissions();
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

    private void log(String msg, boolean ok) {
        int color = ok ? R.color.r1_success : R.color.r1_warn;
        status.setTextColor(getResources().getColor(color));
        status.setText(msg);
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
            case R.id.btnScanAp:
                scanAp();
                break;
            case R.id.btnConnectAp:
                connectSelectedAp();
                break;
            case R.id.btnFetchWifi:
                fetchWifiList();
                break;
            case R.id.btnConfig:
                submitConfig();
                break;
            case R.id.btnQuit:
                quitConfigMode();
                break;
            default:
                break;
        }
    }

    // ---------- 步骤 1：扫描并连接音箱热点 ----------

    private void scanAp() {
        try {
            if (!wifi.isWifiEnabled()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    log("请到系统设置打开 WiFi 后再扫描", false);
                    return;
                }
                wifi.setWifiEnabled(true);
            }
        } catch (SecurityException e) {
            log("无法打开 WiFi，请到系统设置手动开启", false);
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
                    log("扫描到 " + apResults.size() + " 个热点（★ 为疑似音箱）", true);
                }
            };
            registerReceiver(scanReceiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        }
        log("正在扫描热点…", true);
        wifi.startScan();
    }

    private void connectSelectedAp() {
        if (selectedAp < 0 || selectedAp >= apResults.size()) {
            log("请先在列表里选中音箱热点", false);
            return;
        }
        final String ssid = apResults.get(selectedAp).SSID;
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
                            log("已连接 " + ssid + "，网关 " + gateway, true);
                        }
                    });
                }

                public void onUnavailable() {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("连接热点失败：" + ssid, false);
                        }
                    });
                }
            });
            log("正在连接 " + ssid + "，请在系统弹窗中确认…", true);
        } else {
            WifiConfiguration cfg = new WifiConfiguration();
            cfg.SSID = "\"" + ssid + "\"";
            cfg.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            int id = wifi.addNetwork(cfg);
            wifi.disableNetwork(id);
            wifi.enableNetwork(id, true);
            log("正在连接 " + ssid + "…", true);
            new Handler().postDelayed(new Runnable() {
                public void run() {
                    gateway = intToIp(wifi.getDhcpInfo().gateway);
                    log("已连接 " + ssid + "，网关 " + gateway, true);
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

    // ---------- 步骤 2：读取音箱返回的 WiFi 列表 ----------

    private void fetchWifiList() {
        if (gateway == null) {
            log("请先连接音箱热点", false);
            return;
        }
        log("正在读取 WiFi 列表…", true);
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
                            for (WifiItem w : wifiItems) wifiAdapter.add("  " + w.ssid + "  [" + w.secure + "]");
                            wifiAdapter.notifyDataSetChanged();
                            log("读取到 " + wifiItems.size() + " 个 WiFi，请选择并输入密码", true);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("读取失败：" + e.getMessage(), false);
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
            if (arr == null) throw new Exception("无法识别的列表格式: " + t);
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
                // 字段类型不符合预期时跳过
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

    // ---------- 步骤 3：提交配网 ----------

    private void submitConfig() {
        if (selectedWifi < 0 || selectedWifi >= wifiItems.size()) {
            log("请先选择要连接的 WiFi", false);
            return;
        }
        if (gateway == null) {
            log("请先连接音箱热点", false);
            return;
        }
        final WifiItem item = wifiItems.get(selectedWifi);
        final String password = edtPassword.getText().toString();
        final String secure = item.secure;
        log("正在提交配网：" + item.ssid, true);

        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject j = new JSONObject();
                    j.put("ssid", item.ssid);
                    j.put("password", password);
                    j.put("secure", secure);
                    j.put("pwd", "");
                    j.put("pwd_v2", "");
                    j.put("mac", "");
                    final String resp = client().postJson("/api/configwifi", j.toString());
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("配网已提交，音箱正在连接 " + item.ssid + "：" + resp, true);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("配网失败：" + e.getMessage(), false);
                        }
                    });
                }
            }
        }).start();
    }

    private void quitConfigMode() {
        if (gateway == null) {
            log("未连接音箱热点", false);
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String r = client().get("/api/quit");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("已退出配网模式：" + r, true);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            log("退出失败：" + e.getMessage(), false);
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
