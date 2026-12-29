package com.mikubox.mihomo;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import java.net.*;
import java.io.*;
import java.util.Arrays;

/** Runs under the test APK's separate UID, like a browser captured by the VPN. */
public class NetworkProbeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // Capture this Activity's request before another round can be launched.
        final String probeId = getIntent().getStringExtra("probe_id");
        final String expectedVpn = getIntent().getStringExtra("expected_vpn");
        final boolean echoOnly = getIntent().getBooleanExtra("echo_only", false);
        final boolean remote = getIntent().getBooleanExtra("remote", false);
        new Thread(() -> {
            Bundle result = new Bundle();
            if (probeId != null) result.putString("probe_id", probeId);
            result.putString("probe_uid", Integer.toString(android.os.Process.myUid()));
            result.putString("probe_pid", Integer.toString(android.os.Process.myPid()));
            try {
                if (expectedVpn != null) awaitDefaultVpn(result, expectedVpn);
                for (int size : new int[]{4 * 1024, 64 * 1024, 384 * 1024}) {
                    String leg = "direct_" + size;
                    try {
                        echo(result, leg, 18081, size, expectedVpn);
                        result.putString(leg, "PASS");
                    } catch (Throwable e) {
                        result.putString(leg, "FAIL " + e);
                        recordFailure(result, result.getString("probe_stage") + ": " + e);
                        break;
                    }
                }
                for (int port : echoOnly ? new int[]{} : new int[]{18082}) {
                    echo(result, "port_" + port, port, 384 * 1024, expectedVpn);
                    result.putString("port_" + port, "PASS 393216 bytes each direction");
                }
                if (remote) {
                    for (String host : new String[]{"weixin.qq.com", "douyin.com", "bilibili.com"}) {
                        HttpURLConnection c = null;
                        try {
                            result.putString("probe_stage", host + "/TLS_HTTP");
                            c = (HttpURLConnection)new URL("https://" + host + "/").openConnection(Proxy.NO_PROXY);
                            c.setConnectTimeout(10000); c.setReadTimeout(10000); c.setInstanceFollowRedirects(false);
                            result.putString(host, "TLS/HTTP " + c.getResponseCode());
                        } catch (Exception e) {
                            result.putString(host, "FAIL " + e);
                            recordFailure(result, host + ": " + e);
                        }
                        finally { if (c != null) c.disconnect(); }
                    }
                }
            } catch (Throwable e) { recordFailure(result, result.getString("probe_stage") + ": " + e); }
            // Also observable when checking a killed/restarted release process,
            // where instrumentation cannot stay attached to the target UID.
            android.util.Log.i("MikuNetworkProbe", result.toString());
            sendBroadcast(new Intent("com.mikubox.mihomo.QA_NETWORK_RESULT").setPackage("com.mikubox.mihomo").putExtras(result));
            runOnUiThread(this::finish);
        }, "external-uid-probe").start();
    }

    private void awaitDefaultVpn(Bundle result, String expected) throws Exception {
        result.putString("probe_stage", "default_vpn/ready");
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(1);
        android.net.ConnectivityManager.NetworkCallback callback = new android.net.ConnectivityManager.NetworkCallback() {
            private boolean vpn;
            private boolean routes;
            private void complete(android.net.Network network) {
                if (network.toString().equals(expected) && vpn && routes) ready.countDown();
            }
            @Override public void onAvailable(android.net.Network network) {
                vpn = false;
                routes = false;
                android.util.Log.i("MikuNetworkProbeVPN", "default available=" + network + " expected=" + expected);
            }
            @Override public void onCapabilitiesChanged(android.net.Network network, android.net.NetworkCapabilities caps) {
                vpn = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
                complete(network);
            }
            @Override public void onLinkPropertiesChanged(android.net.Network network, android.net.LinkProperties links) {
                routes = links.getInterfaceName() != null && links.getRoutes().stream().anyMatch(android.net.RouteInfo::isDefaultRoute);
                android.util.Log.i("MikuNetworkProbeVPN", "default links=" + network + " " + links);
                complete(network);
            }
        };
        long start = android.os.SystemClock.elapsedRealtime();
        cm.registerDefaultNetworkCallback(callback);
        try {
            // Readiness is part of this attempt; no HTTP request is retried.
            if (!ready.await(8000, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                throw new IOException("External UID default VPN " + expected + " was not ready");
            }
            result.putString("probe_vpn_ready", expected + " in " + (android.os.SystemClock.elapsedRealtime() - start) + " ms");
        } finally { cm.unregisterNetworkCallback(callback); }
    }

    private void echo(Bundle result, String leg, int port, int size, String expectedVpn) throws Throwable {
        byte[] payload = new byte[size];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte)(i % 251);
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        android.net.Network network = cm.getActiveNetwork();
        android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        android.net.LinkProperties links = cm.getLinkProperties(network);
        result.putString(leg + "_network", "active=" + network + " vpn=" +
                (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) +
                " iface=" + (links == null ? null : links.getInterfaceName()));
        if (expectedVpn != null && (network == null || !network.toString().equals(expectedVpn) ||
                caps == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))) {
            result.putString("probe_stage", leg + "/default_vpn");
            throw new IOException("Expected default VPN " + expectedVpn + ", got " + result.getString(leg + "_network"));
        }
        result.putString(leg + "_sent", "0");
        result.putString(leg + "_received", "0");
        result.putString("probe_stage", leg + "/connect");
        android.util.Log.i("MikuNetworkProbeIO", result.getString("probe_id") + " " + leg +
                " start " + result.getString(leg + "_network"));
        HttpURLConnection c = (HttpURLConnection)new URL("http://10.0.2.2:" + port + "/echo").openConnection(Proxy.NO_PROXY);
        try {
            c.setConnectTimeout(8000); c.setReadTimeout(8000);
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = c.getOutputStream()) {
                result.putString("probe_stage", leg + "/write");
                out.write(payload);
                result.putString(leg + "_sent", Integer.toString(payload.length));
            }
            result.putString("probe_stage", leg + "/response_headers");
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            result.putString("probe_stage", leg + "/read");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] chunk = new byte[16384]; int count;
                while ((count = in.read(chunk)) != -1) {
                    bytes.write(chunk, 0, count);
                    result.putString(leg + "_received", Integer.toString(bytes.size()));
                }
            }
            result.putString("probe_stage", leg + "/verify");
            if (!Arrays.equals(payload, bytes.toByteArray())) throw new IOException("Corrupt TUN payload");
            result.putString("probe_stage", leg + "/complete");
        } finally {
            android.util.Log.i("MikuNetworkProbeIO", result.getString("probe_id") + " " + result.getString("probe_stage") +
                    " sent=" + result.getString(leg + "_sent") + " received=" + result.getString(leg + "_received"));
            c.disconnect();
        }
    }

    private static void recordFailure(Bundle result, String detail) {
        String existing = result.getString("failure");
        result.putString("failure", existing == null ? detail : existing + "; " + detail);
    }
}
