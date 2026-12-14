package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Network;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class ServerEditor {
    private final Activity activity;
    private final List<Server> servers;
    private final Server old;
    private final Supplier<Network> vpn;
    private final Consumer<Server> save;
    private final LinearLayout form;
    private AlertDialog dialog;
    private Button verify;
    private EditText name, host, port, user;

    ServerEditor(Activity activity, List<Server> servers, Server old, Supplier<Network> vpn, Consumer<Server> save) {
        this.activity = activity;
        this.servers = servers;
        this.old = old;
        this.vpn = vpn;
        this.save = save;
        form = new LinearLayout(activity);
    }

    void show() {
        ScrollView scroll = new ScrollView(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        int margin = Math.round(22 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(margin, margin / 2, margin, 0);
        scroll.addView(form);
        name = field(text("Display name (optional)", "显示名称（可选）"), old == null ? "" : old.name());
        host = field(text("Hostname or IP", "主机名或 IP"), old == null ? "" : old.host());
        port = field(text("SSH port", "SSH 端口"), old == null ? "22" : String.valueOf(old.port()));
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        user = field(text("SSH username", "SSH 用户名"), old == null ? "" : old.user());
        dialog = new AlertDialog.Builder(activity)
                .setTitle(old == null ? R.string.add_server : R.string.edit_server)
                .setView(scroll).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.verify_host, null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        verify = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        verify.setOnClickListener(v -> verify());
    }

    private EditText field(String label, String value) {
        TextView caption = new TextView(activity);
        caption.setText(label);
        form.addView(caption);
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(value);
        input.setSingleLine();
        input.setSaveEnabled(false);
        caption.setLabelFor(View.generateViewId());
        input.setId(caption.getLabelFor());
        form.addView(input);
        return input;
    }

    private void verify() {
        Server candidate;
        try {
            candidate = new Server(name.getText().toString(), host.getText().toString(),
                    Integer.parseInt(port.getText().toString()), user.getText().toString(), "");
            for (Server other : servers) {
                if (other != old && other.name().equalsIgnoreCase(candidate.name())) {
                    message(text("Choose a unique display name", "该名称已使用，请换一个显示名称"));
                    return;
                }
            }
        } catch (NumberFormatException e) {
            message(text("Enter an SSH port", "请填写 SSH 端口"));
            return;
        } catch (IllegalArgumentException e) {
            message(e.getMessage());
            return;
        }
        Network network = vpn.get();
        if (network == null) { message(activity.getString(R.string.vpn_error)); return; }
        busy(true);
        new Thread(() -> {
            try {
                Server verified = SshConnection.identify(candidate, (h, p) -> TerminalPane.connect(network, h, p));
                activity.runOnUiThread(() -> {
                    if (!active()) return;
                    busy(false);
                    if (!network.equals(vpn.get())) { message(text("VPN changed. Try again.", "VPN 已切换，请重试")); return; }
                    confirm(verified);
                });
            } catch (Exception | LinkageError e) {
                activity.runOnUiThread(() -> {
                    if (!active()) return;
                    busy(false);
                    message(text("Could not read the fingerprint. Check your VPN, host and port.", "无法获取主机指纹，请检查 VPN、服务器地址和端口"));
                });
            }
        }, "ssh-host-verification").start();
    }

    private boolean active() {
        return dialog.isShowing() && !activity.isDestroyed() && !activity.isFinishing();
    }

    private void busy(boolean waiting) {
        verify.setEnabled(!waiting);
        verify.setText(waiting ? R.string.connecting_host : R.string.verify_host);
        for (EditText input : new EditText[]{name, host, port, user}) input.setEnabled(!waiting);
    }

    private void confirm(Server server) {
        for (Server known : servers) {
            if (known.endpoint().equals(server.endpoint()) && !known.hostKey().equals(server.hostKey())) {
                message(text("Host key differs from a saved profile. Contact the server administrator.", "主机密钥与已保存的记录不同，已停止。请联系服务器管理员核实。"));
                return;
            }
        }
        new AlertDialog.Builder(activity).setTitle(R.string.verify_host)
                .setMessage(server.user() + " @ " + server.endpoint() + "\n\n" + server.hostKey().split(" ")[0]
                        + "\n" + server.fingerprint() + text("\n\nCompare this fingerprint with a trusted copy from the administrator. Cancel if unsure.", "\n\n请与管理员提供的指纹逐字核对。无法确认时请取消。"))
                .setPositiveButton(text("Verified, save", "一致，保存"), (d, which) -> {
                    dialog.dismiss();
                    save.accept(server);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void message(String text) { Toast.makeText(activity, text, Toast.LENGTH_LONG).show(); }
}
