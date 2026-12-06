package dev.codespire.orchestrator.settings;

/** The real {@link ReviewMaxAgents} over a given repository, for tests outside this package. */
public final class ReviewMaxAgentsFixture {

    private ReviewMaxAgentsFixture() {
    }

    public static ReviewMaxAgents over(AppSettingRepository settings) {
        ReviewMaxAgents maxAgents = new ReviewMaxAgents();
        maxAgents.settings = settings;
        return maxAgents;
    }

    /** A cap that is always {@code value}, with no repository behind it. */
    public static ReviewMaxAgents fixed(int value) {
        return new ReviewMaxAgents() {
            @Override
            public int current() {
                return value;
            }
        };
    }
}
