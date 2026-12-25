package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fix runs at the build setup's level and is paid as it says, a seat included (artyomsv/code-spire#625). A plain unit test. */
class FixRunDispatcherPaymentTest extends FixRunDispatcherFixture {

    @Test
    void aFixRunsAtTheBuildSetupsThinkingLevel() {
        setup = FixSetupFixtures.build("codex", "high", PayWith.API_KEY);
        dispatch();
        assertEquals("high", launched.getFirst().reasoningEffort());

        resetToTheHappyPath();
        dispatch();
        assertNull(launched.getFirst().reasoningEffort(), "no level is the model's own default");
    }

    @Test
    void anApiKeyPaysAsAKey() {
        dispatch();

        assertFalse(launched.getFirst().harnessSignIn());
        assertNotEquals(PayWith.SUBSCRIPTION, rows.getFirst().paidBy());
        assertEquals(List.of("TEST-harness-key-do-not-print"), handedOver);
        assertEquals(List.of("cap"), capsAsked);
    }

    /** The command and the row both name the seat: the worker writes a sign-in file, and the charge costs nothing. */
    @Test
    void aSeatPaysForAFixAsForABuild() {
        setup = FixSetupFixtures.build("codex", null, PayWith.SUBSCRIPTION);
        seat = Optional.of(signedInSeat());

        assertInstanceOf(FixRunDispatcher.Dispatched.class, dispatch());

        RunCommand.ExecuteRun command = launched.getFirst();
        assertTrue(command.harnessSignIn());
        assertTrue(command.pushesToAnExistingBranch(), "and it is still a fix");
        assertEquals(CREDENTIAL_ID.toString(), command.payer().credentialId());
        assertEquals(PayWith.SUBSCRIPTION, rows.getFirst().paidBy());
        assertEquals(COMMENT, rows.getFirst().commentId(), "the claim survives the payment");
        assertEquals(CREDENTIAL_ID, rows.getFirst().harnessCredentialId());
        assertEquals(List.of("seat", "row", "launch"), order, "no API key is picked");
    }

    @Test
    void theAgentGetsNoRefreshToken() {
        setup = FixSetupFixtures.build("codex", null, PayWith.SUBSCRIPTION);
        seat = Optional.of(signedInSeat());

        dispatch();

        assertTrue(handedOver.getFirst().contains("TEST-access"), handedOver.toString());
        assertFalse(handedOver.getFirst().contains("TEST-refresh"), handedOver.toString());
    }

    /** The caps count money, and a seat costs none (operator decision 2026-12-02). */
    @Test
    void theCapsDoNotBindASeat() {
        cap = SpendGate.Decision.of(CapRefusal.callCapReached(10, 10));
        setup = FixSetupFixtures.build("codex", null, PayWith.SUBSCRIPTION);
        seat = Optional.of(signedInSeat());

        assertInstanceOf(FixRunDispatcher.Dispatched.class, dispatch());
        assertTrue(capsAsked.isEmpty());
    }

    @Test
    void restingSeatsRefuseWithTheTimeAndNoKeyPays() {
        setup = FixSetupFixtures.build("codex", null, PayWith.SUBSCRIPTION);

        FixRunDispatcher.Refused refused = assertInstanceOf(FixRunDispatcher.Refused.class, dispatch());

        assertTrue(refused.why().contains(SeatSentences.utc(SEAT_BACK)), refused.why());
        assertTrue(keyKindsAsked.isEmpty(), "an API key is never used in place of a seat");
        assertTrue(launched.isEmpty());
    }
}
