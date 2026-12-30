package dev.codespire.runworker;

import com.sun.net.httpserver.HttpServer;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import dev.codespire.runtime.k8s.RegistryImageReader;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static dev.codespire.runworker.LauncherBuilderFakes.building;
import static dev.codespire.runworker.RunLauncherModelProxyTest.PROXY_IMAGE;
import static dev.codespire.runworker.RunLauncherModelProxyTest.command;
import static dev.codespire.runworker.RunLauncherModelProxyTest.directUnit;
import static dev.codespire.runworker.RunLauncherModelProxyTest.proxiedUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A proxied unit's model proxy image is looked up before the unit is created (harness reviews step 3). */
class RunLauncherModelProxyImageTest {

    private final RunLauncherModelProxyTest.ProxiedRuntime runtime = new RunLauncherModelProxyTest.ProxiedRuntime();

    private final RunLauncher launcher = RunLauncherModelProxyTest.launcher(runtime);

    private static RunCommand.ExecuteReviewRun review() {
        return new RunCommand.ExecuteReviewRun(command().runId(), command(),
                new dev.codespire.contract.review.ReviewRunBinding("TEST-review",
                        dev.codespire.contract.review.ReviewRunBinding.Kind.REVIEW, 7, "a".repeat(40), "TEST-slot", 1),
                dev.codespire.contract.review.HarnessReviewInputs.NONE);
    }

    private static final String SECRET = "HTTP 418 TEST-reply https://TEST-user:TEST-password@example.invalid"
            + "/blob?signature=TEST-secret Bearer TEST-token";
    private static final String READ = "the registry could not be read for the model proxy image";
    private final Logger log = Logger.getLogger(RunLauncher.class.getName());
    private final List<LogRecord> warnings = new ArrayList<>();
    private final Handler listener = new Handler() {
        @Override
        public void publish(LogRecord entry) {
            if (entry.getLevel().intValue() == Level.WARNING.intValue()) warnings.add(entry);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void captureWarnings() {
        log.addHandler(listener);
    }

    @AfterEach
    void detach() {
        log.removeHandler(listener);
    }

    @Test
    void aTerminalRegistryResponseReportsOnlyItsCategoryAndStatus() {
        assertFailure(new ImageReadFailure(Category.HTTP, 503), READ, "HTTP, HTTP 503");
    }

    @Test
    void onlyConfirmedAbsenceSaysTheImageWasNotFound() {
        assertFailure(new ImageReadFailure(Category.NOT_FOUND, 404),
                "the model proxy image was not found", "NOT_FOUND, HTTP 404");
    }

    @Test
    void transportFailureHasNoStatusEvenWithStatusLikeText() {
        assertFailure(new ImageReadFailure(Category.TRANSPORT, null), READ, "TRANSPORT");
    }

    @Test
    void anUntypedFailureHasNoStatusEvenWithStatusLikeText() {
        assertFailure(new IllegalStateException(SECRET),
                "the model proxy image could not be found or read. Build it or name one that can be pulled", "UNKNOWN");
    }

    private void assertFailure(RuntimeException fault, String problem, String facts) {
        fault.initCause(new IllegalArgumentException(SECRET));
        runtime.imageFailure = fault;
        building(launcher, proxiedUnit());
        RunCommand.ExecuteReviewRun run = review();

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launcher.launchReview(run, RunObserver.IGNORING));

        assertEquals(RunFailureCause.IMAGE_UNAVAILABLE.name(), failed.cause());
        assertEquals(problem + " (SPIRE_RUN_CREDENTIAL_PROXY_IMAGE, category=" + facts + ")", failed.detail());
        assertEquals(0, runtime.created);
        assertEquals(1, warnings.size());
        LogRecord warning = warnings.getFirst();
        assertNull(warning.getThrown());
        assertEquals("run " + run.runId() + ": IMAGE_UNAVAILABLE: " + failed.detail(),
                ExtLogRecord.wrap(warning).getFormattedMessage());
    }

    @Test
    void aRegistryThatRecoversStartsTheUnitWithoutAWarning() throws IOException {
        HttpServer registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        registry.createContext("/", exchange -> {
            int call = requests.incrementAndGet();
            String body = switch (call) {
                case 1 -> SECRET;
                case 2 -> """
                        {"config":{"digest":"sha256:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"}}
                        """;
                default -> "{}";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Retry-After", "0");
            exchange.sendResponseHeaders(call == 1 ? 503 : 200, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        registry.start();
        try (HttpClient http = HttpClient.newHttpClient()) {
            var recovering = new RunLauncherModelProxyTest.ProxiedRuntime() {
                @Override
                public ImageDescription describeImage(String image) {
                    return new RegistryImageReader(http, null).describe(image);
                }
            };
            RunLauncher worker = RunLauncherModelProxyTest.launcher(recovering);
            String image = "127.0.0.1:" + registry.getAddress().getPort() + "/proxy:v1";
            building(worker, directUnit().withModelProxy(new ContainerSpec(image, List.of(), Map.of(), List.of())));

            worker.launchReview(review(), RunObserver.IGNORING);

            assertEquals(3, requests.get());
            assertEquals(1, recovering.created);
            assertTrue(warnings.isEmpty());
        } finally {
            registry.stop(0);
        }
    }

    /** With the image held, the same review unit is created as usual. */
    @Test
    void aReviewRunWithTheModelProxyImageIsCreated() {
        runtime.images.add(PROXY_IMAGE);
        building(launcher, proxiedUnit());

        launcher.launchReview(review(), RunObserver.IGNORING);

        assertEquals(List.of(PROXY_IMAGE), runtime.described);
        assertTrue(warnings.isEmpty());
        assertEquals(1, runtime.created);
    }

    /** A unit with no model proxy (a seat's, where the mode does not proxy it) is never held up by the model proxy's image. */
    @Test
    void aUnitWithoutAModelProxyIsNotChecked() {
        building(launcher, directUnit());

        launcher.launch(command(), RunObserver.IGNORING);

        assertEquals(List.of(), runtime.described);
        assertTrue(warnings.isEmpty());
        assertEquals(1, runtime.created);
    }
}
