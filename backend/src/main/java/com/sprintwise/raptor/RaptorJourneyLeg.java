package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.util.Optional;

/** One chronological piece of a journey: a ride on one trip, or one walk. */
public sealed interface RaptorJourneyLeg permits RaptorTransitLeg, RaptorWalkLeg {

    Instant startInstant();

    Instant endInstant();

    /** Empty when the leg starts at a coordinate origin. */
    Optional<FeedScopedId> startStopId();

    /** Empty when the leg ends at a coordinate destination. */
    Optional<FeedScopedId> endStopId();
}
