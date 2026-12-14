package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.function.Consumer;

public final class SshActivity extends Activity {
    private final Map<Server, TerminalPane> sessions = new HashMap<>();
    private final Map<Server, TextView> labels = new HashMap<>();
    private ServerStore profiles;
    private List<Server> servers;
    private FrameLayout stack;
    private View home;
    private TerminalPane visible;
    private FilePane browser;
    private Consumer<Uri> documentResult;
    private static final int DOCUMENT = 120;
    private ConnectivityManager cm;
    private boolean ghosttyReady;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onLost(Network network) {
            for (TerminalPane pane : sessions.values()) {
                if (network.equals(pane.network)) pane.fail(text("VPN disconnected.", "VPN 连接已断开。"));
            }
            vpnStatus();
        }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            for (TerminalPane pane : sessions.values()) {
                if (!network.equals(pane.network) || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    pane.fail(text("Network changed. Terminal disconnected.", "默认网络已切换，终端已断开。"));
                }
            }
            vpnStatus();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        stack = new FrameLayout(this);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            stack.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                var insets = windowInsets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            stack.setFitsSystemWindows(true);
        }
        setContentView(stack);
        try {
            ghosttyReady = GhosttyCore.check();
        } catch (LinkageError | RuntimeException e) {
            ghosttyReady = false;
        }
        cm = getSystemService(ConnectivityManager.class);
        home = getLayoutInflater().inflate(R.layout.home, stack, false);
        stack.addView(home);
        home.findViewById(R.id.ghostty).setVisibility(ghosttyReady ? View.VISIBLE : View.GONE);
        home.findViewById(R.id.engine_error).setVisibility(ghosttyReady ? View.GONE : View.VISIBLE);
        checkPdf();
        profiles = new ServerStore(this);
        servers = profiles.load();
        renderServers();
        home.findViewById(R.id.add_server).setOnClickListener(v -> edit(null));
        home.findViewById(R.id.vpn).setOnClickListener(v -> openVpn());
        home.findViewById(R.id.key).setOnClickListener(this::publicKey);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back);
        }
        cm.registerDefaultNetworkCallback(callback, new Handler(getMainLooper()));
        refresh();
        vpnStatus();
    }

    private void renderServers() {
        LinearLayout list = home.findViewById(R.id.servers);
        list.removeAllViews();
        labels.clear();
        for (Server server : servers) {
            View card = getLayoutInflater().inflate(R.layout.server, list, false);
            ((TextView) card.findViewById(R.id.name)).setText(server.name());
            ((TextView) card.findViewById(R.id.address)).setText(address(server));
            labels.put(server, card.findViewById(R.id.status));
            card.setOnClickListener(v -> {
                TerminalPane pane = sessions.get(server);
                if (pane != null) show(pane);
                else if (preferKey(server) && vpn() != null) start(server, null);
                else login(server);
            });
            card.setEnabled(ghosttyReady);
            card.setOnLongClickListener(v -> {
                manage(server);
                return true;
            });
            list.addView(card);
        }
        refresh();
    }

    private void manage(Server server) {
        if (sessions.containsKey(server)) {
            Toast.makeText(this, text("Close this terminal first", "请先关闭该服务器的终端"), Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle(server.name()).setItems(
                new String[]{text("Choose sign-in method", "选择登录方式"), text("Show host fingerprint", "查看主机指纹"), getString(R.string.edit_server),
                        getString(R.string.remove_server)}, (d, action) -> {
                    switch (action) {
                        case 0 -> login(server);
                        case 1 -> new AlertDialog.Builder(this).setTitle(server.endpoint())
                                .setMessage(server.fingerprint()).setPositiveButton(android.R.string.ok, null).show();
                        case 2 -> edit(server);
                        case 3 -> new AlertDialog.Builder(this).setTitle(R.string.remove_server)
                                .setMessage(text("Remove local profile ", "删除本机配置 ") + server.name() + text("? Your phone key will remain.", "？手机密钥将保留。"))
                                .setPositiveButton(text("Remove", "删除"), (dialog, w) -> replace(server, null))
                                .setNegativeButton(android.R.string.cancel, null).show();
                    }
                }).show();
    }

    private void edit(Server old) {
        new ServerEditor(this, servers, old, this::vpn, next -> replace(old, next)).show();
    }

    private void replace(Server old, Server next) {
        if (old != null) {
            getSharedPreferences("login", MODE_PRIVATE).edit().remove(old.name()).apply();
            if (next == null) servers.remove(old);
            else servers.set(servers.indexOf(old), next);
        } else servers.add(next);
        profiles.save(servers);
        renderServers();
    }

    private void checkPdf() {
        View ready = home.findViewById(R.id.pdf_ready);
        var checks = getSharedPreferences("viewer", MODE_PRIVATE);
        String key = "pdf-v1-" + Build.VERSION.SDK_INT;
        if (checks.getBoolean(key, false)) {
            ready.setVisibility(View.VISIBLE);
            return;
        }
        new Thread(() -> {
            if (!PdfBook.check(getApplicationContext())) return;
            checks.edit().putBoolean(key, true).apply();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) ready.setVisibility(View.VISIBLE);
            });
        }, "pdf-check").start();
    }

    private String address(Server server) {
        return getString(R.string.endpoint, server.user(), server.host(), server.port());
    }

    private boolean preferKey(Server server) {
        return getSharedPreferences("login", MODE_PRIVATE).getBoolean(server.name(), false);
    }

    private void refresh() {
        if (browser != null && visible.status != R.string.active) hideFiles();
        for (Server server : servers) {
            TerminalPane pane = sessions.get(server);
            labels.get(server).setText(getString(R.string.row_state,
                    getString(pane == null ? (preferKey(server) ? R.string.fast_key : R.string.connect) : pane.status)));
        }
    }

    private Network vpn() {
        Network network = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? network : null;
    }

    private void vpnStatus() {
        Button vpn = home.findViewById(R.id.vpn);
        boolean available = vpn() != null;
        vpn.setText(available ? R.string.vpn_ready : R.string.vpn_missing);
        vpn.setTextColor(available ? 0xffbdf685 : 0xffffcd94);
    }

    private void openVpn() {
        PackageManager pm = getPackageManager();
        Intent helper = pm.getLaunchIntentForPackage("io.github.jumormt.utsvpn");
        if (helper != null) startActivity(helper);
        else Toast.makeText(this, R.string.open_error, Toast.LENGTH_LONG).show();
    }

    private void publicKey(View view) {
        view.setEnabled(false);
        new Thread(() -> {
            try {
                SshIdentity id = PhoneKey.load(TerminalPane.KEY_ALIAS);
                String line = id.publicLine("uts-ssh-android");
                String hash = Base64.getEncoder().withoutPadding().encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(id.getPublicKeyBlob()));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    view.setEnabled(true);
                    new AlertDialog.Builder(this).setTitle(R.string.key)
                            .setMessage(getString(R.string.key_info, "SHA256:" + hash))
                            .setPositiveButton(R.string.copy, (d, w) ->
                                    getSystemService(ClipboardManager.class).setPrimaryClip(
                                            ClipData.newPlainText(text("UTS SSH public key", "UTS SSH 公钥"), line)))
                            .setNegativeButton(android.R.string.cancel, null).show();
                });
            } catch (Exception | LinkageError e) {
                runOnUiThread(() -> {
                    view.setEnabled(true);
                    Toast.makeText(this, R.string.key_error, Toast.LENGTH_LONG).show();
                });
            }
        }, "terminal-public-key").start();
    }

    private void login(Server server) {
        if (vpn() == null) {
            new AlertDialog.Builder(this).setMessage(R.string.vpn_error)
                    .setPositiveButton(text("Open helper", "打开助手"), (d, w) -> openVpn())
                    .setNegativeButton(android.R.string.cancel, null).show();
            return;
        }
        EditText input = new EditText(this);
        input.setHint(R.string.password);
        input.setSingleLine();
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        int px = Math.round(22 * getResources().getDisplayMetrics().density);
        FrameLayout form = new FrameLayout(this);
        form.setPadding(px, 0, px, 0);
        form.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(server.name() + "  ·  " + address(server)).setMessage(R.string.login_note)
                .setView(form)
                .setPositiveButton(R.string.login, null).setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.key_login, (d, w) -> start(server, null)).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> input.getText().clear());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (input.length() == 0) {
                input.setError(getString(R.string.no_password));
                return;
            }
            ByteBuffer utf8 = StandardCharsets.UTF_8.encode(CharBuffer.wrap(input.getText()));
            byte[] password = new byte[utf8.remaining()];
            utf8.get(password);
            if (utf8.hasArray()) Arrays.fill(utf8.array(), (byte) 0);
            input.getText().clear();
            dialog.dismiss();
            start(server, password);
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (!dialog.isShowing() || (event != null && event.getAction() != android.view.KeyEvent.ACTION_DOWN)) return true;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    private void start(Server server, byte[] password) {
        Network network = vpn();
        if (network == null) {
            if (password != null) Arrays.fill(password, (byte) 0);
            Toast.makeText(this, R.string.vpn_error, Toast.LENGTH_LONG).show();
            return;
        }
        TerminalPane old = sessions.get(server);
        if (old != null) remove(old);
        View root = getLayoutInflater().inflate(R.layout.terminal, stack, false);
        stack.addView(root);
        TerminalPane pane = new TerminalPane(server, network, root, password, this::refresh);
        sessions.put(server, pane);
        root.findViewById(R.id.home).setOnClickListener(v -> show(null));
        root.findViewById(R.id.files).setOnClickListener(v -> showFiles(pane));
        root.findViewById(R.id.retry).setOnClickListener(v -> login(server));
        root.findViewById(R.id.end).setOnClickListener(v -> {
            if (pane.status == R.string.offline) remove(pane);
            else new AlertDialog.Builder(this).setMessage(R.string.end_prompt)
                    .setPositiveButton(R.string.disconnect, (d, w) -> remove(pane))
                    .setNegativeButton(android.R.string.cancel, null).show();
        });
        show(pane);
        refresh();
    }

    private void showFiles(TerminalPane pane) {
        if (pane != visible || pane.status != R.string.active || browser != null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(stack.getWindowToken(), 0);
        pane.root.setVisibility(View.GONE);
        if (pane.files == null) {
            View root = getLayoutInflater().inflate(R.layout.files, stack, false);
            pane.files = new FilePane(this, root, pane, this::hideFiles);
            stack.addView(root);
        }
        browser = pane.files;
        browser.root.setVisibility(View.VISIBLE);
        browser.root.requestFocus();
    }

    private void hideFiles() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(stack.getWindowToken(), 0);
        browser.root.setVisibility(View.GONE);
        browser = null;
        visible.root.setVisibility(View.VISIBLE);
    }

    void chooseDocument(Intent request, Consumer<Uri> selected) {
        if (documentResult != null) return;
        documentResult = selected;
        try {
            startActivityForResult(request.addCategory(Intent.CATEGORY_OPENABLE), DOCUMENT);
        } catch (android.content.ActivityNotFoundException e) {
            documentResult = null;
            Toast.makeText(this, text("System file picker unavailable", "未找到系统文件选择器"), Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != DOCUMENT) return;
        Consumer<Uri> selected = documentResult;
        documentResult = null;
        if (selected != null && result == RESULT_OK && data != null && data.getData() != null
                && "content".equals(data.getData().getScheme())) selected.accept(data.getData());
    }

    private void remove(TerminalPane pane) {
        if (visible == pane) show(null);
        sessions.remove(pane.server);
        if (pane.files != null) stack.removeView(pane.files.root);
        stack.removeView(pane.root);
        pane.destroy();
        refresh();
    }

    private void show(TerminalPane pane) {
        if (visible != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(stack.getWindowToken(), 0);
            visible.root.setVisibility(View.GONE);
        }
        visible = pane;
        home.setVisibility(pane == null ? View.VISIBLE : View.GONE);
        if (pane != null) pane.root.setVisibility(View.VISIBLE);
    }

    private void back() {
        if (browser != null) browser.back();
        else if (visible != null) show(null);
        else if (!sessions.isEmpty()) moveTaskToBack(true);
        else finish();
    }

    // Android 13+ uses the OnBackInvokedDispatcher registered in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { back(); }

    @Override protected void onDestroy() {
        cm.unregisterNetworkCallback(callback);
        for (TerminalPane pane : sessions.values()) {
            stack.removeView(pane.root);
            pane.destroy();
        }
        super.onDestroy();
    }
}
