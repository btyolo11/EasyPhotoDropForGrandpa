package fr.photodrop;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class Transfer {
    private static Transfer instance;
    static synchronized Transfer get(Context context) {
        if (instance == null) instance = new Transfer(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final AtomicBoolean paused = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile Protocol.ReceiverEndpoint endpoint;
    private volatile PeerStore.Peer peer;
    private List<Uri> uris = List.of();
    private String id = "";
    private volatile boolean running;
    private volatile String status = "";
    private volatile long received;
    private volatile long total;
    private volatile String details = "";
    private Consumer<Transfer> listener;

    private Transfer(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("photodrop_transfer", Context.MODE_PRIVATE);
        try {
            JSONObject saved = new JSONObject(preferences.getString("queue", "{}"));
            peer = new PeerStore(context).get(saved.optString("pin"));
            if (peer != null) {
                endpoint = new Protocol.ReceiverEndpoint(saved.getString("name"), saved.getString("host"), saved.getInt("port"), peer.pin().substring(0, 24));
                id = saved.getString("id");
                JSONArray entries = saved.getJSONArray("uris");
                List<Uri> restored = new ArrayList<>();
                for (int i = 0; i < entries.length(); i++) restored.add(Uri.parse(entries.getString(i)));
                uris = List.copyOf(restored);
                status = "Transfert à reprendre";
            }
        } catch (Exception invalid) { id = ""; uris = List.of(); }
    }

    void observe(Consumer<Transfer> consumer) { listener = consumer; }
    boolean running() { return running; }
    boolean pending() { return !id.isEmpty(); }
    String status() { return status; }
    String details() { return details; }
    int percent() { return total == 0 ? 0 : (int) Math.min(100, received * 100 / total); }

    void updateReceiver(List<Protocol.ReceiverEndpoint> found) {
        PeerStore.Peer current = peer;
        if (current == null) return;
        for (Protocol.ReceiverEndpoint mac : found) if (current.pin().startsWith(mac.id())) endpoint = mac;
    }

    void resumeAt(Protocol.ReceiverEndpoint mac) {
        if (peer != null && (mac.id().isEmpty() || peer.pin().startsWith(mac.id()))) endpoint = mac;
    }

    void start(Protocol.ReceiverEndpoint mac, PeerStore.Peer trusted, List<Uri> selection) {
        if (running || pending()) return;
        endpoint = mac;
        peer = trusted;
        uris = List.copyOf(selection);
        id = UUID.randomUUID().toString().replace("-", "");
        received = total = 0;
        details = "";
        remember();
        resume();
    }

    void resume() {
        if (running || !pending()) return;
        paused.set(false);
        cancelled.set(false);
        running = true;
        status = "Préparation des fichiers…";
        signal();
        queue.execute(this::send);
    }

    void pause() {
        if (running) {
            paused.set(true);
            status = "Mise en pause…";
            signal();
        }
    }

    void cancel() {
        if (!pending()) return;
        cancelled.set(true);
        paused.set(true);
        if (!running) {
            running = true;
            status = "Annulation…";
            signal();
            queue.execute(() -> {
                cancelRemote();
                main.post(() -> finished(false, "Transfert annulé"));
            });
        }
    }

    private void remember() {
        try {
            JSONArray entries = new JSONArray();
            for (Uri uri : uris) entries.put(uri.toString());
            JSONObject data = new JSONObject().put("id", id).put("pin", peer.pin())
                .put("name", endpoint.name()).put("host", endpoint.host()).put("port", endpoint.port()).put("uris", entries);
            preferences.edit().putString("queue", data.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void signal() {
        main.post(() -> { if (listener != null) listener.accept(this); });
    }

    private Protocol client() throws Exception { return new Protocol(endpoint, peer.pin(), peer.token()); }
    private String batchPath() { return "/v1/batch/" + id; }

    private void send() {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            JSONArray manifest = new JSONArray();
            List<LocalMedia.Prepared> files = new ArrayList<>();
            long bytes = 0;
            for (Uri uri : uris) {
                LocalMedia.Prepared f = LocalMedia.prepare(context, uri, paused);
                files.add(f);
                bytes += f.size();
                manifest.put(f.manifest());
            }
            total = bytes;
            received = 0;
            String decision = client().json("POST", "/v1/batch",
                new JSONObject().put("id", id).put("files", manifest)).getString("decision");
            status = "En attente de l’accord de l’ordinateur…";
            signal();
            while ("pending".equals(decision) && !paused.get()) {
                Thread.sleep(1000);
                if (!paused.get()) decision = client().json("GET", batchPath(), null).getString("decision");
            }
            if (paused.get()) throw new IOException("Transfert en pause.");
            if (!"accepted".equals(decision)) {
                main.post(() -> finished(false, "Transfert refusé ou annulé sur l’ordinateur"));
                return;
            }
            status = "Envoi vers " + endpoint.name();
            AtomicLongArray progress = new AtomicLongArray(files.size());
            AtomicLongArray traffic = new AtomicLongArray(files.size());
            java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger duplicates = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<Exception> workerError = new java.util.concurrent.atomic.AtomicReference<>();
            long start = System.nanoTime();
            List<Future<?>> tasks = new ArrayList<>();
            for (int worker = 0; worker < 2; worker++) {
                tasks.add(workers.submit(() -> {
                    try {
                        for (int i; !paused.get() && (i = next.getAndIncrement()) < files.size();) {
                            if (upload(i, files.get(i), progress, traffic, start)) duplicates.incrementAndGet();
                        }
                    } catch (Exception error) {
                        if (!paused.get() && workerError.compareAndSet(null, error)) paused.set(true);
                    }
                }));
            }
            for (Future<?> task : tasks) task.get();
            if (workerError.get() != null) throw workerError.get();
            if (paused.get()) throw new IOException("Transfert en pause.");
            int count = files.size();
            int skipped = duplicates.get();
            main.post(() -> finished(true, count + " fichier(s) traités" + (skipped > 0 ? " · " + skipped + " doublon(s)" : "")));
        } catch (Exception error) {
            if (cancelled.get()) {
                cancelRemote();
                main.post(() -> finished(false, "Transfert annulé"));
            } else {
                String reason = error instanceof Protocol.RemoteException ? error.getMessage()
                    : error instanceof javax.net.ssl.SSLException ? "L’identité de l’ordinateur a changé. Vérifie l’appairage."
                    : error instanceof java.net.SocketException || error instanceof java.net.SocketTimeoutException
                    ? "Connexion interrompue. Vérifie le Wi-Fi et reprends l’envoi."
                    : error.getMessage() == null ? "Impossible de poursuivre l’envoi." : error.getMessage();
                main.post(() -> {
                    running = false;
                    status = reason;
                    signal();
                });
            }
        } finally { workers.shutdownNow(); }
    }

    private boolean upload(int index, LocalMedia.Prepared file, AtomicLongArray progress, AtomicLongArray traffic, long start) throws Exception {
        String path = batchPath() + "/file/" + index;
        for (int attempt = 0; attempt < 4; attempt++) {
            if (paused.get()) throw new IOException("Transfert en pause.");
            Protocol api = client();
            try {
                JSONObject current = api.json("GET", path, null);
                long position = current.getLong("offset");
                progress.set(index, position);
                if (current.optBoolean("done")) return current.optBoolean("duplicate");
                try (InputStream input = LocalMedia.open(context.getContentResolver(), file.uri())) {
                    skip(input, position);
                    while (position < file.size()) {
                        long length = Math.min(Protocol.CHUNK, file.size() - position);
                        long newPosition = api.upload(path, input, position, length, paused).getLong("offset");
                        if (newPosition != position + length) throw new IOException("Position inattendue sur l’ordinateur.");
                        position = newPosition;
                        progress.set(index, position);
                        traffic.addAndGet(index, length);
                        report(progress, traffic, start);
                    }
                }
                if (paused.get()) throw new IOException("Transfert en pause.");
                return api.json("POST", path, null).optBoolean("duplicate");
            } catch (IOException error) {
                if (paused.get() || attempt == 3 || error instanceof javax.net.ssl.SSLException
                    || error instanceof Protocol.RemoteException remote && remote.status != 409 && remote.status != 429 && remote.status != 503) {
                    throw error;
                }
                Thread.sleep(500L * (attempt + 1));
            }
        }
        throw new IOException("L’ordinateur n’est plus disponible.");
    }

    private static void skip(InputStream input, long remaining) throws IOException {
        while (remaining > 0) {
            long moved = input.skip(remaining);
            if (moved == 0) {
                if (input.read() < 0) throw new IOException("Le fichier a changé.");
                moved = 1;
            }
            remaining -= moved;
        }
    }

    private synchronized void report(AtomicLongArray progress, AtomicLongArray traffic, long start) {
        long done = 0;
        long sent = 0;
        for (int i = 0; i < progress.length(); i++) {
            done += progress.get(i);
            sent += traffic.get(i);
        }
        received = done;
        double rate = sent / Math.max(0.1, (System.nanoTime() - start) / 1e9);
        if (rate > 0) {
            long seconds = (long) Math.ceil(Math.max(0, total - done) / rate);
            details = done >= total ? "Vérification de l’intégrité sur l’ordinateur…"
                : String.format(Locale.FRANCE, "%.1f Mo/s · %d min %02d s restantes",
                    rate / 1_000_000, seconds / 60, seconds % 60);
        }
        signal();
    }

    private void cancelRemote() {
        try { client().json("DELETE", batchPath(), null); }
        catch (Exception unavailable) { /* The Mac can clear it from its own interface. */ }
    }

    private void finished(boolean success, String message) {
        String target = endpoint.name();
        id = "";
        uris = List.of();
        running = false;
        status = message;
        details = "";
        if (success) received = total;
        preferences.edit().remove("queue").apply();
        if (success) {
            String history = preferences.getString("history", "");
            String date = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date());
            String updated = date + " · " + target + "\n" + message + "\n\n" + history;
            preferences.edit().putString("history", updated.substring(0, Math.min(14000, updated.length()))).apply();
            notifyUser(message);
        }
        signal();
    }

    String history() { return preferences.getString("history", ""); }

    private void notifyUser(String message) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("transfers", "Transferts EasyPhotoDropForGrandpa", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(1, new Notification.Builder(context, "transfers").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Transfert EasyPhotoDropForGrandpa terminé").setContentText(message).setContentIntent(open).setAutoCancel(true).build());
    }
}
