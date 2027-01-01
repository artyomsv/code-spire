package dev.codespire.runworker;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What Apache HttpClient, the client of an image registry, writes to this worker's log when an operator asks for all of it.
 * The call is made with the library itself: the image store takes only a server with a public certificate.
 */
@QuarkusTest
@TestProfile(RegistryTransportLogTest.EverythingIsAskedFor.class)
class RegistryTransportLogTest {

    private static final String BASIC = Base64.getEncoder()
            .encodeToString("TEST-robot:TEST-secret-never-shown".getBytes(StandardCharsets.UTF_8));

    private static final String TOKEN = "TEST-token-in-an-answer";

    private static final String SIGNATURE = "TEST-signature-in-a-query";

    private static final String HEADERS = "org.apache.hc.client5.http.headers";

    private static final String WIRE = "org.apache.hc.client5.http.wire";

    private static final String FRAMES = "org.apache.hc.client5.http2.frame";

    private static final String PAYLOADS = "org.apache.hc.client5.http2.frame.payload";

    private final List<String> logged = new CopyOnWriteArrayList<>();

    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord line) {
            logged.add(line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private HttpServer server;

    public static final class EverythingIsAskedFor implements QuarkusTestProfile {
        @Override
        public List<TestResourceEntry> testResources() {
            return List.of(new TestResourceEntry(LowestLevels.class));
        }
    }

    /**
     * The settings of an operator, given at the start as in production. An override of the profile would not do: Quarkus
     * applies it when it builds the app, before the first test of this JVM, and then other tests log what they send.
     */
    public static final class LowestLevels implements QuarkusTestResourceLifecycleManager {

        /** The library, and each name that httpclient5 5.6.4 gives to a logger of headers or bytes. */
        static final List<String> CATEGORIES = List.of("org.apache.hc", HEADERS, WIRE, FRAMES, PAYLOADS);

        @Override
        public Map<String, String> start() {
            return CATEGORIES.stream().collect(Collectors.toMap(LowestLevels::setting, category -> "TRACE"));
        }

        @Override
        public void stop() {
        }

        static String setting(String category) {
            return "quarkus.log.category.\"" + category + "\".level";
        }
    }

    @BeforeEach
    void startTheRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/blob", exchange -> {
            byte[] answer = TOKEN.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        Logger.getLogger("").addHandler(capture);
    }

    @AfterEach
    void stopTheRegistry() {
        Logger.getLogger("").removeHandler(capture);
        server.stop(0);
    }

    /** Without this, the other tests would pass also when nobody asked for a lower level. */
    @Test
    void theLowestLevelsWereReallySet() {
        for (String category : LowestLevels.CATEGORIES) {
            assertEquals("TRACE", ConfigProvider.getConfig().getValue(LowestLevels.setting(category), String.class));
            assertNotNull(Logger.getLogger(category).getLevel(), "the setting did not reach the logger " + category);
        }
    }

    @Test
    void noLoginNoTokenAndNoSignedAddressIsLogged() throws IOException {
        callWithALogin();

        assertFalse(isLogged(BASIC), "the login is in the log");
        assertFalse(isLogged(TOKEN), "the token of the answer is in the log");
        assertFalse(isLogged(SIGNATURE), "the query of an address is in the log");
    }

    @ParameterizedTest
    @ValueSource(strings = {HEADERS, WIRE, FRAMES, PAYLOADS, "org.apache.hc.client5.http.impl.classic.ProtocolExec"})
    void noCategoryOfTheLibraryGoesBelowInfo(String category) {
        assertTrue(Logger.getLogger(category).isLoggable(Level.INFO), "a fault of the library is still logged");
        assertFalse(Logger.getLogger(category).isLoggable(Level.CONFIG), category);
    }

    /** Shows that the tests above look in the right place: without the floor, the same call prints all of it. */
    @Test
    void withoutTheFloorAllOfItIsLogged() throws IOException {
        List<Logger> loggers = List.of(Logger.getLogger("org.apache.hc"), Logger.getLogger(HEADERS), Logger.getLogger(WIRE));
        List<Level> floor = loggers.stream().map(Logger::getLevel).toList();
        try {
            loggers.forEach(logger -> logger.setLevel(Level.ALL));
            callWithALogin();
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).setLevel(floor.get(i));
            }
        }

        assertTrue(isLogged(BASIC), "the login");
        assertTrue(isLogged(TOKEN), "the token");
        assertTrue(isLogged(SIGNATURE), "the address");
    }

    private boolean isLogged(String text) {
        return logged.stream().anyMatch(line -> line.contains(text));
    }

    private void callWithALogin() throws IOException {
        HttpGet request = new HttpGet("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort()
                + "/blob?signature=" + SIGNATURE);
        request.setHeader("Authorization", "Basic " + BASIC);
        // An answer that is compressed would be unreadable in the log, and the test would pass for that reason.
        try (CloseableHttpClient client = HttpClients.custom().disableContentCompression().build()) {
            assertEquals(TOKEN, client.execute(request, response -> EntityUtils.toString(response.getEntity())));
        }
    }
}
