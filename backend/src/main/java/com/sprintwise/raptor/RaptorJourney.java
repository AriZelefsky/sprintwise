package com.sprintwise.raptor;

import com.sprintwise.model.FeedScopedId;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An immutable, reachable journey reconstructed from a RAPTOR result: transit legs
 * (one per boarded trip) and the walks between them, in chronological order.
 * Waiting is the gap between consecutive legs; no wait leg is invented.
 */
public final class RaptorJourney {

    private final RaptorSearchResult searchResult;
    private final List<RaptorJourneyLeg> legs;
    private final List<RaptorTransitLeg> transitLegs;

    RaptorJourney(RaptorSearchResult searchResult, List<RaptorJourneyLeg> legs) {
        this.searchResult = Objects.requireNonNull(searchResult, "searchResult");
        this.legs = List.copyOf(legs);
        this.transitLegs = this.legs.stream()
            .filter(RaptorTransitLeg.class::isInstance)
            .map(RaptorTransitLeg.class::cast)
            .toList();
        validate();
    }

    /** The complete search result is retained for round and label diagnostics. */
    public RaptorSearchResult searchResult() {
        return searchResult;
    }

    /** Present only for exact-stop requests. */
    public Optional<FeedScopedId> originStopId() {
        return searchResult.originStopId();
    }

    /** Present only for exact-stop requests. */
    public Optional<FeedScopedId> destinationStopId() {
        return searchResult.destinationStopId();
    }

    public Instant requestedDepartureInstant() {
        return searchResult.departureInstant();
    }

    /** When the rider must set off: the first leg's start, or the request time with no legs. */
    public Instant departureInstant() {
        return legs.isEmpty() ? requestedDepartureInstant() : legs.getFirst().startInstant();
    }

    public Instant arrivalInstant() {
        return searchResult.destinationArrivalInstant().orElseThrow();
    }

    public int numberOfBoardings() {
        return transitLegs.size();
    }

    /** Every leg, rides and walks, in order. */
    public List<RaptorJourneyLeg> legs() {
        return legs;
    }

    /** Only the rides, in order. */
    public List<RaptorTransitLeg> transitLegs() {
        return transitLegs;
    }

    public List<RaptorWalkLeg> walkLegs() {
        return legs.stream()
            .filter(RaptorWalkLeg.class::isInstance)
            .map(RaptorWalkLeg.class::cast)
            .toList();
    }

    private void validate() {
        if (!searchResult.destinationReachable()) {
            throw new IllegalArgumentException(
                "Cannot construct a journey from an unreachable RAPTOR result"
            );
        }
        int winningRound = searchResult.winningRound().orElseThrow();
        if (transitLegs.size() != winningRound) {
            throw new IllegalArgumentException(
                "Journey leg count must equal the winning RAPTOR round"
            );
        }
        Instant destinationArrival = arrivalInstant();
        if (legs.isEmpty()) {
            if (winningRound != 0 || !destinationArrival.equals(requestedDepartureInstant())) {
                throw new IllegalArgumentException(
                    "A zero-leg journey must be a round-zero origin-to-origin result"
                );
            }
            return;
        }

        RaptorJourneyLeg first = legs.getFirst();
        if (first.startInstant().isBefore(requestedDepartureInstant())) {
            throw new IllegalArgumentException(
                "The first transit leg cannot depart before the requested time"
            );
        }
        searchResult.originStopId().ifPresent(origin -> {
            if (first instanceof RaptorTransitLeg transit && !transit.boardingStopId().equals(origin)) {
                throw new IllegalArgumentException("The first transit leg must board at the origin");
            }
        });

        for (int index = 1; index < legs.size(); index++) {
            RaptorJourneyLeg previous = legs.get(index - 1);
            RaptorJourneyLeg current = legs.get(index);
            if (previous instanceof RaptorWalkLeg && current instanceof RaptorWalkLeg) {
                throw new IllegalArgumentException("Two walks cannot be consecutive");
            }
            if (!previous.endStopId().equals(current.startStopId())) {
                throw new IllegalArgumentException(
                    "Consecutive transit legs must connect at the same exact stop"
                );
            }
            if (current.startInstant().isBefore(previous.endInstant())) {
                throw new IllegalArgumentException(
                    "A transit leg cannot depart before the preceding leg arrives"
                );
            }
        }

        RaptorJourneyLeg last = legs.getLast();
        searchResult.destinationStopId().ifPresent(destination -> {
            if (!last.endStopId().equals(Optional.of(destination))) {
                throw new IllegalArgumentException(
                    "The final transit leg must alight at the destination"
                );
            }
        });
        if (!last.endInstant().equals(destinationArrival)) {
            throw new IllegalArgumentException(
                "The final transit leg must arrive at the winning label's time"
            );
        }
    }
}
