# TailCtl

**Run official Linux `tailscaled` on a dedicated kernel `tailscale0` interface alongside Clash / FlClash / sing-box VPNs on rooted Android — paired with an ultra-lightweight (~97 KB) Material Design 3 control app, full bidirectional Taildrop, and on-demand Wireless ADB.**

[English](README.md) | [简体中文](README_ZH.md)

---

## Why TailCtl?

Android restricts user-space apps to a single active `VpnService`. If you use a proxy app (Clash, FlClash, sing-box, v2rayNG, etc.), running the official Tailscale Android app knocks out your proxy VPN, while embedding `tsnet` inside Mihomo lacks native Taildrop file reception and resets whenever you switch subscriptions.

**TailCtl** solves this cleanly at the Linux kernel layer for rooted (`arm64`) Android devices:

1. **Magisk / KernelSU / SukiSU / APatch Module (`tailscale-daemon`)**
   - Runs official static Linux `arm64` `tailscaled` + `tailscale` on a real kernel `tailscale0` TUN device.
   - Zero `/system` mounts — lives entirely under `/data/adb/` (friendly to SUSFS / root-hiding setups).
   - Automatic boot startup (`service.sh`) and background Taildrop auto-receiver (`tailscale file get --wait --conflict=rename /sdcard/Download/Taildrop`) with automatic Android MediaStore indexing right after each file lands.
2. **TailCtl Companion App (~97 KB, Material Design 3 / Material You)**
   - Zero third-party dependencies, pure Android SDK, Android 12+ dynamic wallpaper colors, light/dark adaptive theme.
   - Never touches Android `VpnService` — communicates with `tailscaled` over its Unix socket via Root.
   - **Nodes Tab**: Live status hero card, start/stop/restart daemon, one-tap IPv4/MagicDNS copy, peer list with P2P/DERP indicators, traffic counters, and built-in `tailscale ping`.
   - **Taildrop Tab + System Share Sheet**: Vertical target device list that pins your 3 most recently used devices at the top (shared between the app and Android's native **Share → TailCtl** sheet); zero-cache streaming transfer with live progress bar (percentage, bytes, MB/s, ETA, and Cancel button) and no timeout limit for large files; browse, open, re-share, or delete received files in `/sdcard/Download/Taildrop` without requiring `MANAGE_EXTERNAL_STORAGE`.
   - **Network Tab + Quick Settings Tile**:
     - **On-Demand Tailscale Wireless ADB**: Built-in cross-device scripts auto-provisioned under `/data/adb/tailscale/adb/` (Android 8–16 firewall & port probe fallbacks). Off by default; when toggled on from the app or the **Tailscale ADB** Control Center tile (with lock-screen verification), it arms an IPv4/IPv6 `TS_ADB_IN` firewall chain allowing only selected Tailnet peers (or your Tailnet CIDR) over `tailscale0` while dropping Wi-Fi, cellular IPv6, and loopback traffic, then binds a configurable non-standard port (default `25555`) with an optional wall-clock auto-off timer and cable-free `adbkey.pub` import. Works over Wi-Fi and 5G cellular alongside proxy VPNs, and cleans up all rules when turned off.
     - **MagicDNS Hosts Resolution (Zero Resident Process)**: Maps `<machine>.<tailnet>.ts.net` and short hostnames into `/data/adb/tailscale/hosts` and bind-mounts over `/system/etc/hosts` in PID 1's mount namespace so every app and browser resolves Tailnet names even when `ACCEPT_DNS=false` and no proxy VPN is running. Runs once at daemon start and refreshes on demand from TailCtl (zero background polling, preserves underlying AdAway/systemless hosts).
     - Switch Exit Nodes, inspect account info & login/auth URLs, logout, and run `tailscale netcheck`.
   - **Logs Tab**: Live viewer for `tailscaled`, `taildrop`, `up`, `routes`, and Wireless ADB firewall/action logs.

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

### 4. On-Demand Tailscale Wireless ADB (Optional, Wi-Fi & 5G Ready)
1. Open **TailCtl → Network** and tap **Port & Whitelist Settings** to choose a port (default `25555`), check the specific Tailnet peers allowed to connect (or allow the entire Tailnet over `tailscale0`), and set an auto-off timer (default 2 hours).
2. If a new computer has never been authorized over USB, send its `~/.android/adbkey.pub` via Taildrop and tap **Import ADB Public Key** to authorize it directly into `/data/misc/adb/adb_keys` without a cable.
3. Tap **Add Quick Settings Tile** to place the **Tailscale ADB** tile in your Control Center.
4. Toggle the tile on whenever you need debugging and run `adb connect <phone_tailscale_ip>:<port>` from your computer; toggle it off (or let the auto-off timer expire) to restore zero open ports and zero firewall residue.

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
MAGICDNS_HOSTS=1                   # 1 = resolve MagicDNS names in all apps via hosts bind-mount
AUTOSTART_ON_BOOT=1               # 0 = do not start at boot; use the app or the Control Center tile
SLEEP_GUARD=1                      # 1 = freeze tailscaled while the screen is off
SLEEP_DELAY_SEC=20                 # seconds of screen-off before freezing
SLEEP_SKIP_CHARGING=1              # 1 = do not freeze while charging
POLICY_GOTO_PREF=10000             # 16000 = skip a proxy VPN at pref 13000 (direct P2P next to FlClash)
TS_NO_LOGS=1                       # 1 = do not upload tailscaled logs
```

**Screen-off sleep (battery).** The Linux `tailscaled` has no Android Doze awareness: every short kernel suspend looks like a laptop lid reopening (`monitor: time jump detected`) and triggers rebind, captive-portal probe and DERP/control reconnects that keep the cellular modem busy. `module/sleepguard.sh` blocks on the Android event log (`power_screen_state`, no polling, no notification, no app service). SLEEP_DELAY_SEC after screen off it freezes `tailscaled` with the cgroup v2 freezer (SIGSTOP fallback): zero CPU, timers or packets. Screen on thaws it and it reconnects within a second or two. It never freezes while wireless ADB is listening, while charging (optional) or while `tailscale0` carries traffic. While frozen the phone shows as offline in your tailnet, so Taildrop from other devices waits until the screen is on. Toggle it in **Network → Power & Startup**.

**Control Center tile.** Add the **Tailscale** tile (button in the same card) to start/stop the whole stack on demand: tailscaled, Taildrop receiver, MagicDNS hosts, wireless ADB and the sleep watcher; stopping leaves no related process behind. Combine with `AUTOSTART_ON_BOOT=0` for a fully on-demand setup.

**MagicDNS names on Android.** When `ACCEPT_DNS=false`, Android resolves hostnames through `netd` and your carrier / Wi-Fi DNS, which return `NXDOMAIN` for `<machine>.<tailnet>.ts.net`. With `MAGICDNS_HOSTS=1`, the module writes tailnet nodes into `/data/adb/tailscale/hosts` and bind-mounts it over `/system/etc/hosts` in PID 1's mount namespace (`netd` reads `/system/etc/hosts` before querying any DNS server). It runs once after login and exits immediately (no resident loop, zero extra battery cost), and TailCtl automatically refreshes it whenever you open or refresh the app (plus a dedicated toggle and Sync button under **Network**). Underlying systemless hosts layers (such as AdAway) are preserved, nothing on `/system` is modified, and stopping the daemon cleanly unmounts only TailCtl's layer. Browsers that force their own Secure DNS (DoH) bypass system hosts unless disabled or excluded for `*.ts.net`.
AUTOSTART_ON_BOOT=1               # 0 = do not start at boot; use the app or the Control Center tile
SLEEP_GUARD=1                      # 1 = freeze tailscaled while the screen is off
SLEEP_DELAY_SEC=20                 # seconds of screen-off before freezing
SLEEP_SKIP_CHARGING=1              # 1 = do not freeze while charging
POLICY_GOTO_PREF=10000             # 16000 = skip a proxy VPN at pref 13000 (direct P2P next to FlClash)
TS_NO_LOGS=1                       # 1 = do not upload tailscaled logs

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
