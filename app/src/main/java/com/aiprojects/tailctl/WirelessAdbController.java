package com.aiprojects.tailctl;

import android.content.Context;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Self-contained controller for on-demand Tailscale-only Wireless ADB.
 * Auto-provisions cross-device scripts under /data/adb/tailscale/adb/,
 * supports graphical port/CIDR/peer configuration, auto-off timer, and adbkey.pub import.
 */
public final class WirelessAdbController {

    private static final Pattern SAFE_CIDR_V4 = Pattern.compile("^[0-9]{1,3}(\\.[0-9]{1,3}){3}(/[0-9]{1,2})?$");
    private static final Pattern SAFE_CIDR_V6 = Pattern.compile("^[0-9a-fA-F:]+(/[0-9]{1,3})?$");
    private static final Pattern SAFE_B64 = Pattern.compile("^[A-Za-z0-9+/=]{64,4096}$");

    public static final class AdbStatus {
        public boolean rootAvailable = true;
        public boolean installed = false;
        public boolean enabled = false;
        public boolean listening = false;
        public boolean fwV4 = false;
        public boolean fwV6 = false;
        public String fwV6State = "off"; // on | off | na
        public int port = 25555;
        public String propPort = "";
        public String adbdState = "";
        public String tailscaleV4 = "";
        public String tailscaleV6 = "";
        public String allowMode = "tailnet"; // peers | tailnet | custom
        public String allowV4 = WirelessAdbScripts.DEFAULT_TAILNET_V4;
        public String allowV6 = WirelessAdbScripts.DEFAULT_TAILNET_V6;
        public String allowPeers = "";
        public int autoOffMin = 120;
        public long autoOffAt = 0;
        public long remainingSec = 0;
        public int adbKeysCount = 0;
        public String errorMessage = "";

        public boolean tailscaleReady() {
            return tailscaleV4 != null && !tailscaleV4.isEmpty();
        }

        public String connectEndpoint() {
            if (tailscaleV4 == null || tailscaleV4.isEmpty() || port <= 0) return "";
            return tailscaleV4 + ":" + port;
        }

        public String remainingLabel() {
            if (!enabled || autoOffMin <= 0 || remainingSec <= 0) return "";
            long mins = (remainingSec + 59) / 60;
            if (mins >= 60) {
                long h = mins / 60;
                long m = mins % 60;
                return m == 0 ? (h + " 小时") : (h + " 小时 " + m + " 分");
            }
            return mins + " 分钟";
        }
    }

    public static final class AdbConfig {
        public int port = 25555;
        public String allowMode = "tailnet"; // peers | tailnet | custom
        public String allowV4 = WirelessAdbScripts.DEFAULT_TAILNET_V4;
        public String allowV6 = WirelessAdbScripts.DEFAULT_TAILNET_V6;
        public String allowPeers = "";
        public int autoOffMin = 120;
    }

    public static final class PubKeyEntry {
        public final String label;
        public final String preview;

        public PubKeyEntry(String label, String preview) {
            this.label = label;
            this.preview = preview;
        }
    }

    public static RootShell.Result ensureScriptsInstalled() {
        String checkCmd =
                "if [ -f " + RootShell.quote(WirelessAdbScripts.VERSION_FILE) + " ] && " +
                "[ \"$(cat " + RootShell.quote(WirelessAdbScripts.VERSION_FILE) + " 2>/dev/null)\" = '" + WirelessAdbScripts.SCRIPT_VERSION + "' ] && " +
                "[ -x " + RootShell.quote(WirelessAdbScripts.ENABLE_SH) + " ] && " +
                "[ -x " + RootShell.quote(WirelessAdbScripts.DISABLE_SH) + " ] && " +
                "[ -x " + RootShell.quote(WirelessAdbScripts.STATUS_SH) + " ] && " +
                "[ -f " + RootShell.quote(WirelessAdbScripts.CONFIG_FILE) + " ]; then echo UP_TO_DATE; exit 0; fi; echo NEED_INSTALL";
        RootShell.Result chk = RootShell.run(checkCmd, 6);
        if (chk.exitCode == -2) return chk;
        if (chk.ok() && "UP_TO_DATE".equals(chk.stdout.trim())) {
            return chk;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("set -eu\n");
        sb.append("mkdir -p ").append(RootShell.quote(WirelessAdbScripts.BASE_DIR)).append('\n');
        appendWriteFile(sb, WirelessAdbScripts.COMMON_SH, WirelessAdbScripts.COMMON_CONTENT, "0700");
        appendWriteFile(sb, WirelessAdbScripts.ENABLE_SH, WirelessAdbScripts.ENABLE_CONTENT, "0700");
        appendWriteFile(sb, WirelessAdbScripts.DISABLE_SH, WirelessAdbScripts.DISABLE_CONTENT, "0700");
        appendWriteFile(sb, WirelessAdbScripts.STATUS_SH, WirelessAdbScripts.STATUS_CONTENT, "0700");

        // Preserve existing config; migrate legacy /data/adb/tailscale-adb/config.env if present
        sb.append("if [ ! -f ").append(RootShell.quote(WirelessAdbScripts.CONFIG_FILE)).append(" ]; then\n");
        sb.append("  if [ -f ").append(RootShell.quote(WirelessAdbScripts.LEGACY_DIR + "/config.env")).append(" ]; then\n");
        sb.append("    ADB_PORT=25555; TS_IFACE=tailscale0; ALLOW_IPV4=''; ALLOW_IPV6=''; CHAIN_NAME=TS_ADB_IN\n");
        sb.append("    . ").append(RootShell.quote(WirelessAdbScripts.LEGACY_DIR + "/config.env")).append(" 2>/dev/null || true\n");
        sb.append("    cat <<EOF > ").append(RootShell.quote(WirelessAdbScripts.CONFIG_FILE)).append('\n');
        sb.append("# TailCtl Wireless ADB configuration (migrated from legacy path)\n");
        sb.append("ADB_PORT=${ADB_PORT:-25555}\n");
        sb.append("TS_IFACE=${TS_IFACE:-tailscale0}\n");
        sb.append("ALLOW_MODE=custom\n");
        sb.append("ALLOW_IPV4=\"${ALLOW_IPV4}\"\n");
        sb.append("ALLOW_IPV6=\"${ALLOW_IPV6}\"\n");
        sb.append("ALLOW_PEERS=\"\"\n");
        sb.append("AUTO_OFF_MIN=120\n");
        sb.append("CHAIN_NAME=${CHAIN_NAME:-TS_ADB_IN}\n");
        sb.append("EOF\n");
        sb.append("  else\n");
        sb.append("    cat <<'EOF' > ").append(RootShell.quote(WirelessAdbScripts.CONFIG_FILE)).append('\n');
        sb.append("# TailCtl Wireless ADB configuration\n");
        sb.append("ADB_PORT=25555\n");
        sb.append("TS_IFACE=tailscale0\n");
        sb.append("ALLOW_MODE=tailnet\n");
        sb.append("ALLOW_IPV4=\"100.64.0.0/10\"\n");
        sb.append("ALLOW_IPV6=\"fd7a:115c:a1e0::/48\"\n");
        sb.append("ALLOW_PEERS=\"\"\n");
        sb.append("AUTO_OFF_MIN=120\n");
        sb.append("CHAIN_NAME=TS_ADB_IN\n");
        sb.append("EOF\n");
        sb.append("  fi\n");
        sb.append("  chmod 600 ").append(RootShell.quote(WirelessAdbScripts.CONFIG_FILE)).append('\n');
        sb.append("fi\n");
        sb.append("echo '").append(WirelessAdbScripts.SCRIPT_VERSION).append("' > ")
          .append(RootShell.quote(WirelessAdbScripts.VERSION_FILE)).append('\n');
        sb.append("chmod 600 ").append(RootShell.quote(WirelessAdbScripts.VERSION_FILE)).append('\n');
        return RootShell.run(sb.toString(), 12);
    }

    private static void appendWriteFile(StringBuilder sb, String path, String content, String mode) {
        String marker = "TAILCTL_EOF_93F2A";
        sb.append("cat <<'").append(marker).append("' > ").append(RootShell.quote(path)).append('\n');
        sb.append(content);
        if (!content.endsWith("\n")) sb.append('\n');
        sb.append(marker).append('\n');
        sb.append("chmod ").append(mode).append(' ').append(RootShell.quote(path)).append('\n');
    }

    public static AdbStatus fetchStatus() {
        AdbStatus st = new AdbStatus();
        RootShell.Result init = ensureScriptsInstalled();
        if (init.exitCode == -2) {
            st.rootAvailable = false;
            st.errorMessage = init.stderr;
            return st;
        }
        if (!init.ok()) {
            st.installed = false;
            st.errorMessage = init.combined();
            return st;
        }

        RootShell.Result r = RootShell.run(WirelessAdbScripts.STATUS_SH + " --json", 8);
        if (r.exitCode == -2) {
            st.rootAvailable = false;
            st.errorMessage = r.stderr;
            return st;
        }
        String out = r.stdout == null ? "" : r.stdout.trim();
        int jsonStart = out.indexOf('{');
        if (jsonStart < 0) {
            st.installed = true;
            st.errorMessage = r.combined().isEmpty() ? "无法解析无线 ADB 状态" : r.combined();
            return st;
        }
        try {
            JSONObject o = new JSONObject(out.substring(jsonStart));
            st.installed = true;
            st.enabled = o.optBoolean("enabled", false);
            st.port = o.optInt("port", 25555);
            st.propPort = o.optString("prop_port", "");
            st.listening = o.optBoolean("listening", false);
            st.adbdState = o.optString("adbd", "");
            st.tailscaleV4 = o.optString("tailscale_v4", "");
            st.tailscaleV6 = o.optString("tailscale_v6", "");
            st.fwV4 = o.optBoolean("fw_v4", false);
            st.fwV6 = o.optBoolean("fw_v6", false);
            st.fwV6State = o.optString("fw_v6_state", st.fwV6 ? "on" : "off");
            st.allowMode = o.optString("allow_mode", "tailnet");
            st.allowV4 = o.optString("allow_v4", "");
            st.allowV6 = o.optString("allow_v6", "");
            st.allowPeers = o.optString("allow_peers", "");
            st.autoOffMin = o.optInt("auto_off_min", 120);
            st.autoOffAt = o.optLong("auto_off_at", 0);
            st.remainingSec = o.optLong("remaining_sec", 0);
            st.adbKeysCount = o.optInt("adb_keys_count", 0);
        } catch (Throwable e) {
            st.installed = true;
            st.errorMessage = "状态 JSON 解析失败：" + e.getMessage();
        }
        return st;
    }

    public static final String AUTO_STARTED_TS_FLAG = "/data/adb/tailscale/run/adb_autostarted_ts";
    public static final String TAG_STOPPED_TAILSCALE = "TAILCTL_ALSO_STOPPED_TS";

    public interface StageListener {
        void onStage(String text);
    }

    public static RootShell.Result enable() {
        return enable(null);
    }

    /**
     * Enables Tailscale-only Wireless ADB. If tailscaled is stopped (or tailscale0 has no IPv4 yet),
     * automatically starts tailscaled first and waits up to ~15 s for tailscale0 to become ready.
     */
    public static RootShell.Result enable(StageListener listener) {
        RootShell.Result init = ensureScriptsInstalled();
        if (!init.ok()) return init;

        boolean startedDaemonHere = false;
        AdbStatus pre = fetchStatus();
        if (!pre.tailscaleReady()) {
            TailscaleModels.StatusSnapshot snap = TailscaleClient.fetchStatus();
            if (!snap.rootAvailable) {
                return new RootShell.Result(-2, "", "未获取到 Root 权限");
            }
            if (!snap.moduleInstalled) {
                return new RootShell.Result(1, "", snap.modulePendingReboot
                        ? "tailscale-daemon 模块待重启生效"
                        : "尚未安装 tailscale-daemon 模块");
            }
            if (!snap.daemonRunning) {
                if (listener != null) listener.onStage("启动 Tailscale…");
                RootShell.Result sr = TailscaleClient.startDaemon();
                if (sr.exitCode == -2) return sr;
                startedDaemonHere = true;
            } else if ("Sleeping".equalsIgnoreCase(snap.backendState)) {
                if (listener != null) listener.onStage("唤醒 Tailscale…");
                RootShell.run(
                        "if [ -f '/data/adb/modules/tailscale-daemon/sleepguard.sh' ]; then " +
                        "  sh '/data/adb/modules/tailscale-daemon/sleepguard.sh' thaw >/dev/null 2>&1; " +
                        "else " +
                        "  [ -w /sys/fs/cgroup/tailscale/cgroup.freeze ] && echo 0 > /sys/fs/cgroup/tailscale/cgroup.freeze 2>/dev/null; " +
                        "  rm -f '/data/adb/tailscale/run/frozen' 2>/dev/null; " +
                        "fi",
                        6
                );
            }

            if (listener != null) listener.onStage("等待 Tailscale…");
            AdbStatus waitSt = fetchStatus();
            for (int i = 0; i < 30 && !waitSt.tailscaleReady(); i++) {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { break; }
                waitSt = fetchStatus();
            }
            if (!waitSt.tailscaleReady()) {
                return new RootShell.Result(1, "", "已尝试启动 Tailscale，但 tailscale0 尚未拿到 IP，请打开 TailCtl 检查网络或登录状态");
            }

            TailscaleModels.StatusSnapshot afterTs = TailscaleClient.fetchStatus();
            if ("Running".equalsIgnoreCase(afterTs.backendState)) {
                MagicDnsHosts.syncAndFetchStatus(afterTs.daemonRunning, afterTs.backendState);
            }
        }

        if (listener != null) listener.onStage("开启 ADB…");
        RootShell.Result res = RootShell.run(WirelessAdbScripts.ENABLE_SH + " --wait", 16);
        if (res.ok() && startedDaemonHere) {
            RootShell.run("mkdir -p /data/adb/tailscale/run && echo 1 > " + RootShell.quote(AUTO_STARTED_TS_FLAG), 4);
        }
        return res;
    }

    public static RootShell.Result disable() {
        return disable(null);
    }

    /**
     * Disables Wireless ADB. If tailscaled was auto-started by enabling Wireless ADB earlier
     * (indicated by AUTO_STARTED_TS_FLAG), symmetrically stops tailscaled too.
     */
    public static RootShell.Result disable(StageListener listener) {
        RootShell.Result init = ensureScriptsInstalled();
        if (!init.ok()) return init;
        RootShell.Result res = RootShell.run(WirelessAdbScripts.DISABLE_SH + " --wait", 16);
        RootShell.Result chk = RootShell.run(
                "if [ -f " + RootShell.quote(AUTO_STARTED_TS_FLAG) + " ]; then " +
                "  rm -f " + RootShell.quote(AUTO_STARTED_TS_FLAG) + "; echo YES; " +
                "else echo NO; fi",
                4
        );
        if (chk.ok() && "YES".equals(chk.stdout.trim())) {
            if (listener != null) listener.onStage("关闭 Tailscale…");
            TailscaleClient.stopDaemon();
            return new RootShell.Result(res.exitCode,
                    (res.stdout + "\n" + TAG_STOPPED_TAILSCALE).trim(),
                    res.stderr);
        }
        return res;
    }

    public static RootShell.Result saveConfig(AdbConfig cfg, boolean reloadIfEnabled) {
        if (cfg.port < 1024 || cfg.port > 65535) {
            return new RootShell.Result(1, "", "端口必须在 1024 ~ 65535 之间");
        }
        if (cfg.autoOffMin < 0 || cfg.autoOffMin > 1440) {
            return new RootShell.Result(1, "", "自动关闭时间超出允许范围");
        }

        String normV4 = normalizeCidrList(cfg.allowV4, false);
        if (normV4 == null) {
            return new RootShell.Result(1, "", "IPv4 白名单格式无效（示例：100.64.0.0/10 或 100.x.x.x/32，多个用空格分隔）");
        }
        String normV6 = normalizeCidrList(cfg.allowV6, true);
        if (normV6 == null) {
            return new RootShell.Result(1, "", "IPv6 白名单格式无效（示例：fd7a:115c:a1e0::/48，多个用空格分隔）");
        }
        if (normV4.isEmpty() && normV6.isEmpty()) {
            return new RootShell.Result(1, "", "IPv4 与 IPv6 白名单不能同时为空");
        }

        String mode = ("peers".equals(cfg.allowMode) || "custom".equals(cfg.allowMode)) ? cfg.allowMode : "tailnet";
        String safePeers = sanitizeSimpleTokens(cfg.allowPeers);

        RootShell.Result init = ensureScriptsInstalled();
        if (!init.ok()) return init;

        String confText =
                "# TailCtl Wireless ADB configuration\n" +
                "ADB_PORT=" + cfg.port + "\n" +
                "TS_IFACE=tailscale0\n" +
                "ALLOW_MODE=" + mode + "\n" +
                "ALLOW_IPV4=\"" + normV4 + "\"\n" +
                "ALLOW_IPV6=\"" + normV6 + "\"\n" +
                "ALLOW_PEERS=\"" + safePeers + "\"\n" +
                "AUTO_OFF_MIN=" + cfg.autoOffMin + "\n" +
                "CHAIN_NAME=TS_ADB_IN\n";

        StringBuilder sb = new StringBuilder();
        sb.append("set -eu\n");
        appendWriteFile(sb, WirelessAdbScripts.CONFIG_FILE, confText, "0600");
        RootShell.Result wr = RootShell.run(sb.toString(), 8);
        if (!wr.ok()) return wr;

        if (reloadIfEnabled) {
            return RootShell.run(WirelessAdbScripts.ENABLE_SH + " --wait", 16);
        }
        return wr;
    }

    public static List<PubKeyEntry> listAuthorizedKeys() {
        List<PubKeyEntry> out = new ArrayList<>();
        RootShell.Result r = RootShell.run(
                "if [ -f /data/misc/adb/adb_keys ]; then cat /data/misc/adb/adb_keys 2>/dev/null; fi",
                6
        );
        if (!r.ok() || r.stdout.trim().isEmpty()) return out;
        String[] lines = r.stdout.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\s+", 2);
            String body = parts[0];
            String label = parts.length > 1 ? parts[1].trim() : "未命名主机";
            String preview = body.length() > 14 ? (body.substring(0, 10) + "…" + body.substring(body.length() - 4)) : body;
            out.add(new PubKeyEntry(label, preview));
        }
        return out;
    }

    public static List<TailscaleModels.ReceivedFile> listTaildropPubFiles() {
        List<TailscaleModels.ReceivedFile> all = TailscaleClient.listReceivedFiles();
        List<TailscaleModels.ReceivedFile> pubs = new ArrayList<>();
        for (TailscaleModels.ReceivedFile rf : all) {
            String lower = rf.name.toLowerCase();
            if (lower.endsWith(".pub") || lower.contains("adbkey")) {
                pubs.add(rf);
            }
        }
        return pubs;
    }

    public static RootShell.Result importAdbPublicKeyFromPath(String fullPath, boolean restartAdbdIfEnabled) {
        RootShell.Result r = RootShell.run("cat " + RootShell.quote(fullPath), 6);
        if (!r.ok()) {
            return new RootShell.Result(1, "", "读取文件失败：" + r.combined());
        }
        return importAdbPublicKey(r.stdout, restartAdbdIfEnabled);
    }

    public static RootShell.Result importAdbPublicKey(String rawText, boolean restartAdbdIfEnabled) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return new RootShell.Result(1, "", "公钥内容为空");
        }
        String firstLine = "";
        for (String ln : rawText.replace("\r", "").split("\n")) {
            String t = ln.trim();
            if (!t.isEmpty()) {
                firstLine = t;
                break;
            }
        }
        if (firstLine.isEmpty()) {
            return new RootShell.Result(1, "", "未找到有效公钥行");
        }
        String[] parts = firstLine.split("\\s+", 2);
        String b64 = parts[0];
        if (!SAFE_B64.matcher(b64).matches()) {
            return new RootShell.Result(1, "", "不是有效的 Android adbkey.pub 公钥格式（请复制电脑 ~/.android/adbkey.pub 完整内容）");
        }
        String comment = parts.length > 1 ? parts[1].replaceAll("[^A-Za-z0-9._@\\-]", "") : "imported@tailctl";
        if (comment.isEmpty()) comment = "imported@tailctl";
        String cleanLine = b64 + " " + comment;

        // Deduplicate by base64 key body, then append safely and fix owner/mode/SELinux context
        String script =
                "set -eu\n" +
                "KEY_FILE=/data/misc/adb/adb_keys\n" +
                "KEY_BODY=" + RootShell.quote(b64) + "\n" +
                "KEY_LINE=" + RootShell.quote(cleanLine) + "\n" +
                "mkdir -p /data/misc/adb\n" +
                "touch \"$KEY_FILE\"\n" +
                "if grep -Fq \"$KEY_BODY\" \"$KEY_FILE\" 2>/dev/null; then\n" +
                "  echo ALREADY_EXISTS\n" +
                "  exit 0\n" +
                "fi\n" +
                "printf '%s\\n' \"$KEY_LINE\" >> \"$KEY_FILE\"\n" +
                "chown 1000:2000 \"$KEY_FILE\" 2>/dev/null || chown system:shell \"$KEY_FILE\" 2>/dev/null || true\n" +
                "chmod 640 \"$KEY_FILE\"\n" +
                "restorecon \"$KEY_FILE\" 2>/dev/null || chcon u:object_r:adb_keys_file:s0 \"$KEY_FILE\" 2>/dev/null || true\n" +
                "echo IMPORTED\n";

        RootShell.Result r = RootShell.run(script, 8);
        if (!r.ok()) return r;
        if (r.stdout.contains("ALREADY_EXISTS")) {
            return new RootShell.Result(0, "ALREADY_EXISTS", "");
        }
        if (restartAdbdIfEnabled) {
            RootShell.run(WirelessAdbScripts.ENABLE_SH + " --wait --force-restart", 16);
        }
        return new RootShell.Result(0, "IMPORTED:" + comment, "");
    }

    public static String readDiagnosticLog() {
        ensureScriptsInstalled();
        String cmd =
                "echo '=== status ==='; " + WirelessAdbScripts.STATUS_SH + " 2>&1; " +
                "echo ''; echo '=== action.log ==='; " +
                "if [ -f " + RootShell.quote(WirelessAdbScripts.LOG_FILE) + " ]; then tail -n 80 " + RootShell.quote(WirelessAdbScripts.LOG_FILE) + " 2>&1; else echo '（暂无操作日志）'; fi";
        RootShell.Result r = RootShell.run(cmd, 8);
        String out = r.combined();
        return out.isEmpty() ? "（暂无输出）" : out;
    }

    public static void requestTileSync(Context context) {
        WirelessAdbTileService.requestSync(context);
    }

    private static String normalizeCidrList(String raw, boolean isV6) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] parts = raw.trim().replace(',', ' ').split("\\s+");
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            String tok = p.trim();
            if (tok.isEmpty()) continue;
            if (isV6) {
                if (!SAFE_CIDR_V6.matcher(tok).matches() || !tok.contains(":")) return null;
            } else {
                if (!SAFE_CIDR_V4.matcher(tok).matches()) return null;
            }
            if (out.length() > 0) out.append(' ');
            out.append(tok);
        }
        return out.toString();
    }

    private static String sanitizeSimpleTokens(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] parts = raw.trim().replace(',', ' ').split("\\s+");
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            String clean = p.replaceAll("[^A-Za-z0-9._\\-]", "");
            if (clean.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(clean);
        }
        return out.toString();
    }
}
