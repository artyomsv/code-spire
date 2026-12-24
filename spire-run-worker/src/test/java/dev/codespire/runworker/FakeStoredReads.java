package dev.codespire.runworker;

import dev.codespire.runtime.RunUnitSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Every build is read from its disk, unless a case gives an environment. The parent would open a database. */
class FakeStoredReads extends StoredReads {
    Map<String, String> environment;
    RuntimeException failure;
    /** What a build is started from in place of its saved unit; null leaves the saved one. */
    RunUnitSpec startedFrom;

    @Override Optional<Map<String, String>> forCheck(String heldRunId, Duration limit) {
        return answered();
    }

    @Override Optional<Map<String, String>> forPublisher(String heldRunId, Instant permitEnd) {
        return answered();
    }

    @Override RunUnitSpec started(RunUnitSpec unit) {
        return startedFrom == null ? unit : startedFrom;
    }

    private Optional<Map<String, String>> answered() {
        if (failure != null) {
            throw failure;
        }
        return Optional.ofNullable(environment);
    }
}
