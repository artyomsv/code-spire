package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.kafka.client.serialization.ObjectMapperSerializer;

/** JSON on {@code cs.run-worker-status}, keyed by the worker's id. */
public class RunWorkerStatusSerializer extends ObjectMapperSerializer<RunWorkerStatus> {
}
