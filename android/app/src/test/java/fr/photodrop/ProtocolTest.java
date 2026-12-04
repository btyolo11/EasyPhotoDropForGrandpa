package fr.photodrop;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProtocolTest {
    @Test public void manualAddressAcceptsOnlyNumericIPv4AndValidPorts() {
        assertTrue(Protocol.validIPv4("192.168.43.1"));
        assertTrue(Protocol.validIPv4("172.20.10.1"));
        assertFalse(Protocol.validIPv4("192.168.01.4"));
        assertFalse(Protocol.validIPv4("256.0.0.1"));
        assertFalse(Protocol.validIPv4("127.0.0.1/redirect"));
        assertFalse(Protocol.validIPv4("example.org"));
        assertThrows(IllegalArgumentException.class, () -> new Protocol.ReceiverEndpoint("Mac", "192.168.1.1", 0, ""));
    }

    @Test public void pairingUsesExactHexAndAcceptsFormattingFromMac() throws Exception {
        assertEquals("abcd0123", Protocol.cleanCode("ABCD-0123 "));
        assertEquals("007f80ff", Protocol.hex(new byte[]{0, 127, -128, -1}));
        var endpoint = new Protocol.ReceiverEndpoint("Mac", "192.168.1.1", 51000, "");
        assertThrows(java.io.IOException.class, () -> new Protocol(endpoint, "123456", null));
        new Protocol(endpoint, "abcd0123abcd0123abcd", null);
    }
}
