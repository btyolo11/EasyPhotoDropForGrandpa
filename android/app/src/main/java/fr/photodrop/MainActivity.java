package fr.photodrop;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int PHOTOS = 1, DOCUMENTS = 2, ALBUM_PERMISSION = 3;
    private static final int MAX_SELECTION = 2000;
    private final LinkedHashSet<Uri> selection = new LinkedHashSet<>();
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private List<Protocol.ReceiverEndpoint> nearby = List.of();
    private Protocol.ReceiverEndpoint chosen;
    private boolean chosenManually;
    private Discovery discovery;
    private PeerStore peers;
    private Transfer transfer;
    private boolean pairing;
    private boolean discoveryStarted;
    private int bg, card, text, muted, accent, onAccent;
    private LinearLayout devices, preview, actions;
    private TextView selectionLabel, status, metrics;
    private ProgressBar progress;
    private Button send, pause, cancel, resume;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        peers = new PeerStore(this);
        transfer = Transfer.get(this);
        discovery = new Discovery(this, found -> {
            nearby = found;
            transfer.updateReceiver(found);
            if (chosen != null && !chosen.id().isEmpty()) {
                for (Protocol.ReceiverEndpoint mac : found) if (mac.id().equals(chosen.id())) {
                    chosen = mac;
                    chosenManually = false;
                    break;
                }
            }
            showDevices();
        });
        makeView();
        if (state == null) readIncoming(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readIncoming(intent);
    }

    @Override protected void onStart() {
        super.onStart();
        transfer.observe(ignored -> refreshTransfer());
        if (!discoveryStarted) {
            discovery.start(deviceName());
            discoveryStarted = true;
        }
        refreshTransfer();
    }

    @Override protected void onStop() {
        transfer.observe(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        discovery.stop();
        background.shutdownNow();
        thumbnails.shutdownNow();
        super.onDestroy();
    }

    private boolean dark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void makeView() {
        bg = Color.parseColor(dark() ? "#0B1220" : "#EFF5FE");
        card = Color.parseColor(dark() ? "#17243A" : "#FFFFFF");
        text = Color.parseColor(dark() ? "#EEF5FF" : "#11213C");
        muted = Color.parseColor(dark() ? "#AABCDA" : "#465D7E");
        accent = Color.parseColor(dark() ? "#86BCFF" : "#1459D3");
        onAccent = dark() ? Color.parseColor("#081C3C") : Color.WHITE;

        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(bg);
        LinearLayout content = vertical();
        content.setPadding(dp(20), dp(20), dp(20), dp(28));
        scroll.addView(content);
        if (Build.VERSION.SDK_INT >= 35) scroll.setOnApplyWindowInsetsListener((view, inset) -> {
            var bars = inset.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            scroll.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(scroll);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(fr.photodrop.R.drawable.photodrop_logo);
        header.addView(icon, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView title = label("EasyPhotoDropForGrandpa", 26, true, text);
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title);
        content.addView(header);
        add(content, label("Envoie tes fichiers vers ton ordinateur", 16, false, muted), 8);

        LinearLayout deviceCard = panel(content, "Ordinateurs à proximité");
        devices = vertical();
        deviceCard.addView(devices);
        add(deviceCard, button("Saisir une adresse IP", false, v -> manual()), 8);

        LinearLayout selectCard = panel(content, "Fichiers à envoyer");
        selectionLabel = label("Aucun fichier sélectionné", 15, false, muted);
        add(selectCard, selectionLabel, 4);
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        preview = new LinearLayout(this);
        strip.addView(preview);
        add(selectCard, strip, 8);
        add(selectCard, button("Choisir des photos ou vidéos", false, v -> picker(true)), 8);
        add(selectCard, button("Sélectionner un album entier", false, v -> requestAlbums()), 6);
        add(selectCard, button("Ajouter des fichiers", false, v -> picker(false)), 6);
        add(selectCard, button("Vider la sélection", false, v -> {
            selection.clear();
            showSelection();
        }), 6);

        actions = panel(content, "Transfert");
        send = button("Envoyer à l’ordinateur", true, v -> send());
        add(actions, send, 4);
        status = label("", 15, true, text);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(actions, status, 10);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setContentDescription("Progression du transfert");
        add(actions, progress, 6);
        metrics = label("", 14, false, muted);
        add(actions, metrics, 6);
        pause = button("Mettre en pause", false, v -> transfer.pause());
        resume = button("Reprendre", true, v -> {
            if (chosen != null) transfer.resumeAt(chosen);
            transfer.resume();
        });
        cancel = button("Annuler le transfert", false, v -> new AlertDialog.Builder(this)
            .setTitle("Annuler le transfert ?").setMessage("Les fichiers déjà reçus restent sur l’ordinateur.")
            .setNegativeButton("Retour", null).setPositiveButton("Annuler l’envoi", (d, w) -> transfer.cancel()).show());
        add(actions, pause, 6);
        add(actions, resume, 6);
        add(actions, cancel, 6);
        add(content, button("Historique", false, v -> showHistory()), 14);
        add(content, button("Ordinateurs mémorisés", false, v -> managePeers()), 6);
        showDevices();
        showSelection();
        refreshTransfer();
    }

    private LinearLayout panel(LinearLayout parent, String name) {
        LinearLayout section = vertical();
        section.setPadding(dp(16), dp(14), dp(16), dp(16));
        section.setBackground(shape(card, 22));
        TextView heading = label(name, 19, true, text);
        heading.setAccessibilityHeading(true);
        add(section, heading, 0);
        add(parent, section, 16);
        return section;
    }

    private TextView label(String name, int size, boolean bold, int color) {
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextSize(size);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setTextColor(color);
        return label;
    }

    private Button button(String name, boolean primary, View.OnClickListener action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(name);
        button.setTextSize(15);
        button.setMinHeight(dp(48));
        button.setTextColor(primary ? onAccent : accent);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(dark() ? 0x337FBBFF : 0x332466DD),
            shape(primary ? accent : bg, 14), null));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setOnClickListener(action);
        return button;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void add(LinearLayout target, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        target.addView(child, params);
    }

    private int dp(int count) { return Math.round(count * getResources().getDisplayMetrics().density); }

    private void showDevices() {
        devices.removeAllViews();
        if (nearby.isEmpty() && chosen == null) {
            add(devices, label("Recherche sur le réseau Wi-Fi…", 15, false, muted), 8);
        }
        boolean foundChosen = false;
        for (Protocol.ReceiverEndpoint mac : nearby) {
            boolean current = chosen != null && mac.id().equals(chosen.id());
            foundChosen |= current;
            boolean trusted = peers.get(mac.id()) != null;
            add(devices, button(mac.name() + (current ? " · sélectionné" : trusted ? " · appairé" : " · disponible"), current, v -> {
                chosen = mac;
                chosenManually = false;
                showDevices();
            }), 6);
        }
        if (chosen != null && !foundChosen) {
            String state = chosenManually ? " · adresse manuelle" : " · hors ligne";
            add(devices, label(chosen.name() + state, 15, true, muted), 8);
        }
        if (chosen != null && (foundChosen || chosenManually) && peers.get(chosen.id()) == null
                && !pairing && !transfer.pending()) {
            add(devices, button("Appairer cet ordinateur", false, v -> pairCode(chosen, List.of())), 8);
        }
        updateSendButton();
    }

    private void showSelection() {
        int n = selection.size();
        selectionLabel.setText(n == 0 ? "Aucun fichier sélectionné" : n + (n == 1 ? " fichier sélectionné" : " fichiers sélectionnés"));
        preview.removeAllViews();
        int i = 0;
        for (Uri uri : selection) {
            if (i++ == 20) break;
            ImageView image = new ImageView(this);
            image.setImageResource(android.R.drawable.ic_menu_save);
            image.setBackground(shape(bg, 10));
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setContentDescription("Retirer le fichier " + i);
            image.setOnClickListener(v -> {
                selection.remove(uri);
                showSelection();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(60), dp(60));
            lp.setMarginEnd(dp(6));
            preview.addView(image, lp);
            thumbnails.execute(() -> {
                try {
                    var bitmap = getContentResolver().loadThumbnail(uri, new Size(dp(64), dp(64)), null);
                    runOnUiThread(() -> image.setImageBitmap(bitmap));
                } catch (Exception ignored) { /* Generic file icon is used. */ }
            });
        }
        updateSendButton();
    }

    private void updateSendButton() {
        if (send == null) return;
        boolean ready = !pairing && !transfer.pending() && chosen != null && !selection.isEmpty();
        send.setEnabled(ready);
        send.setAlpha(ready ? 1f : .52f);
        send.setText(pairing ? "Appairage en cours…" : "Envoyer à l’ordinateur");
    }

    private void refreshTransfer() {
        status.setText(transfer.status());
        metrics.setText(transfer.details());
        progress.setProgress(transfer.percent(), true);
        boolean pending = transfer.pending();
        progress.setVisibility(pending || transfer.percent() > 0 ? View.VISIBLE : View.GONE);
        pause.setVisibility(transfer.running() && pending ? View.VISIBLE : View.GONE);
        resume.setVisibility(!transfer.running() && pending ? View.VISIBLE : View.GONE);
        cancel.setVisibility(pending ? View.VISIBLE : View.GONE);
        updateSendButton();
    }

    private void picker(boolean media) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        if (media) intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(intent, media ? PHOTOS : DOCUMENTS); }
        catch (android.content.ActivityNotFoundException missing) { toast("Le sélecteur de fichiers est indisponible."); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode == PHOTOS || requestCode == DOCUMENTS) && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = collect(data);
            boolean canRead = (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0;
            if (canRead) for (Uri uri : uris) {
                try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                catch (SecurityException ignored) { /* Some providers grant temporary access only. */ }
            }
            addFiles(uris);
        }
    }

    private void readIncoming(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            addFiles(collect(intent));
            intent.setAction(Intent.ACTION_MAIN);
        }
    }

    @SuppressWarnings("deprecation")
    private List<Uri> collect(Intent intent) {
        LinkedHashSet<Uri> uris = new LinkedHashSet<>();
        if (intent.getData() != null) uris.add(intent.getData());
        ClipData clips = intent.getClipData();
        if (clips != null) for (int i = 0; i < clips.getItemCount(); i++) {
            Uri uri = clips.getItemAt(i).getUri();
            if (uri != null) uris.add(uri);
        }
        try {
            Bundle extras = intent.getExtras();
            Object value = extras == null ? null : extras.get(Intent.EXTRA_STREAM);
            if (value instanceof Uri uri) uris.add(uri);
            if (value instanceof ArrayList<?> list) for (Object entry : list) if (entry instanceof Uri uri) uris.add(uri);
        } catch (RuntimeException ignored) { /* Malformed share data. */ }
        return new ArrayList<>(uris);
    }

    private void addFiles(List<Uri> uris) {
        boolean truncated = false;
        for (Uri uri : uris) {
            if (!"content".equals(uri.getScheme()) || selection.contains(uri)) continue;
            if (selection.size() == MAX_SELECTION) { truncated = true; break; }
            selection.add(uri);
        }
        if (truncated) toast("Maximum de 2 000 fichiers par envoi.");
        showSelection();
    }

    private void requestAlbums() {
        List<String> permissions = new ArrayList<>();
        permissions.add(Manifest.permission.READ_MEDIA_IMAGES);
        permissions.add(Manifest.permission.READ_MEDIA_VIDEO);
        permissions.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        permissions.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        boolean hasMedia = checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED;
        boolean hasLocation = checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (hasMedia && hasLocation) { chooseAlbum(); return; }
        new AlertDialog.Builder(this).setTitle("Accéder aux albums")
            .setMessage("Autorise l’accès aux photos et vidéos pour choisir un album. L’accès à la localisation des médias permet de conserver les coordonnées déjà présentes dans tes fichiers.")
            .setNegativeButton("Retour", null).setPositiveButton("Continuer", (d, w) ->
                requestPermissions(permissions.toArray(new String[0]), ALBUM_PERMISSION)).show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == ALBUM_PERMISSION) chooseAlbum();
    }

    private void chooseAlbum() {
        background.execute(() -> {
            Map<String, List<Uri>> albums = LocalMedia.albums(getContentResolver());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (albums.isEmpty()) { toast("Aucun album accessible. Vérifie les autorisations ou utilise le sélecteur."); return; }
                var entries = new ArrayList<>(albums.entrySet());
                String[] labels = new String[entries.size()];
                for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).getKey().split("\n")[0]
                    + " · " + entries.get(i).getValue().size();
                new AlertDialog.Builder(this).setTitle("Choisir un album")
                    .setItems(labels, (d, which) -> addFiles(entries.get(which).getValue()))
                    .setNegativeButton("Retour", null).show();
            });
        });
    }

    private void manual() {
        EditText address = new EditText(this);
        address.setHint("192.168.1.12:54321");
        address.setSingleLine(true);
        address.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("Adresse de l’ordinateur")
            .setMessage("Recopie l’adresse et le port affichés dans EasyPhotoDropForGrandpa sur l’ordinateur.")
            .setView(address).setNegativeButton("Retour", null)
            .setPositiveButton("Sélectionner", (d, w) -> {
                try {
                    String[] parts = address.getText().toString().trim().split(":", -1);
                    if (parts.length != 2) throw new IllegalArgumentException();
                    chosen = new Protocol.ReceiverEndpoint("Ordinateur", parts[0], Integer.parseInt(parts[1]), "");
                    chosenManually = true;
                    showDevices();
                } catch (RuntimeException invalid) { toast("Vérifie l’adresse IPv4 et le numéro de port."); }
            }).show();
    }

    private void send() {
        if (chosen == null || selection.isEmpty()) return;
        Protocol.ReceiverEndpoint mac = chosen;
        List<Uri> files = List.copyOf(selection);
        PeerStore.Peer trusted = peers.get(mac.id());
        if (trusted != null) { start(mac, trusted, files); return; }
        if (mac.id().isEmpty() && !peers.list().isEmpty()) {
            List<PeerStore.Peer> known = peers.list();
            List<String> labels = new ArrayList<>();
            for (PeerStore.Peer peer : known) labels.add(peer.name());
            labels.add("Appairer un nouveà l’ordinateur");
            new AlertDialog.Builder(this).setTitle("À quel ordinateur appartient cette adresse ?")
                .setItems(labels.toArray(new String[0]), (d, index) -> {
                    if (index == known.size()) pairCode(mac, files);
                    else start(mac, known.get(index), files);
                }).setNegativeButton("Retour", null).show();
        } else pairCode(mac, files);
    }

    private void pairCode(Protocol.ReceiverEndpoint mac, List<Uri> files) {
        EditText code = new EditText(this);
        code.setHint("Code à 4 chiffres");
        code.setSingleLine(true);
        code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        new AlertDialog.Builder(this).setTitle("Appairer l’ordinateur")
            .setMessage("Sur l’ordinateur, clique sur « Appairer un téléphone », puis recopie le code à 4 chiffres.")
            .setView(code).setNegativeButton("Retour", null)
            .setPositiveButton("Vérifier", (d, w) -> {
                String pin = Protocol.cleanCode(code.getText().toString());
                if (!pin.matches("[0-9]{4}")) { toast("Le code doit contenir 4 chiffres."); return; }
                pairing = true;
                showDevices();
                background.execute(() -> pair(mac, pin, files));
            }).show();
    }

    private void pair(Protocol.ReceiverEndpoint mac, String pin, List<Uri> files) {
        AlertDialog[] waiting = new AlertDialog[1];
        var stopped = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            Protocol connection = Protocol.firstContact(mac);
            JSONObject offer = connection.json("POST", "/v1/pair", new JSONObject().put("name", deviceName()).put("pin", pin));
            String full = connection.fingerprint;
            if (full == null || (!mac.id().isEmpty() && !full.startsWith(mac.id()))) throw new IOException("Identité de l’ordinateur différente de celle annoncée.");
            String confirmation = offer.getString("code").toUpperCase(Locale.ROOT);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) { stopped.set(true); return; }
                waiting[0] = new AlertDialog.Builder(this).setTitle("Vérifie sur l’ordinateur")
                    .setMessage("Accepte la demande qui affiche ce code\n\n" + confirmation)
                    .setNegativeButton("Annuler", (d, w) -> stopped.set(true))
                    .setOnCancelListener(d -> stopped.set(true)).show();
            });
            Protocol poll = new Protocol(mac, full, offer.getString("ticket"));
            long deadline = android.os.SystemClock.elapsedRealtime() + 120000;
            while (!stopped.get() && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(800);
                JSONObject result = poll.json("GET", "/v1/pair", null);
                if (stopped.get()) break;
                String decision = result.getString("decision");
                if ("refused".equals(decision)) throw new IOException("Appairage refusé sur l’ordinateur.");
                if ("accepted".equals(decision)) {
                    PeerStore.Peer peer = new PeerStore.Peer(full, result.getString("token"), mac.name());
                    peers.save(peer);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (waiting[0] != null) waiting[0].dismiss();
                        pairing = false;
                        chosen = new Protocol.ReceiverEndpoint(mac.name(), mac.host(), mac.port(), full.substring(0, 24));
                        showDevices();
                        if (files.isEmpty()) toast("Ordinateur appairé.");
                        else start(chosen, peer, files);
                    });
                    return;
                }
            }
            if (!stopped.get()) throw new IOException("Appairage expiré. Rouvre-le sur l’ordinateur.");
            runOnUiThread(() -> { pairing = false; showDevices(); });
        } catch (Exception error) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (waiting[0] != null) waiting[0].dismiss();
                pairing = false;
                showDevices();
                toast(error instanceof javax.net.ssl.SSLException ? "Connexion sécurisée impossible avec cet ordinateur."
                    : error instanceof Protocol.RemoteException ? error.getMessage()
                    : "Appairage interrompu. Vérifie l’adresse, le code et le Wi-Fi.");
            });
        }
    }

    private void start(Protocol.ReceiverEndpoint mac, PeerStore.Peer peer, List<Uri> files) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && !getPreferences(MODE_PRIVATE).getBoolean("notification_asked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notification_asked", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4);
        }
        transfer.start(mac, peer, files);
        refreshTransfer();
    }

    private void showHistory() {
        String history = transfer.history();
        new AlertDialog.Builder(this).setTitle("Historique des envois")
            .setMessage(history.isBlank() ? "Aucun transfert terminé." : history)
            .setPositiveButton("Fermer", null).show();
    }

    private void managePeers() {
        List<PeerStore.Peer> saved = peers.list();
        var dialog = new AlertDialog.Builder(this).setTitle("Ordinateurs mémorisés").setNegativeButton("Fermer", null);
        if (saved.isEmpty()) dialog.setMessage("Aucun ordinateur appairé.");
        else dialog.setItems(saved.stream().map(PeerStore.Peer::name).toArray(String[]::new), (d, which) ->
            new AlertDialog.Builder(this).setTitle("Oublier cet ordinateur ?")
                .setMessage("Pour révoquer également l’accès côté ordinateur, retire le téléphone de la liste des appareils de confiance sur l’ordinateur.")
                .setNegativeButton("Retour", null).setPositiveButton("Oublier", (confirm, index) -> {
                    peers.remove(saved.get(which).pin());
                    showDevices();
                }).show());
        dialog.show();
    }

    private String deviceName() {
        String name = Build.MODEL == null ? "Téléphone Android" : Build.MODEL.trim();
        return name.isBlank() ? "Téléphone Android" : name;
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
