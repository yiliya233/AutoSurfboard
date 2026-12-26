# AutoSurfboard

一个轻量的 **LSPosed 模块**：打开指定应用时自动拉起 [Surfboard](https://github.com/getsurfboard/surfboard)，并在 VPN 就绪前拦截请求防止地区/IP 泄露；退出目标应用后自动关闭 Surfboard。

## 核心特性

- **按需自动启停**：无需全天常驻梯子。目标应用进入前台时触发 `surfboard:///start`，所有受管应用退到后台超过设定延迟后自动触发 `surfboard:///stop`。
- **Root 可靠关闭**：默认通过 `su -c "am start --user 0 -a android.intent.action.VIEW -d 'surfboard:///stop'"` 执行关闭，绕过 Android 10+ / HyperOS 后台弹出界面限制（失败时自动回退普通方式）。
- **双层防地区 / IP 泄露**：
  1. **Java 层网络闸门（VpnGate）**：Hook `InetAddress.getAllByName` 与 `Socket.connect`，非主线程请求会等待 `TRANSPORT_VPN` 就绪并稳定 `150ms` 后再放行，超时默认拒绝直连（严格防泄露）。
  2. **Root `iptables` / `ip6tables` 内核级防泄露（Kill-Switch）**：为受保护应用 UID 创建独立链 `AUTOSURF_KS`，仅放行 `lo` 与 `tun+`，彻底拦截 Cronet / QUIC / WebView / Flutter / 后台偷跑的直连流量，支持开机自动恢复。
- **自动同步 LSPosed 作用域**：通过 Root 只读解析 `/data/adb/lspd/config/modules_config.db`（动态探测表结构，兼容 LSPosed 1.x / 2.x），自动将作用域内全部应用默认勾选进 Kill-Switch，同时支持在独立管理页面按需排除（会记住排除项）。
- **跨包交接兼容**：针对 Gemini（`com.google.android.apps.bard`）→ Google App（`com.google.android.googlequicksearchbox`）这类启动壳交接与后台静默唤醒做了处理，防止误开或卡住不关。
- **现代原生界面**：浅色 / 深色自动适配、透明状态栏与导航栏避让、开关与输入框即时自动保存、一键无限制省电与 HyperOS 自启动设置直达。

## 环境要求

- Android 8.0+（`minSdk 26`，`targetSdk 35`）
- Root（Magisk / KernelSU / APatch）
- LSPosed（支持 1.x / 2.x，建议 API 93+）
- Surfboard（需支持 `surfboard:///start` 与 `surfboard:///stop` URL Scheme）

## 安装与配置

1. 从 [Releases](https://github.com/yiliya233/AutoSurfboard/releases) 下载并安装 APK。
2. 在 **LSPosed 管理器** 中启用 **AutoSurfboard**，在作用域中**仅勾选需要自动走梯子的目标应用**（不要勾选 Surfboard 和系统框架）。
   - **提示**：使用 **Gemini** 时，需同时勾选 **Gemini** 和 **Google**（实际界面与联网运行在 Google App 中）。
3. 在 **Surfboard** 中提前选好目标地区节点，建议开启「分应用代理」并同步勾选对应目标应用。
4. 打开 **AutoSurfboard**：
   - 授予 **Root 权限**（点击首页「Root 权限」卡片可检测/申请）。
   - 在「后台保活权限」卡片点击 **「无限制省电」** 与 **「自启动设置」**，确保 HyperOS / 定制系统不会拦截退出广播（默认使用 Root 关闭方式时**不需要**悬浮窗权限）。
   - 按需开启 **「内核级防泄露（Root iptables）」**（会自动同步 LSPosed 作用域，可在「管理保护应用」中搜索、单独排除或增减）。
5. 强杀并重启一次目标应用即可生效。

## 注意事项

- 开启「内核级防泄露（Kill-Switch）」后，受保护应用在 Surfboard 关闭期间会处于完全断网状态（防止后台偷跑泄露）；正常打开该应用时会自动拉起 Surfboard 恢复联网。
- 卸载模块前建议先关闭「内核级防泄露」开关以清理 `iptables` 规则（重启设备也会自动清空）。
- 如发现某个目标应用切回桌面后没有自动关闭，可查看首页「最近关闭」记录与 LSPosed 日志排查。

## 从源码构建

需要 JDK 17+ 与 Android SDK 35（在 `local.properties` 中配置 `sdk.dir`）：

```powershell
# Windows (PowerShell)
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
gradle assembleDebug --no-daemon
```

输出 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

## License

[MIT](LICENSE)
