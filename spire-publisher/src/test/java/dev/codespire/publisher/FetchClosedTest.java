package dev.codespire.publisher;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FetchClosedTest {

    private static final Seal.Target CLOSE = Seal.Target.parse("TEST-close:1");

    private static final Seal.Target TARGET = Seal.Target.parse("TEST-target:2");

    private static final Duration TIMEOUT = Duration.ofMillis(500);

    private final FakeTime time = new FakeTime();

    private boolean run(FetchClosed.Prober prober) throws InterruptedException, UnknownHostException {
        FetchClosed.Settings settings = new FetchClosed.Settings(CLOSE, TARGET, 3, TIMEOUT,
                Duration.ofMillis(250), Duration.ofSeconds(30));
        return new FetchClosed(settings, new FetchClosed.Probing(prober, time, time)).run();
    }

    private static int main(FetchClosed.Prober prober, ByteArrayOutputStream out, ByteArrayOutputStream err) {
        FakeTime other = new FakeTime();
        return FetchClosedMain.run(new String[] {"--close", "TEST-close:1", "--target", "TEST-target:2"},
                new Streams(new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(err, true, StandardCharsets.UTF_8)),
                new FetchClosed.Probing(prober, other, other));
    }

    @Test
    void itSendsTheCloseOnceThenNeedsThreeRefusalsInARow() throws Exception {
        int[] closeCalls = {0};
        int[] targetCalls = {0};
        FetchClosed.Prober prober = (target, timeout) -> {
            if (target.equals(CLOSE)) {
                closeCalls[0]++;
                return FetchClosed.Answer.CONNECTED;
            }
            targetCalls[0]++;
            return targetCalls[0] == 2 ? FetchClosed.Answer.CONNECTED : FetchClosed.Answer.REFUSED;
        };

        assertEquals(true, run(prober));
        assertEquals(1, closeCalls[0], "the close is sent once");
        assertEquals(5, targetCalls[0], "refused, open, then three refusals");
    }

    @Test
    void aProxyThatIgnoresTheCloseFailsAtTheDeadline() throws Exception {
        assertEquals(false, run((target, timeout) -> FetchClosed.Answer.CONNECTED));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int code = main((target, timeout) -> FetchClosed.Answer.CONNECTED, bytes, new ByteArrayOutputStream());
        assertEquals(4, code);
        assertEquals("{\"fetchClosed\":false}", bytes.toString(StandardCharsets.UTF_8).trim());
    }

    @Test
    void aCloseTargetThatAlreadyRefusesIsFine() throws Exception {
        assertEquals(true, run((target, timeout) -> FetchClosed.Answer.REFUSED));
    }

    @Test
    void timeoutsAreNeverCountedAsRefusals() throws Exception {
        // Three dropped SYNs prove nothing: the proxy may be alive behind a network that drops.
        assertEquals(false, run((target, timeout) -> FetchClosed.Answer.INCONCLUSIVE));
        int[] calls = {0};
        FetchClosed.Prober mixed = (target, timeout) -> {
            if (target.equals(CLOSE)) {
                return FetchClosed.Answer.REFUSED;
            }
            calls[0]++;
            return calls[0] % 3 == 0 ? FetchClosed.Answer.INCONCLUSIVE : FetchClosed.Answer.REFUSED;
        };
        assertEquals(false, run(mixed), "a timeout between refusals broke no row of three");
    }

    @Test
    void aNameThatDoesNotResolveIsABadArgument() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int code = main((target, timeout) -> {
            throw new UnknownHostException(target.host());
        }, new ByteArrayOutputStream(), err);

        assertEquals(2, code);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("does not resolve"), err.toString());
    }

    @Test
    void theSocketProberTellsARefusalFromAConnectAndAnUnresolvableName() throws IOException {
        FetchClosed.SocketProber prober = new FetchClosed.SocketProber();
        String loopback = InetAddress.getLoopbackAddress().getHostAddress();
        int closedPort;
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = listening.getLocalPort();
            assertEquals(FetchClosed.Answer.CONNECTED, prober.probe(new Seal.Target(loopback, closedPort), TIMEOUT));
        }

        assertEquals(FetchClosed.Answer.REFUSED, prober.probe(new Seal.Target(loopback, closedPort), TIMEOUT));
        assertThrows(UnknownHostException.class,
                () -> prober.probe(new Seal.Target("test-unresolvable.invalid", 1), TIMEOUT));
    }
}
