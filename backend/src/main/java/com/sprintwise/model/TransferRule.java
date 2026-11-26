package com.sprintwise.model;

import java.util.Objects;
import java.util.Optional;

/**
 * One {@code transfers.txt} row. Stop IDs may name a boardable platform or a
 * parent station; trip IDs are present only for trip-to-trip rules.
 */
public record TransferRule(
    FeedScopedId fromStopId,
    FeedScopedId toStopId,
    FeedScopedId fromTripId,
    FeedScopedId toTripId,
    TransferType type,
    Integer minTransferSeconds
) {

    public TransferRule {
        Objects.requireNonNull(fromStopId, "fromStopId");
        Objects.requireNonNull(toStopId, "toStopId");
        Objects.requireNonNull(type, "type");
        if ((fromTripId == null) != (toTripId == null)) {
            throw new IllegalArgumentException(
                "Trip-specific transfer rules require both from_trip_id and to_trip_id"
            );
        }
        if (minTransferSeconds != null && minTransferSeconds < 0) {
            throw new IllegalArgumentException("min_transfer_time must not be negative");
        }
    }

    /** Stop-to-stop rule with no trip qualifier. */
    public static TransferRule stops(
        FeedScopedId fromStopId,
        FeedScopedId toStopId,
        TransferType type,
        Integer minTransferSeconds
    ) {
        return new TransferRule(fromStopId, toStopId, null, null, type, minTransferSeconds);
    }

    public boolean isTripSpecific() {
        return fromTripId != null;
    }

    public Optional<Integer> minTransferTime() {
        return Optional.ofNullable(minTransferSeconds);
    }
}
