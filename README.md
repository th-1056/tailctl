# TailCtl

**Run official Linux `tailscaled` on a dedicated kernel `tailscale0` interface alongside Clash / FlClash / sing-box VPNs on rooted Android — paired with an ultra-lightweight (~53 KB) Material Design 3 control app & full bidirectional Taildrop.**

[English](README.md) | [简体中文](README_ZH.md)

---

## Why TailCtl?

Android restricts user-space apps to a single active `VpnService`. If you use a proxy app (Clash, FlClash, sing-box, v2rayNG, etc.), running the official Tailscale Android app knocks out your proxy VPN, while embedding `tsnet` inside Mihomo lacks native Taildrop file reception and resets whenever you switch subscriptions.

**TailCtl** solves this cleanly at the Linux kernel layer for rooted (`arm64`) Android devices:

1. **Magisk / KernelSU / SukiSU / APatch Module (`tailscale-daemon`)**
   - Runs official static Linux `arm64` `tailscaled` + `tailscale` on a real kernel `tailscale0` TUN device.
   - Zero `/system` mounts — lives entirely under `/data/adb/` (friendly to SUSFS / root-hiding setups).
   - Automatic boot startup (`service.sh`) and background Taildrop auto-receiver (`tailscale file get --wait --loop /sdcard/Download/Taildrop`).
2. **TailCtl Companion App (~53 KB, Material Design 3 / Material You)**
   - Zero third-party dependencies, pure Android SDK, Android 12+ dynamic wallpaper colors, light/dark adaptive theme.
   - Never touches Android `VpnService` — communicates with `tailscaled` over its Unix socket via Root.
   - **Nodes Tab**: Live status hero card, start/stop/restart daemon, one-tap IPv4/MagicDNS copy, peer list with P2P/DERP indicators, traffic counters, and built-in `tailscale ping`.
   - **Taildrop Tab + System Share Sheet**: Vertical target device list that pins your 3 most recently used devices at the top (shared between the app and Android's native **Share → TailCtl** sheet); send single/multiple files or plain text, and browse, open, re-share, or delete received files in `/sdcard/Download/Taildrop` without requiring `MANAGE_EXTERNAL_STORAGE`.
   - **Network Tab**: Switch Exit Nodes, inspect account info & login/auth URLs, logout, and run `tailscale netcheck`.
   - **Logs Tab**: Live viewer for `tailscaled`, `taildrop`, `up` logs, and kernel `tailscale0` / `ip rule` / process state.

---

## How Coexistence Works (Android Policy Routing)

On desktop Linux, `tailscaled` inserts policy routing rules (`5210 main`, `5230 default`, `5250 unreachable`) for packets carrying its own `fwmark 0x80000`, plus `5270 lookup 52` for Tailscale traffic.

On Android, `main` and `default` routing tables have no default gateway — Android's `netd` routes traffic starting at priority `10000+` (with `VpnService` / `tun0` around `13000`). Without intervention, `tailscaled`'s own outbound packets hit `5250 unreachable` and fail with `network is unreachable`.

TailCtl's `start.sh` fixes this cleanly with two rules (IPv4 & IPv6):

```sh
ip rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000
ip -6 rule add pref 5200 fwmark 0x80000/0xff0000 goto 10000
```

- `tailscaled`'s own control/WireGuard packets (`fwmark 0x80000`) jump from `5200` straight to Android's `10000+` routing rules — automatically following Wi-Fi, 5G, and VPN changes with zero daemon fights.
- All normal app traffic destined for `100.64.0.0/10` and `fd7a:115c:a1e0::/48` matches `5270 lookup 52` (`tailscale0`) **before** reaching your proxy app's `tun0` at `13000`.

---

## Quick Start

### Requirements
- Rooted `arm64` or `x86_64` (`amd64`, including WSA / Android-x86) Android 8.0+ device (Magisk, KernelSU, SukiSU Ultra, or APatch).
- Kernel with `/dev/net/tun` support (standard on modern Android kernels).

### 1. Flash the Daemon Module
Download `tailscale-daemon-v*-arm64.zip` (or `amd64.zip` for x86_64 / WSA) from Releases (or package it yourself via `scripts/package-module.sh` / `.ps1`) and flash it in **Magisk / KernelSU / SukiSU / APatch**, then reboot.

### 2. Install TailCtl & Grant Root
1. Install `TailCtl.apk`.
2. Grant Root permission to `TailCtl` in your root manager (on KernelSU / SukiSU, enable `TailCtl` manually under **Superuser**).
3. Open **TailCtl** → tap **Login / Open Auth URL** to authorize the device in your browser.

### 3. Recommended Proxy Coexistence Rules (Clash / FlClash / Mihomo)
Although kernel rule `5270` already intercepts `100.64.0.0/10` above `VpnService`, excluding Tailscale ranges in your proxy config keeps DNS and routing completely clean:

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

---

## Configuration

Edit `/data/adb/tailscale/config.env` on your device (created automatically on first install) and tap **Restart** in TailCtl:

```sh
HOSTNAME=""                        # Empty = keep default / Admin Console hostname
PORT=41641                         # WireGuard UDP listen port
TAILDROP_DIR="/sdcard/Download/Taildrop"
TAILDROP_ENABLED=1                 # 1 = auto-receive Taildrop files, 0 = disable
ACCEPT_ROUTES=false
ACCEPT_DNS=false
ENABLE_SSH=false
```

---

## Building from Source

TailCtl has **zero Gradle or external library dependencies** — it compiles directly with JDK 17 + Android SDK build-tools in seconds.

### Linux / macOS
```bash
export ANDROID_HOME=/path/to/android-sdk
./build.sh                        # -> dist/TailCtl.apk
./scripts/package-module.sh       # -> dist/tailscale-daemon-vX.Y.Z-arm64.zip
```

### Windows (PowerShell)
```powershell
$env:ANDROID_HOME = "C:\path\to\android-sdk"
pwsh -File build.ps1 -Install     # Builds dist/TailCtl.apk and installs via adb
pwsh -File scripts/package-module.ps1
```

---

## Security & Privacy Notes
- TailCtl runs commands locally via `su` against `/data/adb/modules/tailscale-daemon` only; it makes zero telemetry or network requests of its own.
- All file paths passed to the shell are strictly POSIX single-quote escaped.
- Received Taildrop files are opened through an internal unexported `ContentProvider` (`TaildropFileProvider`) with temporary read grants, avoiding broad storage permissions.

## License
[MIT License](LICENSE)
