package com.sprintwise.debug;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sprintwise.service.PlanOutcome;
import com.sprintwise.service.TransitFeedCatalog;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Stable JSON projection of a door-to-door plan; internal labels are never serialized. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlanDebugResponse(
    String from,
    String to,
    Instant departAt,
    double walkSpeedMetersPerSecond,
    boolean reachable,
    Instant leaveAt,
    Instant arrivalAt,
    Long durationSeconds,
    Integer numberOfBoardedTrips,
    List<JourneyLegDebugResponse> legs,
    Diagnostics diagnostics
) {

    public record Diagnostics(
        int accessStopCount,
        int egressStopCount,
        boolean directWalkConsidered,
        List<PlanOutcome.SnapWarning> snapWarnings,
        long walkRoutingMillis,
        long searchMillis,
        int roundsAttempted
    ) {}

    static PlanDebugResponse from(PlanOutcome outcome, TransitFeedCatalog names, boolean geometry) {
        var request = outcome.request();
        var itinerary = outcome.itinerary().orElse(null);
        var d = outcome.diagnostics();
        return new PlanDebugResponse(
            request.from().label(),
            request.to().label(),
            request.departAt(),
            request.walkSpeedMetersPerSecond(),
            itinerary != null,
            itinerary == null ? null : itinerary.departureInstant(),
            itinerary == null ? null : itinerary.arrivalInstant(),
            itinerary == null ? null
                : Duration.between(request.departAt(), itinerary.arrivalInstant()).toSeconds(),
            itinerary == null ? null : itinerary.numberOfBoardings(),
            itinerary == null ? List.of() : itinerary.legs().stream()
                .map(leg -> JourneyLegDebugResponse.from(leg, names, geometry))
                .toList(),
            new Diagnostics(
                d.accessStopCount(),
                d.egressStopCount(),
                d.directWalkConsidered(),
                d.snapWarnings(),
                d.walkRoutingMillis(),
                d.searchMillis(),
                d.roundsAttempted()
            )
        );
    }
}
