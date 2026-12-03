package com.aiprojects.tailctl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Graphical dialogs for configuring Tailscale Wireless ADB (port, peer/CIDR whitelist, auto-off timer)
 * and importing host adbkey.pub files without a USB cable.
 */
public final class WirelessAdbDialogs {

    public interface ConfigSaveCallback {
        void onSave(WirelessAdbController.AdbConfig cfg);
    }

    public interface PubKeyImportCallback {
        void onImportText(String keyText);
        void onImportTaildropFile(TailscaleModels.ReceivedFile file);
        void onPickFileFromSystem();
    }

    public static void showConfigDialog(
            final Activity activity,
            final ThemeTokens t,
            final WirelessAdbController.AdbStatus current,
            final List<TailscaleModels.PeerNode> peers,
            final ConfigSaveCallback callback) {

        ScrollView sv = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(t.dp(20), t.dp(12), t.dp(20), t.dp(8));
        sv.addView(box);

        // 1) Port
        box.addView(makeLabel(activity, t, "监听端口（1024 ~ 65535，推荐使用非标准端口如 25555）"));
        final EditText portEt = new EditText(activity);
        portEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        portEt.setText(String.valueOf(current.port > 0 ? current.port : 25555));
        portEt.setSingleLine(true);
        box.addView(portEt);

        // 2) Auto-off timer
        box.addView(makeLabel(activity, t, "自动关闭倒计时（防止忘记关闭影响风控）"));
        final int[] timerValues = {30, 120, 240, 0};
        final String[] timerLabels = {"30 分钟后自动关闭", "2 小时后自动关闭（推荐）", "4 小时后自动关闭", "不自动关闭（手动关）"};
        final RadioGroup timerGroup = new RadioGroup(activity);
        timerGroup.setOrientation(RadioGroup.VERTICAL);
        int selectedTimerIdx = 1;
        for (int i = 0; i < timerValues.length; i++) {
            RadioButton rb = new RadioButton(activity);
            rb.setId(2000 + i);
            rb.setText(timerLabels[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            timerGroup.addView(rb);
            if (timerValues[i] == current.autoOffMin) {
                selectedTimerIdx = i;
            }
        }
        timerGroup.check(2000 + selectedTimerIdx);
        box.addView(timerGroup);

        // 3) Whitelist mode
        box.addView(makeLabel(activity, t, "防火墙放行范围（仅限 tailscale0 网卡入站，其余一律丢弃）"));
        final RadioGroup modeGroup = new RadioGroup(activity);
        modeGroup.setOrientation(RadioGroup.VERTICAL);

        final RadioButton rbPeers = new RadioButton(activity);
        rbPeers.setId(3001);
        rbPeers.setText("仅放行勾选的 Tailnet 设备（最严格）");
        rbPeers.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        modeGroup.addView(rbPeers);

        final RadioButton rbTailnet = new RadioButton(activity);
        rbTailnet.setId(3002);
        rbTailnet.setText("放行整个 Tailnet（100.64.0.0/10 与 IPv6 Tailnet）");
        rbTailnet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        modeGroup.addView(rbTailnet);

        final RadioButton rbCustom = new RadioButton(activity);
        rbCustom.setId(3003);
        rbCustom.setText("自定义 IPv4 / IPv6 CIDR（空格分隔）");
        rbCustom.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        modeGroup.addView(rbCustom);
        box.addView(modeGroup);

        // Peer checkboxes container
        final LinearLayout peerBox = new LinearLayout(activity);
        peerBox.setOrientation(LinearLayout.VERTICAL);
        peerBox.setPadding(t.dp(12), t.dp(6), t.dp(4), t.dp(6));

        Set<String> existingV4 = splitToSet(current.allowV4);
        Set<String> existingPeers = splitToSet(current.allowPeers);
        final List<CheckBox> peerChecks = new ArrayList<>();
        final List<TailscaleModels.PeerNode> peerModels = new ArrayList<>();
        int matchedPeerCount = 0;

        if (peers != null && !peers.isEmpty()) {
            for (TailscaleModels.PeerNode p : peers) {
                if (p.ipv4 == null || p.ipv4.isEmpty()) continue;
                CheckBox cb = new CheckBox(activity);
                String tag = p.targetName() + "  (" + p.ipv4 + (p.os.isEmpty() ? "" : ", " + p.os) + ")";
                cb.setText(tag);
                cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                boolean preChecked = existingV4.contains(p.ipv4 + "/32")
                        || existingV4.contains(p.ipv4)
                        || existingPeers.contains(p.targetName());
                if (preChecked) matchedPeerCount++;
                cb.setChecked(preChecked);
                peerBox.addView(cb);
                peerChecks.add(cb);
                peerModels.add(p);
            }
        }
        if (peerChecks.isEmpty()) {
            TextView emptyTv = new TextView(activity);
            emptyTv.setText("当前未拉取到 Tailnet 节点，请先启动 Tailscale 或选择其他模式。");
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            emptyTv.setTextColor(t.onSurfaceVariant);
            peerBox.addView(emptyTv);
        }
        box.addView(peerBox);

        // Custom CIDR inputs container
        final LinearLayout customBox = new LinearLayout(activity);
        customBox.setOrientation(LinearLayout.VERTICAL);
        customBox.setPadding(t.dp(8), t.dp(6), t.dp(4), t.dp(6));

        customBox.addView(makeSmallHint(activity, t, "IPv4 CIDR（例如 100.64.0.0/10 或 100.x.x.x/32，多个用空格分隔）"));
        final EditText v4Et = new EditText(activity);
        v4Et.setText(current.allowV4);
        v4Et.setSingleLine(true);
        v4Et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        customBox.addView(v4Et);

        customBox.addView(makeSmallHint(activity, t, "IPv6 CIDR（留空则封禁所有 IPv6 访问该端口）"));
        final EditText v6Et = new EditText(activity);
        v6Et.setText(current.allowV6);
        v6Et.setSingleLine(true);
        v6Et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        customBox.addView(v6Et);
        box.addView(customBox);

        // Decide initial mode: if migrated custom CIDRs match peer(s), pre-select peers mode
        int initialModeId;
        if ("peers".equals(current.allowMode)) {
            initialModeId = 3001;
        } else if ("tailnet".equals(current.allowMode)) {
            initialModeId = 3002;
        } else if (matchedPeerCount > 0 && matchedPeerCount == existingV4.size()) {
            initialModeId = 3001;
        } else {
            initialModeId = 3003;
        }
        modeGroup.check(initialModeId);

        final Runnable updateVisibility = new Runnable() {
            @Override
            public void run() {
                int id = modeGroup.getCheckedRadioButtonId();
                peerBox.setVisibility(id == 3001 ? View.VISIBLE : View.GONE);
                customBox.setVisibility(id == 3003 ? View.VISIBLE : View.GONE);
            }
        };
        modeGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                updateVisibility.run();
            }
        });
        updateVisibility.run();

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Tailscale 无线 ADB 设置")
                .setView(sv)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();

        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int port;
                        try {
                            port = Integer.parseInt(portEt.getText().toString().trim());
                        } catch (Throwable e) {
                            Toast.makeText(activity, "请输入有效的数字端口", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (port < 1024 || port > 65535) {
                            Toast.makeText(activity, "端口必须在 1024 ~ 65535 之间", Toast.LENGTH_SHORT).show();
                            return;
                        }

                        WirelessAdbController.AdbConfig cfg = new WirelessAdbController.AdbConfig();
                        cfg.port = port;
                        int tIdx = timerGroup.getCheckedRadioButtonId() - 2000;
                        cfg.autoOffMin = (tIdx >= 0 && tIdx < timerValues.length) ? timerValues[tIdx] : 120;

                        int mId = modeGroup.getCheckedRadioButtonId();
                        if (mId == 3001) {
                            StringBuilder sbV4 = new StringBuilder();
                            StringBuilder sbV6 = new StringBuilder();
                            StringBuilder sbNames = new StringBuilder();
                            for (int i = 0; i < peerChecks.size(); i++) {
                                if (!peerChecks.get(i).isChecked()) continue;
                                TailscaleModels.PeerNode pn = peerModels.get(i);
                                if (!pn.ipv4.isEmpty()) {
                                    if (sbV4.length() > 0) sbV4.append(' ');
                                    sbV4.append(pn.ipv4).append("/32");
                                }
                                if (!pn.ipv6.isEmpty()) {
                                    if (sbV6.length() > 0) sbV6.append(' ');
                                    sbV6.append(pn.ipv6).append("/128");
                                }
                                if (sbNames.length() > 0) sbNames.append(' ');
                                sbNames.append(pn.targetName());
                            }
                            if (sbV4.length() == 0 && sbV6.length() == 0) {
                                Toast.makeText(activity, "请至少勾选一台允许连接的设备", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            cfg.allowMode = "peers";
                            cfg.allowV4 = sbV4.toString();
                            cfg.allowV6 = sbV6.toString();
                            cfg.allowPeers = sbNames.toString();
                        } else if (mId == 3002) {
                            cfg.allowMode = "tailnet";
                            cfg.allowV4 = WirelessAdbScripts.DEFAULT_TAILNET_V4;
                            cfg.allowV6 = WirelessAdbScripts.DEFAULT_TAILNET_V6;
                            cfg.allowPeers = "";
                        } else {
                            cfg.allowMode = "custom";
                            cfg.allowV4 = v4Et.getText().toString().trim();
                            cfg.allowV6 = v6Et.getText().toString().trim();
                            cfg.allowPeers = "";
                            if (cfg.allowV4.isEmpty() && cfg.allowV6.isEmpty()) {
                                Toast.makeText(activity, "IPv4 与 IPv6 白名单不能同时为空", Toast.LENGTH_SHORT).show();
                                return;
                            }
                        }

                        dialog.dismiss();
                        callback.onSave(cfg);
                    }
                });
            }
        });
        dialog.show();
    }

    public static void showPubKeyDialog(
            final Activity activity,
            final ThemeTokens t,
            final List<WirelessAdbController.PubKeyEntry> authorizedKeys,
            final List<TailscaleModels.ReceivedFile> taildropPubs,
            final PubKeyImportCallback callback) {

        ScrollView sv = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(t.dp(20), t.dp(12), t.dp(20), t.dp(8));
        sv.addView(box);

        TextView guide = new TextView(activity);
        guide.setText("若新电脑从未插线授权本机，把电脑 ~/.android/adbkey.pub 通过 Taildrop 发到手机或直接粘贴导入，即可免数据线通过 ADB 认证。");
        guide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        guide.setTextColor(t.onSurfaceVariant);
        guide.setLineSpacing(t.dp(2), 1f);
        box.addView(guide);

        // Authorized keys list
        box.addView(makeLabel(activity, t, "本机已授权主机公钥（" + authorizedKeys.size() + "）"));
        if (authorizedKeys.isEmpty()) {
            box.addView(makeSmallHint(activity, t, "暂无已授权公钥"));
        } else {
            StringBuilder kb = new StringBuilder();
            for (int i = 0; i < authorizedKeys.size(); i++) {
                WirelessAdbController.PubKeyEntry e = authorizedKeys.get(i);
                if (i > 0) kb.append('\n');
                kb.append("• ").append(e.label).append("  (").append(e.preview).append(')');
            }
            TextView kv = new TextView(activity);
            kv.setText(kb.toString());
            kv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            kv.setTypeface(Typeface.MONOSPACE);
            kv.setTextColor(t.onSurface);
            kv.setBackground(t.roundedRect(t.surfaceContainer, 12f));
            kv.setPadding(t.dp(10), t.dp(8), t.dp(10), t.dp(8));
            box.addView(kv);
        }

        final AlertDialog[] holder = new AlertDialog[1];

        // Taildrop detected .pub files
        if (taildropPubs != null && !taildropPubs.isEmpty()) {
            box.addView(makeLabel(activity, t, "从 Taildrop 已收文件一键导入"));
            for (final TailscaleModels.ReceivedFile rf : taildropPubs) {
                TextView btn = t.pillButton(activity, "导入 " + rf.name, t.primaryContainer, t.onPrimaryContainer, false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = t.dp(6);
                btn.setLayoutParams(lp);
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        callback.onImportTaildropFile(rf);
                    }
                });
                box.addView(btn);
            }
        }

        // Paste input
        box.addView(makeLabel(activity, t, "或直接粘贴 adbkey.pub 内容"));
        final EditText keyEt = new EditText(activity);
        keyEt.setHint("QAAA... user@hostname");
        keyEt.setMinLines(3);
        keyEt.setMaxLines(5);
        keyEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        keyEt.setTypeface(Typeface.MONOSPACE);
        box.addView(keyEt);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("免插线导入 ADB 公钥")
                .setView(sv)
                .setPositiveButton("导入粘贴的公钥", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String txt = keyEt.getText().toString().trim();
                        if (txt.isEmpty()) {
                            Toast.makeText(activity, "请先粘贴 adbkey.pub 内容", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        callback.onImportText(txt);
                    }
                })
                .setNeutralButton("从手机选择文件", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        callback.onPickFileFromSystem();
                    }
                })
                .setNegativeButton("关闭", null)
                .create();
        holder[0] = dialog;
        dialog.show();
    }

    private static TextView makeLabel(Activity activity, ThemeTokens t, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(t.onSurface);
        tv.setPadding(0, t.dp(12), 0, t.dp(4));
        return tv;
    }

    private static TextView makeSmallHint(Activity activity, ThemeTokens t, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.onSurfaceVariant);
        tv.setPadding(0, t.dp(4), 0, t.dp(2));
        return tv;
    }

    private static Set<String> splitToSet(String s) {
        Set<String> set = new HashSet<>();
        if (s == null || s.trim().isEmpty()) return set;
        for (String tok : s.trim().replace(',', ' ').split("\\s+")) {
            if (!tok.isEmpty()) set.add(tok.trim());
        }
        return set;
    }
}
