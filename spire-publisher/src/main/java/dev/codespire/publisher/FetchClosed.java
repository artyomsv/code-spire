package dev.codespire.publisher;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * {@code spire-fetch-closed}: closes the fetch proxy and proves it is closed (M5 slice 1).
 *
 * <p>It connects once to the close port (a refused connect is fine: the proxy is already closed), then needs
 * {@code refusals} refused connects to the target in a row. Only a refusal counts: a closed proxy's pod lives on and
 * answers with a reset. A connect that completes, or one that times out (a dropped packet proves nothing), resets the
 * count. A name that does not resolve is a fault of the arguments, never a refusal.
 */
final class FetchClosed {

    record Settings(Seal.Target close, Seal.Target target, int refusals, Duration timeout, Duration interval,
            Duration deadline) {

        Settings {
            if (close == null || target == null) {
                throw new IllegalArgumentException("--close and --target are required");
            }
            if (refusals < 1) {
                throw new IllegalArgumentException("refusals must be at least 1");
            }
        }
    }

    /** What one connect attempt proved. */
    enum Answer {
        CONNECTED,
        REFUSED,
        /** A timeout or another failure that is not a refusal: the proxy may still be alive. */
        INCONCLUSIVE
    }

    interface Prober {

        Answer probe(Seal.Target target, Duration timeout) throws UnknownHostException;
    }

    /** How the check reaches the proxy and waits between attempts. */
    record Probing(Prober prober, Clock clock, Seal.Sleeper sleeper) {
    }

    /** The real prober: a plain TCP connect with a timeout. */
    static final class SocketProber implements Prober {

        @Override
        public Answer probe(Seal.Target target, Duration timeout) throws UnknownHostException {
            // A reachability probe: it completes the TCP handshake and sends no byte, so TLS has nothing to protect.
            // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(target.host(), target.port()), (int) timeout.toMillis());
                return Answer.CONNECTED;
            } catch (ConnectException refused) {
                return Answer.REFUSED;
            } catch (UnknownHostException unresolved) {
                throw unresolved;
            } catch (IOException inconclusive) {
                return Answer.INCONCLUSIVE;
            }
        }
    }

    private final Settings settings;

    private final Probing probing;

    FetchClosed(Settings settings, Probing probing) {
        this.settings = settings;
        this.probing = probing;
    }

    /** @return true when the target refused {@code refusals} times in a row before the deadline */
    boolean run() throws InterruptedException, UnknownHostException {
        Instant deadline = probing.clock().instant().plus(settings.deadline());
        probing.prober().probe(settings.close(), settings.timeout());
        int refused = 0;
        while (true) {
            Answer answer = probing.prober().probe(settings.target(), settings.timeout());
            refused = answer != Answer.CONNECTED ? refused + 1 : 0;
            if (refused >= settings.refusals()) {
                return true;
            }
            if (!probing.clock().instant().isBefore(deadline)) {
                return false;
            }
            probing.sleeper().sleep(settings.interval());
        }
    }
}
