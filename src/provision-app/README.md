# R1 配网助手

给全新/未配置的斐讯 R1 音箱配 WiFi 的独立安卓手机 App。复刻原厂 `netctl` 的本地配网协议，不依赖斐讯云，新音箱零改动。

## 构建

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\provision-app\build.ps1
```

产物：`src/provision-app/build/r1provision.apk`，并自动同步到 `一键安装包/apps/r1provision.apk`。

依赖本机 Android SDK（`LOCALAPPDATA\Android\Sdk`，build-tools 36.0.0 + android-36 platform），无需 Gradle。

## 使用

1. 音箱长按配网键 3 秒，进入配网模式（5 分钟超时）。
2. 手机打开 App，点「扫描热点」；`★` 标记的是疑似音箱热点（SSID 含 phicomm）。
3. 选中热点，点「连接选中热点」。Android 10+ 会弹系统确认框，需点确认。
4. 点「读取列表」获取音箱扫到的 WiFi；端口默认 `8989`（原厂 i-Jetty 默认值），如固件改过可手动改。
5. 选中目标 WiFi，输入密码，点「发送配网」。
6. 完成后可点「退出配网模式」。

> 密码以明文 `password` 字段提交——原厂 `WifiHelper$3` 在 `pwd`/`pwd_v2` 为空时直接使用明文，无需复刻 AES 加密。

## 协议与逆向依据

见 `src/docs/26-provision-app.md`。

## v2 待办

BLE 通道（Service `8235a8e8-c6cb-48ea-bae2-3d2431384478`，写 `ea8229fd-92ed-49aa-8c9c-1aca5c989d73` 送同样 JSON），UUID 与字段已记录在设计中。
