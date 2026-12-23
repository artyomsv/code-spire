package dev.codespire.objectstore;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every named cause, against a stand-in whose answers hold a text that must not come out. */
class ObjectStoreFaultTest {

    private static final String HIDDEN = "TEST-hidden";

    private static final StoreKeys KEYS = new StoreKeys("TEST-ACCESS-KEY", "TEST-hidden-secret-key");

    private static final String HOST = TestAddresses.ofThisMachine();

    private WireMockServer server;

    private WireMockServer elsewhere;

    @BeforeEach
    void start() {
        server = new WireMockServer(options().dynamicPort().dynamicHttpsPort());
        server.start();
        elsewhere = new WireMockServer(options().dynamicPort());
        elsewhere.start();
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        everythingWorks();
    }

    @AfterEach
    void stop() {
        server.stop();
        elsewhere.stop();
    }

    @Test
    void aStoreThatDoesEverythingPasses() {
        assertEquals(Optional.empty(), StoreProbe.run(connection(endpoint())));
    }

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
    void aServerThatDoesNotAnswerIsGivenUpAfterTenSeconds() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200).withFixedDelay(40_000)));
        StoreFault fault = assertTimeout(Duration.ofSeconds(20), () -> putFails(connection(endpoint())).fault());
        assertEquals(StoreFault.UNREACHABLE, fault);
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

    @Test
    void aRefusedAnswerForAMissingObjectIsNamed() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(403)));
        assertEquals(Optional.of(StoreFault.CANNOT_TELL_MISSING), StoreProbe.run(connection(endpoint())));
    }

    @Test
    void aStoreThatHasEveryObjectIsNotTrusted() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(200)));
        assertEquals(Optional.of(StoreFault.OTHER), StoreProbe.run(connection(endpoint())));
    }

    @Test
    void anotherContentThanWasWrittenIsNotTrusted() {
        for (String body : List.of("spire-tesT", "spire-test-and-more", "")) {
            server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody(body)));
            assertEquals(Optional.of(StoreFault.OTHER), StoreProbe.run(connection(endpoint())), body);
        }
    }

    @Test
    void theTestObjectIsDeletedAlsoWhenItCannotBeRead() {
        server.stubFor(get(anyUrl()).willReturn(refusal(403, "AccessDenied")));
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED), StoreProbe.run(connection(endpoint())));
        server.verify(1, deleteRequestedFor(anyUrl()));
    }

    @Test
    void aKeyThatCannotDeleteFails() {
        server.stubFor(delete(anyUrl()).willReturn(refusal(403, "AccessDenied")));
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED), StoreProbe.run(connection(endpoint())));
    }

    @Test
    void theAddressOfAVirtualHostHoldsTheBucket() {
        StoreLocation location = new StoreLocation("https://s3.example.com", "", "test-bucket", "a", false);
        try (ObjectStore store = ObjectStore.open(new StoreConnection(location, KEYS))) {
            SignedLink link = store.signedGet("one", Duration.ofMinutes(5));
            assertEquals("test-bucket.s3.example.com", link.uri().getHost());
            assertEquals("/a/one", link.uri().getPath());
            assertTrue(link.uri().getQuery().contains("X-Amz-Expires=300"), "the life of the link");
            assertFalse(link.uri().toString().contains(HIDDEN));
        }
    }

    @Test
    void aLinkLivesFromOneSecondToSevenDays() {
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            for (Duration wrong : List.of(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(7).plusSeconds(1))) {
                assertThrows(IllegalArgumentException.class, () -> store.signedPut("one", wrong));
                assertThrows(IllegalArgumentException.class, () -> store.signedGet("one", wrong));
            }
        }
    }

    private void everythingWorks() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200)));
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("spire-test")));
        server.stubFor(delete(anyUrl()).willReturn(aResponse().withStatus(204)));
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(404)));
    }

    private static ResponseDefinitionBuilder refusal(int status, String code) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/xml")
                .withBody("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code + "</Code><Message>" + HIDDEN
                        + "</Message><RequestId>" + HIDDEN + "</RequestId></Error>");
    }

    private String endpoint() {
        return "http://" + HOST + ":" + server.port();
    }

    private static StoreConnection connection(String endpoint) {
        return new StoreConnection(new StoreLocation(endpoint, "", "test-bucket", "TEST", true), KEYS);
    }

    private List<LoggedRequest> requests() {
        return server.findAll(anyRequestedFor(anyUrl()));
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
