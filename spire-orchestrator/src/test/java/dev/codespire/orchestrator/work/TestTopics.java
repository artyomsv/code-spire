package dev.codespire.orchestrator.work;

/** The topic of the build lane without a broker. Each is an anonymous class: a named one would be a second bean. */
final class TestTopics {

    private TestTopics() {
    }

    static WorkTopic of(int partitions) {
        return of(new KnownPartitions(partitions));
    }

    static WorkTopic of(KnownPartitions known) {
        return asked(() -> { }, known);
    }

    /** Runs {@code atTheQuestion} each time that somebody asks. */
    static WorkTopic asked(Runnable atTheQuestion, KnownPartitions known) {
        return new WorkTopic() {
            @Override
            KnownPartitions partitions() {
                atTheQuestion.run();
                return known;
            }
        };
    }
}
