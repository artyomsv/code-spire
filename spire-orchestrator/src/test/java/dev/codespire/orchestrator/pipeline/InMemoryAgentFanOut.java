package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Answer;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Entry;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Failed;
import dev.codespire.orchestrator.pipeline.AgentFanOut.FanOutKey;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Held;
import dev.codespire.orchestrator.pipeline.AgentFanOut.MergeReady;
import dev.codespire.orchestrator.pipeline.AgentFanOut.Recorded;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * {@link AgentFanOutStore} and its {@link AgentCallStore} ({@link #calls}) in memory, for saga tests (review agents 2b), with the same rules as V130's statements. Every
 * method is overridden, so no saga test opens a database (CLAUDE.md, saga fakes).
 */
class InMemoryAgentFanOut extends AgentFanOutStore {

    static final class Call {
        String state = "OUTSTANDING";
        int attempt = 1;
        Instant dispatchedAt;
        Instant resentAt;
        Instant replayedAt;

        Instant lastSent() {
            return resentAt != null ? resentAt : dispatchedAt;
        }
        Instant retryAt;
        String failure;
    }

    static final class Row {
        final Held held;
        Instant mergeSentAt;
        final Map<String, Call> calls = new TreeMap<>();

        Row(Held held) {
            this.held = held;
        }
    }

    /** The open fan-outs; a closed one moves to {@link #closed}, its receipt (V133). */
    final Map<FanOutKey, Row> rows = new LinkedHashMap<>();
    final java.util.Set<FanOutKey> closed = new java.util.HashSet<>();

    /** The fan-out's entries, over the same rows: {@link AgentCallStore} in memory. */
    final Calls calls = new Calls();

    /** Every method is overridden, so no saga test opens a database (CLAUDE.md, saga fakes). */
    final class Calls extends AgentCallStore {

        @Override
        public List<Entry> undispatched(FanOutKey key, Instant now) {
            List<Entry> entries = new ArrayList<>();
            Row row = rows.get(key);
            if (row != null) {
                row.calls.forEach((agent, call) -> {
                    if ("OUTSTANDING".equals(call.state) && call.dispatchedAt == null
                            && (call.retryAt == null || !call.retryAt.isAfter(now))) {
                        entries.add(new Entry(agent, call.attempt));
                    }
                });
            }
            return entries;
        }

        @Override
        public List<Entry> silent(FanOutKey key, AgentFanOut.Silence silence) {
            List<Entry> entries = new ArrayList<>();
            Row row = rows.get(key);
            if (row != null && !row.held.deadline().isAfter(silence.resendWindow())
                    && row.held.deadline().isAfter(silence.now())) {
                row.calls.forEach((agent, call) -> {
                    if ("OUTSTANDING".equals(call.state) && call.dispatchedAt != null
                            && !call.lastSent().isAfter(silence.resendSince())) {
                        entries.add(new Entry(agent, call.attempt));
                    }
                });
            }
            return entries;
        }

        @Override
        public List<Entry> unreplayed(FanOutKey key, AgentFanOut.Silence silence) {
            List<Entry> entries = new ArrayList<>();
            Row row = rows.get(key);
            if (row != null && !row.held.deadline().isAfter(silence.replayFrom())) {
                boolean beforeCeiling = row.held.deadline().isAfter(silence.ceilingDeadline());
                row.calls.forEach((agent, call) -> {
                    boolean again = call.replayedAt != null && !call.replayedAt.isAfter(silence.replayAnsweredBy())
                            && beforeCeiling;
                    if ("OUTSTANDING".equals(call.state) && call.dispatchedAt != null
                            && (call.replayedAt == null || again)) {
                        entries.add(new Entry(agent, call.attempt));
                    }
                });
            }
            return entries;
        }

        @Override
        public void markReplayed(FanOutKey key, String agent, Instant at) {
            outstanding(key, agent).ifPresent(call -> call.replayedAt = at);
        }

        @Override
        public void markResent(FanOutKey key, String agent, Instant at) {
            Row row = rows.get(key);
            if (row != null && row.calls.containsKey(agent)) {
                row.calls.get(agent).resentAt = at;
            }
        }

        @Override
        public void markDispatched(FanOutKey key, String agent, Instant at) {
            outstanding(key, agent).ifPresent(call -> call.dispatchedAt = at);
        }

        @Override
        public void fail(FanOutKey key, String agent, String reason) {
            outstanding(key, agent).ifPresent(call -> {
                call.state = "FAILED";
                call.failure = reason;
            });
        }

        @Override
        public Recorded answer(FanOutKey key, Answer answer, Instant retryAt) {
            Optional<Call> found = outstanding(key, answer.agent()).filter(call -> call.attempt == answer.attempt());
            if (found.isEmpty()) {
                return Recorded.IGNORED;
            }
            Call call = found.get();
            if (answer.failure() == null) {
                call.state = "ANSWERED";
                return Recorded.ANSWERED;
            }
            if (answer.retryable() && answer.attempt() < AgentCallStore.MAX_ATTEMPTS) {
                call.attempt++;
                call.dispatchedAt = null;
                call.resentAt = null;
                call.replayedAt = null;
                call.retryAt = retryAt;
                return Recorded.RETRYING;
            }
            call.state = "FAILED";
            call.failure = answer.failure();
            return Recorded.FAILED;
        }

        @Override
        public int failPastDeadline(FanOutKey key, AgentFanOut.Silence silence, String reason) {
            Row row = rows.get(key);
            if (row == null || row.held.deadline().isAfter(silence.now())) {
                return 0;
            }
            boolean pastCeiling = !row.held.deadline().isAfter(silence.ceilingDeadline());
            boolean pastUnreplayedCeiling = !row.held.deadline().isAfter(silence.unreplayedCeilingDeadline());
            int failed = 0;
            for (Call call : row.calls.values()) {
                boolean replayUnanswered = call.replayedAt != null && !call.replayedAt.isAfter(silence.replayAnsweredBy());
                if ("OUTSTANDING".equals(call.state) && (call.dispatchedAt == null || (replayUnanswered && pastCeiling)
                        || (call.replayedAt == null && pastUnreplayedCeiling))) {
                    call.state = "FAILED";
                    call.failure = reason;
                    failed++;
                }
            }
            return failed;
        }
    }


    @Override
    public boolean open(AgentsPlanned planned, AgentFailurePolicy policy, Instant deadline) {
        FanOutKey key = new FanOutKey(planned.reviewId(), planned.commit(), planned.run());
        if (rows.containsKey(key) || closed.contains(key)) {
            return false;
        }
        Row row = new Row(new Held(key, planned.prId(), planned.contextRef(), planned.agents(), planned.verdicts(),
                policy, deadline));
        AgentFanOutRows.entriesOf(planned).forEach(agent -> row.calls.put(agent, new Call()));
        rows.put(key, row);
        return true;
    }

    @Override
    public Optional<Held> held(FanOutKey key) {
        return Optional.ofNullable(rows.get(key)).map(row -> row.held);
    }

    @Override
    public Optional<MergeReady> claimMerge(FanOutKey key, Instant now) {
        Row row = rows.get(key);
        if (row == null || row.calls.values().stream().anyMatch(call -> "OUTSTANDING".equals(call.state))
                || (row.mergeSentAt != null && row.mergeSentAt.isAfter(now.minusSeconds(MERGE_LEASE_SECONDS)))) {
            return Optional.empty();
        }
        row.mergeSentAt = now;
        List<String> answered = new ArrayList<>();
        List<Failed> failed = new ArrayList<>();
        row.calls.forEach((agent, call) -> {
            if ("ANSWERED".equals(call.state)) {
                answered.add(agent);
            } else {
                failed.add(new Failed(agent, call.failure));
            }
        });
        return Optional.of(new MergeReady(row.held, answered, failed));
    }

    @Override
    public List<FanOutKey> keys() {
        return List.copyOf(rows.keySet());
    }

    @Override
    public boolean isOpen(FanOutKey key) {
        return rows.containsKey(key);
    }

    @Override
    public void close(FanOutKey key) {
        if (rows.remove(key) != null) {
            closed.add(key);
        }
    }

    /** Lapses every merge lease, as time passing would. */
    void lapseMergeLeases() {
        rows.values().forEach(row -> row.mergeSentAt = null);
    }

    private Optional<Call> outstanding(FanOutKey key, String agent) {
        Row row = rows.get(key);
        Call call = row == null ? null : row.calls.get(agent);
        return call != null && "OUTSTANDING".equals(call.state) ? Optional.of(call) : Optional.empty();
    }
}
