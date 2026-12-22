package dev.codespire.contract.work;

import java.util.Objects;

/**
 * Which pool member pays for a run: its id and the version of its secret, neither of which is a secret. The command
 * carries it and the worker returns it when the run starts, because a dispatch can be sent twice with two members, and
 * only the worker knows which command it ran.
 *
 * @param secretVersion which secret of the member the command carries; null when it is not known
 */
public record HarnessPayer(String credentialId, Integer secretVersion) {

    public HarnessPayer {
        Objects.requireNonNull(credentialId, "credentialId");
    }
}
