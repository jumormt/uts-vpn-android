package dev.utsvpn.android;

import static dev.utsvpn.android.UiText.text;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.IBinder;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ForwardService extends Service {
    private static final String CHANNEL = "forward";
    // Service lifecycle, rule updates and UI reads all run on the main thread.
    private static final Map<Integer, Tunnel> active = new HashMap<>();
    private static final ExecutorService cleanup = Executors.newSingleThreadExecutor();
    private ConnectivityManager cm;
    private Network vpn;
    private boolean watching;

    static Tunnel get(ForwardRule r) { return active.get(r.local()); }
    static boolean running() { return !active.isEmpty(); }

    static Network currentVpn(Context context) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        Network network = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? network : null;
    }

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onLost(Network network) {
            if (network.equals(vpn)) stopSelf();
        }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            if (!network.equals(vpn) || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) stopSelf();
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if ("stop".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, text("Port forwarding", "端口转发"), NotificationManager.IMPORTANCE_LOW));
        PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, ForwardActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, ForwardService.class).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE);
        startForeground(101, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_vpn).setContentTitle(text("UTS VPN · Forwarding", "UTS VPN · 端口转发"))
                .setContentText(text("Tap for status and host fingerprints", "点此查看监听状态和主机指纹")).setContentIntent(show)
                .setOngoing(true).addAction(new Notification.Action.Builder(null, text("Stop", "停止"), stop).build()).build());

        cm = getSystemService(ConnectivityManager.class);
        Network network = currentVpn(this);
        if (network == null || (vpn != null && !vpn.equals(network))) {
            stopSelf();
            return START_NOT_STICKY;
        }
        vpn = network;
        if (!watching) {
            cm.registerDefaultNetworkCallback(callback, new Handler(getMainLooper()));
            watching = true;
        }
        RuleStore store = new RuleStore(this);
        List<ForwardRule> rules = store.read();
        active.values().removeIf(t -> {
            if (rules.contains(t.rule) && !(t.pendingKey != null && store.hostKey(t.rule) != null)) return false;
            cleanup.execute(t::close);
            return true;
        });
        for (ForwardRule rule : rules) {
            if (!rule.enabled() || active.containsKey(rule.local())) continue;
            Tunnel t = new Tunnel(rule, (host, port) -> connect(network, host, port));
            active.put(rule.local(), t);
            // Queue behind closed listeners so edits can immediately reuse the same port.
            cleanup.execute(() -> new Thread(() -> {
                try {
                    t.start(rule.ssh() ? PhoneKey.load("uts-forward-v1") : null, store.hostKey(rule));
                } catch (Exception | LinkageError e) {
                    t.failed();
                }
            }, "forward-" + rule.local()).start());
        }
        if (!running()) stopSelf();
        return START_NOT_STICKY;
    }

    private static Socket connect(Network network, String host, int port) throws IOException {
        // Resolve and connect on the selected VPN only. Never retry over mobile data or Wi-Fi.
        Socket s = network.getSocketFactory().createSocket();
        try {
            s.connect(new InetSocketAddress(network.getByName(host), port), Tunnel.TIMEOUT);
            return s;
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
    }

    @Override public void onDestroy() {
        if (watching) cm.unregisterNetworkCallback(callback);
        for (Tunnel tunnel : active.values()) cleanup.execute(tunnel::close);
        active.clear();
        super.onDestroy();
    }
}
