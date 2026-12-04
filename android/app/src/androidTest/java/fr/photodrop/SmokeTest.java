package fr.photodrop;

import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SmokeTest {
    @Test public void freshScreenOffersSelectionAndRequiresMacAndFilesBeforeSending() {
        try (ActivityScenario<MainActivity> screen = ActivityScenario.launch(MainActivity.class)) {
            screen.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                assertNotNull(button(root, "Choisir des photos ou vidéos"));
                assertNotNull(button(root, "Sélectionner un album entier"));
                Button send = button(root, "Envoyer au Mac");
                assertNotNull(send);
                assertFalse(send.isEnabled());
            });
        }
    }

    @Test public void sharesToPhotoDropWithoutOpeningItFirst() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent share = new Intent(Intent.ACTION_SEND_MULTIPLE)
            .setPackage(context.getPackageName()).setType("image/jpeg");
        assertNotNull(share.resolveActivity(context.getPackageManager()));
    }

    @Test public void discoversRegisteredReceiverAndItsPort() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        NsdManager nsd = context.getSystemService(NsdManager.class);
        try (ServerSocket socket = new ServerSocket(0)) {
            NsdServiceInfo info = new NsdServiceInfo();
            String id = "feed0123456789abcdef0123";
            info.setServiceType(Discovery.RECEIVER);
            info.setServiceName("PhotoDrop test réseau");
            info.setPort(socket.getLocalPort());
            info.setAttribute("id", id.getBytes(StandardCharsets.US_ASCII));
            CountDownLatch registered = new CountDownLatch(1);
            AtomicReference<Integer> error = new AtomicReference<>();
            NsdManager.RegistrationListener advertiser = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo service) { registered.countDown(); }
                @Override public void onServiceUnregistered(NsdServiceInfo service) {}
                @Override public void onRegistrationFailed(NsdServiceInfo service, int code) {
                    error.set(code);
                    registered.countDown();
                }
                @Override public void onUnregistrationFailed(NsdServiceInfo service, int code) {}
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, advertiser);
            CountDownLatch found = new CountDownLatch(1);
            Discovery discovery = new Discovery(context, macs -> {
                if (macs.stream().anyMatch(mac -> id.equals(mac.id()) && mac.port() == socket.getLocalPort())) {
                    found.countDown();
                }
            });
            try {
                assertTrue("Bonjour n’a pas enregistré le service", registered.await(15, TimeUnit.SECONDS));
                assertNull(error.get());
                instrumentation.runOnMainSync(() -> discovery.start("Android test"));
                assertTrue("Bonjour n’a pas détecté le service", found.await(25, TimeUnit.SECONDS));
            } finally {
                instrumentation.runOnMainSync(discovery::stop);
                try { nsd.unregisterService(advertiser); } catch (IllegalArgumentException ignored) {}
            }
        }
    }

    private static Button button(View view, String title) {
        if (view instanceof Button action && action.getText().toString().equals(title)) return action;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            Button found = button(group.getChildAt(i), title);
            if (found != null) return found;
        }
        return null;
    }
}
