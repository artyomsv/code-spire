package dev.codespire.objectstore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Against a server that checks the signature and the rights of a key ({@link S3TestServer}). */
class ObjectStoreServerTest {

    private static final byte[] CONTENT = "TEST content".getBytes(StandardCharsets.UTF_8);

    private static final int LIMIT = 1024;

    private static S3TestServer server;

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

    @Test
    void anObjectIsWrittenReadMeasuredAndDeleted() {
        try (ObjectStore store = store()) {
            store.put("TEST-round/one", CONTENT);
            assertArrayEquals(CONTENT, store.get("TEST-round/one", LIMIT).orElseThrow());
            assertEquals(OptionalLong.of(CONTENT.length), store.size("TEST-round/one"));
            store.delete("TEST-round/one");
            assertEquals(OptionalLong.empty(), store.size("TEST-round/one"));
            assertEquals(Optional.empty(), store.get("TEST-round/one", LIMIT));
            store.delete("TEST-round/one");
        }
    }

    @Test
    void anObjectIsReadWhileItArrives() {
        try (ObjectStore store = store()) {
            store.put("TEST-stream", CONTENT);
            assertArrayEquals(CONTENT,
                    store.read("TEST-stream", Duration.ofMinutes(1), InputStream::readAllBytes).orElseThrow());
            store.delete("TEST-stream");
            assertTrue(store.read("TEST-stream", Duration.ofMinutes(1), InputStream::readAllBytes).isEmpty());
        }
    }

    @Test
    void anObjectLongerThanTheLimitIsNotRead() {
        try (ObjectStore store = store()) {
            store.put("TEST-long", CONTENT);
            assertArrayEquals(CONTENT, store.get("TEST-long", CONTENT.length).orElseThrow());
            ObjectStoreException tooLong = assertThrows(ObjectStoreException.class,
                    () -> store.get("TEST-long", CONTENT.length - 1));
            assertEquals(StoreFault.OTHER, tooLong.fault());
        }
    }

    @Test
    void aSignedLinkWritesAndAnotherReadsWithoutAKey() throws IOException, InterruptedException {
        try (ObjectStore store = store(); HttpClient anyone = HttpClient.newHttpClient()) {
            SignedLink put = store.signedPut("TEST-link", Duration.ofMinutes(5));
            HttpRequest write = HttpRequest.newBuilder(put.uri())
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(CONTENT)).build();
            assertEquals(200, anyone.send(write, HttpResponse.BodyHandlers.discarding()).statusCode());

            SignedLink get = store.signedGet("TEST-link", Duration.ofMinutes(5));
            HttpResponse<byte[]> read = anyone.send(HttpRequest.newBuilder(get.uri()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, read.statusCode());
            assertArrayEquals(CONTENT, read.body());

            HttpRequest writeWithTheReadLink = HttpRequest.newBuilder(get.uri())
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(CONTENT)).build();
            assertEquals(403, anyone.send(writeWithTheReadLink, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void theProbePassesWithTheRightsOfTheGuide() {
        assertEquals(Optional.empty(), StoreProbe.run(server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS)));
    }

    @Test
    void aWrongKeyIsRefused() {
        StoreKeys wrongSecret = new StoreKeys(S3TestServer.BUILDS_KEYS.accessKey(), "TEST-SECRET-NOT-REAL-WRONG");
        StoreKeys unknown = new StoreKeys("TEST-UNKNOWN-KEY", "TEST-SECRET-NOT-REAL-WRONG");
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED),
                StoreProbe.run(server.connection(S3TestServer.BUCKET, wrongSecret)));
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED),
                StoreProbe.run(server.connection(S3TestServer.BUCKET, unknown)));
    }

    @Test
    void aBucketThatDoesNotExistIsNamed() {
        assertEquals(Optional.of(StoreFault.NO_SUCH_BUCKET),
                StoreProbe.run(server.connection("test-no-such-bucket", S3TestServer.ANY_BUCKET_KEYS)));
    }

    private static ObjectStore store() {
        return ObjectStore.open(server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS));
    }
}
