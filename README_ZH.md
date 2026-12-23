# TailCtl

**在已 Root 的 Android 手机上通过内核独立网卡 `tailscale0` 24 小时运行官方 `tailscaled`，与 Clash / FlClash / sing-box 等代理 VPN 和平共存 —— 配套约 97 KB 的 Google Material Design 3 原生控制台、完整双向 Taildrop 与按需无线 ADB。**

[English](README.md) | [简体中文](README_ZH.md)

---

## 项目解决什么问题

Android 系统同一时间只允许一个应用占用 `VpnService`。对于日常使用 Clash、FlClash、sing-box、v2rayNG 等代理软件的用户，开启官方 Tailscale App 会顶掉代理 VPN；而在 Mihomo 内核里嵌入 `tsnet` 又缺少原生 Taildrop 文件接收能力，换订阅时也容易漏配。

**TailCtl** 在已 Root 的 `arm64` Android 设备上提供了一套干净的内核级组合方案：

1. **Magisk / KernelSU / SukiSU / APatch 通用模块（`tailscale-daemon`）**
   - 直接运行官方静态编译的 Linux `arm64` `tailscaled` / `tailscale`，创建真实内核网卡 `tailscale0`。
   - 全部文件位于 `/data/adb/` 下，零 `/system` 分区挂载，对 SUSFS 等隐藏方案友好。
   - 开机自动拉起（`service.sh`），并在后台自动运行 Taildrop 接收守护（文件自动落盘到 `/sdcard/Download/Taildrop` 后立即触发 Android MediaStore 扫描，系统「下载 / 最近文件」与微信等 App 文件选择器立即可见）。
2. **TailCtl 原生控制台 App（约 97 KB，Material Design 3 / Material You）**
   - 零第三方依赖，纯原生 Android SDK 编写，支持 Android 12+ 壁纸动态取色与深浅色自适应。
   - 完全不碰系统 `VpnService`，通过 Root 访问 `tailscaled` 的 Unix Socket 完成全部控制。
   - **设备页**：本机状态卡片、一键启停/重启守护进程、一键复制 IPv4/MagicDNS、Tailnet 节点列表（在线状态、P2P/DERP 链路、流量统计）与内置 `tailscale ping`。
   - **传文件页 + 系统分享菜单**：目标设备列表采用竖向展开并自动置顶最近使用的前 3 台设备（主界面与系统分享菜单共享排序）；采用零缓存流式传输，支持大文件无超时发送并实时显示进度条、百分比、速率（MB/s）、预计剩余时间与取消按钮；支持在相册、文件管理器、聊天软件中直接点击 **「分享 → 通过 TailCtl 发送」** 传单文件、多文件或纯文本，并支持查看、直接打开、转发或删除 `/sdcard/Download/Taildrop` 中的已收文件（无需授予「所有文件访问权限」）。
   - **网络页 + 控制中心快捷磁贴**：
     - **Tailscale 按需无线 ADB（含系统控制中心快捷磁贴）**：内置跨机型控制脚本（自动初始化至 `/data/adb/tailscale/adb/`，支持 Android 8–16 端口与防火墙兼容探测），默认关闭、按需开启。开启时先挂载 IPv4/IPv6 防火墙白名单（仅放行 `tailscale0` 上勾选的指定电脑或 Tailnet 网段，其他网卡及本机回环一律丢弃），再启用运行态 `service.adb.tcp.port`（支持非标准端口如 `25555`、自动关闭倒计时，以及免数据线导入电脑 `adbkey.pub` 公钥）；Wi-Fi / 5G 蜂窝与代理共存环境下均可直连，关闭后零监听、零防火墙残留。
     - **MagicDNS 域名解析（Hosts 映射，零常驻进程）**：在 `ACCEPT_DNS=false` 且未开启代理软件的环境下，将 Tailnet 节点写入 `/data/adb/tailscale/hosts` 并在 PID 1 全局挂载命名空间内 bind mount 至 `/system/etc/hosts`，让浏览器和任意 App 都能解析 `<机器名>.<tailnet>.ts.net` 与短主机名。开机登录后运行一次即退出，打开或刷新 TailCtl 时自动增量同步（并在「网络」页提供开关与一键同步），无常驻轮询、不耗电，兼容 AdAway 等已有 systemless hosts 模块。
     - Exit Node 出口节点一键切换、账号与授权链接管理（登录/登出）、一键 `tailscale netcheck` 诊断。
   - **日志页**：实时查看/复制/清空 `tailscaled`、`taildrop`、`up` 日志，以及 `tailscale0`、`ip rule`、无线 ADB 防火墙计数与进程状态。

---

## 与代理 VPN 和平共存的原理

Linux 版 `tailscaled` 启动后会自动插入以下策略路由规则：
- `5210` / `5230` / `5250`：针对带有自身 `fwmark 0x80000` 标记的出站包，依次查 `main`、`default`，最后 `unreachable`；
- `5270`：所有流量查表 `52`（含 `100.64.0.0/10` 指向 `tailscale0`）。

在 Android 上，`main` 和 `default` 路由表里没有默认网关（Android 由 `netd` 从优先级 `10000` 开始管理 Wi-Fi、蜂窝网和位于 `13000` 的 `VpnService`/`tun0`），导致 `tailscaled` 自己发出的控制与隧道包撞上 `5250 unreachable` 报错。

模块中的 `start.sh` 用两条简洁的策略路由跳转规则解决了这个问题：

```sh
ip rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000
ip -6 rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000
```

- `tailscaled` 自身的外网控制包和 WireGuard 加密包（`fwmark 0x80000`）在 `5200` 直接跳转至 `10000`，交由 Android 正常路由体系转发，切 Wi-Fi / 5G 或开关代理都能自动跟随，且完全不触发 `tailscaled` 的规则恢复冲突。
- 手机普通 App 访问 `100.64.0.0/10` 和 `fd7a:115c:a1e0::/48` 时，会先命中 `5270 lookup 52` 走 `tailscale0`，优先级高于代理软件位于 `13000` 的 `tun0`。

---

## 快速开始

### 环境要求
- 已 Root 的 `arm64` 或 `x86_64`（`amd64`，含 WSA / Android-x86）Android 8.0+ 设备（支持 Magisk、KernelSU、SukiSU Ultra、APatch）。
- 内核支持 `/dev/net/tun`（现代 Android 内核默认支持）。

### 1. 刷入底层模块
从 Releases 下载对应架构的 `tailscale-daemon-v*-arm64.zip`（或 x86_64 / WSA 用 `amd64.zip`，也可运行 `scripts/package-module.sh` / `.ps1` 自行打包），在 **Magisk / KernelSU / SukiSU / APatch** 中刷入并重启设备。

### 2. 安装 TailCtl 并授予 Root
1. 安装 `TailCtl.apk`。
2. 在 Root 管理器中授予 `TailCtl` 超级用户权限（KernelSU / SukiSU 需在「超级用户」列表中手动开启）。
3. 打开 **TailCtl**，点击登录授权链接并在浏览器中完成授权，即可上线使用。

### 3. 推荐的代理软件共存规则（Clash / FlClash / Mihomo）
虽然内核 `5270` 规则已经优先拦截了 Tailscale 内网段，在代理配置中同步排除网段并放行 MagicDNS 可以获得最干净的体验：

```yaml
tun:
  route-exclude-address:
    - 100.64.0.0/10
    - fd7a:115c:a1e0::/48

dns:
  fake-ip-filter:
    - "+.ts.net"
  nameserver-policy:
    "+.ts.net": [100.100.100.100]

rules:
  - IP-CIDR,100.64.0.0/10,DIRECT,no-resolve
  - IP-CIDR6,fd7a:115c:a1e0::/48,DIRECT,no-resolve
  - DOMAIN-SUFFIX,ts.net,DIRECT
```

### 4. 按需使用 Tailscale 无线 ADB（可选，支持 Wi-Fi / 5G 跨网直连）
1. 在 **TailCtl → 网络** 页点击「**端口与白名单设置**」：选择监听端口（默认 `25555`）、勾选允许连接的 Tailnet 电脑（或选整个 Tailnet）以及自动关闭倒计时（默认 2 小时）。
2. 如新电脑从未通过 USB 授权过本机，可通过 Taildrop 将电脑的 `~/.android/adbkey.pub` 发送至手机，点击「**导入 ADB 公钥**」一键写入 `/data/misc/adb/adb_keys`，全程无需插线。
3. 点击「**添加到系统控制中心快捷开关**」将「**Tailscale ADB**」磁贴加入下拉控制中心（支持锁屏校验防误触）。
4. 需要调试时点一下磁贴开启，电脑运行 `adb connect <手机Tailscale_IP>:<端口>` 即可连接；用完再点一次磁贴（或等待倒计时结束）即可彻底关闭端口并清理防火墙规则。

---

## 自定义配置

首次刷入模块后会在手机生成 `/data/adb/tailscale/config.env`，按需修改后在 TailCtl 点击「重启」即可生效：

```sh
HOSTNAME=""                        # 留空沿用默认或 Tailscale 后台已设置的主机名
PORT=41641                         # WireGuard UDP 监听端口
TAILDROP_DIR="/sdcard/Download/Taildrop"
TAILDROP_ENABLED=1                 # 1 开启自动接收 Taildrop，0 关闭
ACCEPT_ROUTES=false
ACCEPT_DNS=false
ENABLE_SSH=false
MAGICDNS_HOSTS=1                   # 1 让所有 App 通过 hosts 映射解析 MagicDNS 名字（见下）
AUTOSTART_ON_BOOT=1               # 0 开机不自启，需要时用 App 或控制中心磁贴开启
SLEEP_GUARD=1                      # 1 息屏时冻结 tailscaled
SLEEP_DELAY_SEC=20                 # 息屏多少秒后冻结
SLEEP_SKIP_CHARGING=1              # 1 充电时不冻结
POLICY_GOTO_PREF=10000             # 16000 跳过 13000 的代理 VPN（与 FlClash 共存时 P2P 直连）
TS_NO_LOGS=1                       # 1 不上传 tailscaled 日志
```

**息屏休眠（省电）**：Linux 版 `tailscaled` 不认识 Android 的 Doze，系统每次短暂深睡它都当成笔记本合盖唤醒（日志 `monitor: time jump detected`），随即重绑定、探测、重连 DERP 与控制面，反复拉起蜂窝基带。`module/sleepguard.sh` 阻塞监听 Android 事件日志（`power_screen_state`），不轮询、不占通知栏、不需要 App 前台服务；息屏 SLEEP_DELAY_SEC 秒后用 cgroup v2 freezer（不支持则退回 SIGSTOP）冻结 `tailscaled`：零 CPU、零定时器、零数据包，亮屏立即解冻并在一两秒内重连。无线 ADB 开启、充电（可选）或 `tailscale0` 上有传输时不冻结。冻结期间本机在 Tailnet 显示离线，别的设备发来的 Taildrop 要等亮屏后才收。开关在 **网络 → 省电与启动**。

**控制中心磁贴**：卡片里可添加「Tailscale」磁贴，一键启停整套服务（tailscaled、Taildrop 接收、MagicDNS hosts、无线 ADB、休眠监听），关闭后无相关进程残留；配合 `AUTOSTART_ON_BOOT=0` 可做到完全按需。

**Android 上的 MagicDNS 域名解析**：当 `ACCEPT_DNS=false` 时，Android 仍通过 `netd` 向运营商或 Wi-Fi DNS 发起查询，对 `<机器名>.<tailnet>.ts.net` 会返回 `NXDOMAIN`。启用 `MAGICDNS_HOSTS=1` 后，模块会将 Tailnet 全部节点写入 `/data/adb/tailscale/hosts`，并在 PID 1 全局挂载命名空间里 bind mount 到 `/system/etc/hosts`（`netd` 查询上游 DNS 前会优先读取该文件）。守护进程启动登录成功后仅运行一次即退出，不常驻、不耗电；后续新增或改名设备时，打开或刷新 TailCtl（或在「网络」页点击「立即同步」）即可就地更新。该映射不改动 `/system` 分区，保留底层的 AdAway 等 systemless hosts 规则，停用或停止服务时仅卸载本模块挂载层。浏览器若开启强制安全 DNS（DoH），会绕过系统 hosts，关闭或排除 `*.ts.net` 即可。
AUTOSTART_ON_BOOT=1               # 0 开机不自启，需要时用 App 或控制中心磁贴开启
SLEEP_GUARD=1                      # 1 息屏时冻结 tailscaled
SLEEP_DELAY_SEC=20                 # 息屏多少秒后冻结
SLEEP_SKIP_CHARGING=1              # 1 充电时不冻结
POLICY_GOTO_PREF=10000             # 16000 跳过 13000 的代理 VPN（与 FlClash 共存时 P2P 直连）
TS_NO_LOGS=1                       # 1 不上传 tailscaled 日志

---

## 从源码构建

项目零 Gradle、零第三方依赖，只需 JDK 17 与 Android SDK build-tools 即可秒级编译签名。

### Linux / macOS
```bash
export ANDROID_HOME=/path/to/android-sdk
./build.sh                        # 生成 dist/TailCtl.apk
./scripts/package-module.sh       # 生成 dist/tailscale-daemon-vX.Y.Z-arm64.zip
```

### Windows (PowerShell)
```powershell
$env:ANDROID_HOME = "C:\path\to\android-sdk"
pwsh -File build.ps1 -Install     # 编译 dist/TailCtl.apk 并通过 adb 安装
pwsh -File scripts/package-module.ps1
```

---

## 安全与隐私说明
- TailCtl 仅在本地通过 `su` 操作 `/data/adb/modules/tailscale-daemon`，不收集任何数据，也不发起任何额外网络请求。
- 所有传入 Shell 的文件路径均经过严格的 POSIX 单引号转义。
- 打开已收文件通过内部未导出的 `TaildropFileProvider` 授予临时只读权限，无需申请宽泛的存储权限。

## 开源协议
[MIT License](LICENSE)
