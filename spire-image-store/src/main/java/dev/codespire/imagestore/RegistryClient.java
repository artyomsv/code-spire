package dev.codespire.imagestore;

import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HeaderElements;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends one request: over HTTPS only, to a checked address only, and with an end. It uses nothing of the machine, so no
 * proxy: a proxy looks the name up itself, and then {@link GuardedDns} would check the address of the proxy.
 *
 * <p>It follows no redirect, tries nothing twice and answers no login question. {@link RegistryRepository} decides those.
 */
final class RegistryClient implements AutoCloseable {

    /**
     * @param lookup   for the lookup of a name
     * @param connect  for the connection to one address
     * @param silence  how long the other side may send nothing
     * @param document for a whole request that carries a document or nothing
     * @param layer    for the whole copy of one layer. It only ends a copy that nobody watches: the caller of a save is
     *                 asked again and again, and knows how long it can wait
     * @param connections how many there are to one host at a time
     */
    record Limits(Duration lookup, Duration connect, Duration silence, Duration document, Duration layer,
            int connections) {

        /** A registry may store a layer after its last byte, and says nothing meanwhile. */
        static final Limits DEFAULT = new Limits(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofMinutes(1),
                Duration.ofSeconds(30), Duration.ofMinutes(30), 20);
    }

    private static final int BUSY_HOSTS = 3;

    /** A connection can end while a large layer is copied over another one. */
    private static final TimeValue TRUSTED_WITHOUT_USE = TimeValue.ofSeconds(1);

    private final CloseableHttpClient http;

    private final Limits limits;

    /** The client library has a limit for each wait and none for a whole request. */
    private final ScheduledThreadPoolExecutor clock;

    /** What production uses. */
    RegistryClient() {
        this(HostLookup.SYSTEM, DefaultClientTlsStrategy.createDefault(), Limits.DEFAULT);
    }

    /** For a test: its servers have names and certificates of their own. Every rule stays on. */
    RegistryClient(HostLookup lookup, TlsSocketStrategy tls, Limits limits) {
        this.limits = limits;
        PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new GuardedDns(lookup, limits.lookup()))
                .setTlsSocketStrategy(tls)
                .setMaxConnPerRoute(limits.connections())
                .setMaxConnTotal(BUSY_HOSTS * limits.connections())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(limits.connect()))
                        .setSocketTimeout(Timeout.of(limits.silence()))
                        .setValidateAfterInactivity(TRUSTED_WITHOUT_USE)
                        .build())
                .build();
        this.http = HttpClients.custom()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.of(limits.document()))
                        // The library writes a login question that it cannot read into the log.
                        .setAuthenticationEnabled(false)
                        .setProtocolUpgradeEnabled(false)
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableAuthCaching()
                .disableCookieManagement()
                // A layer is gzip itself, and its digest is that of the bytes as they are sent.
                .disableContentCompression()
                .disableDefaultUserAgent()
                .build();
        this.clock = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("registry-clock").factory());
        this.clock.setRemoveOnCancelPolicy(true);
    }

    Limits limits() {
        return limits;
    }

    /**
     * @param authorizationOrNull the caller answers for it: it must belong to the host of this call
     * @throws ImageStoreException for every failure, and for a call after {@link #close()}
     */
    <T> T send(Call call, String authorizationOrNull, ResponseReader<T> reader) {
        HttpUriRequestBase request = request(call, authorizationOrNull);
        AtomicBoolean isLate = new AtomicBoolean();
        ScheduledFuture<?> end = endAfter(call.limit(), () -> {
            isLate.set(true);
            request.cancel();
        });
        try {
            ClassicHttpResponse response = http.executeOpen(null, request, null);
            return reader.read(response);
        } catch (ImageStoreException failed) {
            throw isLate.get() ? new ImageStoreException(ImageStoreFault.TIMED_OUT) : failed;
        } catch (IOException | IllegalArgumentException | IllegalStateException failed) {
            throw isLate.get() ? new ImageStoreException(ImageStoreFault.TIMED_OUT) : ImageStoreException.of(failed);
        } finally {
            end.cancel(false);
            // A connection whose answer was read to its end is back in the pool, and this does nothing to it. Any other is
            // cut. To close the response instead would first read the rest of the layer.
            request.cancel();
        }
    }

    private ScheduledFuture<?> endAfter(Duration limit, Runnable end) {
        try {
            return clock.schedule(end, limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException closed) {
            throw new ImageStoreException(ImageStoreFault.STOPPED);
        }
    }

    private static HttpUriRequestBase request(Call call, String authorizationOrNull) {
        if (!"https".equalsIgnoreCase(call.uri().getScheme()) || call.uri().getHost() == null) {
            throw new ImageStoreException(ImageStoreFault.FORBIDDEN_ADDRESS);
        }
        try {
            HttpUriRequestBase request = new HttpUriRequestBase(call.method(), call.uri());
            if (call.accept() != null) {
                request.setHeader("Accept", call.accept());
            }
            if (authorizationOrNull != null) {
                request.setHeader("Authorization", authorizationOrNull);
            }
            request.setEntity(call.body());
            if (call.body() instanceof StreamedBody) {
                // A registry that refuses at the headers closes the connection. Without this question the client is still
                // sending then, and sees a broken connection in place of the answer. A registry that says nothing gets the
                // body after some seconds.
                request.setHeader(HttpHeaders.EXPECT, HeaderElements.CONTINUE);
            }
            return request;
        } catch (IllegalArgumentException e) {
            // Its text holds the address.
            throw new ImageStoreException(ImageStoreFault.FORBIDDEN_ADDRESS);
        }
    }

    @Override
    public void close() {
        clock.shutdownNow();
        http.close(CloseMode.IMMEDIATE);
    }
}
