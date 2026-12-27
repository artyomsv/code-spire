package dev.codespire.orchestrator.lifecycle;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.EventStore;
import dev.codespire.orchestrator.llm.ReviewRuns;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * The real {@link ReviewLifecycleService} over an in-memory event log, recording every envelope it publishes on
 * {@code cs.events} as it publishes it. The log refuses an envelope whose sequence is not the position it is stored at,
 * as {@code JdbcEventStore} does, so a test that reads a published envelope's position against the log sees exactly
 * what the supersede listener reads against {@code event_log}.
 */
public final class InMemoryReviewLifecycle {

    private static final String REQUESTED = DomainEvent.ReviewRequested.class.getSimpleName();

    private final List<EventEnvelope> log = new ArrayList<>();
    private final List<EventEnvelope> published = new ArrayList<>();
    private final ReviewLifecycleService service;

    /** {@code onRequest} sees the state each run request left, so a test's other fakes can read the same aggregate. */
    public InMemoryReviewLifecycle(Consumer<ReviewState> onRequest) {
        ReviewLifecycleService real = new ReviewLifecycleService() {
            @Override
            public Requested request(String reviewId, RecordCommand.RunRequest command) {
                Requested requested = super.request(reviewId, command);
                onRequest.accept(requested.state());
                return requested;
            }
        };
        real.eventStore = new Log();
        real.events = new Published();
        this.service = real;
    }

    /** Exercise a database-backed aggregate with the same recording broker as the in-memory fixture. */
    public ReviewLifecycleService using(EventStore store) {
        service.eventStore = store;
        return service;
    }

    public ReviewLifecycleService service() {
        return service;
    }

    /** Every envelope published on {@code cs.events}, in order. */
    public List<EventEnvelope> published() {
        return List.copyOf(published);
    }

    /** {@link ReviewRuns#roundSupersededAt} over this log: the requests stored before {@code sequence}. */
    public int roundSupersededAt(String reviewId, long sequence) {
        long requests = log.stream().filter(e -> e.streamId().equals(reviewId) && REQUESTED.equals(e.eventType())
                && e.sequence() < sequence).count();
        return requests >= ReviewRuns.FIRST_RUN ? (int) requests : ReviewRuns.UNKNOWN_RUN;
    }

    private final class Log implements EventStore {
        @Override
        public List<EventEnvelope> load(String streamId) {
            return log.stream().filter(e -> e.streamId().equals(streamId)).toList();
        }

        @Override
        public void append(String streamId, long expectedNextSequence, List<EventEnvelope> events) {
            long sequence = load(streamId).size();
            if (sequence != expectedNextSequence) throw new ConcurrencyException(streamId, expectedNextSequence);
            for (EventEnvelope e : events) {
                // As JdbcEventStore: the envelope published is the one stored, at the position it carries.
                if (e.sequence() != sequence++) {
                    throw new IllegalArgumentException("Event for " + streamId + " carries sequence " + e.sequence()
                            + ", but is stored at " + (sequence - 1));
                }
            }
            log.addAll(events);
        }
    }

    /** The broker: records the envelope and acknowledges it, so the service's awaited send returns. */
    private final class Published implements Emitter<EventEnvelope> {
        @Override
        public CompletionStage<Void> send(EventEnvelope envelope) {
            published.add(envelope);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public <M extends Message<? extends EventEnvelope>> void send(M message) {
            published.add(message.getPayload());
            message.ack();
        }

        @Override
        public void complete() {
        }

        @Override
        public void error(Exception e) {
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean hasRequests() {
            return true;
        }
    }
}
