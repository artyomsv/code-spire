package dev.codespire.runworker;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** One drain on fakes and real files. What it does to a whole worker is in {@link DrainWithWorkTest}. */
abstract class WorkerDrainCase {

    @TempDir
    Path directory;

    final List<String> done = new ArrayList<>();

    final WorkInHand hand = new WorkInHand();

    final WorkerDrain drain = new WorkerDrain();

    boolean isDown;

    @BeforeEach
    void wire() {
        uses(new DrainRequests(directory));
        drain.hand = hand;
        drain.heartbeat = HeartbeatLivenessTest.started();
        drain.isNotLive = () -> isDown;
        drain.status = new RunWorkerStatusReporter() {
            @Override
            public synchronized void report() {
                done.add("status, draining " + hand.isDraining());
            }
        };
        drain.status.hand = hand; // The one that report() reads: a field of the reporter hides the field of this class.
        drain.channels = new RunChannels() {
            @Override
            void leaveAll() {
                done.add("leave");
            }
        };
    }

    void uses(DrainRequests requests) {
        drain.requests = requests;
        requests.open();
    }

    DrainRequestFiles ask() throws IOException {
        return DrainRequestFiles.ask(directory);
    }

    void theHeartbeatIsPastItsLimit() {
        drain.heartbeat.clock = HeartbeatLivenessTest.at(HeartbeatLivenessTest.LIMIT.plusSeconds(1));
    }

    String lookedAndLogged() {
        return LoggedText.of(WorkerDrain.class, drain::look);
    }
}
