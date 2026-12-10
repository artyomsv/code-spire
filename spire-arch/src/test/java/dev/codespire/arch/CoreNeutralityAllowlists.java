package dev.codespire.arch;

import java.util.Map;

/**
 * Entries of {@link CoreIsProviderNeutralTest}'s allowlist grouped by the work that added them, each with the reason
 * the file is not a leak. Kept here so the test class itself stays within its size.
 */
final class CoreNeutralityAllowlists {

    private CoreNeutralityAllowlists() {
    }

    /** Seat limits, Task 6: the one core file that reads a vendor's reported limit numbers. */
    static void addSeatLimits(Map<String, String> allowed) {
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/SeatLimitReset.java",
                "Turns the numbers a vendor reported on a model answer into the instant a limited seat may be used "
                        + "again. The names it reads are the vendor's own wire names, which the model proxy records "
                        + "verbatim; it is pure, makes no decision on which harness ran, and a name that is absent is "
                        + "no source, so another vendor's numbers are simply ignored and the pool's default rest applies.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/SeatSentences.java",
                "The one vocabulary for seat-limit sentences. Its harnessName maps a harness id to the name a person "
                        + "calls it, so a refused run, a review note and an attention row name the seat's product. It "
                        + "decides nothing: an id it does not list is printed as it is, and no behaviour depends on the name.");
    }

    /** The dashboard's author ranking. */
    static void addDashboard(Map<String, String> allowed) {
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/dashboard/DashboardAuthorQueries.java",
                "Leaves GitLab out of the author ranking: its merge request events carry the person who acted, not the "
                        + "request's author, so ranking it would credit one person's push with another's request "
                        + "(docs/UNVERIFIED.md, 'The dashboard'). It reads only; remove the entry when the GitLab "
                        + "adapter sends the merge request's author as its own field.");
    }

    /** Harness reviews, step 8: the one file that maps a provider type to its pull ref. */
    static void addPullRefs(Map<String, String> allowed) {
        allowed.put("spire-contract/src/main/java/dev/codespire/contract/review/PullRefs.java",
                "Maps a provider type to the ref its pull request head is read from. Those two refs are forge "
                        + "facts (the base repository's own pull ref), not a decision core code makes. forType switches "
                        + "on the SCM type to pick one of the two fixed shapes (or none, for Bitbucket) and does nothing "
                        + "else with the provider; the command that carries a ref validates it against those shapes and "
                        + "its own pull request's number, and never looks at a provider.");
    }
}
