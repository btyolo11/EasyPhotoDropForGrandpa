package fr.photodrop;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ReceiverIntegrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void actualAndroidClientProtocolTransfersBytesToGoReceiver() throws Exception {
        String executable = System.getenv("PHOTODROP_RECEIVER_TEST_BIN");
        assumeTrue("Le binaire Go doit être compilé pour ce test", executable != null && Files.isExecutable(Path.of(executable)));

        String controlToken = Protocol.hex(new SecureRandom().generateSeed(32));
        Path state = temporary.newFolder("state").toPath();
        Path destination = temporary.newFolder("incoming").toPath();
        ProcessBuilder command = new ProcessBuilder(executable, state.toString(), destination.toString());
        command.environment().put("PHOTODROP_CONTROL", controlToken);
        command.redirectError(ProcessBuilder.Redirect.INHERIT);
        Process receiver = command.start();
        try (BufferedReader startup = new BufferedReader(new InputStreamReader(receiver.getInputStream(), StandardCharsets.UTF_8))) {
            JSONObject addresses = new JSONObject(startup.readLine());
            var mac = new Protocol.ReceiverEndpoint("Mac de test", "127.0.0.1", addresses.getInt("lan"), addresses.getString("id"));
            Control desk = new Control(addresses.getInt("local"), controlToken);
            String pairingCode = desk.json("/pair/open", new JSONObject()).getString("code");
            assertTrue(pairingCode.matches("[0-9]{4}"));

            Protocol wrongCertificate = new Protocol(mac, "0".repeat(20), null);
            assertThrows(javax.net.ssl.SSLException.class,
                () -> wrongCertificate.json("POST", "/v1/pair", new JSONObject().put("name", "Faux certificat").put("pin", pairingCode)));

            Protocol first = Protocol.firstContact(mac);
            String wrongCode = String.format("%04d", (Integer.parseInt(pairingCode) + 1) % 10000);
            Protocol.RemoteException refused = assertThrows(Protocol.RemoteException.class,
                () -> first.json("POST", "/v1/pair", new JSONObject().put("name", "Faux code").put("pin", wrongCode)));
            assertEquals(403, refused.status);
            JSONObject offer = first.json("POST", "/v1/pair", new JSONObject().put("name", "Samsung de test").put("pin", pairingCode));
            assertTrue(first.fingerprint.startsWith(addresses.getString("id")));
            JSONObject pending = desk.json("/snapshot", null).getJSONArray("offers").getJSONObject(0);
            assertEquals(offer.getString("code"), pending.getString("code"));
            desk.json("/pair/decision", new JSONObject().put("id", pending.getString("id")).put("accept", true));
            Protocol polling = new Protocol(mac, first.fingerprint, offer.getString("ticket"));
            String token = polling.json("GET", "/v1/pair", null).getString("token");
            Protocol sender = new Protocol(mac, first.fingerprint, token);

            byte[] data = "PhotoDrop conserve la suite d’octets originale.".getBytes(StandardCharsets.UTF_8);
            String check = Protocol.hex(MessageDigest.getInstance("SHA-256").digest(data));
            String id = UUID.randomUUID().toString().replace("-", "");
            JSONObject file = new JSONObject().put("name", "transfert.txt").put("size", data.length)
                .put("hash", check).put("modified", 1720000000000L);
            assertEquals("pending", sender.json("POST", "/v1/batch",
                new JSONObject().put("id", id).put("files", new JSONArray().put(file))).getString("decision"));
            desk.json("/batch/decision", new JSONObject().put("id", id).put("accept", true));
            String path = "/v1/batch/" + id + "/file/0";
            int firstPart = 12;
            var paused = new AtomicBoolean();
            sender.upload(path, new ByteArrayInputStream(data, 0, firstPart), 0, firstPart, paused);
            assertEquals(firstPart, sender.json("GET", path, null).getLong("offset"));
            sender.upload(path, new ByteArrayInputStream(data, firstPart, data.length - firstPart),
                firstPart, data.length - firstPart, paused);
            assertTrue(sender.json("POST", path, null).getBoolean("done"));
            assertArrayEquals(data, Files.readAllBytes(destination.resolve("transfert.txt")));
        } finally {
            receiver.getOutputStream().close();
            if (!receiver.waitFor(5, TimeUnit.SECONDS)) receiver.destroyForcibly();
        }
    }

    private record Control(int port, String token) {
        JSONObject json(String path, JSONObject body) throws Exception {
            URL url = new URL("http", "127.0.0.1", port, path);
            HttpURLConnection request = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            request.setRequestProperty("Authorization", "Bearer " + token);
            request.setConnectTimeout(5000);
            request.setReadTimeout(5000);
            try {
                if (body != null) {
                    request.setRequestMethod("POST");
                    request.setDoOutput(true);
                    try (var output = request.getOutputStream()) {
                        output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }
                assertEquals(200, request.getResponseCode());
                String reply;
                try (var input = request.getInputStream()) {
                    reply = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                return "true".equals(reply.strip()) ? new JSONObject().put("ok", true) : new JSONObject(reply);
            } finally {
                request.disconnect();
            }
        }
    }
}
