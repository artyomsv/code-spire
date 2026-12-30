package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.RecordedRegistry.resource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import dev.codespire.runtime.RegistryCredential;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLSession;

abstract class RegistryExchangeFixture implements RegistryExchange.Time {

    static final String IMAGE = "ghcr.io/" + RecordedRegistry.REPOSITORY + ":" + RecordedRegistry.TAG;
    static final String INDEX = resource("index.json");
    static final String MANIFEST = resource("amd64-manifest.json");
    static final String CONFIG = resource("amd64-config.json");
    final Queue<RegistryExchange.Sender> script = new ArrayDeque<>();
    final List<HttpRequest> sent = new ArrayList<>();
    final List<Long> sleeps = new ArrayList<>();
    long millis;
    long oversleep;
    boolean interruptSleep;

    @Override
    public long nanos() {
        return TimeUnit.MILLISECONDS.toNanos(millis);
    }

    @Override
    public Instant now() {
        return Instant.parse("2026-12-30T12:00:00Z").plusMillis(millis);
    }

    @Override
    public void sleep(Duration delay) throws InterruptedException {
        sleeps.add(delay.toMillis());
        if (interruptSleep) throw new InterruptedException();
        millis += delay.toMillis() + oversleep;
    }

    ImageDescription describe() {
        RegistryExchange.Sender sender = (request, handler) -> {
            sent.add(request);
            return script.remove().send(request, handler);
        };
        return new RegistryImageReader(new RegistrySession.Target(sender,
                new RegistryCredential("ghcr.io", "user", "pass"), RegistryImageReader.DESCRIBE_DEADLINE, this))
                .describe(IMAGE);
    }

    void fault(Category category, Integer status, int count, Long... waits) {
        ImageReadFailure failure = assertThrows(ImageReadFailure.class, this::describe);
        assertEquals(category, failure.category());
        assertEquals(status, failure.status());
        assertEquals(count, sent.size());
        assertEquals(List.of(waits), sleeps);
    }

    record Answer(HttpRequest request, int statusCode, HttpHeaders headers, byte[] body)
            implements HttpResponse<byte[]>, HttpResponse.ResponseInfo {
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
        public Optional<SSLSession> sslSession() { return Optional.empty(); }
        public URI uri() { return request.uri(); }
    }

    static Answer answer(HttpRequest request, int code, String body, Map<String, List<String>> headers) {
        return new Answer(request, code, HttpHeaders.of(headers, (k, v) -> true), body.getBytes(StandardCharsets.UTF_8));
    }

    void reply(int code, String body, Map<String, List<String>> headers) {
        script.add((request, handler) -> {
            Answer response = answer(request, code, body, headers);
            handler.apply(response);
            return CompletableFuture.completedFuture(response);
        });
    }

    void reply(int code, String body) {
        reply(code, body, Map.of());
    }

    void limited(String hint) {
        reply(429, "", Map.of("Retry-After", List.of(hint)));
    }

    /** Charge completed exchanges to the same monotonic clock as sleeps. */
    void slow(int code, String body, long elapsed) {
        script.add((request, handler) -> {
            Answer response = answer(request, code, body, Map.of());
            handler.apply(response);
            millis += elapsed;
            return CompletableFuture.completedFuture(response);
        });
    }

    void almostExpired() {
        slow(503, "", 29_750);
        slow(200, INDEX, 29_750);
        slow(200, MANIFEST, 29_250);
    }

    CompletableFuture<HttpResponse<byte[]>> stalledBody(long expectedMillis, boolean interrupt) {
        CompletableFuture<HttpResponse<byte[]>> future = new CompletableFuture<>() {
            @Override
            public HttpResponse<byte[]> get(long timeout, TimeUnit unit) throws TimeoutException, InterruptedException {
                assertEquals(expectedMillis, unit.toMillis(timeout));
                if (interrupt) throw new InterruptedException();
                millis += expectedMillis;
                throw new TimeoutException();
            }
        };
        script.add((request, handler) -> {
            handler.apply(answer(request, 200, "", Map.of()));
            millis += 100;
            return future;
        });
        return future;
    }
}
