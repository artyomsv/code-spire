package dev.codespire.harness;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Drives one agent harness. Two contract rules that are not obvious:
 *
 * <ul>
 *   <li>{@link #usage} answers {@link UsageReport#unknown()} when the harness did not say. It is
 *       NOT Optional: two ways to spell one fact gives a caller an {@code orElse(0L)} door that
 *       reads as careful code and fabricates the very zero ADR-023 exists to prevent.</li>
 *   <li>{@link #command} returns argv, never a shell string — a prompt is untrusted text.</li>
 * </ul>
 */
public interface HarnessAdapter {

    HarnessType type();

    HarnessCapabilities capabilities();

    /**
     * How this arm receives the prompt. The worker must honour it: a {@link PromptDelivery#STDIN}
     * arm whose stdin nobody writes runs, produces nothing and exits cleanly.
     */
    PromptDelivery promptDelivery();

    List<String> command(HarnessInvocation invocation);

    Map<String, String> environment(HarnessInvocation invocation);

    /** @return one normalized event, or empty when the line carries nothing the domain models. */
    Optional<RunEvent> parse(String line);

    /**
     * Every normalized event one line carries, in order. An arm whose line can carry several (one message with a
     * text, a thinking and a tool block; a result with its usage and its outcome) overrides this; for every other arm
     * it is {@link #parse}'s one event or none. The worker folds each event in turn.
     */
    default List<RunEvent> parseAll(String line) {
        return parse(line).stream().toList();
    }

    /**
     * The harness's final answer text, when this one stdout line carries it: what the agent said last, as opposed to
     * what it wrote to the answer file. The worker keeps the last one; only a reply run with no answer file falls back
     * to it. Empty for an arm whose stream has no such line, and for every line that is not it.
     */
    default Optional<String> finalMessage(String line) {
        return Optional.empty();
    }

    TerminalOutcome classify(int exitCode, RunEventSummary seen);

    /** SHA-256 of the final model error from the independent proxy, or empty when unconfirmed. */
    default TerminalOutcome classifyReview(int exitCode, RunEventSummary seen, String vendorErrorDigest) {
        return classify(exitCode, seen);
    }

    /**
     * @return what the run consumed. Never null; {@link UsageReport#unknown()} when the harness
     *         reported nothing this adapter recognises — never a zeroed report.
     */
    UsageReport usage(RunEventSummary seen);

    /**
     * What the harness said of its failure, whatever the exit was: a run that was stopped, or that exited 0 with no answer
     * after the vendor refused it, has no {@link #classify} failure to carry it.
     */
    default ReportedFailure reported(RunEventSummary seen) {
        return seen.reported().orElse(ReportedFailure.NONE);
    }

    /**
     * The bare host names this arm's agent needs to reach for this invocation, and no others: in enforce mode the
     * run's egress proxy refuses every host not named here.
     *
     * <p>The vendor's knowledge, like {@link #command}: which endpoint a payment kind talks to is this arm's to say,
     * never the reviewed repository's or the ticket's. Empty declares nothing, which in enforce mode refuses
     * everything; that is the safe direction for an arm that has not measured its hosts.
     */
    default Set<String> egressHosts(HarnessInvocation invocation) {
        return Set.of();
    }

    /**
     * The route a model proxy takes for this invocation, when {@link HarnessInvocation#credentialProxied()} says the
     * unit has one. Empty means this arm does not run behind a model proxy, and the worker then hands it the real
     * credential as before.
     *
     * <p>An arm that answers a route must build its {@link #command} and {@link #environment} without the real secret:
     * in a proxied unit the worker hands it placeholders under the same keys.
     */
    default Optional<CredentialRoute> credentialRoute(HarnessInvocation invocation) {
        return Optional.empty();
    }

    /**
     * How an OPERATOR signs this arm in, for a run paid by a subscription rather than a key
     * (M3.5 part F).
     *
     * <p>Here rather than in the worker for the reason {@link #command} is here: which binary to run
     * and where it writes are this vendor's knowledge, and a worker that held them would be a core
     * module naming one arm — which the provider-neutrality guard fails the build over, correctly.
     *
     * <p>Empty for an arm that has no such flow, and then this deployment refuses a subscription
     * sign-in for it rather than starting a container that cannot do anything.
     */
    default Optional<SignInFlow> signIn() {
        return Optional.empty();
    }

    /**
     * @param command argv for a trusted unit, never a shell string
     * @param resultPath where the arm writes the finished sign-in, read out of the stopped container
     *     rather than from its output — a credential on stdout is a credential in the daemon's log
     * @param verificationHost the ONE host this arm's device page lives on, lower case and bare — no
     *     scheme, no port, no path.
     *     <p>Load-bearing, and the reason it exists: the sign-in is read out of prose the vendor prints
     *     for a person, and an operator is then told to go to whatever came back and type their account
     *     credentials there. Without a host to check against, a parser can only ask whether something
     *     LOOKS like a link — and {@code https://auth.openai.com@attacker.example/device} looks like one
     *     while actually addressing {@code attacker.example}. Only the arm knows the right answer, so
     *     only the arm can state it.
     */
    record SignInFlow(List<String> command, String resultPath, String verificationHost) {
        public SignInFlow {
            command = List.copyOf(command);
            if (command.isEmpty()) throw new IllegalArgumentException("a sign-in flow needs a command");
            if (resultPath == null || !resultPath.startsWith("/")) {
                throw new IllegalArgumentException("the result path must be absolute inside the unit");
            }
            if (verificationHost == null || verificationHost.isBlank()
                    || verificationHost.contains("/") || verificationHost.contains(":")) {
                throw new IllegalArgumentException("the verification host is a bare host name, was: " + verificationHost);
            }
            verificationHost = verificationHost.toLowerCase(java.util.Locale.ROOT);
        }
    }
}
