package dev.codespire.worker.adapters;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckLogStream.Attempt;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.OptionalLong;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RetryingCheckLogStreamTest {
    private static final CheckLogStream.Request REQUEST = new CheckLogStream.Request(
            new RepoRef("TEST-owner", "TEST-repo"), new CheckRun("TEST-job", "failure", "101"), 100);
    private final Supplier<Attempt<Integer>> attempts = () -> {
        throw new AssertionError("Unexpected attempt");
    };

    @Test
    void unsupportedSourcesStayUnavailable() {
        DiffSource source = mock(DiffSource.class, CALLS_REAL_METHODS);
        assertEquals(CheckLogStream.Result.unavailable(), new RetryingDiffSource(source).streamCheckLog(REQUEST, attempts));
    }

    @Test
    void passesTheFactoryAndSelectedResultThrough() {
        DiffSource source = mock(DiffSource.class);
        CheckLogStream.Result<Integer> partial = new CheckLogStream.Result<>(CheckLogStream.Stop.TIME,
                OptionalLong.empty(), 3);
        when(source.streamCheckLog(REQUEST, attempts)).thenReturn(partial);
        assertSame(partial, new RetryingDiffSource(source).streamCheckLog(REQUEST, attempts));
    }

    @Test
    void doesNotReplayAfterDelivery() {
        DiffSource source = mock(DiffSource.class);
        Counter counter = new Counter();
        Supplier<Attempt<Integer>> factory = () -> counter;
        when(source.streamCheckLog(REQUEST, factory)).thenAnswer(call -> {
            factory.get().accept(new byte[3], 3);
            throw new UncheckedIOException(new IOException());
        });
        assertThrows(UncheckedIOException.class, () -> new RetryingDiffSource(source).streamCheckLog(REQUEST, factory));
        verify(source).streamCheckLog(REQUEST, factory);
        assertEquals(3, counter.count);
    }

    private static final class Counter implements Attempt<Integer> {
        private int count;

        @Override public void accept(byte[] buffer, int length) {
            count += length;
        }

        @Override public Integer finish(CheckLogStream.Stop stop) {
            return count;
        }
    }
}
