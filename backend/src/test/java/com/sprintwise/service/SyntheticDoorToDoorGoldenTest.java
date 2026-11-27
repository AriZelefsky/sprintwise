package com.sprintwise.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.config.GtfsProperties;
import com.sprintwise.config.GtfsProperties.FeedProperties;
import com.sprintwise.config.WalkingProperties;
import com.sprintwise.gtfs.onebusaway.OneBusAwayGtfsLoader;
import com.sprintwise.model.FeedScopedId;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorNetworkBuilder;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.raptor.RaptorWalkLeg;
import com.sprintwise.service.PlanOutcome.Itinerary;
import com.sprintwise.transfer.TransferGraphBuilder;
import com.sprintwise.walking.FixtureFootpathRouter;
import com.sprintwise.walking.FootpathSource;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.WalkingNetwork;
import com.sprintwise.walking.WalkingUnavailableException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Time-only door-to-door goldens on the synthetic feed with GraphHopper replaced by
 * {@code mock-graphhopper-footpaths.csv} (see docs/golden-queries.md).
 *
 * <pre>
 * START --240m--> A --RED--> B_RED --120m--> B_BLUE --BLUE--> C --180m--> END
 * </pre>
 */
class SyntheticDoorToDoorGoldenTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final Path FIXTURE = fixture();
    private static final PlanPlace START =
        new PlanPlace.Coordinate(new GeoPoint(39.9990, -74.0000), "START");
    private static final PlanPlace END =
        new PlanPlace.Coordinate(new GeoPoint(40.0030, -74.0000), "END");

    /** The documented synthetic goldens define exact platform-to-door distances: no station allowance. */
    private final JourneyPlanner planner = planner(true, false);

    @Test
    void syn01WalkTransferWalkAtOneMeterPerSecondTakesTheLateTrains() {
        Itinerary itinerary = plan(START, END, at(2026, 8, 12, 7, 56, 30), 1.0);

        assertEquals(at(2026, 8, 12, 8, 33, 0), itinerary.arrivalInstant());
        assertEquals(List.of("RED_LATE", "BLUE_LATE"), trips(itinerary));
        assertEquals(List.of("ACCESS:240", "TRANSFER:120", "EGRESS:180"), walks(itinerary));
        RaptorWalkLeg access = assertInstanceOf(RaptorWalkLeg.class, itinerary.legs().getFirst());
        assertEquals(at(2026, 8, 12, 8, 6, 0), access.departureInstant(), "leave in time for 08:10");
        assertEquals(FootpathSource.FIXTURE, access.footpath().source());
        assertEquals(at(2026, 8, 12, 8, 6, 0), itinerary.departureInstant());
    }

    @Test
    void walkingSpeedRetimesEveryWalkAndCanCatchEarlierTrains() {
        Itinerary twice = plan(START, END, at(2026, 8, 12, 7, 56, 30), 2.0);
        assertEquals(List.of("ACCESS:120", "TRANSFER:60", "EGRESS:90"), walks(twice));
        assertEquals(List.of("RED_EARLY", "BLUE_LATE"), trips(twice), "08:06:00 misses BLUE_EARLY at 08:05:50");
        assertEquals(at(2026, 8, 12, 8, 31, 30), twice.arrivalInstant());

        Itinerary triple = plan(START, END, at(2026, 8, 12, 7, 56, 30), 3.0);
        assertEquals(List.of("ACCESS:80", "TRANSFER:40", "EGRESS:60"), walks(triple));
        assertEquals(List.of("RED_EARLY", "BLUE_EARLY"), trips(triple));
        assertEquals(at(2026, 8, 12, 8, 16, 50), triple.arrivalInstant());
    }

    @Test
    void theStationAllowanceIsAddedOnceToAccessAndOnceToEgressAndItsDistancePartScalesWithSpeed() {
        Itinerary itinerary = planner(true, true).plan(new PlanRequest(
            START, END, at(2026, 8, 12, 7, 56, 30), 1.0, 4
        )).itinerary().orElseThrow();

        // At 1 m/s: (240 m + 66.5 m station distance) -> 307 s, plus the 10 s fare gate = 317 s.
        assertEquals(List.of("ACCESS:317", "TRANSFER:120", "EGRESS:257"), walks(itinerary));
        assertEquals(List.of("RED_LATE", "BLUE_LATE"), trips(itinerary));
        assertEquals(at(2026, 8, 12, 8, 34, 17), itinerary.arrivalInstant());
        RaptorWalkLeg access = assertInstanceOf(RaptorWalkLeg.class, itinerary.legs().getFirst());
        assertEquals(10, access.footpath().fixedSeconds());
        assertEquals(66.5, access.footpath().stationMeters(), 1e-9);
        assertEquals(240.0, access.meters(), 1e-9, "the displayed street distance stays real");
    }

    @Test
    void anEndpointStandingAtTheStationGetsNoEntryOrExitAllowance() {
        // Coordinates exactly on stations A and C: already at the station, so no walk and no allowance,
        // even though the default 60 s station entry/exit allowance is on.
        var atA = new PlanPlace.Coordinate(new GeoPoint(40.0000, -74.0000), "at A");
        var atC = new PlanPlace.Coordinate(new GeoPoint(40.0020, -74.0000), "at C");
        Itinerary itinerary = planner(true, true).plan(new PlanRequest(atA, atC, at(2026, 8, 13, 8, 1, 0), 1.0, 4))
            .itinerary().orElseThrow();
        assertEquals(List.of("ACCESS:0", "EGRESS:0"), walks(itinerary));
        assertEquals(List.of("DIRECT_SLOW"), trips(itinerary));
        assertEquals(at(2026, 8, 13, 8, 25, 0), itinerary.arrivalInstant());
    }

    @Test
    void syn04TimeOnlyFromAStopTakesTheDirectTrainAndWalksOut() {
        Itinerary itinerary = plan(new PlanPlace.Stop(id("A")), END, at(2026, 8, 13, 8, 1, 30), 1.0);

        assertEquals(List.of("DIRECT_SLOW"), trips(itinerary));
        assertEquals(List.of("EGRESS:180"), walks(itinerary));
        assertEquals(at(2026, 8, 13, 8, 28, 0), itinerary.arrivalInstant());
    }

    @Test
    void syn05WalkToAPlatformDestination() {
        Itinerary itinerary = plan(START, new PlanPlace.Stop(id("B_RED")), at(2026, 8, 12, 7, 55, 0), 1.0);

        assertEquals(List.of("RED_EARLY"), trips(itinerary));
        assertEquals(List.of("ACCESS:240"), walks(itinerary));
        assertEquals(at(2026, 8, 12, 8, 5, 0), itinerary.arrivalInstant());
    }

    @Test
    void aParentStationOriginBoardsFromAnyOfItsPlatforms() {
        Itinerary itinerary = plan(
            new PlanPlace.Stop(id("B_STATION")),
            new PlanPlace.Stop(id("C")),
            at(2026, 8, 12, 8, 4, 0),
            1.0
        );

        assertEquals(List.of("BLUE_EARLY"), trips(itinerary));
        assertTrue(walks(itinerary).isEmpty());
        assertEquals(at(2026, 8, 12, 8, 15, 50), itinerary.arrivalInstant());
    }

    @Test
    void coordinateRequestsNeedStreetWalkingButStopRequestsDoNot() {
        JourneyPlanner noStreets = planner(false, false);
        assertThrows(
            WalkingUnavailableException.class,
            () -> noStreets.plan(new PlanRequest(START, END, at(2026, 8, 12, 7, 56, 30), 1.0, 4))
        );
        PlanOutcome stops = noStreets.plan(new PlanRequest(
            new PlanPlace.Stop(id("A")),
            new PlanPlace.Stop(id("C")),
            at(2026, 8, 13, 8, 1, 30),
            1.0,
            4
        ));
        assertTrue(stops.reachable());
    }

    @Test
    void unknownStopsAreRejectedAndUnreachableTripsAreExplicit() {
        assertThrows(
            UnknownTransitStopException.class,
            () -> planner.plan(new PlanRequest(
                new PlanPlace.Stop(id("NOWHERE")), END, at(2026, 8, 12, 7, 0, 0), 1.0, 4
            ))
        );
        // Saturday after WEEKEND_ONLY (10:00) has gone; NIGHT runs only on weekday service dates.
        PlanOutcome tooLate = planner.plan(new PlanRequest(START, END, at(2026, 8, 15, 11, 0, 0), 1.0, 4));
        assertFalse(tooLate.reachable());
        assertEquals(1, tooLate.diagnostics().accessStopCount());
        assertEquals(1, tooLate.diagnostics().egressStopCount());
    }

    private Itinerary plan(PlanPlace from, PlanPlace to, Instant departAt, double speed) {
        return planner.plan(new PlanRequest(from, to, departAt, speed, 4)).itinerary().orElseThrow();
    }

    /** {@code stationAccess=false}: the documented goldens' mock distances already run platform to door. */
    private static JourneyPlanner planner(boolean streets, boolean stationAccess) {
        var properties = new GtfsProperties();
        properties.setFeeds(List.of(new FeedProperties("syn", FIXTURE, true)));
        TransitFeedCatalog catalog = new TransitFeedCatalog(new OneBusAwayGtfsLoader(), properties);
        RaptorNetwork network = new RaptorNetworkBuilder().build(catalog);
        var router = FixtureFootpathRouter.fromCsv(FIXTURE.resolve("mock-graphhopper-footpaths.csv"));
        WalkingNetwork walking = streets ? WalkingNetwork.available(router) : WalkingNetwork.unavailable("test");
        var settings = new WalkingProperties();
        if (!stationAccess) {
            settings.setStationEntryExitMeters(0);
            settings.setStationEntryExitFixedSeconds(0);
        }
        RaptorTransferGraph transfers = new TransferGraphBuilder(TransferGraphBuilder.Settings.from(settings))
            .build(network, streets ? Optional.of(router) : Optional.empty());
        return new JourneyPlanner(catalog, network, transfers, walking, settings);
    }

    private static List<String> trips(Itinerary itinerary) {
        return itinerary.transitLegs().stream().map(leg -> leg.tripId().id()).toList();
    }

    private static List<String> walks(Itinerary itinerary) {
        return itinerary.legs().stream()
            .filter(RaptorWalkLeg.class::isInstance)
            .map(RaptorWalkLeg.class::cast)
            .map(walk -> walk.kind() + ":" + walk.durationSeconds())
            .toList();
    }

    private static FeedScopedId id(String rawId) {
        return new FeedScopedId("syn", rawId);
    }

    private static Instant at(int year, int month, int day, int hour, int minute, int second) {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, NEW_YORK).toInstant();
    }

    private static Path fixture() {
        try {
            return Path.of(SyntheticDoorToDoorGoldenTest.class.getClassLoader()
                .getResource("fixtures/synthetic-gtfs").toURI());
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
}
