package dev.codespire.objectstore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Which host is called. A saved key and the address check depend on it. */
class CalledHostTest extends StandInStore {

    @ParameterizedTest
    @CsvSource({
            "http://store.test, test-bucket, true, store.test",
            "http://store.test, test-bucket, false, test-bucket.store.test",
            "https://store.test:9000/s3, test-bucket, false, test-bucket.store.test",
            "https://store.test, test.bucket, false, store.test",
            "http://10.0.0.7:9000, test-bucket, false, 10.0.0.7",
    })
    void theHostIsTheOneThatTheClientLooksUp(String endpoint, String bucket, boolean pathStyle, String expected) {
        StoreLocation location = new StoreLocation(endpoint, "", bucket, "", pathStyle);
        assertEquals(expected, CalledHost.of(location));

        List<String> asked = new CopyOnWriteArrayList<>();
        try (ObjectStore store = ObjectStore.open(new StoreConnection(location, KEYS), host -> noAnswer(host, asked))) {
            assertThrows(ObjectStoreException.class, () -> store.put("one", "content".getBytes()));
        }
        assertEquals(List.of(expected), asked);
    }

    /** A name, because the library uses the path style for an IP address in any case. */
    @Test
    void aCallFindsTheBucketInThePathOrInTheHost() {
        HostLookup toTheStandIn = host -> InetAddress.getAllByName(HOST);
        String endpoint = "http://store.test:" + server.port();
        for (boolean pathStyle : new boolean[] {true, false}) {
            StoreLocation location = new StoreLocation(endpoint, "", "test-bucket", "TEST", pathStyle);
            try (ObjectStore store = ObjectStore.open(new StoreConnection(location, KEYS), toTheStandIn)) {
                store.put("one", "content".getBytes());
            }
        }
        server.verify(1, putRequestedFor(urlPathEqualTo("/test-bucket/TEST/one")));
        server.verify(1, putRequestedFor(urlPathEqualTo("/TEST/one")));
    }

    private static InetAddress[] noAnswer(String host, List<String> asked) throws UnknownHostException {
        asked.add(host);
        throw new UnknownHostException(host);
    }
}
