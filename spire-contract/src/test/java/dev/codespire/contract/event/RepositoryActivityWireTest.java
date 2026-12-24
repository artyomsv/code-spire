package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.scm.RepoRef;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RepositoryActivityWireTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RepoRef repo = new RepoRef("TEST-team", "TEST-project");
    private final RepositoryActivity original = new RepositoryActivity(
            repo, "comment", "11", "refs/heads/work", "abc", 7, "12", "13", true);
    private final ActivityAttribution details = new ActivityAttribution(true, "TEST-app", "left an inline comment");

    @Test void eitherRebuildOrderPreservesEveryComponentThroughDelivery() throws Exception {
        RepositoryActivity expected = new RepositoryActivity(
                repo, "comment", "11", "refs/heads/work", "abc", 7, "12", "13", true, "14", details);
        assertEquals(expected, original.withAttribution(details).withMergedBy("14"));
        assertEquals(expected, original.withMergedBy("14").withAttribution(details));
        RepositoryDelivery delivery = delivery(expected);
        assertEquals(delivery, mapper.readValue(mapper.writeValueAsBytes(delivery), RepositoryDelivery.class));
    }

    @Test void olderConstructorsAndDeliveriesSupplyNoBotEvidence() throws Exception {
        assertNull(original.attribution());
        RepositoryActivity merged = new RepositoryActivity(
                repo, "merged", "11", "refs/heads/work", "abc", 7, null, null, false, "14");
        assertNull(merged.attribution());
        ObjectNode old = mapper.valueToTree(delivery(merged.withAttribution(details)));
        ((ObjectNode) old.get("event")).remove("attribution");
        assertEquals(merged, mapper.treeToValue(old, RepositoryDelivery.class).event());
    }

    private RepositoryDelivery delivery(RepositoryActivity event) {
        return new RepositoryDelivery(UUID.randomUUID(), UUID.randomUUID(), 1, "TEST-forge",
                "https://forge.example.test", RepositoryEventKind.FACTORY, "TEST-delivery", event);
    }
}
