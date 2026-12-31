package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewLifecycle;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.TestRepositoryProjection;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.checks.ReviewStartGate;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The restart tests' fakes: no CDI container, no database. The aggregate is the real {@link ReviewLifecycle} decider
 * over an in-memory state, so its guard is the real one. The clock is the epoch, an obviously synthetic time.
 */
public abstract class RestartFakes {

    /** The real scheduler with an in-memory store for a saga test spanning multiple rounds. */
    public static ReviewRestarts scheduling(ReviewLifecycleService lifecycle) {
        RestartFakes ports = new RestartFakes() {};
        ReviewRestarts restarts = new ReviewRestarts();
        restarts.store = ports.store;
        restarts.settings = ports.settings();
        restarts.lifecycle = lifecycle;
        restarts.projection = ports.projection();
        restarts.clock = ports.clock();
        return restarts;
    }

    static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    static final String HEAD = "a".repeat(40);
    static final String NEXT_HEAD = "b".repeat(40);
    static final Instant NOW = Instant.EPOCH;

    final InMemoryRestarts store = new InMemoryRestarts();
    final List<String> history = new ArrayList<>();
    final List<FetchDiff> fetches = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    int touches;
    /** The settings now; empty when they cannot be read. */
    Optional<AutomaticRestart> values = Optional.of(AutomaticRestart.DEFAULT);
    Instant now = NOW;
    ReviewState state = reviewing(HEAD, 1, null);

    static ReviewState reviewing(String head, int round, String trigger) {
        return stateOf(ReviewState.Status.REVIEWING, head, round, trigger);
    }

    static ReviewState failed(String head, int round) {
        return stateOf(ReviewState.Status.FAILED, head, round, null);
    }

    /** A round that a restart started, failed too. */
    static ReviewState endedRestart(String head, int round) {
        return stateOf(ReviewState.Status.FAILED, head, round, RecordCommand.RestartReview.TRIGGER);
    }

    private static ReviewState stateOf(ReviewState.Status status, String head, int round, String trigger) {
        return new ReviewState(REVIEW_ID, REPO, 7L, status, head, Set.of(), null, Map.of(), Set.of(), round, null, trigger);
    }

    static ReviewRestart restart(int round, int number, ReviewRestart.State state) {
        return new ReviewRestart(new ReviewRestart.Failure(REVIEW_ID, HEAD, round), number, NOW,
                NOW.plus(AutomaticRestart.DEFAULT.interval()), state);
    }

    Clock clock() {
        return Clock.fixed(now, ZoneOffset.UTC);
    }

    AutomaticRestartSettings settings() {
        return new AutomaticRestartSettings() {
            @Override
            public Optional<AutomaticRestart> current() {
                return values;
            }
        };
    }

    TestRepositoryProjection projection() {
        return new TestRepositoryProjection() {
            @Override
            public void appendEvent(String reviewId, String lane, String type, String detail) {
                history.add(type);
            }

            @Override
            public void touch(String reviewId) {
                touches++;
            }
        };
    }

    ReviewLifecycleService lifecycle() {
        ReviewLifecycle decider = new ReviewLifecycle();
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String reviewId, RecordCommand command) {
                recorded.add(command);
                List<DomainEvent> events = decider.decide(command, state);
                for (DomainEvent event : events) state = decider.evolve(state, event);
                return events;
            }

            @Override
            public Requested request(String reviewId, RecordCommand.RunRequest command) {
                return new Requested(handle(reviewId, command), state);
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return state;
            }
        };
    }

    /** The start gate's public steps over {@link #lifecycle()}; {@code waits} is the repository's "Start review". */
    final class RecordingStarts extends ReviewStartGate {

        boolean waits;
        int waitsRegistered;
        int waitsBegun;
        /** Runs once after the aggregate accepted a round: a push, or a crash. */
        Runnable afterAcceptance;

        @Override
        public Optional<UUID> waitingRepository(String reviewId) {
            return waits ? Optional.of(TestRepositoryProjection.REPOSITORY_ID) : Optional.empty();
        }

        @Override
        public Optional<AcceptedRun> startsAtOnce(Admission admission) {
            return accepted(admission, false);
        }

        @Override
        public Optional<AcceptedRun> admitWaiting(Admission admission, UUID repositoryId) {
            Optional<AcceptedRun> run = accepted(admission, true);
            waitsRegistered++;
            return run;
        }

        private Optional<AcceptedRun> accepted(Admission admission, boolean waiting) {
            ReviewLifecycleService.Requested requested = lifecycle().request(admission.reviewId(), admission.request());
            if (!requested.accepted()) return Optional.empty();
            Runnable once = afterAcceptance;
            afterAcceptance = null;
            if (once != null) once.run();
            return Optional.of(new AcceptedRun(requested.state().round(), waiting));
        }

        @Override
        public void begin(FetchDiff fetch, AcceptedRun run) {
            if (run.waits()) {
                waitsBegun++;
            } else {
                fetches.add(fetch);
            }
        }
    }
}
