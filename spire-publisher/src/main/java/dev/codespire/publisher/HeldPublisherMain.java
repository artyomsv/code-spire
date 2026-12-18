package dev.codespire.publisher;

import java.util.List;

/** Distinct executable: an older publisher image must fail to start, never fall back to pushing. */
public final class HeldPublisherMain {
    private HeldPublisherMain() {}

    /**
     * With no argument it gates beside the agent and waits for DONE (Docker). With {@code --agent-ended} it gates a
     * handoff whose agent is gone, once (Kubernetes). Neither pushes.
     */
    public static void main(String[] args) throws Exception {
        List<String> arguments = List.of(args);
        if (arguments.isEmpty()) {
            PublisherMain.run(PublicationPolicy.Mode.HELD);
        } else if (arguments.equals(List.of(PublisherMain.AGENT_ENDED))) {
            PublisherMain.runHeldAfterTheAgent();
        } else {
            new OutcomeWriter().failed("PUBLISHER_MISCONFIGURED", "The only argument is " + PublisherMain.AGENT_ENDED);
            System.exit(2);
        }
    }
}
