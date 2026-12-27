package dev.codespire.runworker;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;

/** Two factory runs are in hand at once, and never three. */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(BuildSlotsCase.TwoSlots.class)
class TwoBuildSlotsTest extends BuildSlotRules {

    @Override
    int slots() {
        return 2;
    }
}
