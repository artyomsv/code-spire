package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the caller hears, and when, before this arm makes a publisher that may push (artyomsv/code-spire#679). */
@EnableKubernetesMockClient(crud = true)
class HeldPublicationStartTest {
    private static final String RUN = "TEST-run-start";
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000002");

    KubernetesClient client;

    private MockUnits units;
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void aParkedBuild() {
        units = new MockUnits(client);
        new HeldMocks(client).seedParked(RUN);
    }

    /** A caller that lets everything pass but the start itself. */
    private Finalization publish() {
        HeldStart start = new HeldStart(() -> asked.add("allowed"), () -> !asked.add("marked with " + permitOnTheAnchor()),
                () -> true, () -> asked.add("found"));
        return units.runtime().publishHeld(MockUnits.handle(RUN),
                new HeldPublish(HeldMocks.BINDING, PERMIT, TestUnits.permitted(RUN), line -> asked.add("said"), start));
    }

    private String permitOnTheAnchor() {
        return units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.PERMIT_ANNOTATION);
    }

    private Object pod() {
        return client.pods().inNamespace(HeldMocks.NAMESPACE).withName(UnitNames.publisherPod(RUN)).get();
    }

    /** After the wait for the network and the second look at a revoke. A line would be read as the end of a publisher. */
    @Test
    void aCallerThatRefusesTheStartGetsNoPublisherAndNoMark() {
        Finalization end = publish();

        assertFalse(end.salvaged(), "nothing is known of a publication that did not begin");
        assertEquals(List.of("allowed", "allowed", "marked with null"), asked);
        assertNull(permitOnTheAnchor());
        assertNull(pod());
    }

    /** An earlier call made it, so it may have pushed already, and nobody is asked for leave. */
    @Test
    void aPublisherOfAnEarlierCallIsToldAndNotAskedFor() {
        client.configMaps().inNamespace(HeldMocks.NAMESPACE).withName(UnitNames.anchor(RUN)).edit(anchor ->
                new ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitNames.PERMIT_ANNOTATION, PERMIT.toString()).endMetadata().build());

        publish();

        assertEquals(List.of("found", "said"), asked);
    }
}
