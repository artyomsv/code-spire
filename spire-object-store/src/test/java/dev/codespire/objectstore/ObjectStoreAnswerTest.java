package dev.codespire.objectstore;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Answers that are too long, too slow or incomplete, and what is left open after a failure. */
class ObjectStoreAnswerTest extends StandInStore {

    /** Less than the limit of a whole call, which would end the call too. */
    private static final Duration LESS_THAN_A_CALL = Duration.ofSeconds(14);

    private static final Duration READ_LIMIT = Duration.ofMinutes(1);

    @Test
    void aReadTakesUpToItsLimit() {
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("abc")));
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            assertArrayEquals("abc".getBytes(), store.get("one", 3).orElseThrow());
            assertArrayEquals("abc".getBytes(), store.get("one", Integer.MAX_VALUE).orElseThrow());
            assertEquals(StoreFault.OTHER, failed(() -> store.get("one", 2)));
            assertEquals(StoreFault.OTHER, failed(() -> store.get("one", 0)));
        }
    }

    @Test
    void aNegativeLimitIsRefusedBeforeACall() {
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            assertThrows(IllegalArgumentException.class, () -> store.get("one", -1));
        }
        assertEquals(0, requests().size());
    }

    @Test
    void aSizeIsReadFromTheAnswer() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(200).withHeader("Content-Length", "12")));
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            assertEquals(OptionalLong.of(12), store.size("one"));
        }
    }

    @Test
    void anAnswerThatDoesNotSayTheSizeIsNotAnEmptyObject() throws IOException {
        try (RawStore raw = new RawStore("HTTP/1.1 200 OK", Duration.ZERO);
             ObjectStore store = ObjectStore.open(connection(raw.endpoint()))) {
            assertEquals(StoreFault.OTHER, failed(() -> store.size("one")));
        }
    }

    @Test
    void aServerThatDoesNotAnswerIsGivenUpBeforeTheLimitOfTheCall() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(200).withFixedDelay(40_000)));
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            assertEquals(StoreFault.UNREACHABLE, assertTimeoutPreemptively(LESS_THAN_A_CALL,
                    () -> failed(() -> store.put("one", "content".getBytes()))));
        }
    }

    /** Each byte comes in time, so only the limit of the whole call ends this one. */
    @Test
    void anAnswerInDropsIsGivenUpToo() throws IOException {
        try (RawStore raw = new RawStore("HTTP/1.1 200 OK\r\nContent-Length: 100000", Duration.ofMillis(500));
             ObjectStore store = ObjectStore.open(connection(raw.endpoint()))) {
            assertEquals(StoreFault.UNREACHABLE, assertTimeoutPreemptively(Duration.ofSeconds(25),
                    () -> failed(() -> store.get("one", 100_000))));
        }
    }

    @Test
    void aReaderGetsAnObjectLongerThanItsBuffer() {
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("x".repeat(200_000))));
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            assertEquals(200_000L, store.read("one", READ_LIMIT,
                    content -> content.transferTo(OutputStream.nullOutputStream())).orElseThrow());
        }
    }

    /** The limit of the read counts, not that of every other call: this one ends long before 15 seconds. */
    @Test
    void aReadThatTakesTooLongIsGivenUpAtItsOwnLimit() throws IOException {
        try (RawStore raw = new RawStore("HTTP/1.1 200 OK\r\nContent-Length: 100000", Duration.ofMillis(500));
             ObjectStore store = ObjectStore.open(connection(raw.endpoint()))) {
            assertEquals(StoreFault.UNREACHABLE, assertTimeoutPreemptively(Duration.ofSeconds(12),
                    () -> failed(() -> store.read("one", Duration.ofSeconds(2), InputStream::readAllBytes))));
        }
    }

    /** What is left of a bad object is not read: here it would take hours. */
    @Test
    void aReaderMayStopEarly() throws IOException {
        try (RawStore raw = new RawStore("HTTP/1.1 200 OK\r\nContent-Length: 100000", Duration.ofMillis(500));
             ObjectStore store = ObjectStore.open(connection(raw.endpoint()))) {
            Integer first = assertTimeoutPreemptively(Duration.ofSeconds(12),
                    () -> store.read("one", READ_LIMIT, InputStream::read).orElseThrow());
            assertEquals((int) 'x', first);
        }
    }

    /** Such a reader is common, and the close of a connection reads what is left of the answer first. */
    @Test
    void aReaderThatClosesTheContentMayStopEarlyToo() throws IOException {
        try (RawStore raw = new RawStore("HTTP/1.1 200 OK\r\nContent-Length: 100000", Duration.ofMillis(500));
             ObjectStore store = ObjectStore.open(connection(raw.endpoint()))) {
            Integer first = assertTimeoutPreemptively(Duration.ofSeconds(12), () -> store.read("one", READ_LIMIT, content -> {
                try (content) {
                    return content.read();
                }
            }).orElseThrow());
            assertEquals((int) 'x', first);
        }
    }

    @Test
    void theTextOfAFailedReaderDoesNotLeave() {
        server.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody("abc")));
        try (ObjectStore store = ObjectStore.open(connection(endpoint()))) {
            ObjectStoreException named = assertThrows(ObjectStoreException.class, () -> store.read("one", READ_LIMIT,
                    content -> {
                        throw new IOException(HIDDEN);
                    }));
            assertEquals(StoreFault.UNREACHABLE, named.fault());
            assertFalse(named.getMessage().contains(HIDDEN), named.getMessage());
            assertNull(named.getCause());
        }
    }

    @Test
    void theClientIsClosedWhenTheSignerCannotBeMade() {
        List<String> closed = new ArrayList<>();
        S3Client client = closing(S3Client.class, () -> closed.add("client"));
        StoreLocation location = connection(endpoint()).location();
        assertThrows(IllegalStateException.class, () -> ObjectStore.open(location, client, () -> {
            throw new IllegalStateException("TEST");
        }));
        assertEquals(List.of("client"), closed);
    }

    @Test
    void aFailureToCloseOneLeavesNothingOpenAndIsNamed() {
        List<String> closed = new ArrayList<>();
        for (int failing = 0; failing < 2; failing++) {
            closed.clear();
            boolean clientFails = failing == 0;
            S3Client client = closing(S3Client.class, () -> closeOne(closed, "client", clientFails));
            S3Presigner signer = closing(S3Presigner.class, () -> closeOne(closed, "signer", !clientFails));
            ObjectStore store = ObjectStore.open(connection(endpoint()).location(), client, () -> signer);
            assertEquals(StoreFault.OTHER, failed(store::close));
            assertEquals(List.of("client", "signer"), closed.stream().sorted().toList());
        }
    }

    private static void closeOne(List<String> closed, String name, boolean fails) {
        closed.add(name);
        if (fails) {
            throw new IllegalStateException("TEST-hidden");
        }
    }

    /** An object of the library that can only be closed. */
    private static <T> T closing(Class<T> type, Runnable close) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, given) -> {
            if (!method.getName().equals("close")) {
                throw new UnsupportedOperationException(method.getName());
            }
            close.run();
            return null;
        }));
    }

    private static StoreFault failed(Runnable call) {
        return assertThrows(ObjectStoreException.class, call::run).fault();
    }
}
