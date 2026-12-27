package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunFailureFacts;
import org.jboss.logging.Logger;

/**
 * A run's failure as a screen shows it: the cause in words, and each recorded fact on its own. Made when the row is read,
 * so a run from before {@code failure_facts} has a title too, and the parts it never recorded are null.
 *
 * @param code              the stored cause
 * @param title             the cause as a sentence ({@link RunFailureCause#title})
 * @param reportedCode      the error code as the harness reported it
 * @param message           the vendor's message as it wrote it; untrusted text
 * @param sessionId         the harness's name for the session
 * @param requestId         the vendor's id of the last model call
 * @param pushed            whether a commit of this run reached the forge; null when it is not known
 * @param agentMayHaveSpent false only for a cause that is always before the agent's first model call
 */
public record RunFailure(String code, String title, String reportedCode, String message, String sessionId,
                         String requestId, Boolean pushed, boolean agentMayHaveSpent) {

    private static final Logger LOG = Logger.getLogger(RunFailure.class);

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** What the row says of a run; the two other facts are read beside the cause. */
    record Row(String runId, String cause, String factsJson, RunKind kind, String pushedRef) {
    }

    /** Null for a run with no failure cause. */
    static RunFailure of(Row row) {
        if (row.cause() == null) {
            return null;
        }
        RunFailureCause cause = RunFailureCause.of(row.cause());
        RunFailureFacts facts = factsOf(row);
        return new RunFailure(row.cause(), cause.title(), facts.code(), facts.message(), facts.sessionId(),
                facts.requestId(), pushed(row, cause, facts), cause.agentMayHaveSpent());
    }

    /** The column's text, or null when the worker sent no facts. */
    static String toJson(RunFailureFacts facts) {
        if (facts == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(facts);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The facts of a failed run could not be written", e);
        }
    }

    /** An unreadable value is no facts: the page still has the cause and the joined detail. */
    private static RunFailureFacts factsOf(Row row) {
        String json = row.factsJson();
        if (json == null || json.isBlank()) {
            return RunFailureFacts.NONE;
        }
        try {
            return RunFailureFacts.orNone(JSON.readValue(json, RunFailureFacts.class));
        } catch (JsonProcessingException e) {
            LOG.debugf("run %s: the facts of its failure could not be read (%s)", row.runId(), e.getClass().getSimpleName());
            return RunFailureFacts.NONE;
        }
    }

    /**
     * From recorded facts only: a ref on the row, the worker's own word, a kind that has no way to push, or a cause from
     * before the agent. For anything else, an older row among them, it is not known.
     */
    private static Boolean pushed(Row row, RunFailureCause cause, RunFailureFacts facts) {
        if (row.pushedRef() != null) {
            return true;
        }
        if (facts.pushed() != null) {
            return facts.pushed();
        }
        boolean mayPush = row.kind() == RunKind.BUILD || row.kind() == RunKind.FIX;
        return mayPush && cause.agentMayHaveSpent() ? null : Boolean.FALSE;
    }
}
