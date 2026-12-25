package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.objectstore.ObjectStore;
import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.S3TestServer;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a real store's answers mean for a build. Only "no such object" may be read as a lost build. */
class BuildStoreCallsTest {
    private static final UUID STORE = FakeStoredBuilds.STORE;
    private static final String NAME = "TEST-object";

    private static S3TestServer server;

    private StoreConnection connection;
    private final BuildStoreCalls calls = new BuildStoreCalls();

    @BeforeAll
    static void start() {
        server = S3TestServer.start();
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
    }

    @BeforeEach
    void wire() {
        connection = server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS);
        calls.stores = new BuildStores() {
            @Override Optional<StoreConnection> find(UUID id) {
                return Optional.ofNullable(connection);
            }
        };
        calls.delete(STORE, NAME);
    }

    private void put() {
        put(new byte[] {1, 2, 3});
    }

    private void put(byte[] content) {
        try (ObjectStore store = ObjectStore.open(server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS))) {
            store.put(NAME, content);
        }
    }

    /** More than one segment of the cipher, so a change near the end is found only by a read of the whole object. */
    private static byte[] sealed(HeldObject object) throws IOException {
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        new KeptWorkCipher(object.dataKey(), object.runId())
                .seal(new ByteArrayInputStream(new byte[3 * 1024 * 1024]), sealed);
        return sealed.toByteArray();
    }

    @Test
    void onlyTheObjectThatTheGateSentOpens() throws IOException {
        HeldObject object = new HeldObject("TEST-run", STORE, NAME, KeptWorkCipher.newKey());
        assertFalse(calls.opens(object), "there is none");
        byte[] content = sealed(object);
        put(content);
        assertTrue(calls.opens(object));

        content[content.length - 100] ^= 1;
        put(content);
        assertEquals(OptionalLong.of(content.length), calls.size(STORE, NAME));
        assertFalse(calls.opens(object), "it has the same size and one other bit");
        put(new byte[content.length]);
        assertFalse(calls.opens(object));
    }

    @Test
    void anObjectOfAnotherRunDoesNotOpen() throws IOException {
        String key = KeptWorkCipher.newKey();
        put(sealed(new HeldObject("TEST-other-run", STORE, NAME, key)));

        assertFalse(calls.opens(new HeldObject("TEST-run", STORE, NAME, key)));
    }

    @Test
    void aStoreThatRefusesTheReadIsNoBadObject() {
        put();
        connection = server.connection(S3TestServer.BUCKET, new StoreKeys("TEST-UNKNOWN-KEY", "TEST-SECRET-NOT-REAL"));
        HeldObject object = new HeldObject("TEST-run", STORE, NAME, KeptWorkCipher.newKey());

        ObjectStoreException refused = assertThrows(ObjectStoreException.class, () -> calls.opens(object));

        assertEquals(StoreFault.ACCESS_DENIED, refused.fault());
        assertFalse(refused.getMessage().contains(object.dataKey()));
    }

    @Test
    void onlyAStoreWithoutTlsIsPlain() {
        assertTrue(calls.isPlain(STORE));
        connection = new StoreConnection(new StoreLocation("https://store.example.test", "", S3TestServer.BUCKET, "TEST", true),
                S3TestServer.BUILDS_KEYS);
        assertFalse(calls.isPlain(STORE));
        connection = null;
        assertThrows(IllegalStateException.class, () -> calls.isPlain(STORE));
    }

    @Test
    void anObjectIsThereUntilItIsDeleted() {
        assertEquals(StoreAnswer.MISSING, calls.ask(STORE, NAME));
        put();
        assertEquals(StoreAnswer.THERE, calls.ask(STORE, NAME));
        assertEquals(OptionalLong.of(3), calls.size(STORE, NAME));

        calls.delete(STORE, NAME);
        assertEquals(OptionalLong.empty(), calls.size(STORE, NAME));

        assertEquals(StoreAnswer.MISSING, calls.ask(STORE, NAME));
    }

    @Test
    void aRefusedKeyIsNoAnswer() {
        put();
        connection = server.connection(S3TestServer.BUCKET, new StoreKeys("TEST-UNKNOWN-KEY", "TEST-SECRET-NOT-REAL"));

        assertEquals(StoreAnswer.NO_ANSWER, calls.ask(STORE, NAME));
        assertThrows(RuntimeException.class, () -> calls.size(STORE, NAME));
        assertThrows(RuntimeException.class, () -> calls.delete(STORE, NAME));
    }

    @Test
    void aStoreThatThisWorkerDoesNotKnowIsNoAnswer() {
        connection = null;

        assertEquals(StoreAnswer.NO_ANSWER, calls.ask(STORE, NAME));
    }

    @Test
    void anObjectWhoseBucketIsGoneCountsAsDeleted() {
        connection = server.connection("test-no-such-bucket", S3TestServer.ANY_BUCKET_KEYS);

        calls.delete(STORE, NAME);
    }

    @Test
    void theLinkWritesThisOneObject() throws IOException, InterruptedException {
        SignedLink link = calls.writeLink(STORE, NAME, Duration.ofMinutes(1));

        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<Void> answer = client.send(HttpRequest.newBuilder(link.uri())
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[] {1})).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(200, answer.statusCode());
        }
        assertEquals(StoreAnswer.THERE, calls.ask(STORE, NAME));
        assertFalse(link.toString().contains("X-Amz-Signature"));
    }

    @Test
    void theOtherLinkReadsTheObjectAndWritesNothing() throws IOException, InterruptedException {
        put();
        SignedLink link = calls.readLink(STORE, NAME, Duration.ofMinutes(1));

        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<byte[]> read = client.send(HttpRequest.newBuilder(link.uri()).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, read.statusCode());
            assertEquals(3, read.body().length);
            HttpResponse<Void> written = client.send(HttpRequest.newBuilder(link.uri())
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[] {1})).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(403, written.statusCode());
        }
        assertEquals(OptionalLong.of(3), calls.size(STORE, NAME));
    }
}
