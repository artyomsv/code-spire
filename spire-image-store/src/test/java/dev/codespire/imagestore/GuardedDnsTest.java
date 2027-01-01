package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardedDnsTest {

    private static final Duration LONG = Duration.ofSeconds(30);

    @Test
    void aPrivateAddressIsFineBecauseManyRegistriesAreInTheHouse() throws UnknownHostException {
        InetAddress[] inTheHouse = {InetAddress.getByName("10.0.0.1")};

        assertArrayEquals(inTheHouse, new GuardedDns(host -> inTheHouse, LONG).resolve("registry.test"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1", "169.254.169.254", "0.0.0.0", "fe80::1", "::ffff:127.0.0.1",
            "64:ff9b::7f00:1"})
    void aForbiddenAddressIsRefusedAlsoBehindAGoodOne(String forbidden) {
        GuardedDns names = new GuardedDns(host -> new InetAddress[] {InetAddress.getByName("10.0.0.1"),
                InetAddress.getByName(forbidden)}, LONG);

        assertThrows(GuardedDns.ForbiddenAddressException.class, () -> names.resolve("registry.test"));
    }

    @Test
    void aNameWithoutAnAddressIsUnknown() {
        assertThrows(UnknownHostException.class, () -> new GuardedDns(host -> new InetAddress[0], LONG).resolve("x.test"));
    }

    @Test
    @Timeout(20)
    void aLookupThatHangsEnds() {
        CountDownLatch never = new CountDownLatch(1);
        GuardedDns names = new GuardedDns(host -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new InetAddress[0];
        }, Duration.ofMillis(50));

        UnknownHostException late = assertThrows(UnknownHostException.class, () -> names.resolve("registry.test"));
        assertTrue(late.getMessage().contains("too long"));
    }

    @Test
    void aFailedLookupDoesNotNameTheHost() {
        GuardedDns names = new GuardedDns(host -> {
            throw new UnknownHostException(host);
        }, LONG);

        UnknownHostException failed = assertThrows(UnknownHostException.class, () -> names.resolve("registry.test"));
        assertFalse(failed.toString().contains("registry.test"));
    }
}
