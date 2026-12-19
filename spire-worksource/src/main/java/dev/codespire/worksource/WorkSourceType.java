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
}
