package com.sprintwise.debug;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sprintwise.raptor.RaptorJourney;
import com.sprintwise.raptor.RaptorSearchResult;
import com.sprintwise.service.RaptorRoutingOutcome;
import com.sprintwise.service.TransitFeedCatalog;
import java.time.Instant;
import java.util.List;

/** Stable JSON projection that deliberately excludes internal RAPTOR labels and rounds. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RaptorRouteDebugResponse(
    String fromStopId,
    String toStopId,
    Instant departAt,
    boolean reachable,
    Instant arrivalAt,
    Integer winningRound,
    int numberOfBoardedTrips,
    int roundsAttempted,
    List<JourneyLegDebugResponse> legs
) {

    static RaptorRouteDebugResponse from(RaptorRoutingOutcome outcome, TransitFeedCatalog names) {
        RaptorSearchResult result = outcome.searchResult();
        RaptorJourney journey = outcome.journey().orElse(null);
        List<JourneyLegDebugResponse> legs = journey == null
            ? List.of()
            : journey.legs().stream()
                .map(leg -> JourneyLegDebugResponse.from(leg, names, false))
                .toList();
        return new RaptorRouteDebugResponse(
            result.originStopId().orElseThrow().toString(),
            result.destinationStopId().orElseThrow().toString(),
            result.departureInstant(),
            result.destinationReachable(),
            journey == null ? null : journey.arrivalInstant(),
            result.winningRound().isEmpty() ? null : result.winningRound().getAsInt(),
            journey == null ? 0 : journey.numberOfBoardings(),
            result.completedTransitRounds(),
            legs
        );
    }

    public RaptorRouteDebugResponse {
        legs = List.copyOf(legs);
        if (reachable != (arrivalAt != null && winningRound != null)) {
            throw new IllegalArgumentException(
                "Reachable RAPTOR JSON must include arrivalAt and winningRound"
            );
        }
        long transitLegs = legs.stream().filter(leg -> "TRANSIT".equals(leg.mode())).count();
        if (numberOfBoardedTrips != transitLegs) {
            throw new IllegalArgumentException(
                "RAPTOR JSON boarded-trip count must equal its transit leg count"
            );
        }
    }
}
