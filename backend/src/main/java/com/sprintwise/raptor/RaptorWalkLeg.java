package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.walking.Footpath;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One walk. Access walks start at the origin (no stop ID) and are shown leaving as
 * late as possible for the first boarded trip; egress walks end at the destination
 * (no stop ID); transfer walks connect two different stops; a direct walk replaces
 * transit entirely.
 */
public record RaptorWalkLeg(
    Kind kind,
    FeedScopedId fromStopId,
    FeedScopedId toStopId,
    int durationSeconds,
    Instant departureInstant,
    Instant arrivalInstant,
    Footpath footpath
) implements RaptorJourneyLeg {

    public enum Kind { ACCESS, TRANSFER, EGRESS, DIRECT }

    public RaptorWalkLeg {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(departureInstant, "departureInstant");
        Objects.requireNonNull(arrivalInstant, "arrivalInstant");
        if (durationSeconds < 0) {
            throw new IllegalArgumentException("Walk duration must not be negative");
        }
        if (!Duration.between(departureInstant, arrivalInstant).equals(Duration.ofSeconds(durationSeconds))) {
            throw new IllegalArgumentException("Walk times must differ by exactly its duration");
        }
        boolean startsAtStop = kind == Kind.TRANSFER || kind == Kind.EGRESS;
        boolean endsAtStop = kind == Kind.TRANSFER || kind == Kind.ACCESS;
        if (startsAtStop != (fromStopId != null) || endsAtStop != (toStopId != null)) {
            throw new IllegalArgumentException(kind + " walk has inconsistent stop endpoints");
        }
        if (kind == Kind.TRANSFER && fromStopId.equals(toStopId)) {
            throw new IllegalArgumentException("A transfer walk must connect two different stops");
        }
    }

    /** Length used for timing; zero for an untimed exact-stop start or end. */
    public double meters() {
        return footpath == null ? 0 : footpath.meters();
    }

    public Optional<Footpath> path() {
        return Optional.ofNullable(footpath);
    }

    @Override
    public Instant startInstant() {
        return departureInstant;
    }

    @Override
    public Instant endInstant() {
        return arrivalInstant;
    }

    @Override
    public Optional<FeedScopedId> startStopId() {
        return Optional.ofNullable(fromStopId);
    }

    @Override
    public Optional<FeedScopedId> endStopId() {
        return Optional.ofNullable(toStopId);
    }
}
