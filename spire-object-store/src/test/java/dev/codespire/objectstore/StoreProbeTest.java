package dev.codespire.objectstore;

import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the test of a store asks for, and what it does not accept. */
class StoreProbeTest extends StandInStore {

    @Test
    void aStoreThatDoesEverythingPasses() {
        assertEquals(Optional.empty(), StoreProbe.run(connection(endpoint())));
    }

    @Test
    void aRefusedAnswerForAMissingObjectIsNamed() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(403)));
        assertEquals(Optional.of(StoreFault.CANNOT_TELL_MISSING), StoreProbe.run(connection(endpoint())));
    }

    @Test
    void aStoreThatHasEveryObjectIsNotTrusted() {
        server.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Length", "10")));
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

    /** The object may have been stored although the answer was lost. */
    @Test
    void theTestObjectIsDeletedAlsoWhenTheWriteGotNoClearAnswer() {
        server.stubFor(put(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        server.stubFor(delete(anyUrl()).willReturn(refusal(403, "AccessDenied")));
        assertEquals(Optional.of(StoreFault.UNREACHABLE), StoreProbe.run(connection(endpoint())));
        server.stubFor(put(anyUrl()).willReturn(refusal(500, "InternalError")));
        assertEquals(Optional.of(StoreFault.OTHER), StoreProbe.run(connection(endpoint())));
        server.verify(2, deleteRequestedFor(anyUrl()));
    }

    @Test
    void aRefusedWriteLeavesNothingToDelete() {
        server.stubFor(put(anyUrl()).willReturn(refusal(403, "AccessDenied")));
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED), StoreProbe.run(connection(endpoint())));
        server.verify(0, deleteRequestedFor(anyUrl()));
    }

    @Test
    void aKeyThatCannotDeleteFails() {
        server.stubFor(delete(anyUrl()).willReturn(refusal(403, "AccessDenied")));
        assertEquals(Optional.of(StoreFault.ACCESS_DENIED), StoreProbe.run(connection(endpoint())));
    }
}
