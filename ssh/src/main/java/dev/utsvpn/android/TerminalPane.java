package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Semaphore;

/** One SSH pseudo-terminal paired with a native Ghostty viewport. */
final class TerminalPane implements SshConnection.Listener, GhosttyView.Listener {
    static final String KEY_ALIAS = "uts-terminal-v1";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Semaphore window = new Semaphore(8);
    final Server server;
    final Network network;
    final View root;
    private final GhosttyView console;
    final SshConnection connection;
    FilePane files;
    private final Runnable onChanged;
    private final boolean keyLogin;
    private final Button ctrl;
    private final LinearLayout choices;
    private byte[] pendingPassword;
    private Thread worker;
    private boolean disposed;
    private int columns, rows;
    int status = R.string.waiting;

    TerminalPane(Server server, Network network, View root, byte[] password, Runnable onChanged) {
        this.server = server;
        this.network = network;
        this.root = root;
        this.onChanged = onChanged;
        this.pendingPassword = password;
        keyLogin = password == null;
        connection = new SshConnection(server, (host, port) -> connect(network, host, port), this);
        console = root.findViewById(R.id.console);
        choices = root.findViewById(R.id.choices);
        LinearLayout keys = root.findViewById(R.id.keys);
        button(keys, "Tab", () -> console.send("\t"));
        ctrl = button(keys, "Ctrl", console::toggleCtrl);
        button(keys, "Esc", () -> console.send("\033"));
        button(keys, "←", () -> console.arrow('D'));
        button(keys, "↑", () -> console.arrow('A'));
        button(keys, "↓", () -> console.arrow('B'));
        button(keys, "→", () -> console.arrow('C'));
        button(keys, "^C", () -> console.send("\003"));
        button(keys, "PgUp", () -> console.send("\033[5~"));
        button(keys, "PgDn", () -> console.send("\033[6~"));
        root.findViewById(R.id.latest).setOnClickListener(v -> console.latest());
        root.findViewById(R.id.history).setOnClickListener(v -> console.send("\022"));
        suggest(List.of());
        change(R.string.waiting);
        console.attach(this);
    }

    private Button button(LinearLayout row, String label, Runnable action) {
        Button key = new Button(root.getContext());
        key.setText(label);
        key.setTextSize(14);
        key.setFocusable(false);
        key.setOnClickListener(v -> action.run());
        row.addView(key);
        return key;
    }

    @Override public void ctrlChanged(boolean value) {
        ctrl.setTextColor(value ? 0xff142315 : 0xffbdf685);
        ctrl.setBackgroundColor(value ? 0xffbdf685 : 0x00000000);
    }

    @Override public void suggest(List<Suggestions.Match> matches) {
        choices.removeAllViews();
        if (matches.isEmpty()) {
            button(choices, text("Complete ⇥", "补全 ⇥"), () -> console.send("\t"));
            button(choices, "/", () -> console.send("/"));
            button(choices, "-", () -> console.send("-"));
            button(choices, "~", () -> console.send("~"));
        } else {
            for (var match : matches) button(choices, match.label(), () -> console.complete(match));
        }
        choices.post(() -> ((View)choices.getParent()).scrollTo(0, 0));
    }

    static Socket connect(Network network, String host, int number) throws IOException {
        Socket socket = network.getSocketFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(network.getByName(host), number), 12000);
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    @Override public void size(int cols, int lines) {
        columns = cols;
        rows = lines;
        if (disposed) return;
        if (worker != null) {
            connection.resize(cols, lines);
            return;
        }
        byte[] password = pendingPassword;
        pendingPassword = null;
        worker = new Thread(() -> {
            try {
                SshIdentity identity = keyLogin ? PhoneKey.load(KEY_ALIAS) : null;
                connection.run(password, identity, cols, lines);
            } catch (Exception | LinkageError e) {
                ended(text("Could not initialise SSH or load the phone key.", "无法使用手机密钥或初始化 SSH。"));
            } finally {
                if (password != null) Arrays.fill(password, (byte) 0);
            }
        }, "ssh-" + server.name());
        worker.start();
    }

    @Override public void input(byte[] bytes) { connection.send(bytes); }

    private void change(int next) {
        status = next;
        root.findViewById(R.id.files).setVisibility(next == R.string.active ? View.VISIBLE : View.GONE);
        TextView title = root.findViewById(R.id.heading);
        title.setText(root.getResources().getString(R.string.heading, server.name(), root.getResources().getString(next)));
        onChanged.run();
    }

    @Override public void connected() {
        ui.post(() -> {
            if (disposed) return;
            root.getContext().getSharedPreferences("login", 0).edit()
                    .putBoolean(server.name(), keyLogin).apply();
            change(R.string.active);
            connection.resize(columns, rows);
            console.active(true);
            if (root.isShown()) console.performClick();
        });
    }

    @Override public void output(byte[] bytes) throws InterruptedException {
        window.acquire();
        ui.post(() -> {
            try { if (!disposed) console.feed(bytes); }
            finally { window.release(); }
        });
    }

    @Override public void ended(String reason) { ui.post(() -> fail(reason)); }

    void fail(String reason) {
        if (disposed) return;
        stop();
        change(R.string.offline);
        TextView message = root.findViewById(R.id.reason);
        message.setText(reason);
        message.setVisibility(View.VISIBLE);
        root.findViewById(R.id.retry).setVisibility(View.VISIBLE);
        root.findViewById(R.id.keyboard).setVisibility(View.GONE);
        ((TextView) root.findViewById(R.id.end)).setText(R.string.end);
    }

    private void stop() {
        disposed = true;
        if (files != null) files.close();
        console.active(false);
        ui.removeCallbacksAndMessages(null);
        if (pendingPassword != null) Arrays.fill(pendingPassword, (byte) 0);
        if (worker != null) worker.interrupt();
        connection.close();
    }

    void destroy() {
        if (!disposed) stop();
        console.destroy();
    }
}
