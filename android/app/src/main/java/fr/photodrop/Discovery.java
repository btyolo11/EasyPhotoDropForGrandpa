package fr.photodrop;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class Discovery {
    static final String RECEIVER = "_photodrop._tcp.";
    static final String SENDER = "_photodrop-tx._tcp.";
    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<List<Protocol.ReceiverEndpoint>> update;
    private final Map<String, Protocol.ReceiverEndpoint> results = new LinkedHashMap<>();
    private final Map<String, NsdManager.ServiceInfoCallback> subscriptions = new LinkedHashMap<>();
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private NsdManager.DiscoveryListener discovery;
    private NsdManager.RegistrationListener registration;
    private java.net.ServerSocket presence;
    private boolean resolving;

    Discovery(Context context, Consumer<List<Protocol.ReceiverEndpoint>> update) {
        this.nsd = context.getSystemService(NsdManager.class);
        this.update = update;
    }

    void start(String name) {
        if (discovery != null || nsd == null) return;
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onStartDiscoveryFailed(String type, int error) { main.post(() -> {
                if (discovery == this) discovery = null;
            }); }
            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onServiceFound(NsdServiceInfo info) { main.post(() -> {
                if (discovery != this) return;
                if (Build.VERSION.SDK_INT >= 34) subscribe(info);
                else { queue.add(info); resolveNext(); }
            }); }
            @Override public void onServiceLost(NsdServiceInfo info) { main.post(() -> {
                if (discovery != this) return;
                String key = info.getServiceName();
                if (Build.VERSION.SDK_INT >= 34) {
                    var existing = subscriptions.remove(key);
                    if (existing != null) nsd.unregisterServiceInfoCallback(existing);
                }
                queue.removeIf(candidate -> candidate.getServiceName().equals(key));
                results.remove(key);
                update.accept(List.copyOf(results.values()));
            }); }
        };
        try { nsd.discoverServices(RECEIVER, NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (RuntimeException unavailable) { discovery = null; }
        advertise(name);
    }

    private void advertise(String name) {
        if (registration != null) return;
        try {
            // Reserve a real port for Bonjour. Presence does not expose a receive API.
            presence = new java.net.ServerSocket();
            presence.bind(new java.net.InetSocketAddress(0));
            java.net.ServerSocket socket = presence;
            Thread listener = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (java.net.Socket ignored = socket.accept()) { /* Presence only. */ }
                    catch (java.io.IOException closed) { return; }
                }
            }, "PhotoDrop Bonjour");
            listener.setDaemon(true);
            listener.start();
            NsdServiceInfo service = new NsdServiceInfo();
            service.setServiceType(SENDER);
            service.setServiceName(name);
            service.setPort(socket.getLocalPort());
            registration = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo info) {}
                @Override public void onServiceUnregistered(NsdServiceInfo info) {}
                @Override public void onRegistrationFailed(NsdServiceInfo info, int code) { main.post(() -> {
                    if (registration == this) { registration = null; closePresence(); }
                }); }
                @Override public void onUnregistrationFailed(NsdServiceInfo info, int code) {}
            };
            nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration);
        } catch (Exception unavailable) { registration = null; closePresence(); }
    }

    private void closePresence() {
        if (presence == null) return;
        try { presence.close(); } catch (java.io.IOException ignored) {}
        presence = null;
    }

    void stop() {
        var current = discovery;
        discovery = null;
        if (current != null) {
            try { nsd.stopServiceDiscovery(current); } catch (RuntimeException ignored) {}
        }
        if (Build.VERSION.SDK_INT >= 34) for (var callback : subscriptions.values()) {
            try { nsd.unregisterServiceInfoCallback(callback); } catch (RuntimeException ignored) {}
        }
        subscriptions.clear();
        queue.clear();
        results.clear();
        if (registration != null) {
            try { nsd.unregisterService(registration); } catch (RuntimeException ignored) {}
            registration = null;
        }
        closePresence();
    }

    @android.annotation.TargetApi(34)
    private void subscribe(NsdServiceInfo service) {
        String key = service.getServiceName();
        if (subscriptions.containsKey(key)) return;
        NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
            @Override public void onServiceInfoCallbackRegistrationFailed(int code) { subscriptions.remove(key, this); }
            @Override public void onServiceUpdated(NsdServiceInfo info) {
                if (subscriptions.get(key) == this) record(info, info.getHostAddresses());
            }
            @Override public void onServiceLost() {
                if (subscriptions.get(key) == this) {
                    results.remove(key);
                    update.accept(List.copyOf(results.values()));
                }
            }
            @Override public void onServiceInfoCallbackUnregistered() {}
        };
        subscriptions.put(key, callback);
        try { nsd.registerServiceInfoCallback(service, main::post, callback); }
        catch (RuntimeException unavailable) { subscriptions.remove(key); }
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || queue.isEmpty() || discovery == null) return;
        resolving = true;
        var activeDiscovery = discovery;
        try {
            nsd.resolveService(queue.remove(), new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo info, int code) { main.post(() -> {
                    resolving = false;
                    resolveNext();
                }); }
                @Override public void onServiceResolved(NsdServiceInfo info) { main.post(() -> {
                    resolving = false;
                    InetAddress host = info.getHost();
                    if (activeDiscovery == discovery && host != null) record(info, List.of(host));
                    resolveNext();
                }); }
            });
        } catch (RuntimeException unavailable) { resolving = false; }
    }

    private void record(NsdServiceInfo info, List<InetAddress> addresses) {
        byte[] raw = info.getAttributes().get("id");
        String id = raw == null ? "" : new String(raw, StandardCharsets.US_ASCII);
        if (!id.matches("[0-9a-f]{24}")) return;
        for (InetAddress host : addresses) {
            if (!(host instanceof Inet4Address) || host.isLoopbackAddress()) continue;
            try {
                results.put(info.getServiceName(), new Protocol.ReceiverEndpoint(info.getServiceName(), host.getHostAddress(), info.getPort(), id));
                update.accept(List.copyOf(results.values()));
            } catch (IllegalArgumentException ignored) {}
            return;
        }
    }
}
