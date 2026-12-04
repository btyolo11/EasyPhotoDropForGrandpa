package fr.photodrop;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class PeerStore {
    record Peer(String pin, String token, String name) {}
    private static final String ALIAS = "PhotoDrop.network.v1";
    private final SharedPreferences preferences;

    PeerStore(Context context) {
        preferences = context.getSharedPreferences("photodrop_peers", Context.MODE_PRIVATE);
    }

    private synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    synchronized void save(Peer peer) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(peer.pin().getBytes(StandardCharsets.UTF_8));
        JSONObject data = new JSONObject().put("name", peer.name())
            .put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
            .put("token", Base64.encodeToString(cipher.doFinal(peer.token().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP));
        if (!preferences.edit().putString(peer.pin(), data.toString()).commit()) {
            throw new java.io.IOException("Impossible de mémoriser cet ordinateur.");
        }
    }

    synchronized Peer get(String identity) {
        if (identity == null || identity.length() < 24) return null;
        for (String pin : preferences.getAll().keySet()) {
            if (!pin.startsWith(identity)) continue;
            try {
                JSONObject data = new JSONObject(preferences.getString(pin, ""));
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
                    Base64.decode(data.getString("iv"), Base64.NO_WRAP)));
                cipher.updateAAD(pin.getBytes(StandardCharsets.UTF_8));
                String token = new String(cipher.doFinal(Base64.decode(data.getString("token"), Base64.NO_WRAP)), StandardCharsets.UTF_8);
                return new Peer(pin, token, data.getString("name"));
            } catch (Exception unreadable) {
                return null;
            }
        }
        return null;
    }

    List<Peer> list() {
        List<Peer> peers = new ArrayList<>();
        for (String pin : preferences.getAll().keySet()) {
            Peer peer = get(pin);
            if (peer != null) peers.add(peer);
        }
        return peers;
    }

    void remove(String pin) { preferences.edit().remove(pin).apply(); }
}
