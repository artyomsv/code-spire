package dev.codespire.worker.pipeline;

import java.util.HashMap;
import java.util.Map;

/** In-memory mirror of the store's claim semantics, shared by the worker tests. */
class InMemoryIdempotency extends CommentIdempotencyStore {

    final Map<ReviewPartStore.Key, String> parts = new HashMap<>();

    @Override
    ReviewPartStore parts() {
        return new ReviewPartStore(null, null) {
            @Override <T> T exclusive(Key key, java.util.function.Supplier<T> work) {
                synchronized (parts) {
                    return work.get();
                }
            }

            @Override String load(Key key) { return parts.get(key); }
            @Override void save(Key key, String json) { parts.put(key, json); }
        };
    }

    /** Key {@code review|commit|anchor} to the recorded ref, or null; the agent lane's claims are InMemoryAgentClaims'. */
    final Map<String, String> slots = new HashMap<>();

    @Override
    public Claim claim(String reviewId, String commit, String anchorKey) {
        String key = reviewId + "|" + commit + "|" + anchorKey;
        if (slots.containsKey(key) && slots.get(key) != null) {
            return new Claim.AlreadyPosted(slots.get(key));
        }
        slots.put(key, null);
        return new Claim.Post();
    }

    @Override
    public void markPosted(String reviewId, String commit, String anchorKey, String postedRef) {
        slots.put(reviewId + "|" + commit + "|" + anchorKey, postedRef);
    }

    @Override
    public Map<String, String> postedFor(String reviewId, String commit) {
        Map<String, String> posted = new HashMap<>();
        slots.forEach((k, v) -> {
            if (v != null && k.startsWith(reviewId + "|" + commit + "|")) {
                posted.put(k.substring((reviewId + "|" + commit + "|").length()), v);
            }
        });
        return posted;
    }

    @Override
    public String payload(String reviewId, String commit, String anchorKey) {
        return slots.get(reviewId + "|" + commit + "|" + anchorKey);
    }
}
