package dev.codespire.contract.command;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.contract.work.WorkRunBinding;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tools of each check on the message that asks a run worker for a verify. */
class CheckToolsMessageTest {

    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule()).build();

    private static final CheckImage JDK = new CheckImage("registry.invalid/test/base@sha256:" + "0".repeat(64),
            List.of(new ToolBlock("jdk21", "registry.invalid/test/jdk21@sha256:" + "1".repeat(64),
                    List.of("/opt/spire/tools/jdk/21/bin"), Map.of())));

    private static final SealedImageRegistry REGISTRY = new SealedImageRegistry(UUID.randomUUID(), 2, "TEST-ciphertext");

    private static RunCommand.VerifyWork plain() {
        return new RunCommand.VerifyWork("TEST-run", new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)),
                UUID.randomUUID(), "b".repeat(40), List.of("TEST-build", "TEST-lint"), 60);
    }

    @Test
    void theFormFromBeforeTheToolsIsACheckWithoutTools() {
        RunCommand.VerifyWork check = plain();
        SealedBuildStore store = new SealedBuildStore(UUID.randomUUID(), 1, "TEST-store");

        assertEquals(new RunCommand.VerifyWork(check.runId(), check.work(), check.attemptId(), check.head(), check.commands(), 60,
                        store, Instant.EPOCH, List.of(), null, null),
                new RunCommand.VerifyWork(check.runId(), check.work(), check.attemptId(), check.head(), check.commands(), 60,
                        store, Instant.EPOCH));
    }

    @Test
    void theToolsAndTheRegistryStayThroughEveryRebuild() throws Exception {
        SealedBuildStore store = new SealedBuildStore(UUID.randomUUID(), 1, "TEST-store");
        RunCommand.VerifyWork check = plain().withImages(List.of(JDK, CheckImage.AGENT)).withRegistry(REGISTRY)
                .withStore(store).endingAt(Instant.EPOCH);

        assertEquals(List.of(JDK, CheckImage.AGENT), check.images());
        assertEquals(REGISTRY, check.registry());
        assertEquals(check, check.withImages(check.images()).withRegistry(REGISTRY), "nothing else goes");
        assertEquals(check, JSON.readValue(JSON.writeValueAsString((RunCommand) check), RunCommand.class));
        assertNull(check.withRegistry(null).registry());
        assertTrue(check.withRegistry(null).hasTools(), "the registry does not take the images with it");

        RunCommand.VerifyWork sent = check.forImageMakers();
        assertEquals(sent, sent.withImages(sent.images()).withRegistry(REGISTRY).withStore(store).endingAt(Instant.EPOCH));
        assertEquals(sent, JSON.readValue(JSON.writeValueAsString((RunCommand) sent), RunCommand.class));
        assertEquals(60, sent.forImageMakers().limitSeconds(), "the real limit is not lost when it is done twice");
    }

    /** An older worker reads only the one number, and refuses what is over its maximum. */
    @Test
    void aCheckWithToolsIsSentWithALimitThatNoOlderWorkerAllows() throws Exception {
        RunCommand.VerifyWork sent = plain().withImages(List.of(JDK, CheckImage.AGENT)).forImageMakers();

        ObjectNode wire = JSON.valueToTree((RunCommand) sent);
        assertEquals(Long.MAX_VALUE, wire.path("timeoutSeconds").asLong());
        assertEquals(60, wire.path("toolsTimeoutSeconds").asLong());
        assertEquals(60, sent.limitSeconds());
        assertFalse(sent.hasNoLimit());

        wire.remove(List.of("images", "registry", "toolsTimeoutSeconds"));
        RunCommand.VerifyWork asAnOlderOneStoresIt = (RunCommand.VerifyWork) JSON.treeToValue(wire, RunCommand.class);
        assertTrue(asAnOlderOneStoresIt.hasNoLimit(), "it looks like a check without tools, and must not run as one");
    }

    @Test
    void aCheckWithoutToolsIsWrittenAsBefore() {
        RunCommand.VerifyWork plain = plain().withImages(List.of(CheckImage.AGENT, CheckImage.AGENT)).forImageMakers();

        List<String> names = new ArrayList<>();
        ObjectNode wire = JSON.valueToTree((RunCommand) plain);
        wire.fieldNames().forEachRemaining(names::add);
        assertEquals(List.of("type", "runId", "work", "attemptId", "head", "commands", "timeoutSeconds", "store", "expiresAt"), names);
        assertEquals(60, wire.path("timeoutSeconds").asLong());
        assertEquals(60, plain.limitSeconds());
    }

    @Test
    void aLimitOfNothingIsRefused() {
        ObjectNode wire = JSON.valueToTree((RunCommand) plain().withImages(List.of(JDK, JDK)).forImageMakers());
        wire.put("toolsTimeoutSeconds", 0);

        assertThrows(JsonProcessingException.class, () -> JSON.treeToValue(wire, RunCommand.class));
    }

    /** What an orchestrator from before this change sent, and a row that a worker stored then. */
    @Test
    void anOlderMessageHasNoTools() throws Exception {
        ObjectNode older = JSON.valueToTree((RunCommand) plain());
        older.remove(List.of("images", "registry"));

        RunCommand.VerifyWork read = (RunCommand.VerifyWork) JSON.treeToValue(older, RunCommand.class);

        assertFalse(read.hasTools());
        assertEquals(List.of(), read.images());
        assertNull(read.registry());
    }

    @Test
    void onlyAgentImagesIsTheSameAsNoTools() {
        RunCommand.VerifyWork plain = plain();

        assertEquals(plain, plain.withImages(List.of(CheckImage.AGENT, CheckImage.AGENT)));
    }

    /** With one image too few, a check would run in an image that nobody approved for it. */
    @Test
    void eachCheckHasOneImage() {
        RunCommand.VerifyWork plain = plain();

        assertThrows(IllegalArgumentException.class, () -> plain.withImages(List.of(JDK)));
    }

    @Test
    void theTextFormHoldsNoLogin() {
        assertFalse(plain().withRegistry(REGISTRY).toString().contains("TEST-ciphertext"));
    }
}
