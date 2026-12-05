package fr.photodrop;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class Protocol {
    static final int CHUNK = 8 * 1024 * 1024;
    record ReceiverEndpoint(String name, String host, int port, String id) {
        ReceiverEndpoint {
            if (!validIPv4(host) || port < 1 || port > 65535) throw new IllegalArgumentException("Adresse de l’ordinateur invalide.");
        }
    }
    static final class RemoteException extends IOException {
        final int status;
        RemoteException(int status, String message) { super(message); this.status = status; }
    }

    private final ReceiverEndpoint mac;
    private final String token;
    private final SSLSocketFactory sockets;
    volatile String fingerprint;

    /** Trusts the first certificate it sees and records its fingerprint: only for pairing with a 4-digit code. */
    static Protocol firstContact(ReceiverEndpoint mac) throws Exception { return new Protocol(mac, "", null); }

    Protocol(ReceiverEndpoint mac, String pin, String token) throws Exception {
        if (!pin.matches("|[0-9a-f]{20}|[0-9a-f]{64}")) throw new IOException("Code de l’ordinateur invalide.");
        this.mac = mac;
        this.token = token;
        SSLContext ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String method) throws CertificateException {
                throw new CertificateException("Identité TLS inattendue.");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String method) throws CertificateException {
                try {
                    if (chain == null || chain.length != 1) throw new CertificateException("Identité de l’ordinateur absente.");
                    chain[0].checkValidity();
                    String full = hex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
                    byte[] expected = pin.getBytes(StandardCharsets.US_ASCII);
                    byte[] received = full.substring(0, pin.length()).getBytes(StandardCharsets.US_ASCII);
                    if (!MessageDigest.isEqual(expected, received)) throw new CertificateException("Le code ne correspond pas à cet ordinateur.");
                    fingerprint = full;
                } catch (java.security.GeneralSecurityException error) { throw new CertificateException(error); }
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        sockets = ssl.getSocketFactory();
    }

    JSONObject json(String method, String path, JSONObject body) throws Exception {
        byte[] data = body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8);
        return request(method, path, data == null ? -1 : data.length, -1,
            data == null ? null : out -> out.write(data));
    }

    JSONObject upload(String path, InputStream input, long offset, long count, AtomicBoolean paused) throws Exception {
        return request("PUT", path, count, offset, out -> {
            byte[] buffer = new byte[128 * 1024];
            long remaining = count;
            while (remaining > 0) {
                if (paused.get()) throw new IOException("Transfert en pause.");
                int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) throw new EOFException("Le fichier a changé pendant l’envoi.");
                out.write(buffer, 0, read);
                remaining -= read;
            }
        });
    }

    private interface Body { void write(OutputStream out) throws IOException; }

    private JSONObject request(String method, String path, long length, long offset, Body body) throws Exception {
        URL url = new URL("https", mac.host(), mac.port(), path);
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
        try {
            conn.setSSLSocketFactory(sockets);
            // The pinned certificate is the identity. IP addresses can change.
            conn.setHostnameVerifier((host, session) -> fingerprint != null);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(method.equals("POST") && path.contains("/file/") ? 1800000 : 15000);
            conn.setRequestMethod(method);
            conn.setUseCaches(false);
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(length);
                conn.setRequestProperty("Content-Type", offset < 0 ? "application/json" : "application/octet-stream");
                if (offset >= 0) conn.setRequestProperty("X-Offset", Long.toString(offset));
                try (OutputStream out = conn.getOutputStream()) { body.write(out); }
            }
            int status = conn.getResponseCode();
            InputStream response = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            JSONObject value = new JSONObject();
            if (response != null) {
                try (InputStream in = response; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[1024];
                    for (int n; (n = in.read(buffer)) != -1;) {
                        if (bytes.size() + n > 65536) throw new IOException("Réponse locale trop grande.");
                        bytes.write(buffer, 0, n);
                    }
                    try { value = new JSONObject(bytes.toString("UTF-8")); }
                    catch (org.json.JSONException invalid) {
                        if (status < 400) throw new IOException("Cet ordinateur ne répond pas avec EasyPhotoDropForGrandpa.", invalid);
                    }
                }
            }
            if (status < 200 || status >= 300) throw new RemoteException(status,
                value.optString("error", "Réponse de l’ordinateur inattendue (" + status + ")."));
            return value;
        } finally { conn.disconnect(); }
    }

    static boolean validIPv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return false;
        }
        return true;
    }

    static String hex(byte[] bytes) {
        char[] chars = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            result[i * 2] = chars[(bytes[i] & 255) >>> 4];
            result[i * 2 + 1] = chars[bytes[i] & 15];
        }
        return new String(result);
    }

    static String cleanCode(String code) { return code.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT); }
}
