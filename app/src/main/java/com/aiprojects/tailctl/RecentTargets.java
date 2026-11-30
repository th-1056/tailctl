package com.aiprojects.tailctl;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Persists the 3 most recently used Taildrop target devices (MRU)
 * and sorts peer lists so recent targets appear at the top (1st, 2nd, 3rd).
 */
public final class RecentTargets {

    private static final String PREFS = "tailctl_prefs";
    private static final String KEY_RECENT = "recent_drop_targets";
    public static final int MAX_RECENT = 3;

    public static List<String> load(Context ctx) {
        List<String> list = new ArrayList<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_RECENT, "");
        if (raw == null || raw.trim().isEmpty()) return list;
        for (String part : raw.split("\n")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !containsIgnoreCase(list, trimmed)) {
                list.add(trimmed);
                if (list.size() >= MAX_RECENT) break;
            }
        }
        return list;
    }

    public static void record(Context ctx, String targetName) {
        if (targetName == null || targetName.trim().isEmpty()) return;
        String clean = targetName.trim();
        List<String> list = load(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).equalsIgnoreCase(clean)) {
                list.remove(i);
            }
        }
        list.add(0, clean);
        while (list.size() > MAX_RECENT) {
            list.remove(list.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(list.get(i));
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_RECENT, sb.toString())
                .apply();
    }

    public static int recentRank(List<String> recent, String targetName) {
        if (recent == null || targetName == null) return -1;
        for (int i = 0; i < recent.size(); i++) {
            if (recent.get(i).equalsIgnoreCase(targetName)) return i;
        }
        return -1;
    }

    public static List<TailscaleModels.PeerNode> sortPeersForDrop(Context ctx, List<TailscaleModels.PeerNode> peers) {
        List<TailscaleModels.PeerNode> sorted = new ArrayList<>();
        if (peers == null) return sorted;
        sorted.addAll(peers);
        final List<String> recent = load(ctx);
        if (recent.isEmpty()) return sorted;

        Collections.sort(sorted, new Comparator<TailscaleModels.PeerNode>() {
            @Override
            public int compare(TailscaleModels.PeerNode a, TailscaleModels.PeerNode b) {
                int ra = recentRank(recent, a.targetName());
                int rb = recentRank(recent, b.targetName());
                boolean aRec = ra >= 0;
                boolean bRec = rb >= 0;
                if (aRec && bRec) return Integer.compare(ra, rb);
                if (aRec) return -1;
                if (bRec) return 1;
                if (a.online != b.online) return a.online ? -1 : 1;
                if (a.active != b.active) return a.active ? -1 : 1;
                return a.targetName().compareToIgnoreCase(b.targetName());
            }
        });
        return sorted;
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        for (String item : list) {
            if (item.equalsIgnoreCase(value)) return true;
        }
        return false;
    }
}
