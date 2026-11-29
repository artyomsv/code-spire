package dev.codespire.agentimage;

/**
 * The non-root clause: root is uid 0, however the image spells it, and the uid must be a number.
 *
 * <p>Decided on the UID FIELD alone. An earlier version tested the whole string against
 * {@code "root"}, {@code "0"} and a {@code "0:"} prefix — so {@code USER root:root}, a
 * documented and common Dockerfile form, matched none of them and an image running as uid 0 was
 * reported as conforming. That is the one clause whose whole purpose is that this container runs
 * untrusted model output at full shell access.
 */
final class NonRootClause {

    private NonRootClause() {
    }

    static ConformanceReport.Verification of(String user) {
        String uid = user == null ? "" : user.split(":", 2)[0].trim();
        if (uid.isEmpty() || uid.equals("root") || uid.equals("0")) {
            return ConformanceReport.Verification.failed(Clauses.NON_ROOT,
                    "runs as root (USER=" + (user == null || user.isBlank()
                            ? "<unset>" : AgentImageVerifier.bounded(user))
                            + "); this container runs untrusted model output at full shell access");
        }
        if (!uid.chars().allMatch(Character::isDigit)) {
            // Kubernetes runAsNonRoot checks the image's uid and cannot check a name, so it refuses the container.
            return ConformanceReport.Verification.failed(Clauses.NON_ROOT, "USER=" + AgentImageVerifier.bounded(user)
                    + " names a user; USER must be numeric (uid), e.g. 1001");
        }
        return ConformanceReport.Verification.passed(Clauses.NON_ROOT, "USER=" + AgentImageVerifier.bounded(user));
    }
}
