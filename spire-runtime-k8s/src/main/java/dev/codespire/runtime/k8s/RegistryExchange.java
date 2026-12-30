package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.ResponseInfo;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/** One lookup's budgets. Only the current GET, with its original headers, can be repeated. */
final class RegistryExchange {

    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler);
    }

    interface Time {
        Time SYSTEM = new Time() {
            public long nanos() { return System.nanoTime(); }
            public Instant now() { return Instant.now(); }
            public void sleep(Duration delay) throws InterruptedException { Thread.sleep(delay); }
        };

        long nanos();
        Instant now();
        void sleep(Duration delay) throws InterruptedException;
    }

    private static final long REQUEST_NANOS = Duration.ofSeconds(30).toNanos();
    private static final List<Duration> FALLBACK = List.of(Duration.ofMillis(250), Duration.ofMillis(750));

    private final Sender sender;
    private final Time time;
    private final long deadline;
    private Duration sleepLeft = Duration.ofSeconds(2);

    RegistryExchange(Sender sender, Time time, Duration budget) {
        this.sender = sender;
        this.time = time;
        deadline = time.nanos() + budget.toNanos();
    }

    HttpResponse<byte[]> send(HttpRequest.Builder request, int limit) throws InterruptedException {
        for (int retry = 0; ; retry++) {
            AtomicReference<ResponseInfo> headers = new AtomicReference<>();
            ImageReadFailure failure;
            try {
                HttpResponse<byte[]> response = once(request, limit, headers);
                if (!transientStatus(response.statusCode())) {
                    return response;
                }
                failure = RegistrySession.httpFailure(response.statusCode());
            } catch (TimeoutException | ExecutionException e) {
                Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
                failure = transportFailure(cause, headers.get());
            } catch (CancellationException e) {
                throw new ImageReadFailure(Category.INTERRUPTED, status(headers.get()));
            }
            if (retry == FALLBACK.size()) {
                throw failure;
            }
            Duration delay = delay(headers.get(), FALLBACK.get(retry));
            if (delay.compareTo(sleepLeft) > 0 || delay.toNanos() >= deadline - time.nanos()) {
                throw failure;
            }
            sleepLeft = sleepLeft.minus(delay);
            if (!delay.isZero()) {
                time.sleep(delay);
            }
        }
    }

    private HttpResponse<byte[]> once(HttpRequest.Builder request, int limit, AtomicReference<ResponseInfo> headers)
            throws InterruptedException, TimeoutException, ExecutionException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        long start = time.nanos();
        long budget = Math.min(REQUEST_NANOS, deadline - start);
        if (budget <= 0) {
            throw new ImageReadFailure(Category.TIMEOUT, null);
        }
        HttpRequest get = request.timeout(Duration.ofNanos(budget)).build();
        long end = start + budget;
        if (end - time.nanos() <= 0) {
            throw new ImageReadFailure(Category.TIMEOUT, null);
        }
        CompletableFuture<HttpResponse<byte[]>> pending = sender.send(get, info -> {
            headers.set(info);
            return new BoundedBody(limit);
        });
        try {
            long left = end - time.nanos();
            if (left <= 0) {
                throw new TimeoutException();
            }
            HttpResponse<byte[]> response = pending.get(left, TimeUnit.NANOSECONDS);
            if (end - time.nanos() <= 0) {
                throw new TimeoutException();
            }
            return response;
        } catch (TimeoutException | InterruptedException e) {
            pending.cancel(true);
            throw e;
        }
    }

    private static boolean transientStatus(int status) {
        return status == 429 || status / 100 == 5;
    }

    private static Integer status(ResponseInfo info) {
        return info == null ? null : info.statusCode();
    }

    /** A lost body may be retried, but never let it override a definitive refusal or a size limit. */
    private static ImageReadFailure transportFailure(Throwable cause, ResponseInfo info) throws InterruptedException {
        Integer status = status(info);
        if (cause instanceof InterruptedException interrupted) {
            throw interrupted;
        }
        if (cause instanceof CancellationException) {
            throw new ImageReadFailure(Category.INTERRUPTED, status);
        }
        if (cause instanceof BoundedBody.TooLarge) {
            throw new ImageReadFailure(Category.SIZE, status);
        }
        boolean timeout = cause instanceof TimeoutException || cause instanceof HttpTimeoutException
                || cause instanceof SocketTimeoutException;
        ImageReadFailure fault = new ImageReadFailure(timeout ? Category.TIMEOUT : Category.TRANSPORT, status);
        if (status != null && status != 200 && !transientStatus(status)) {
            throw fault;
        }
        // The JDK also reports a closed connection or truncated body as a plain IOException.
        boolean connectionLoss = cause.getClass() == IOException.class || cause instanceof EOFException
                || cause instanceof SocketException || cause instanceof ClosedChannelException;
        if (!timeout && !connectionLoss) {
            throw fault;
        }
        return fault;
    }

    private Duration delay(ResponseInfo info, Duration fallback) {
        String hint = info == null ? "" : info.headers().firstValue("Retry-After").orElse("").trim();
        if (hint.isEmpty()) {
            return fallback;
        }
        if (hint.matches("[0-9]+")) {
            try {
                return Duration.ofSeconds(Long.parseLong(hint));
            } catch (NumberFormatException excessive) {
                return Duration.ofSeconds(Long.MAX_VALUE);
            }
        }
        try {
            Instant due = ZonedDateTime.parse(hint, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Duration delay = Duration.between(time.now(), due);
            return delay.isNegative() ? Duration.ZERO : delay;
        } catch (DateTimeParseException malformed) {
            return fallback;
        }
    }
}
