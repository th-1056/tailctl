package com.aiprojects.tailctl;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class TailscaleModels {

    public static final class StatusSnapshot {
        public boolean rootAvailable = true;
        public boolean moduleInstalled = true;
        public boolean modulePendingReboot = false;
        public boolean daemonRunning = false;
        public String backendState = "Stopped";
        public String version = "";
        public String authUrl = "";
        public String tailnetName = "";
        public String magicDnsSuffix = "";
        public String accountLogin = "";
        public String selfHostName = "android";
        public String selfDnsName = "";
        public String selfIpv4 = "";
        public String selfIpv6 = "";
        public String selfRelay = "";
        public String activeExitNodeId = "";
        public String activeExitNodeName = "";
        public List<String> health = new ArrayList<>();
        public List<PeerNode> peers = new ArrayList<>();
        public String errorMessage = "";
    }

    public static final class PeerNode {
        public String id = "";
        public String hostName = "";
        public String dnsName = "";
        public String os = "";
        public String ipv4 = "";
        public String ipv6 = "";
        public boolean online = false;
        public boolean active = false;
        public String curAddr = "";
        public String relay = "";
        public long rxBytes = 0;
        public long txBytes = 0;
        public boolean isExitNode = false;
        public boolean exitNodeOption = false;
        public String lastPingText = "";

        public String shortDns() {
            if (dnsName == null) return "";
            return dnsName.endsWith(".") ? dnsName.substring(0, dnsName.length() - 1) : dnsName;
        }

        public String targetName() {
            if (hostName != null && !hostName.isEmpty()) return hostName;
            return ipv4;
        }

        public String connectionSummary() {
            if (!online) return "离线";
            if (curAddr != null && !curAddr.isEmpty()) return "P2P 直连 · " + curAddr;
            if (relay != null && !relay.isEmpty()) return "中继 · " + relay.toUpperCase(Locale.US);
            return "在线";
        }
    }

    public static final class ReceivedFile {
        public final String name;
        public final String fullPath;
        public final long sizeBytes;
        public final long mtimeSeconds;

        public ReceivedFile(String name, String fullPath, long sizeBytes, long mtimeSeconds) {
            this.name = name;
            this.fullPath = fullPath;
            this.sizeBytes = sizeBytes;
            this.mtimeSeconds = mtimeSeconds;
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String formatEpochSec(long sec) {
        if (sec <= 0) return "";
        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        return sdf.format(new Date(sec * 1000L));
    }
}
