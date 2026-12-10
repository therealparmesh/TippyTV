package com.parmesh.livetv;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkRequest;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

/** One local HTTPS process per visible pairing dialog. Closing the dialog revokes the QR. */
final class PhoneSetup {
    private final MainActivity activity;
    private volatile TvDialog dialog;
    private Process process;
    private ConnectivityManager.NetworkCallback networkWatch;
    private boolean awaitingLocalNetwork;

    PhoneSetup(MainActivity activity) {
        this.activity = activity;
    }

    /** Opens setup, or a backup when a profile store is supplied. */
    void show(SessionStore backupStore) {
        close();
        boolean backup = backupStore != null;
        TvDialog screen =
                new TvDialog(
                        activity,
                        activity.getString(
                                backup ? R.string.back_up_profiles : R.string.phone_setup));
        dialog = screen;
        TextView status =
                activity.text(
                        activity.getString(
                                backup ? R.string.backup_consent : R.string.phone_consent),
                        17,
                        MainActivity.TEXT);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ProgressBar spinner = new ProgressBar(activity);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(MainActivity.ACCENT));
        spinner.setVisibility(View.GONE);
        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spinSize =
                new LinearLayout.LayoutParams(activity.dp(20), activity.dp(20));
        spinSize.rightMargin = activity.dp(10);
        statusRow.addView(spinner, spinSize);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        screen.add(statusRow, 8);
        ImageView qr = new ImageView(activity);
        qr.setKeepScreenOn(true);
        qr.setVisibility(View.GONE);
        qr.setContentDescription(activity.getString(R.string.phone_scan));
        screen.add(qr, 8);
        Button start = activity.button(R.string.phone_start, null);
        start.setBackground(activity.focusBackground(MainActivity.PRIMARY));
        start.setOnClickListener(
                v -> {
                    start.setEnabled(false);
                    awaitingLocalNetwork = true;
                    activity.requestLocalNetwork(
                            allowed -> {
                                awaitingLocalNetwork = false;
                                if (dialog != screen) return;
                                if (!allowed) {
                                    status.setText(R.string.local_network_access);
                                    start.setEnabled(true);
                                    return;
                                }
                                start.setVisibility(View.GONE);
                                spinner.setVisibility(View.VISIBLE);
                                status.setText(R.string.phone_preparing);
                                new Thread(
                                                () ->
                                                        serve(
                                                                screen,
                                                                backupStore,
                                                                status,
                                                                spinner,
                                                                qr,
                                                                start),
                                                "phone-setup")
                                        .start();
                            });
                });
        screen.add(start, 12);
        screen.add(activity.button(R.string.cancel, screen::dismiss), 8);
        screen.onDismiss(() -> {
            if (dialog == screen) close();
        });
        screen.show(start);
    }

    synchronized void onStop() {
        if (!awaitingLocalNetwork) close();
    }

    synchronized void close() {
        awaitingLocalNetwork = false;
        TvDialog previous = dialog;
        dialog = null;
        stopSharing();
        if (previous != null) previous.dismiss();
    }

    private void stopSharing() {
        if (networkWatch != null) {
            activity.getSystemService(ConnectivityManager.class)
                    .unregisterNetworkCallback(networkWatch);
            networkWatch = null;
        }
        if (process != null) {
            process.destroy();
            process = null;
        }
    }

    private void serve(
            TvDialog screen,
            SessionStore backupStore,
            TextView status,
            ProgressBar spinner,
            ImageView qr,
            Button start) {
        Process child = null;
        int error = R.string.phone_unavailable;
        try {
            String line = "\n";
            if (backupStore != null) {
                error = R.string.backup_unreadable;
                line = backupStore.backup(activity) + "\n";
                error = R.string.phone_unavailable;
            }
            ConnectivityManager cm = activity.getSystemService(ConnectivityManager.class);
            Network network = cm.getActiveNetwork();
            LinkProperties link = cm.getLinkProperties(network);
            if (link == null || link.getDnsServers().isEmpty()) throw new IOException();
            InetAddress ip =
                    link.getLinkAddresses().stream()
                            .map(LinkAddress::getAddress)
                            .filter(a -> a instanceof Inet4Address && a.isSiteLocalAddress())
                            .findFirst()
                            .orElseThrow();
            File exe = new File(activity.getApplicationInfo().nativeLibraryDir, "libphonesetup.so");
            synchronized (this) {
                if (dialog != screen) return;
                ConnectivityManager.NetworkCallback watch =
                        new ConnectivityManager.NetworkCallback() {
                            @Override
                            public void onLost(Network lost) {
                                if (lost.equals(network))
                                    activity.runOnUiThread(() -> {
                                        synchronized (PhoneSetup.this) {
                                            if (dialog == screen && networkWatch == this) close();
                                        }
                                    });
                            }

                            @Override
                            public void onLinkPropertiesChanged(
                                    Network changed, LinkProperties properties) {
                                if (changed.equals(network)
                                        && properties.getLinkAddresses().stream()
                                                .noneMatch(a -> a.getAddress().equals(ip)))
                                    onLost(changed);
                            }
                        };
                cm.registerNetworkCallback(new NetworkRequest.Builder().build(), watch);
                networkWatch = watch;
                if (!network.equals(cm.getActiveNetwork())) throw new IOException();
                child =
                        new ProcessBuilder(
                                        exe.toString(),
                                        ip.getHostAddress(),
                                        new File(activity.getNoBackupFilesDir(), "phone-tls")
                                                .toString(),
                                        link.getDnsServers().get(0).getHostAddress())
                                .start();
                process = child;
            }
            OutputStream input = child.getOutputStream();
            input.write(line.getBytes(StandardCharsets.UTF_8));
            input.flush();
            try (BufferedReader out =
                    new BufferedReader(
                            new InputStreamReader(
                                    child.getInputStream(), StandardCharsets.UTF_8))) {
                String url = new JSONObject(out.readLine()).getString("url");
                BitMatrix bits = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 450, 450);
                int[] pixels = new int[450 * 450];
                for (int y = 0; y < 450; y++)
                    for (int x = 0; x < 450; x++)
                        pixels[y * 450 + x] = bits.get(x, y) ? 0xff000000 : 0xffffffff;
                Bitmap image = Bitmap.createBitmap(pixels, 450, 450, Bitmap.Config.ARGB_8888);
                activity.runOnUiThread(() -> {
                    if (dialog != screen) return;
                    spinner.setVisibility(View.GONE);
                    status.setText(R.string.phone_scan);
                    qr.getLayoutParams().height = activity.dp(186);
                    qr.setImageBitmap(image);
                    qr.setVisibility(View.VISIBLE);
                });
                JSONObject form = new JSONObject(out.readLine());
                activity.runOnUiThread(() -> {
                    if (dialog != screen) return;
                    close();
                    activity.phoneSubmitted(form);
                });
            }
        } catch (Exception failure) {
            int message = error;
            activity.runOnUiThread(
                    () -> {
                        synchronized (this) {
                            if (dialog != screen) return;
                            stopSharing();
                        }
                        spinner.setVisibility(View.GONE);
                        status.setText(message);
                        qr.setVisibility(View.GONE);
                        start.setText(R.string.retry);
                        start.setEnabled(true);
                        start.setVisibility(View.VISIBLE);
                        start.requestFocus();
                    });
        } finally {
            if (child != null) child.destroy();
        }
    }
}
