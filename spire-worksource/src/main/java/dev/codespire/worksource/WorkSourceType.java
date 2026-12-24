package dev.codespire.worksource;

public enum WorkSourceType {
    GITHUB, GITLAB, JIRA;

    /**
     * Whether a source of this type can ever answer {@link WorkSource#pollsActivities()} with true. Asked before a
     * client is built, because building one costs a forge request: a GitHub client reads its repository first, and
     * the activity poll built one for every open work item twice a minute only to hear "no" (2,400 requests an hour
     * on one account, measured 2026-12-19). A new type that polls must be named here, or it is never asked.
     */
    public boolean mayPollActivities() {
        return this == JIRA;
    }

    /**
     * Whether everyone who can read a ticket here can read a pull request of the same repository. Only then may a ticket
     * say something about a comment on the pull request. GitLab sets the readers of issues and of merge requests apart, and
     * a guest of a private project reads its issues and not its merge requests. A Jira project holds no pull request. A new
     * type is false until its permissions say otherwise, and until its {@link WorkSource#reply} can judge a comment on a pull
     * request too.
     */
    public boolean pullRequestsHaveTheReadersOfTickets() {
        return this == GITHUB;
    }

    /**
     * Whether the requests of this type's clients are counted per account. A counted account that is limited is shown
     * by itself, so a scan that waits for it needs no notice of its own; without a count nothing else says it.
     */
    public boolean countsRequests() {
        return this == GITHUB;
    }

    /** How many requests a new client of this type sends to check its scope before the first read. */
    public int requestsToOpen() {
        return this == JIRA ? 2 : 1;
    }
}
