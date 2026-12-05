package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link VerifyPendingStore} in memory, for saga tests (review quality 7c): the same one-winner rule, since release and
 * claim each remove the entry. Every method is overridden, so no saga test opens a database (CLAUDE.md, saga fakes).
 */
class InMemoryVerifyPending extends VerifyPendingStore {

    private record Held(int run, ReviewGenerated generated, Instant deadline) {
    }

    private final Map<String, Held> held = new LinkedHashMap<>();

    private static String key(String reviewId, String commit, int run) {
        return reviewId + "|" + commit + "|" + run;
    }

    @Override
    public void hold(ReviewGenerated generated, int run, Instant deadline) {
        held.putIfAbsent(key(generated.reviewId(), generated.commit(), run), new Held(run, generated, deadline));
    }

    @Override
    public boolean release(String reviewId, String commit, int run) {
        return held.remove(key(reviewId, commit, run)) != null;
    }

    @Override
    public List<Expired> claimExpired(Instant now) {
        List<Expired> claimed = new ArrayList<>();
        for (Iterator<Held> it = held.values().iterator(); it.hasNext(); ) {
            Held h = it.next();
            if (!h.deadline().isAfter(now)) {
                claimed.add(new Expired(h.run(), h.generated()));
                it.remove();
            }
        }
        return claimed;
    }

    int size() {
        return held.size();
    }
}
