package dev.codespire.runworker;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;

/** The default: nothing sets the number, and two factory runs are never in hand at once. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(BuildSlotsCase.OneSlot.class)
class OneBuildSlotTest extends BuildSlotRules {

    @Override
    int slots() {
        return 1;
    }
}
