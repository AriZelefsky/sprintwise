package com.sprintwise.debug;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.raptor.RaptorJourneyLeg;
import com.sprintwise.raptor.RaptorTransitLeg;
import com.sprintwise.raptor.RaptorWalkLeg;
import com.sprintwise.service.TransitFeedCatalog;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * JSON projection of one journey leg. Transit legs keep the Stage 2 field names;
 * walk legs carry their kind, length, duration (including any provisional station
 * entry/exit allowance, also shown separately), and length source. Names are
 * looked up for readability only.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JourneyLegDebugResponse(
    String mode,
    String walkKind,
    String tripId,
    String routeId,
    String routeShortName,
    String serviceId,
    LocalDate serviceDate,
    String boardingStopId,
    String boardingStopName,
    String alightingStopId,
    String alightingStopName,
    Integer boardingStopPosition,
    Integer alightingStopPosition,
    Integer departureSeconds,
    Integer arrivalSeconds,
    String fromStopId,
    String fromStopName,
    String toStopId,
    String toStopName,
    Double distanceMeters,
    Integer durationSeconds,
    Double stationEquivalentMeters,
    Integer stationFixedSeconds,
    String entrance,
    String distanceSource,
    Instant departureTime,
    Instant arrivalTime,
    List<double[]> geometry
) {

    static JourneyLegDebugResponse from(RaptorJourneyLeg leg, TransitFeedCatalog names, boolean geometry) {
        return switch (leg) {
            case RaptorTransitLeg transit -> transit(transit, names);
            case RaptorWalkLeg walk -> walk(walk, names, geometry);
        };
    }

    private static JourneyLegDebugResponse transit(RaptorTransitLeg leg, TransitFeedCatalog names) {
        return new JourneyLegDebugResponse(
            "TRANSIT",
            null,
            leg.tripId().toString(),
            leg.routeId().toString(),
            routeName(names, leg.routeId()),
            leg.serviceId().toString(),
            leg.serviceDate(),
            leg.boardingStopId().toString(),
            stopName(names, leg.boardingStopId()),
            leg.alightingStopId().toString(),
            stopName(names, leg.alightingStopId()),
            leg.boardingStopPosition(),
            leg.alightingStopPosition(),
            leg.scheduledDepartureSeconds(),
            leg.scheduledArrivalSeconds(),
            null, null, null, null, null, null, null, null, null, null,
            leg.departureInstant(),
            leg.arrivalInstant(),
            null
        );
    }

    private static JourneyLegDebugResponse walk(RaptorWalkLeg leg, TransitFeedCatalog names, boolean geometry) {
        List<double[]> points = !geometry || leg.footpath() == null || leg.footpath().geometry().isEmpty()
            ? null
            : leg.footpath().geometry().stream()
                .map(point -> new double[] {point.latitude(), point.longitude()})
                .toList();
        return new JourneyLegDebugResponse(
            "WALK",
            leg.kind().name(),
            null, null, null, null, null, null, null, null, null, null, null, null, null,
            leg.fromStopId() == null ? null : leg.fromStopId().toString(),
            leg.fromStopId() == null ? null : stopName(names, leg.fromStopId()),
            leg.toStopId() == null ? null : leg.toStopId().toString(),
            leg.toStopId() == null ? null : stopName(names, leg.toStopId()),
            Math.round(leg.meters() * 10) / 10.0,
            leg.durationSeconds(),
            leg.footpath() == null || leg.footpath().stationMeters() == 0 ? null
                : Math.round(leg.footpath().stationMeters() * 10) / 10.0,
            leg.footpath() == null || leg.footpath().fixedSeconds() == 0 ? null : leg.footpath().fixedSeconds(),
            entranceLabel(leg),
            leg.footpath() == null ? null : leg.footpath().source().name(),
            leg.departureInstant(),
            leg.arrivalInstant(),
            points
        );
    }

    private static String entranceLabel(RaptorWalkLeg leg) {
        if (leg.footpath() == null || leg.footpath().entrance() == null) {
            return null;
        }
        var entrance = leg.footpath().entrance();
        return entrance.name() == null ? "OSM node " + entrance.osmNodeId() : entrance.name();
    }

    private static String stopName(TransitFeedCatalog names, FeedScopedId stopId) {
        return names.find(stopId.feedId())
            .filter(entry -> entry.isAvailable())
            .flatMap(entry -> entry.index().stop(stopId))
            .map(stop -> stop.name())
            .orElse(null);
    }

    private static String routeName(TransitFeedCatalog names, FeedScopedId routeId) {
        return names.find(routeId.feedId())
            .filter(entry -> entry.isAvailable())
            .flatMap(entry -> entry.index().route(routeId))
            .map(route -> route.shortName() == null || route.shortName().isBlank()
                ? route.longName()
                : route.shortName())
            .orElse(null);
    }
}
