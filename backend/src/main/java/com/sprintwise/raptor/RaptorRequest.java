package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.walking.WalkTime;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One time-only RAPTOR search from a set of access stops to a set of egress stops.
 *
 * <p>The optional stop IDs only label exact-stop requests; the search itself uses
 * the access and egress lists. The walking speed converts transfer meters and
 * same-stop reboarding meters into seconds.</p>
 */
public record RaptorRequest(
    Instant departureInstant,
    int maxRounds,
    List<RaptorAccess> accesses,
    List<RaptorEgress> egresses,
    double walkSpeedMetersPerSecond,
    FeedScopedId originStopId,
    FeedScopedId destinationStopId
) {

    /** The default used when a caller does not state a walking speed. */
    public static final double DEFAULT_WALK_SPEED = 1.33;

    public RaptorRequest {
        Objects.requireNonNull(departureInstant, "departureInstant");
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds must be positive");
        }
        accesses = accesses.stream()
            .sorted(Comparator.comparingInt(RaptorAccess::stopIndex)
                .thenComparingInt(RaptorAccess::durationSeconds))
            .toList();
        egresses = egresses.stream()
            .sorted(Comparator.comparingInt(RaptorEgress::stopIndex)
                .thenComparingInt(RaptorEgress::durationSeconds))
            .toList();
        WalkTime.requireSpeed(walkSpeedMetersPerSecond);
    }

    public static RaptorRequest exactStops(
        FeedScopedId originStopId,
        int originStopIndex,
        FeedScopedId destinationStopId,
        int destinationStopIndex,
        Instant departureInstant,
        int maxRounds,
        double walkSpeedMetersPerSecond
    ) {
        return new RaptorRequest(
            departureInstant,
            maxRounds,
            List.of(RaptorAccess.atStop(originStopIndex)),
            List.of(RaptorEgress.atStop(destinationStopIndex)),
            walkSpeedMetersPerSecond,
            Objects.requireNonNull(originStopId, "originStopId"),
            Objects.requireNonNull(destinationStopId, "destinationStopId")
        );
    }

    public Optional<FeedScopedId> origin() {
        return Optional.ofNullable(originStopId);
    }

    public Optional<FeedScopedId> destination() {
        return Optional.ofNullable(destinationStopId);
    }

    public int walkSeconds(double meters) {
        return WalkTime.seconds(meters, walkSpeedMetersPerSecond);
    }

    public int walkSeconds(com.sprintwise.walking.Footpath path) {
        return WalkTime.seconds(path, walkSpeedMetersPerSecond);
    }
}
