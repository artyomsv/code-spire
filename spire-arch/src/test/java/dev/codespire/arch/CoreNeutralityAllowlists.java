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
    /** The orchestrator's two provider files: the adapters it builds, and the facts about each type. */
    static void addProviders(Map<String, String> allowed) {
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ProviderClients.java",
                "Composition root: maps a provider type to its adapter. Choosing an adapter IS its job.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ProviderTypes.java",
                "Facts about each provider type that need no client: a forge's API host alias, the account kinds a "
                        + "context source may use, the forges whose review header names the actor, and the form of a "
                        + "comment's web address on each forge that has one. Split from "
                        + "ProviderClients to keep it within its size; callers read the facts and name no provider.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ReviewThreadClients.java",
                "Composition root for one adapter: maps a provider type to the client that answers and resolves review "
                        + "threads, or to none. Split from ProviderClients to keep that file from growing past its size.");
    }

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
