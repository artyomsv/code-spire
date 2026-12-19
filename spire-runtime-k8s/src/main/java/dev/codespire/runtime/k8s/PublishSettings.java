package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Quantity;
import java.math.BigDecimal;
import java.time.Duration;

/**
 * How a pushing unit keeps its work and publishes it: the claim its handoff is written to, and how long the publisher pod
 * may work.
 *
 * @param diskSize     the claim's size, as Kubernetes writes it
 * @param storageClass the claim's class, or empty for the cluster's default class
 * @param timeout      how long the publisher may clone, check and push, after its pod started
 */
public record PublishSettings(String diskSize, String storageClass, Duration timeout) {

    public static final PublishSettings DEFAULTS = new PublishSettings("2Gi", "", Duration.ofSeconds(600));

    public PublishSettings {
        storageClass = storageClass == null ? "" : storageClass.strip();
        if (diskSize == null || !isPositive(diskSize)) {
            throw new IllegalArgumentException("the run disk's size is " + diskSize
                    + "; give a positive Kubernetes quantity, such as 2Gi");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("the publish timeout is " + timeout + "; it must be positive");
        }
    }

    private static boolean isPositive(String quantity) {
        try {
            return Quantity.getAmountInBytes(new Quantity(quantity.strip())).compareTo(BigDecimal.ZERO) > 0;
        } catch (IllegalArgumentException notAQuantity) {
            return false;
        }
    }
}
