package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A registry, or a proxy before it, refuses a large upload at its headers and closes the connection. */
class EarlyRefusalTest {

    /** More than the buffers of two sockets hold, so a client that sends at once is still sending at the close. */
    private static final byte[] LAYER = noise(8 * 1024 * 1024);

    private static final String ACCEPTED = "HTTP/1.1 202 Accepted\r\nLocation: /upload/TEST";

    private final AtomicInteger sent = new AtomicInteger();

    @Test
    void aTokenThatEndedIsRenewedAndTheBodyIsSentOnce() throws IOException {
        try (RawRegistry registry = new RawRegistry(head -> {
            if (head.startsWith("POST ")) {
                return new RawRegistry.Answer(false, ACCEPTED);
            }
            return head.contains("Authorization: Basic ")
                    ? new RawRegistry.Answer(true, "HTTP/1.1 201 Created")
                    : new RawRegistry.Answer(false,
                            "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"TEST\"");
        }); RegistryClient client = TestNetwork.client()) {
            RegistryRepository repository = repository(client, registry);

            assertFalse(upload(repository));
            assertEquals(0, sent.get());

            // This registry never says "100 Continue", and gets the body all the same.
            assertTrue(upload(repository));
            assertEquals(1, sent.get());
            assertEquals(1, registry.bodies.size());
            assertArrayEquals(LAYER, registry.bodies.getFirst());
            assertTrue(registry.requests.getLast().toLowerCase().contains("expect: 100-continue"));
        }
    }

    @Test
    void aLayerThatIsTooLargeForTheRegistryIsARefusedWrite() throws IOException {
        try (RawRegistry registry = new RawRegistry(head -> new RawRegistry.Answer(false,
                head.startsWith("POST ") ? ACCEPTED : "HTTP/1.1 413 Content Too Large"));
                RegistryClient client = TestNetwork.client()) {
            RegistryRepository repository = repository(client, registry);

            assertEquals(ImageStoreFault.REFUSED_WRITE,
                    assertThrows(ImageStoreException.class, () -> upload(repository)).fault());
            assertEquals(0, sent.get());
        }
    }

    private static byte[] noise(int length) {
        byte[] noise = new byte[length];
        new Random(1).nextBytes(noise);
        return noise;
    }

    private boolean upload(RegistryRepository repository) {
        return repository.upload(Digests.of(LAYER), LAYER.length, out -> {
            sent.incrementAndGet();
            out.write(LAYER);
        });
    }

    private static RegistryRepository repository(RegistryClient client, RawRegistry registry) {
        RegistryAddress address = RegistryAddress.of(TestNetwork.REGISTRY + ":" + registry.port(), "team");
        return RegistryRepository.own(client, new RegistryLogin(address, "TEST-user", "TEST-SECRET-NOT-REAL"),
                "spire-check", RegistryRepository.PULL_AND_PUSH);
    }
}
