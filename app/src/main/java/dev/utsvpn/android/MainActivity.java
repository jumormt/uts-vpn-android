package dev.utsvpn.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.widget.Button;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final String F5 = "com.f5.edge.client_ics";
    private static final String GUIDE = "https://www.uts.edu.au/for-students/current-students/"
            + "managing-your-course/using-uts-systems/uts-vpn-guide";

    private ConnectivityManager connectivity;
    private TextView status;
    private TextView hint;
    private Button start;
    private Button open;
    private Button stop;

    private final ConnectivityManager.NetworkCallback callback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    showNetwork(caps);
                }

                @Override
                public void onLost(Network network) {
                    showNetwork(null);
                }
            };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        connectivity = getSystemService(ConnectivityManager.class);
        status = findViewById(R.id.status);
        hint = findViewById(R.id.hint);
        start = findViewById(R.id.start);
        open = findViewById(R.id.open);
        stop = findViewById(R.id.stop);
        start.setOnClickListener(v -> connect());
        open.setOnClickListener(v -> {
            if (!launch(getPackageManager().getLaunchIntentForPackage(F5))) {
                showMessage(getString(R.string.manual_hint, getString(R.string.gateway)));
            }
        });
        stop.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(R.string.confirm_stop)
                .setMessage(R.string.stop_hint)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.disconnect, (dialog, which) -> {
                    if (!launch(new Intent(Intent.ACTION_VIEW, Uri.parse("f5access://stop"))
                            .setPackage(F5))) {
                        showMessage(getString(R.string.manual_stop));
                    }
                }).show());
        findViewById(R.id.forwards).setOnClickListener(v ->
                startActivity(new Intent(this, ForwardActivity.class)));
        findViewById(R.id.passwords).setOnClickListener(v ->
                new AlertDialog.Builder(this).setTitle(R.string.fill_title).setMessage(R.string.fill_detail)
                        .setPositiveButton(R.string.fill_open, (d, which) -> {
                            Intent settings = new Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
                                    .setData(Uri.fromParts("package", getPackageName(), null));
                            if (!launch(settings)) showMessage(getString(R.string.fill_missing));
                        }).setNegativeButton(android.R.string.cancel, null).show());
        findViewById(R.id.guide).setOnClickListener(v -> browse(GUIDE));
    }

    @Override
    protected void onStart() {
        super.onStart();
        connectivity.registerDefaultNetworkCallback(callback, new Handler(getMainLooper()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        showNetwork(currentNetwork());
    }

    @Override
    protected void onStop() {
        connectivity.unregisterNetworkCallback(callback);
        super.onStop();
    }

    private NetworkCapabilities currentNetwork() {
        return connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
    }

    private static boolean usesVpn(NetworkCapabilities caps) {
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private boolean hasClient() {
        return getPackageManager().getLaunchIntentForPackage(F5) != null;
    }

    private void showNetwork(NetworkCapabilities caps) {
        boolean installed = hasClient();
        // Android only reports the transport of our default network, not its VPN gateway.
        boolean vpn = usesVpn(caps);
        status.setText(caps == null ? R.string.no_network : vpn ? R.string.vpn : R.string.no_vpn);
        hint.setText(caps == null ? R.string.offline_hint : !installed ? R.string.missing_hint
                : vpn ? R.string.vpn_hint : R.string.login_hint);
        start.setText(installed ? R.string.connect : R.string.install);
        open.setVisibility(installed ? Button.VISIBLE : Button.GONE);
        stop.setVisibility(installed ? Button.VISIBLE : Button.GONE);
    }

    private void connect() {
        if (!hasClient()) {
            browse("https://play.google.com/store/apps/details?id=" + F5);
        } else if (usesVpn(currentNetwork())) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.confirm_start)
                    .setMessage(R.string.switch_hint)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.connect, (dialog, which) -> startF5()).show();
        } else {
            startF5();
        }
    }

    private void startF5() {
        String gateway = getString(R.string.gateway);
        Uri uri = new Uri.Builder().scheme("f5access").authority("start")
                .appendQueryParameter("server", gateway)
                .appendQueryParameter("logon_mode", "web").build();
        if (!launch(new Intent(Intent.ACTION_VIEW, uri).setPackage(F5))) {
            showMessage(getString(R.string.manual_hint, gateway));
        }
    }

    private void browse(String url) {
        if (!launch(new Intent(Intent.ACTION_VIEW, Uri.parse(url)))) {
            showMessage(getString(R.string.no_browser));
        }
    }

    private boolean launch(Intent intent) {
        if (intent == null) return false;
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private void showMessage(String message) {
        new AlertDialog.Builder(this).setMessage(message)
                .setPositiveButton(android.R.string.ok, null).show();
    }
}
