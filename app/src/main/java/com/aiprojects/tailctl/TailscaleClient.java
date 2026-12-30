package com.aiprojects.tailctl;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Controller for the Magisk / KernelSU / SukiSU / APatch tailscale-daemon module
 * installed at /data/adb/modules/tailscale-daemon.
 */
public final class TailscaleClient {

    public static final String MOD_DIR = "/data/adb/modules/tailscale-daemon";
    public static final String TS_BIN = MOD_DIR + "/bin/tailscale";
    public static final String START_SH = MOD_DIR + "/start.sh";
    public static final String STOP_SH = MOD_DIR + "/stop.sh";
    public static final String DATA_DIR = "/data/adb/tailscale";
    public static final String CONFIG_ENV = DATA_DIR + "/config.env";
    public static final String SOCK = DATA_DIR + "/run/tailscaled.sock";
    public static final String LOG_DIR = DATA_DIR + "/logs";
    public static final String DEFAULT_TAILDROP_DIR = "/sdcard/Download/Taildrop";

    private static String tsCmd() {
        return TS_BIN + " --socket=" + SOCK;
    }

    public static String getTaildropDir() {
        RootShell.Result r = RootShell.run(
                "TAILDROP_DIR=" + RootShell.quote(DEFAULT_TAILDROP_DIR) + "; " +
                "[ -f " + CONFIG_ENV + " ] && . " + CONFIG_ENV + " 2>/dev/null; " +
                "echo \"${TAILDROP_DIR:-" + DEFAULT_TAILDROP_DIR + "}\"",
                5
        );
        String dir = r.ok() ? r.stdout.trim() : "";
        return dir.isEmpty() ? DEFAULT_TAILDROP_DIR : dir;
    }

    public static TailscaleModels.StatusSnapshot fetchStatus() {
        TailscaleModels.StatusSnapshot snap = new TailscaleModels.StatusSnapshot();

        RootShell.Result check = RootShell.run(
                "if [ ! -x '/data/adb/modules/tailscale-daemon/bin/tailscaled' ]; then " +
                "  if [ -d '/data/adb/modules_update/tailscale-daemon' ]; then echo MOD_PENDING_REBOOT; else echo MOD_MISSING; fi; " +
                "  exit 0; " +
                "fi; " +
                "if ! pgrep -f '/data/adb/modules/tailscale-daemon/bin/tailscaled' >/dev/null 2>&1; then echo DAEMON_DOWN; exit 0; fi; " +
                "if [ -f '/data/adb/tailscale/run/frozen' ]; then " +
                "  if dumpsys power 2>/dev/null | grep -m1 'mWakefulness=' | grep -q 'Awake'; then " +
                "    if [ -f '/data/adb/modules/tailscale-daemon/sleepguard.sh' ]; then sh '/data/adb/modules/tailscale-daemon/sleepguard.sh' thaw >/dev/null 2>&1; " +
                "    else [ -w /sys/fs/cgroup/tailscale/cgroup.freeze ] && echo 0 > /sys/fs/cgroup/tailscale/cgroup.freeze 2>/dev/null; rm -f '/data/adb/tailscale/run/frozen' 2>/dev/null; fi; " +
                "  else " +
                "    echo DAEMON_FROZEN; exit 0; " +
                "  fi; " +
                "fi; " +
                "echo DAEMON_UP; " +
                tsCmd() + " status --json 2>&1",
                10
        );

        if (check.exitCode == -2) {
            snap.rootAvailable = false;
            snap.errorMessage = check.stderr;
            return snap;
        }

        String raw = check.stdout == null ? "" : check.stdout;
        String marker = "";
        String jsonText = "";
        String[] lines = raw.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if ("MOD_PENDING_REBOOT".equals(trimmed)
                    || "MOD_MISSING".equals(trimmed)
                    || "DAEMON_DOWN".equals(trimmed)
                    || "DAEMON_FROZEN".equals(trimmed)
                    || "DAEMON_UP".equals(trimmed)) {
                marker = trimmed;
                StringBuilder rest = new StringBuilder();
                for (int j = i + 1; j < lines.length; j++) {
                    if (rest.length() > 0) rest.append('\n');
                    rest.append(lines[j]);
                }
                jsonText = rest.toString().trim();
                break;
            }
        }

        if ("MOD_PENDING_REBOOT".equals(marker)) {
            snap.moduleInstalled = false;
            snap.modulePendingReboot = true;
            snap.backendState = "PendingReboot";
            return snap;
        }
        if ("MOD_MISSING".equals(marker)) {
            snap.moduleInstalled = false;
            snap.backendState = "NoModule";
            return snap;
        }

        if ("DAEMON_FROZEN".equals(marker)) {
            snap.daemonRunning = true;
            snap.backendState = "Sleeping";
            return snap;
        }

        snap.daemonRunning = "DAEMON_UP".equals(marker);
        if (!snap.daemonRunning) {
            snap.backendState = "Stopped";
            return snap;
        }

        int jsonStart = jsonText.indexOf('{');
        if (jsonStart < 0) {
            snap.backendState = "Starting";
            if (check.exitCode == -1) {
                snap.errorMessage = "状态查询超时（tailscaled 可能正在重连，将自动重试）";
            } else {
                snap.errorMessage = jsonText.isEmpty() ? check.stderr : jsonText;
            }
            return snap;
        }

        try {
            JSONObject root = new JSONObject(jsonText.substring(jsonStart));
            snap.version = root.optString("Version", "");
            if (snap.version.contains("-")) {
                snap.version = snap.version.substring(0, snap.version.indexOf('-'));
            }
            snap.backendState = root.optString("BackendState", "Unknown");
            snap.authUrl = root.optString("AuthURL", "");

            JSONObject tailnet = root.optJSONObject("CurrentTailnet");
            if (tailnet != null) {
                snap.tailnetName = tailnet.optString("Name", "");
                snap.magicDnsSuffix = tailnet.optString("MagicDNSSuffix", "");
            }

            JSONArray healthArr = root.optJSONArray("Health");
            if (healthArr != null) {
                for (int i = 0; i < healthArr.length(); i++) {
                    String h = healthArr.optString(i, "").trim();
                    if (!h.isEmpty()) snap.health.add(h);
                }
            }

            JSONObject self = root.optJSONObject("Self");
            if (self != null) {
                snap.selfHostName = self.optString("HostName", "android");
                snap.selfDnsName = self.optString("DNSName", "");
                if (snap.selfDnsName.endsWith(".")) {
                    snap.selfDnsName = snap.selfDnsName.substring(0, snap.selfDnsName.length() - 1);
                }
                snap.selfRelay = self.optString("Relay", "");
                JSONArray ips = self.optJSONArray("TailscaleIPs");
                if (ips != null) {
                    for (int i = 0; i < ips.length(); i++) {
                        String ip = ips.optString(i, "");
                        if (ip.contains(":") && snap.selfIpv6.isEmpty()) snap.selfIpv6 = ip;
                        else if (!ip.contains(":") && snap.selfIpv4.isEmpty()) snap.selfIpv4 = ip;
                    }
                }
                long selfUid = self.optLong("UserID", 0);
                JSONObject users = root.optJSONObject("User");
                if (users != null && selfUid > 0) {
                    JSONObject u = users.optJSONObject(String.valueOf(selfUid));
                    if (u != null) {
                        snap.accountLogin = u.optString("LoginName", "");
                    }
                }
            }

            JSONObject exitStatus = root.optJSONObject("ExitNodeStatus");
            if (exitStatus != null) {
                snap.activeExitNodeId = exitStatus.optString("ID", "");
            }

            JSONObject peersObj = root.optJSONObject("Peer");
            if (peersObj != null) {
                Iterator<String> keys = peersObj.keys();
                while (keys.hasNext()) {
                    JSONObject p = peersObj.optJSONObject(keys.next());
                    if (p == null) continue;
                    TailscaleModels.PeerNode node = new TailscaleModels.PeerNode();
                    node.id = p.optString("ID", "");
                    node.hostName = p.optString("HostName", "");
                    node.dnsName = p.optString("DNSName", "");
                    node.os = p.optString("OS", "");
                    node.online = p.optBoolean("Online", false);
                    node.active = p.optBoolean("Active", false);
                    node.curAddr = p.optString("CurAddr", "");
                    node.relay = p.optString("Relay", "");
                    node.rxBytes = p.optLong("RxBytes", 0);
                    node.txBytes = p.optLong("TxBytes", 0);
                    node.isExitNode = p.optBoolean("ExitNode", false);
                    node.exitNodeOption = p.optBoolean("ExitNodeOption", false);

                    JSONArray pips = p.optJSONArray("TailscaleIPs");
                    if (pips != null) {
                        for (int i = 0; i < pips.length(); i++) {
                            String ip = pips.optString(i, "");
                            if (ip.contains(":") && node.ipv6.isEmpty()) node.ipv6 = ip;
                            else if (!ip.contains(":") && node.ipv4.isEmpty()) node.ipv4 = ip;
                        }
                    }

                    if (node.isExitNode || (!snap.activeExitNodeId.isEmpty() && snap.activeExitNodeId.equals(node.id))) {
                        snap.activeExitNodeName = node.targetName();
                    }
                    snap.peers.add(node);
                }
            }

            Collections.sort(snap.peers, new Comparator<TailscaleModels.PeerNode>() {
                @Override
                public int compare(TailscaleModels.PeerNode a, TailscaleModels.PeerNode b) {
                    if (a.online != b.online) return a.online ? -1 : 1;
                    if (a.active != b.active) return a.active ? -1 : 1;
                    return a.targetName().compareToIgnoreCase(b.targetName());
                }
            });
        } catch (Throwable e) {
            snap.errorMessage = "解析状态 JSON 失败：" + e.getMessage();
        }
        return snap;
    }

    public static RootShell.Result startDaemon() {
        return RootShell.run("rm -f '/data/adb/tailscale/run/adb_autostarted_ts' 2>/dev/null; " + START_SH + " && sleep 2", 15);
    }

    public static RootShell.Result stopDaemon() {
        RootShell.Result r = RootShell.run("rm -f '/data/adb/tailscale/run/adb_autostarted_ts' 2>/dev/null; " + STOP_SH, 10);
        MagicDnsHosts.unmountOnly();
        return r;
    }

    public static RootShell.Result restartDaemon() {
        return RootShell.run(STOP_SH + " && sleep 1 && " + START_SH + " && sleep 2", 18);
    }

    public static RootShell.Result pingPeer(String target) {
        return RootShell.run(tsCmd() + " ping -c 3 --timeout=4s " + RootShell.quote(target), 15);
    }

    public static RootShell.Result sendFiles(List<File> localFiles, String targetHost) {
        if (localFiles == null || localFiles.isEmpty()) {
            return new RootShell.Result(1, "", "没有选择文件");
        }
        StringBuilder cmd = new StringBuilder();
        cmd.append(tsCmd()).append(" file cp");
        for (File f : localFiles) {
            cmd.append(' ').append(RootShell.quote(f.getAbsolutePath()));
        }
        cmd.append(' ').append(RootShell.quote(targetHost + ":"));
        return RootShell.run(cmd.toString(), 0);
    }

    /**
     * Streams a single file directly from an InputStream into `tailscale file cp --name <name> - <target>:`
     * without copying to app cache and without any timeout limit.
     */
    public static RootShell.Result sendStream(
            String fileName,
            InputStream dataIn,
            long totalBytes,
            String targetHost,
            RootShell.StreamProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<Process> activeProc) {
        if (dataIn == null) {
            return new RootShell.Result(1, "", "无法读取文件数据流");
        }
        String safeName = (fileName == null || fileName.trim().isEmpty())
                ? ("file_" + System.currentTimeMillis())
                : fileName.replace('/', '_').replace('\\', '_');
        String cmd = tsCmd() + " file cp --name " + RootShell.quote(safeName) + " - " + RootShell.quote(targetHost + ":");
        return RootShell.runWithInputStream(cmd, dataIn, totalBytes, listener, cancelled, activeProc);
    }

    public static List<TailscaleModels.ReceivedFile> listReceivedFiles() {
        String dropDir = getTaildropDir();
        List<TailscaleModels.ReceivedFile> list = new ArrayList<>();
        String script =
                "DIR=" + RootShell.quote(dropDir) + "; " +
                "mkdir -p \"$DIR\" 2>/dev/null; " +
                "for f in \"$DIR\"/*; do " +
                "  [ -f \"$f\" ] || continue; " +
                "  sz=$(stat -c '%s' \"$f\" 2>/dev/null || echo 0); " +
                "  mt=$(stat -c '%Y' \"$f\" 2>/dev/null || echo 0); " +
                "  bn=$(basename \"$f\"); " +
                "  printf '%s\\t%s\\t%s\\n' \"$mt\" \"$sz\" \"$bn\"; " +
                "done";
        RootShell.Result r = RootShell.run(script, 8);
        if (!r.ok() || r.stdout.trim().isEmpty()) return list;

        String[] lines = r.stdout.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\t", 3);
            if (parts.length < 3) continue;
            long mt = parseLongSafe(parts[0]);
            long sz = parseLongSafe(parts[1]);
            String name = parts[2];
            list.add(new TailscaleModels.ReceivedFile(name, dropDir + "/" + name, sz, mt));
        }

        Collections.sort(list, new Comparator<TailscaleModels.ReceivedFile>() {
            @Override
            public int compare(TailscaleModels.ReceivedFile a, TailscaleModels.ReceivedFile b) {
                return Long.compare(b.mtimeSeconds, a.mtimeSeconds);
            }
        });
        return list;
    }

    public static boolean copyReceivedToCache(String sourceFullPath, File destFile, int appUid) {
        if (destFile.getParentFile() != null) {
            destFile.getParentFile().mkdirs();
        }
        String script =
                "cp -f " + RootShell.quote(sourceFullPath) + " " + RootShell.quote(destFile.getAbsolutePath()) +
                " && chown " + appUid + ":" + appUid + " " + RootShell.quote(destFile.getAbsolutePath()) +
                " && chmod 600 " + RootShell.quote(destFile.getAbsolutePath());
        return RootShell.run(script, 20).ok();
    }

    public static String normalizeMediaPath(String path) {
        if (path == null) return "";
        if ("/sdcard".equals(path)) return "/storage/emulated/0";
        if (path.startsWith("/sdcard/")) return "/storage/emulated/0/" + path.substring("/sdcard/".length());
        return path;
    }

    public static void scanMediaPath(String path) {
        String norm = normalizeMediaPath(path);
        if (norm.isEmpty()) return;
        String cmd = "if command -v content >/dev/null 2>&1; then " +
                "content call --uri content://media --method scan_file --arg " + RootShell.quote(norm) + " >/dev/null 2>&1 || true; " +
                "else am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d " + RootShell.quote("file://" + norm) + " >/dev/null 2>&1 || true; fi";
        RootShell.run(cmd, 8);
    }

    /**
     * Resolves a received file's real MediaStore content:// URI and verifies this app can open it
     * directly (so ACTION_VIEW / ACTION_SEND can grant read permission without copying to cache).
     * Returns null if unindexed or blocked by Android scoped storage, letting caller fall back cleanly.
     */
    public static Uri resolveReadableMediaStoreUri(Context ctx, String fullPath) {
        if (ctx == null || fullPath == null || fullPath.isEmpty()) return null;
        String norm = normalizeMediaPath(fullPath);
        String sqlEsc = norm.replace("'", "''");
        String queryCmd = "content query --uri content://media/external/file --projection _id --where " +
                RootShell.quote("_data='" + sqlEsc + "'") + " 2>/dev/null";
        RootShell.Result r = RootShell.run(queryCmd, 6);
        long id = parseMediaStoreId(r.stdout);
        if (id <= 0) {
            // Trigger one-shot scan for legacy/unscanned files then re-query once
            scanMediaPath(norm);
            r = RootShell.run(queryCmd, 6);
            id = parseMediaStoreId(r.stdout);
        }
        if (id <= 0) return null;

        Uri uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), String.valueOf(id));
        AssetFileDescriptor afd = null;
        try {
            afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r");
            if (afd != null) return uri;
        } catch (Throwable ignored) {
        } finally {
            if (afd != null) {
                try { afd.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static long parseMediaStoreId(String out) {
        if (out == null || out.isEmpty()) return -1L;
        int idx = out.indexOf("_id=");
        if (idx < 0) return -1L;
        int start = idx + 4;
        int end = start;
        while (end < out.length() && Character.isDigit(out.charAt(end))) {
            end++;
        }
        if (end <= start) return -1L;
        return parseLongSafe(out.substring(start, end));
    }

    public static RootShell.Result deleteReceivedFile(String fullPath) {
        String dropDir = getTaildropDir();
        if (fullPath == null || !fullPath.startsWith(dropDir + "/")) {
            return new RootShell.Result(1, "", "非法路径");
        }
        RootShell.Result res = RootShell.run("rm -f " + RootShell.quote(fullPath), 8);
        if (res.ok()) {
            scanMediaPath(dropDir);
        }
        return res;
    }

    public static RootShell.Result setExitNode(String exitNodeIpOrEmpty) {
        String val = exitNodeIpOrEmpty == null ? "" : exitNodeIpOrEmpty.trim();
        return RootShell.run(tsCmd() + " set --exit-node=" + RootShell.quote(val), 12);
    }

    public static RootShell.Result runNetcheck() {
        return RootShell.run(tsCmd() + " netcheck", 20);
    }

    public static RootShell.Result triggerLogin() {
        String cmd =
                "HOSTNAME=''; ACCEPT_ROUTES=false; ACCEPT_DNS=false; ENABLE_SSH=false; " +
                "[ -f " + CONFIG_ENV + " ] && . " + CONFIG_ENV + " 2>/dev/null; " +
                "HOST_ARG=''; [ -n \"$HOSTNAME\" ] && HOST_ARG=\"--hostname=$HOSTNAME\"; " +
                tsCmd() + " up $HOST_ARG --netfilter-mode=off " +
                "--accept-routes=${ACCEPT_ROUTES:-false} " +
                "--accept-dns=${ACCEPT_DNS:-false} " +
                "--ssh=${ENABLE_SSH:-false} " +
                "</dev/null >" + LOG_DIR + "/up.log 2>&1 & sleep 2; cat " + LOG_DIR + "/up.log 2>&1";
        return RootShell.run(cmd, 12);
    }

    public static RootShell.Result logout() {
        return RootShell.run(tsCmd() + " logout", 12);
    }

    public static String readLog(String which) {
        if ("adb".equals(which)) {
            return WirelessAdbController.readDiagnosticLog();
        }
        String cmd;
        if ("taildrop".equals(which)) {
            cmd = "tail -n 120 " + LOG_DIR + "/taildrop.log 2>&1";
        } else if ("sleepguard".equals(which)) {
            cmd = "echo '=== status ==='; " +
                  "if [ -f " + MOD_DIR + "/sleepguard.sh ]; then sh " + MOD_DIR + "/sleepguard.sh status 2>&1; else echo 'sleepguard.sh not installed'; fi; " +
                  "if [ -f /sys/fs/cgroup/tailscale/cgroup.events ]; then cat /sys/fs/cgroup/tailscale/cgroup.events 2>&1; fi; " +
                  "echo ''; echo '=== sleepguard.log ==='; tail -n 120 " + LOG_DIR + "/sleepguard.log 2>&1";
        } else if ("up".equals(which)) {
            cmd = "tail -n 120 " + LOG_DIR + "/up.log 2>&1";
        } else if ("routes".equals(which)) {
            cmd = "echo '=== tailscale0 ==='; ip addr show tailscale0 2>&1; " +
                  "echo ''; echo '=== ip rule (Tailscale & VPN) ==='; ip rule show | grep -E '5200|5210|5230|5250|5270|13000|52' 2>&1; " +
                  "echo ''; echo '=== table 52 ==='; ip route show table 52 2>&1; " +
                  "echo ''; echo '=== processes ==='; ps -ef | grep -i tailscale | grep -v grep 2>&1";
        } else {
            cmd = "tail -n 120 " + LOG_DIR + "/tailscaled.log 2>&1";
        }
        RootShell.Result r = RootShell.run(cmd, 8);
        String out = r.combined();
        return out.isEmpty() ? "（暂无输出）" : out;
    }

    public static RootShell.Result clearLogs() {
        return RootShell.run("for f in " + LOG_DIR + "/*.log; do [ -f \"$f\" ] && : > \"$f\"; done", 8);
    }

    private static long parseLongSafe(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable e) {
            return 0L;
        }
    }
}
