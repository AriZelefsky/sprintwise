package com.sprintwise.raptor;

import java.util.Collections;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.TreeMap;

/**
 * One immutable marked-stop round.
 *
 * <p>{@link #improvedLabels()} holds labels created with exactly {@link #number()}
 * boarded trips that strictly improved the best vehicle arrival from all earlier
 * rounds (round zero: the access labels). {@link #improvedTransferLabels()} holds
 * the strictly improving transfer walks taken after those rides. Both are
 * improvement deltas, not copies of every best label.</p>
 */
public final class RaptorRound {

    private final int number;
    private final NavigableMap<Integer, RaptorLabel> improvedLabels;
    private final NavigableMap<Integer, RaptorLabel> improvedTransferLabels;
    private final int patternScanCount;

    RaptorRound(
        int number,
        NavigableMap<Integer, RaptorLabel> improvedLabels,
        int patternScanCount
    ) {
        this(number, improvedLabels, new TreeMap<>(), patternScanCount);
    }

    RaptorRound(
        int number,
        NavigableMap<Integer, RaptorLabel> improvedLabels,
        NavigableMap<Integer, RaptorLabel> improvedTransferLabels,
        int patternScanCount
    ) {
        if (number < 0) {
            throw new IllegalArgumentException("RAPTOR round number must not be negative");
        }
        if (patternScanCount < 0 || (number == 0 && patternScanCount != 0)) {
            throw new IllegalArgumentException("Invalid RAPTOR pattern scan count");
        }
        if (number == 0 && !improvedTransferLabels.isEmpty()) {
            throw new IllegalArgumentException("Round zero cannot contain transfer walks");
        }
        this.number = number;
        validate(improvedLabels, number, number == 0 ? RaptorLabel.Kind.ACCESS : RaptorLabel.Kind.RIDE);
        validate(improvedTransferLabels, number, RaptorLabel.Kind.TRANSFER);
        this.improvedLabels = Collections.unmodifiableNavigableMap(new TreeMap<>(improvedLabels));
        this.improvedTransferLabels = Collections.unmodifiableNavigableMap(
            new TreeMap<>(improvedTransferLabels)
        );
        this.patternScanCount = patternScanCount;
    }

    private static void validate(
        Map<Integer, RaptorLabel> labels,
        int number,
        RaptorLabel.Kind kind
    ) {
        labels.forEach((stopIndex, label) -> {
            if (stopIndex != label.stopIndex()) {
                throw new IllegalArgumentException("Round label key must equal its stop index");
            }
            if (label.round() != number) {
                throw new IllegalArgumentException("Round contains a label from another round");
            }
            if (label.kind() != kind) {
                throw new IllegalArgumentException("Round contains a " + label.kind() + " label where "
                    + kind + " was expected");
            }
        });
    }

    public int number() {
        return number;
    }

    public NavigableMap<Integer, RaptorLabel> improvedLabels() {
        return improvedLabels;
    }

    public NavigableMap<Integer, RaptorLabel> improvedTransferLabels() {
        return improvedTransferLabels;
    }

    public NavigableSet<Integer> markedStopIndexes() {
        return improvedLabels.navigableKeySet();
    }

    public int patternScanCount() {
        return patternScanCount;
    }

    public boolean hasImprovements() {
        return !improvedLabels.isEmpty() || !improvedTransferLabels.isEmpty();
    }
}
