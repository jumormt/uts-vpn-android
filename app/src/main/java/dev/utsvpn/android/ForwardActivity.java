package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public final class ForwardActivity extends Activity {
    private RuleStore store;
    private List<ForwardRule> rules;
    private final List<Runnable> indicators = new ArrayList<>();
    private final Handler ui = new Handler(android.os.Looper.getMainLooper());
    private Button toggle;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            toggle.setText(ForwardService.running() ? R.string.halt : R.string.run);
            for (Runnable update : indicators) update.run();
            ui.postDelayed(this, 700);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.forwards);
        store = new RuleStore(this);
        rules = store.read();
        toggle = findViewById(R.id.toggle);
        toggle.setOnClickListener(v -> {
            if (ForwardService.running()) {
                stopService(new Intent(this, ForwardService.class));
            } else if (rules.stream().noneMatch(ForwardRule::enabled)) {
                message(text("Add and enable a rule first", "请先添加并启用一条规则"));
            } else if (ForwardService.currentVpn(this) == null) {
                message(text("Connect your VPN first", "请先连接学校 VPN，再启动转发"));
            } else {
                new AlertDialog.Builder(this).setTitle(text("Start forwarding over this VPN?", "使用当前 VPN 启动转发？"))
                        .setMessage(text("Check the gateway in F5 Access. Forwarding stops if the VPN changes or disconnects.", "请确认 F5 Access 已连接学校网关。VPN 切换或断开时会停止转发。"))
                        .setPositiveButton(R.string.run, (d, w) -> {
                            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
                            }
                            startForegroundService(new Intent(this, ForwardService.class));
                        }).setNegativeButton(android.R.string.cancel, null).show();
            }
        });
        findViewById(R.id.key).setOnClickListener(this::showKey);
        findViewById(R.id.add).setOnClickListener(v -> edit(rules.size()));
        render();
    }

    @Override protected void onStart() { super.onStart(); refresh.run(); }
    @Override protected void onStop() { ui.removeCallbacks(refresh); super.onStop(); }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private void showKey(View view) {
        view.setEnabled(false);
        new Thread(() -> {
            try {
                String publicLine = PhoneKey.load("uts-forward-v1").publicLine();
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    view.setEnabled(true);
                    new AlertDialog.Builder(this).setTitle(text("Phone SSH public key", "手机 SSH 公钥"))
                            .setMessage(text("Register the public key with your administrator. The private key stays on your phone. Uninstalling removes it.\n\n", "复制公钥，按服务器管理员的流程登记到你的 SSH 账号。私钥只保存在本机。卸载后需要重新登记。\n\n")
                                    + Tunnel.fingerprint(publicLine.split(" ")[1]))
                            .setPositiveButton(text("Copy public key", "复制公钥"), (d, w) -> {
                                getSystemService(ClipboardManager.class).setPrimaryClip(
                                        ClipData.newPlainText(text("SSH public key", "SSH 公钥"), publicLine));
                                message(text("Public key copied", "已复制手机公钥"));
                            }).setNegativeButton(android.R.string.cancel, null).show();
                });
            } catch (Exception | LinkageError e) {
                ui.post(() -> { view.setEnabled(true); message(text("Android Keystore unavailable", "无法使用 Android 密钥库")); });
            }
        }, "public-key").start();
    }

    private void save() {
        store.save(rules);
        if (ForwardService.running()) startForegroundService(new Intent(this, ForwardService.class));
        render();
    }

    private void render() {
        LinearLayout list = findViewById(R.id.list);
        list.removeAllViews();
        indicators.clear();
        findViewById(R.id.add).setEnabled(rules.size() < ForwardRule.LIMIT);
        for (int i = 0; i < rules.size(); i++) {
            int index = i;
            ForwardRule r = rules.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.rule_card);
            card.setPadding(dp(16), dp(14), dp(16), dp(14));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(10);
            list.addView(card, params);
            card.setOnClickListener(v -> edit(index));
            TextView title = line(card, 18, 0xff113f43);
            title.setText(getString(R.string.rule_title, r.name(), r.ssh() ? "SSH" : text("Direct", "直连")));
            TextView destination = line(card, 14, 0xff465c59);
            String target = r.ssh() ? (r.user().isEmpty() ? "" : r.user() + "@") + r.host() + "  /  localhost" : r.host();
            destination.setText(getString(R.string.destination, String.valueOf(r.local()), target, String.valueOf(r.remote())));
            TextView status = line(card, 15, 0xff076452);
            Button trust = new Button(this);
            trust.setText(R.string.verify);
            card.addView(trust);
            trust.setOnClickListener(v -> verify(r));
            Runnable update = () -> {
                Tunnel t = ForwardService.get(r);
                String label = !r.enabled() ? text("Off", "已关闭") : t == null ? text("Ready", "待启动") : t.status();
                status.setText(label);
                status.setTextColor(!r.enabled() ? 0xff657672 : label.startsWith(text("Listening ·", "监听中 ·")) ? 0xff076452 : 0xff98501d);
                trust.setVisibility(t != null && t.pendingKey != null ? View.VISIBLE : View.GONE);
            };
            indicators.add(update);
            update.run();
        }
    }

    private TextView line(LinearLayout parent, int size, int color) {
        TextView text = new TextView(this);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setPadding(0, dp(3), 0, dp(3));
        parent.addView(text);
        return text;
    }

    private void verify(ForwardRule r) {
        Tunnel t = ForwardService.get(r);
        if (t == null || t.pendingKey == null || !r.equals(t.rule)) return;
        new AlertDialog.Builder(this).setTitle(r.endpoint())
                .setMessage(text("Compare the host fingerprint with an independent record from your administrator. Cancel if unsure.\n\n", "请通过管理员或已验证的设备独立核对服务器主机指纹。无法确认时请取消。\n\n")
                        + t.pendingKey.split(" ")[0] + "\n" + t.fingerprint)
                .setPositiveButton(text("Verified, trust host", "已核对并信任"), (d, w) -> {
                    if (ForwardService.get(r) == t && store.hostKey(r) == null) {
                        store.trust(r, t.pendingKey);
                        startForegroundService(new Intent(this, ForwardService.class));
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private EditText field(LinearLayout form, String hint, String value, boolean number) {
        line(form, 13, 0xff465c59).setText(hint);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(number ? InputType.TYPE_CLASS_NUMBER :
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(value);
        input.setHint(hint);
        form.addView(input);
        return input;
    }

    private static int port(EditText input, int fallback) {
        String s = input.getText().toString().trim();
        try { return s.isEmpty() ? fallback : Integer.parseInt(s); }
        catch (NumberFormatException e) { return 0; }
    }

    private void edit(int index) {
        ForwardRule r = index == rules.size() ? null : rules.get(index);
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22), dp(8), dp(22), 0);
        scroll.addView(form);
        CheckBox enabled = new CheckBox(this);
        enabled.setText(text("Enable this rule", "启用这条规则"));
        enabled.setChecked(r == null || r.enabled());
        form.addView(enabled);
        EditText name = field(form, text("Name", "名称"), r == null ? "" : r.name(), false);
        EditText host = field(form, text("Server address", "服务器地址"), r == null ? "" : r.host(), false);
        EditText local = field(form, text("Local port", "手机端口"), r == null ? "" : String.valueOf(r.local()), true);
        EditText remote = field(form, text("Remote port (default: local port)", "远端端口（留空同手机端口）"), r == null ? "" : String.valueOf(r.remote()), true);
        CheckBox ssh = new CheckBox(this);
        ssh.setText(R.string.via_ssh);
        form.addView(ssh);
        LinearLayout login = new LinearLayout(this);
        login.setOrientation(LinearLayout.VERTICAL);
        form.addView(login);
        EditText user = field(login, text("SSH username", "SSH 用户名"), r == null ? "" : r.user(), false);
        EditText sshPort = field(login, text("SSH port", "SSH 端口"), r == null ? "22" : String.valueOf(r.sshPort()), true);
        ssh.setChecked(r == null || r.ssh());
        login.setVisibility(ssh.isChecked() ? View.VISIBLE : View.GONE);
        ssh.setOnCheckedChangeListener((button, checked) -> login.setVisibility(checked ? View.VISIBLE : View.GONE));
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(r == null ? text("Add rule", "添加规则") : text("Edit rule", "编辑规则")).setView(scroll)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(text("Save", "保存"), null);
        if (r != null) builder.setNeutralButton(text("Delete", "删除"), (d, w) ->
                new AlertDialog.Builder(this).setTitle(text("Delete rule ", "删除规则 ") + r.name() + text("?", "？"))
                        .setPositiveButton(text("Delete", "删除"), (dialog, which) -> { rules.remove(index); save(); })
                        .setNegativeButton(android.R.string.cancel, null).show());
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int lp = port(local, 0);
                ForwardRule updated = new ForwardRule(name.getText().toString(), host.getText().toString(),
                        lp, port(remote, lp), ssh.isChecked(), user.getText().toString(),
                        ssh.isChecked() ? port(sshPort, 22) : 22, enabled.isChecked());
                updated.validateSlot(rules, index);
                if (r == null) rules.add(updated); else rules.set(index, updated);
                save();
                dialog.dismiss();
            } catch (IllegalArgumentException e) { message(e.getMessage()); }
        });
    }
}
