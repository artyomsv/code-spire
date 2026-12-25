package dev.codespire.orchestrator.factory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

/** Where the record of a build command goes. */
class RunCommandEmitterTest {

    private static final String RUN_ID = "run::github:TEST-acme/app:s:1";

    /** What the client reads as "not given". */
    private static final int NO_PARTITION = -1;

    private final List<OutgoingKafkaRecordMetadata<?>> sent = new ArrayList<>();

    private RunCommandEmitter emitter() {
        RunCommandEmitter emitter = new RunCommandEmitter();
        emitter.commands = new Emitter<>() {
            @Override
            public CompletionStage<Void> send(RunCommand payload) {
                throw new UnsupportedOperationException("a run command has a key");
            }

            @Override
            public <M extends Message<? extends RunCommand>> void send(M message) {
                sent.add(message.getMetadata(OutgoingKafkaRecordMetadata.class).orElseThrow());
                message.ack();
            }

            @Override public void complete() { }

            @Override public void error(Exception e) { }

            @Override public boolean isCancelled() { return false; }

            @Override public boolean hasRequests() { return true; }
        };
        return emitter;
    }

    private static RunCommand.ExecuteRun command() {
        return new RunCommand.ExecuteRun(RUN_ID, new RepoRef("TEST-acme", "app"),
                "https://example.test/app.git", "main", "cafe1234", "spire/x", "TEST-task",
                "codex", "TEST-MODEL", "img", List.of(), 900, "TEST-scm-credential", "TEST-harness-credential");
    }

    @Test
    void aCommandGoesToThePartitionOfItsWorkerAndKeepsItsKey() {
        emitter().dispatch(command(), new RunTarget("TEST-worker", 7));

        assertEquals(7, sent.getFirst().getPartition());
        assertEquals(RUN_ID, sent.getFirst().getKey());
    }

    @Test
    void withNoWorkerChosenTheKeyDecides() {
        emitter().dispatch(command(), RunTarget.BY_KEY);

        assertEquals(NO_PARTITION, sent.getFirst().getPartition());
        assertEquals(RUN_ID, sent.getFirst().getKey());
    }
}
