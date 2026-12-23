package dev.codespire.publisher;

/** Runs only the publisher over the retained handoff, under trusted process environment authority. */
public final class PermittedPublisherMain {
    private PermittedPublisherMain() {}

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        if (!env.containsKey("SPIRE_OBSERVE_HEAD")) {
            PublisherMain.run(PublicationPolicy.Mode.PERMITTED);
            return;
        }
        OutcomeWriter outcome = new OutcomeWriter();
        try {
            CorporateTransport.apply(env);
            observe(PublisherConfig.fromEnv(env), new Heads(Env.required(env, "SPIRE_OBSERVE_HEAD"),
                    Env.required(env, "SPIRE_EXPECTED_REMOTE_HEAD")), outcome);
        } catch (RuntimeException | org.eclipse.jgit.api.errors.GitAPIException unreadable) {
            outcome.failed("TRANSPORT_UNRESOLVED", "The destination could not be read");
        }
    }

    record Heads(String intended, String expected) {}

    static void observe(PublisherConfig config, Heads heads, OutcomeWriter outcome)
            throws org.eclipse.jgit.api.errors.GitAPIException {
        var head = dev.codespire.workspace.PublishRepo.advertisedHead(config.remoteUri(), config.branch(), config.credential());
        if (head.filter(heads.intended()::equals).isPresent()) {
            outcome.pushed("refs/heads/" + config.branch(), java.util.List.of());
        } else if (head.filter(heads.expected()::equals).isPresent()) {
            outcome.failed("REMOTE_HEAD_UNCHANGED", "The original head is still present");
        } else {
            outcome.failed("REMOTE_HEAD_MOVED", "The destination changed or disappeared");
        }
    }
}
