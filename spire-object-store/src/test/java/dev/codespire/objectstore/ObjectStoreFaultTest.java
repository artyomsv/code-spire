package dev.codespire.objectstore;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every named cause, and what the client must not do on its own. */
class ObjectStoreFaultTest extends StandInStore {

    @ParameterizedTest
    @CsvSource({
            "403, AccessDenied, ACCESS_DENIED",
            "403, InvalidAccessKeyId, ACCESS_DENIED",
            "403, SignatureDoesNotMatch, ACCESS_DENIED",
            "404, NoSuchBucket, NO_SUCH_BUCKET",
            "301, PermanentRedirect, REGION_MISMATCH",
            "400, AuthorizationHeaderMalformed, REGION_MISMATCH",
            "500, InternalError, OTHER",
            "503, SlowDown, OTHER",
    })
    void anAnswerWithACodeHasItsName(int status, String code, StoreFault expected) {
        server.stubFor(put(anyUrl()).willReturn(refusal(status, code)));
        ObjectStoreException failed = putFails(connection(endpoint()));
        assertEquals(expected, failed.fault());
        assertEquals("The object store call failed: " + expected.wireName(), failed.getMessage());
        assertNull(failed.getCause());
        assertEquals(0, failed.getSuppressed().length);
    }

    @Test
    void anAnswerThatIsNoS3AnswerIsOther() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(404).withBody("<html>" + HIDDEN + "</html>")));
        assertEquals(StoreFault.OTHER, putFails(connection(endpoint())).fault());
    }

    @Test
    void aRedirectIsNotFollowed() {
        server.stubFor(put(anyUrl()).willReturn(refusal(307, "TemporaryRedirect")
                .withHeader("Location", "http://" + HOST + ":" + elsewhere.port() + "/")));
        assertEquals(StoreFault.OTHER, putFails(connection(endpoint())).fault());
        elsewhere.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void aFailedCallIsNotRepeated() {
        server.stubFor(put(anyUrl()).willReturn(refusal(503, "SlowDown")));
        putFails(connection(endpoint()));
        assertEquals(1, requests().size());
    }

    @Test
    void aServerThatIsNotThereIsUnreachable() throws IOException {
        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        assertEquals(StoreFault.UNREACHABLE, putFails(connection("http://" + HOST + ":" + closed)).fault());
    }

    @Test
    void aNameWithNoAddressIsUnreachable() {
        assertEquals(StoreFault.UNREACHABLE, putFails(connection("https://store.invalid")).fault());
    }

    @Test
    void aCutConnectionIsUnreachable() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertEquals(StoreFault.UNREACHABLE, putFails(connection(endpoint())).fault());
    }

    @Test
    void aCertificateThatIsNotTrustedAndAServerWithoutTlsAreTls() {
        assertEquals(StoreFault.TLS, putFails(connection("https://" + HOST + ":" + server.httpsPort())).fault());
        assertEquals(StoreFault.TLS, putFails(connection("https://" + HOST + ":" + server.port())).fault());
        assertEquals(0, requests().size());
    }

    @Test
    void aServerOnThisMachineIsNotCalled() {
        assertEquals(StoreFault.ADDRESS_REFUSED,
                putFails(connection("http://127.0.0.1:" + server.port())).fault());
        assertEquals(StoreFault.ADDRESS_REFUSED,
                putFails(connection("http://localhost:" + server.port())).fault());
        assertEquals(0, requests().size());
    }

    /** The lookup of the real client is told that the address is http. */
    @Test
    void aPublicAddressIsNotCalledOverHttp() {
        HostLookup toAPublicAddress = host -> InetAddress.getAllByName("192.0.2.10");
        try (ObjectStore store = ObjectStore.open(connection("http://store.test"), toAPublicAddress)) {
            assertEquals(StoreFault.ADDRESS_REFUSED, putFails(store).fault());
        }
    }

    /** The first answer is good and the second leads to this machine: each connect asks again and checks again. */
    @Test
    void aNameThatChangesItsAnswerIsRefusedAtTheConnect() {
        AtomicInteger asked = new AtomicInteger();
        HostLookup changing = host -> InetAddress.getAllByName(asked.getAndIncrement() == 0 ? HOST : "127.0.0.1");
        StoreConnection connection = connection("http://store.test:" + server.port());
        putOne(connection, changing);
        assertEquals(1, requests().size());
        try (ObjectStore store = ObjectStore.open(connection, changing)) {
            assertEquals(StoreFault.ADDRESS_REFUSED, putFails(store).fault());
        }
        assertEquals(1, requests().size());
    }

    @Test
    void theProxyOfTheMachineIsNotUsed() {
        String host = System.getProperty("http.proxyHost");
        String port = System.getProperty("http.proxyPort");
        try {
            System.setProperty("http.proxyHost", HOST);
            System.setProperty("http.proxyPort", String.valueOf(elsewhere.port()));
            putOne(connection(endpoint()), HostLookup.SYSTEM);
        } finally {
            restore("http.proxyHost", host);
            restore("http.proxyPort", port);
        }
        elsewhere.verify(0, anyRequestedFor(anyUrl()));
        assertEquals(1, requests().size());
    }

    @Test
    void theKeysOfTheMachineAreNotUsedAndNoExtraChecksumIsSent() {
        String access = System.getProperty("aws.accessKeyId");
        String secret = System.getProperty("aws.secretAccessKey");
        try {
            System.setProperty("aws.accessKeyId", "TEST-MACHINE-KEY");
            System.setProperty("aws.secretAccessKey", "TEST-MACHINE-SECRET");
            putOne(connection(endpoint()), HostLookup.SYSTEM);
        } finally {
            restore("aws.accessKeyId", access);
            restore("aws.secretAccessKey", secret);
        }
        LoggedRequest sent = requests().getFirst();
        assertTrue(sent.getHeader("Authorization").contains("Credential=TEST-ACCESS-KEY/"));
        assertTrue(sent.getHeaders().keys().stream().map(String::toLowerCase)
                .noneMatch(name -> name.startsWith("x-amz-checksum") || name.startsWith("x-amz-sdk-checksum")
                        || name.equals("x-amz-trailer")), () -> sent.getHeaders().toString());
        assertEquals("content", sent.getBodyAsString());
    }

    private static void putOne(StoreConnection connection, HostLookup lookup) {
        try (ObjectStore store = ObjectStore.open(connection, lookup)) {
            store.put("one", "content".getBytes());
        }
    }

    private static ObjectStoreException putFails(StoreConnection connection) {
        try (ObjectStore store = ObjectStore.open(connection)) {
            return putFails(store);
        }
    }

    private static ObjectStoreException putFails(ObjectStore store) {
        return assertThrows(ObjectStoreException.class, () -> store.put("one", "content".getBytes()));
    }

    private static void restore(String property, String before) {
        if (before == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, before);
        }
    }
}
