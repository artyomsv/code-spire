package dev.codespire.http.usage;

/** Receives every observed forge API call. An implementation must be safe to call from any thread. */
@FunctionalInterface
public interface ForgeApiObserver {

    ForgeApiObserver NONE = call -> { };

    void observed(ForgeApiCall call);
}
