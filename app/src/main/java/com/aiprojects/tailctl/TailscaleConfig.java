package com.aiprojects.tailctl;

/**
 * Reads and writes the on-device switches in /data/adb/tailscale/config.env that control how
 * tailscaled lives on the phone: boot autostart and screen-off sleep (see module/sleepguard.sh).
 */
public final class TailscaleConfig {

    public static final class Flags {
        public boolean autostartOnBoot = true;
        public boolean sleepGuard = true;
        public boolean watcherRunning = false;
        public boolean frozen = false;
        public boolean scriptPresent = false;
    }

    private static final String MOD_SG = TailscaleClient.MOD_DIR + "/sleepguard.sh";

    public static Flags fetch() {
        String cmd =
                "AUTOSTART_ON_BOOT=1; SLEEP_GUARD=1; " +
                "[ -f " + RootShell.quote(TailscaleClient.CONFIG_ENV) + " ] && . " + RootShell.quote(TailscaleClient.CONFIG_ENV) + " 2>/dev/null; " +
                "echo \"CFG_AUTO=${AUTOSTART_ON_BOOT:-1}\"; echo \"CFG_SLEEP=${SLEEP_GUARD:-1}\"; " +
                "if [ -f " + RootShell.quote(MOD_SG) + " ]; then echo CFG_SCRIPT=1; sh " + RootShell.quote(MOD_SG) + " status | sed 's/^/CFG_ST /'; else echo CFG_SCRIPT=0; fi";
        RootShell.Result r = RootShell.run(cmd, 6);
        Flags f = new Flags();
        for (String line : r.stdout.split("\n")) {
            String s = line.trim();
            if (s.startsWith("CFG_AUTO=")) f.autostartOnBoot = !"0".equals(s.substring(9));
            else if (s.startsWith("CFG_SLEEP=")) f.sleepGuard = !"0".equals(s.substring(10));
            else if (s.startsWith("CFG_SCRIPT=")) f.scriptPresent = "1".equals(s.substring(11));
            else if (s.startsWith("CFG_ST ")) {
                f.watcherRunning = s.contains("watcher=running");
                f.frozen = s.contains("state=frozen");
            }
        }
        return f;
    }

    private static String setKeyCmd(String key, String val) {
        return "CFG=" + RootShell.quote(TailscaleClient.CONFIG_ENV) + "; " +
               "mkdir -p " + RootShell.quote(TailscaleClient.DATA_DIR) + " 2>/dev/null; " +
               "if [ -f \"$CFG\" ] && grep -q '^" + key + "=' \"$CFG\" 2>/dev/null; then " +
               "  sed -i 's/^" + key + "=.*/" + key + "=" + val + "/' \"$CFG\"; " +
               "else " +
               "  printf '\\n" + key + "=" + val + "\\n' >> \"$CFG\"; chmod 644 \"$CFG\"; " +
               "fi; ";
    }

    public static RootShell.Result setAutostart(boolean on) {
        return RootShell.run(setKeyCmd("AUTOSTART_ON_BOOT", on ? "1" : "0"), 6);
    }

    /** Persists SLEEP_GUARD and applies it right away when the module ships sleepguard.sh. */
    public static RootShell.Result setSleepGuard(boolean on) {
        String apply = "if [ -f " + RootShell.quote(MOD_SG) + " ]; then sh " + RootShell.quote(MOD_SG) + (on ? " start" : " stop") + " >/dev/null 2>&1; fi; ";
        return RootShell.run(setKeyCmd("SLEEP_GUARD", on ? "1" : "0") + apply, 8);
    }
}
