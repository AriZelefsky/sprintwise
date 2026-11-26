package com.sprintwise.service;

import com.sprintwise.raptor.RaptorJourney;
import com.sprintwise.raptor.RaptorJourneyLeg;
import com.sprintwise.raptor.RaptorSearchResult;
import com.sprintwise.raptor.RaptorTransitLeg;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The selected itinerary (transit or walk-only), the underlying RAPTOR search,
 * and diagnostics such as snap warnings and timings.
 */
public record PlanOutcome(
    PlanRequest request,
    Optional<Itinerary> itinerary,
    Optional<RaptorSearchResult> searchResult,
    Diagnostics diagnostics
) {

    public PlanOutcome {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(itinerary, "itinerary");
        Objects.requireNonNull(searchResult, "searchResult");
        Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public boolean reachable() {
        return itinerary.isPresent();
    }

    /** Ordered legs with their overall start and end. */
    public record Itinerary(Instant departureInstant, Instant arrivalInstant, List<RaptorJourneyLeg> legs) {

        public Itinerary {
            legs = List.copyOf(legs);
        }

        static Itinerary of(RaptorJourney journey) {
            return new Itinerary(journey.departureInstant(), journey.arrivalInstant(), journey.legs());
        }

        public int numberOfBoardings() {
            return (int) legs.stream().filter(RaptorTransitLeg.class::isInstance).count();
        }

        public List<RaptorTransitLeg> transitLegs() {
            return legs.stream()
                .filter(RaptorTransitLeg.class::isInstance)
                .map(RaptorTransitLeg.class::cast)
                .toList();
        }
    }

    /** One endpoint that snapped suspiciously far from the walkable street graph. */
    public record SnapWarning(String endpoint, double snapMeters) {}

    public record Diagnostics(
        int accessStopCount,
        int egressStopCount,
        boolean directWalkConsidered,
        List<SnapWarning> snapWarnings,
        long walkRoutingMillis,
        long searchMillis,
        int roundsAttempted
    ) {
        public Diagnostics {
            snapWarnings = List.copyOf(snapWarnings);
        }
    }
}
