package dev.codespire.runtime.k8s;

/** A pod of a unit has no node, and the unit may still be moved. {@link PairStart} catches it: it never leaves a create. */
final class NodeFullException extends RuntimeException {

    private final String pod;

    /** @param message what the scheduler says about the pod */
    NodeFullException(String pod, String message) {
        super(message);
        this.pod = pod;
    }

    String pod() {
        return pod;
    }
}
