package com.sprintwise.service;

import com.sprintwise.config.WalkingProperties;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.Stop;
import com.sprintwise.raptor.RaptorAccess;
import com.sprintwise.raptor.RaptorEgress;
import com.sprintwise.raptor.RaptorJourney;
import com.sprintwise.raptor.RaptorJourneyReconstructor;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorRequest;
import com.sprintwise.raptor.RaptorRoundRouter;
import com.sprintwise.raptor.RaptorSearchResult;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.raptor.RaptorWalkLeg;
import com.sprintwise.service.PlanOutcome.Diagnostics;
import com.sprintwise.service.PlanOutcome.Itinerary;
import com.sprintwise.service.PlanOutcome.SnapWarning;
import com.sprintwise.walking.Footpath;
import com.sprintwise.walking.FootpathRouter;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.WalkEndpoint;
import com.sprintwise.walking.WalkTime;
import com.sprintwise.walking.WalkingNetwork;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Door-to-door, time-only planning: access walks, RAPTOR with transfer walks,
 * egress walks, and a walk-only alternative for nearby endpoints.
 *
 * <p>Candidate stops are chosen by straight-line distance; every chosen walk is
 * then routed by GraphHopper and timed with the requester's speed, plus the
 * provisional station entry/exit allowance for the station end of the walk.
 * Stops sharing one coordinate (an MTA parent's platforms) share one routed path.</p>
 */
public final class JourneyPlanner {

    /** Below this routed length an endpoint is treated as standing at the station. */
    static final double AT_STATION_METERS = 1.0;

    private final TransitFeedCatalog feeds;
    private final RaptorNetwork network;
    private final RaptorRoundRouter router;
    private final RaptorJourneyReconstructor reconstructor = new RaptorJourneyReconstructor();
    private final WalkingNetwork walking;
    private final WalkingProperties settings;
    private final List<StopPoint> servedStops;

    public JourneyPlanner(
        TransitFeedCatalog feeds,
        RaptorNetwork network,
        RaptorTransferGraph transfers,
        WalkingNetwork walking,
        WalkingProperties settings
    ) {
        this.feeds = Objects.requireNonNull(feeds, "feeds");
        this.network = Objects.requireNonNull(network, "network");
        this.router = new RaptorRoundRouter(network, Objects.requireNonNull(transfers, "transfers"));
        this.walking = Objects.requireNonNull(walking, "walking");
        this.settings = Objects.requireNonNull(settings, "settings");
        var served = new ArrayList<StopPoint>();
        for (int index = 0; index < network.stops().size(); index++) {
            if (network.isServed(index)) {
                Stop stop = network.stop(index);
                served.add(new StopPoint(index, stop.id(), new GeoPoint(stop.latitude(), stop.longitude())));
            }
        }
        this.servedStops = List.copyOf(served);
    }

    public PlanOutcome plan(PlanRequest request) {
        Objects.requireNonNull(request, "request");
        long walkStarted = System.nanoTime();
        var warnings = new LinkedHashMap<String, SnapWarning>();

        List<RaptorAccess> accesses = switch (request.from()) {
            case PlanPlace.Stop stop -> stopPlatforms(stop.stopId(), "origin").stream()
                .map(RaptorAccess::atStop)
                .toList();
            case PlanPlace.Coordinate origin -> walkLinks(origin, true, request, warnings).entrySet().stream()
                .map(entry -> new RaptorAccess(
                    entry.getKey(),
                    WalkTime.seconds(entry.getValue(), request.walkSpeedMetersPerSecond()),
                    entry.getValue()
                ))
                .toList();
        };
        List<RaptorEgress> egresses = switch (request.to()) {
            case PlanPlace.Stop stop -> stopPlatforms(stop.stopId(), "destination").stream()
                .map(RaptorEgress::atStop)
                .toList();
            case PlanPlace.Coordinate destination -> walkLinks(destination, false, request, warnings).entrySet().stream()
                .map(entry -> new RaptorEgress(
                    entry.getKey(),
                    WalkTime.seconds(entry.getValue(), request.walkSpeedMetersPerSecond()),
                    entry.getValue()
                ))
                .toList();
        };
        Optional<Footpath> direct = directWalk(request);
        long walkMillis = (System.nanoTime() - walkStarted) / 1_000_000;

        long searchStarted = System.nanoTime();
        RaptorSearchResult result = null;
        Optional<RaptorJourney> journey = Optional.empty();
        if (!accesses.isEmpty() && !egresses.isEmpty()) {
            result = router.route(new RaptorRequest(
                request.departAt(),
                request.maxRounds(),
                accesses,
                egresses,
                request.walkSpeedMetersPerSecond(),
                null,
                null
            ));
            journey = reconstructor.reconstruct(result);
        }
        long searchMillis = (System.nanoTime() - searchStarted) / 1_000_000;

        Optional<Itinerary> transit = journey.map(Itinerary::of);
        Optional<Itinerary> walkOnly = direct.map(path -> walkOnly(request, path));
        Optional<Itinerary> chosen = choose(transit, walkOnly);

        return new PlanOutcome(
            request,
            chosen,
            Optional.ofNullable(result),
            new Diagnostics(
                accesses.size(),
                egresses.size(),
                direct.isPresent(),
                List.copyOf(warnings.values()),
                walkMillis,
                searchMillis,
                result == null ? 0 : result.completedTransitRounds()
            )
        );
    }

    /** Earliest arrival wins; on a tie the walk-only itinerary is simpler. */
    private static Optional<Itinerary> choose(Optional<Itinerary> transit, Optional<Itinerary> walkOnly) {
        if (transit.isEmpty()) {
            return walkOnly;
        }
        if (walkOnly.isEmpty()) {
            return transit;
        }
        return walkOnly.get().arrivalInstant().isAfter(transit.get().arrivalInstant()) ? transit : walkOnly;
    }

    private static Itinerary walkOnly(PlanRequest request, Footpath path) {
        int seconds = WalkTime.seconds(path, request.walkSpeedMetersPerSecond());
        Instant arrival = request.departAt().plusSeconds(seconds);
        return new Itinerary(
            request.departAt(),
            arrival,
            List.of(new RaptorWalkLeg(
                RaptorWalkLeg.Kind.DIRECT, null, null, seconds, request.departAt(), arrival, path
            ))
        );
    }

    private Optional<Footpath> directWalk(PlanRequest request) {
        if (!(request.from() instanceof PlanPlace.Coordinate from)
            || !(request.to() instanceof PlanPlace.Coordinate to)
            || from.point().straightLineMetersTo(to.point()) > settings.getMaxDirectWalkMeters()) {
            return Optional.empty();
        }
        return walking.requireRouter().route(
            new WalkEndpoint(from.label(), from.point()),
            new WalkEndpoint(to.label(), to.point())
        );
    }

    /** A boardable stop is itself; a parent station expands to its served platforms. */
    private List<Integer> stopPlatforms(FeedScopedId stopId, String role) {
        if (feeds.index(stopId.feedId()).stop(stopId).isEmpty()) {
            throw new UnknownTransitStopException(stopId, role);
        }
        OptionalInt index = network.stopIndex(stopId);
        if (index.isEmpty()) {
            return List.of();
        }
        if (network.isServed(index.getAsInt())) {
            return List.of(index.getAsInt());
        }
        return servedStops.stream()
            .filter(candidate -> stopId.equals(network.stop(candidate.index()).parentStationId()))
            .map(StopPoint::index)
            .toList();
    }

    /**
     * Routes walks between a coordinate and nearby served stops, in parallel and
     * once per distinct stop coordinate. Paths longer than the routed limit are dropped.
     */
    private TreeMap<Integer, Footpath> walkLinks(
        PlanPlace.Coordinate place,
        boolean placeIsOrigin,
        PlanRequest request,
        Map<String, SnapWarning> warnings
    ) {
        FootpathRouter streets = walking.requireRouter();
        double straightLimit = placeIsOrigin ? settings.getMaxAccessMeters() : settings.getMaxEgressMeters();
        double pathLimit = placeIsOrigin ? settings.getMaxAccessPathMeters() : settings.getMaxEgressPathMeters();
        var placeEndpoint = new WalkEndpoint(place.label(), place.point());

        var stopsByPoint = new LinkedHashMap<GeoPoint, List<StopPoint>>();
        for (StopPoint stop : servedStops) {
            if (place.point().straightLineMetersTo(stop.point()) <= straightLimit) {
                stopsByPoint.computeIfAbsent(stop.point(), ignored -> new ArrayList<>()).add(stop);
            }
        }
        List<List<StopPoint>> groups = List.copyOf(stopsByPoint.values());
        List<Optional<Footpath>> paths = groups.parallelStream()
            .map(group -> {
                var stopEndpoint = new WalkEndpoint(group.getFirst().id().toString(), group.getFirst().point());
                return placeIsOrigin
                    ? streets.route(placeEndpoint, stopEndpoint)
                    : streets.route(stopEndpoint, placeEndpoint);
            })
            .toList();

        var links = new TreeMap<Integer, Footpath>();
        double warnAt = settings.getSnapWarningMeters();
        for (int index = 0; index < groups.size(); index++) {
            Optional<Footpath> path = paths.get(index).filter(found -> found.meters() <= pathLimit);
            if (path.isEmpty()) {
                continue;
            }
            Footpath footpath = path.get();
            double placeSnap = placeIsOrigin ? footpath.fromSnapMeters() : footpath.toSnapMeters();
            double stopSnap = placeIsOrigin ? footpath.toSnapMeters() : footpath.fromSnapMeters();
            if (placeSnap > warnAt) {
                warnings.putIfAbsent(place.label(), new SnapWarning(place.label(), placeSnap));
            }
            for (StopPoint stop : groups.get(index)) {
                if (stopSnap > warnAt) {
                    warnings.putIfAbsent(stop.id().toString(), new SnapWarning(stop.id().toString(), stopSnap));
                }
                links.put(stop.index(), withStationAllowance(footpath));
            }
        }
        return links;
    }

    /**
     * Adds the provisional station entry/exit allowance to a street walk into or out
     * of a station. A routed length under {@link #AT_STATION_METERS} means the
     * endpoint is the station itself (no street walk), so there is nothing to enter
     * or leave and no allowance is added.
     */
    private Footpath withStationAllowance(Footpath footpath) {
        return footpath.meters() < AT_STATION_METERS
            ? footpath
            : footpath.withFixedSeconds(settings.getStationEntryExitSeconds());
    }

    private record StopPoint(int index, FeedScopedId id, GeoPoint point) {}
}
