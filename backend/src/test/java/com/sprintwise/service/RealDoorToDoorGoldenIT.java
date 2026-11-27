package com.sprintwise.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprintwise.config.GtfsProperties;
import com.sprintwise.config.GtfsProperties.FeedProperties;
import com.sprintwise.config.WalkingProperties;
import com.sprintwise.gtfs.onebusaway.OneBusAwayGtfsLoader;
import com.sprintwise.raptor.RaptorJourneyLeg;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorNetworkBuilder;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.raptor.RaptorTransitLeg;
import com.sprintwise.raptor.RaptorWalkLeg;
import com.sprintwise.transfer.StationAccess;
import com.sprintwise.transfer.StationEntrances;
import com.sprintwise.transfer.Stations;
import com.sprintwise.transfer.TransferGraphBuilder;
import com.sprintwise.walking.CachingFootpathRouter;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.GraphHopperFootpathRouter;
import com.sprintwise.walking.OsmEntranceReader;
import com.sprintwise.walking.WalkingNetwork;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Frozen NYC golden queries, planned door to door on the frozen MTA+LIRR GTFS and
 * the frozen OSM extract, with production walking/transfer settings and no sprint.
 *
 * <p>Run with {@code mvn verify -Preal-door-to-door}. Every case must satisfy all
 * four checks (see docs/golden-queries.md):</p>
 * <ol>
 *   <li><b>Reachable.</b></li>
 *   <li><b>Never later than cautious OTP</b> (OTP stock preferences), with zero
 *   tolerance.</li>
 *   <li><b>Not much earlier than minimal OTP</b> (no slack, no walk reluctance, no
 *   board cost): at most {@code max(120 s, 3% of minimal OTP's trip)}, unless the
 *   case carries a reviewed {@code minimalBandAllowanceSeconds} with a reason.</li>
 *   <li><b>Matches the reviewed SprintWise result</b>: arrival within the tolerance
 *   and the same sequence of transit routes.</li>
 * </ol>
 */
class RealDoorToDoorGoldenIT {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static GraphHopperFootpathRouter graphHopper;
    private static JourneyPlanner planner;
    private static JsonNode baseline;
    private static Map<String, JsonNode> bands;
    private static JsonNode expectedDocument;
    private static Map<String, JsonNode> expected;

    @BeforeAll
    static void loadEverything() throws Exception {
        Path mta = property("mta.gtfs.path");
        Path lirr = property("lirr.gtfs.path");
        Path osm = property("osm.path");
        Path cache = property("graphhopper.cache.path");
        Path baselineFile = property("golden.baseline.path");
        assumeTrue(Files.isDirectory(mta) && Files.isDirectory(lirr), "frozen GTFS unavailable");
        assumeTrue(Files.exists(osm) || Files.isDirectory(cache), "frozen OSM unavailable");

        var mapper = new ObjectMapper();
        Path goldenDirectory = baselineFile.getParent();
        baseline = mapper.readTree(baselineFile.toFile());
        bands = byId(mapper.readTree(goldenDirectory.resolve("otp-real-bands.json").toFile()));
        expectedDocument = mapper.readTree(goldenDirectory.resolve("sprintwise-real-expected.json").toFile());
        expected = byId(expectedDocument);

        var properties = new GtfsProperties();
        properties.setFeeds(List.of(
            new FeedProperties("mta", mta, true),
            new FeedProperties("lirr", lirr, true)
        ));
        TransitFeedCatalog catalog = new TransitFeedCatalog(new OneBusAwayGtfsLoader(), properties);
        RaptorNetwork network = new RaptorNetworkBuilder().build(catalog);

        Instant started = Instant.now();
        graphHopper = new GraphHopperFootpathRouter(osm, cache);
        var router = new CachingFootpathRouter(graphHopper, 200_000);
        System.out.printf("GraphHopper ready in %d s%n", Duration.between(started, Instant.now()).toSeconds());

        var walking = new WalkingProperties();
        Stations stations = Stations.of(network);
        // Same derived cache location as the application default (data/station-entrances.csv).
        StationEntrances entrances = StationEntrances.assign(
            stations,
            OsmEntranceReader.read(osm, osm.toAbsolutePath().getParent().resolve("station-entrances.csv")),
            walking.getMaxEntranceDistanceMeters(),
            walking.getEntranceTieMarginMeters()
        );
        // Same frozen MTA stations dataset location as the application default.
        Path mtaStations = osm.toAbsolutePath().getParent().resolve("mta-stations/mta-subway-stations.csv");
        assumeTrue(Files.isRegularFile(mtaStations), "frozen MTA stations dataset unavailable");
        StationAccess access = StationAccess.load(
            stations,
            Optional.of(mtaStations),
            walking.getGtfsReferenceSpeedMetersPerSecond(),
            walking.getStationEntryExitMeters(),
            walking.getStationEntryExitFixedSeconds()
        );
        RaptorTransferGraph transfers = new TransferGraphBuilder(TransferGraphBuilder.Settings.from(walking))
            .build(stations, Optional.of(router), entrances, access);
        planner = new JourneyPlanner(
            catalog, network, transfers, WalkingNetwork.available(router), walking, entrances, access
        );
    }

    @AfterAll
    static void close() {
        if (graphHopper != null) {
            graphHopper.close();
        }
    }

    @Test
    void everyFrozenGoldenQueryIsBracketedByOtpAndMatchesItsReviewedResult() {
        double walkSpeed = expectedDocument.path("walkSpeedMetersPerSecond").asDouble();
        int maxRounds = expectedDocument.path("maxRounds").asInt();
        int tolerance = expectedDocument.path("arrivalToleranceSeconds").asInt();
        JsonNode margin = expectedDocument.path("minimalBandDefaultMargin");
        var failures = new ArrayList<String>();
        var report = new StringBuilder(String.format(
            "%n%-7s %-9s %-9s %-9s %8s %8s %6s  %s%n",
            "case", "cautious", "minimal", "sw", "vs caut", "vs min", "allow", "sprintwise legs"
        ));

        for (JsonNode golden : baseline.path("cases")) {
            String id = golden.path("id").asText();
            JsonNode band = bands.get(id);
            JsonNode review = expected.get(id);
            if (band == null || review == null) {
                failures.add(id + ": missing OTP band or reviewed expectation");
                continue;
            }
            Instant departAt = OffsetDateTime.parse(golden.path("departAt").asText()).toInstant();
            PlanOutcome outcome = planner.plan(new PlanRequest(
                coordinate(golden.path("origin"), "origin"),
                coordinate(golden.path("destination"), "destination"),
                departAt,
                walkSpeed,
                maxRounds
            ));
            Instant cautious = instant(band.path("cautious").path("end"));
            Instant minimal = instant(band.path("minimal").path("end"));
            if (outcome.itinerary().isEmpty()) {
                failures.add(id + ": unreachable");
                report.append(String.format("%-7s %-9s %-9s %-9s%n", id, clock(cautious), clock(minimal), "-"));
                continue;
            }
            var itinerary = outcome.itinerary().orElseThrow();
            Instant arrival = itinerary.arrivalInstant();

            long laterThanCautious = Duration.between(cautious, arrival).toSeconds();
            if (laterThanCautious > 0) {
                failures.add(id + ": " + laterThanCautious + " s later than cautious OTP");
            }

            long earlierThanMinimal = Duration.between(arrival, minimal).toSeconds();
            long allowed = review.has("minimalBandAllowanceSeconds")
                ? review.path("minimalBandAllowanceSeconds").asLong()
                : Math.max(
                    margin.path("minimumSeconds").asLong(),
                    Math.round(margin.path("fractionOfTrip").asDouble()
                        * Duration.between(departAt, minimal).toSeconds())
                );
            if (earlierThanMinimal > allowed) {
                failures.add(id + ": " + earlierThanMinimal + " s earlier than minimal OTP (allowed "
                    + allowed + " s)");
            }

            Instant reviewedArrival = instant(review.path("arrival"));
            long offReview = Math.abs(Duration.between(reviewedArrival, arrival).toSeconds());
            if (offReview > tolerance) {
                failures.add(id + ": arrives " + clock(arrival) + ", reviewed " + clock(reviewedArrival));
            }
            List<String> routes = itinerary.transitLegs().stream().map(leg -> leg.routeId().toString()).toList();
            List<String> reviewedRoutes = new ArrayList<>();
            review.path("transitRouteIds").forEach(route -> reviewedRoutes.add(route.asText()));
            if (!routes.equals(reviewedRoutes)) {
                failures.add(id + ": routes " + routes + ", reviewed " + reviewedRoutes);
            }

            report.append(String.format("%-7s %-9s %-9s %-9s %+7ds %+7ds %5ds  %s%n",
                id,
                clock(cautious),
                clock(minimal),
                clock(arrival),
                laterThanCautious,
                -earlierThanMinimal,
                allowed,
                summary(itinerary.legs())
            ));
        }
        System.out.println(report);
        assertTrue(failures.isEmpty(), () -> "Golden failures: " + failures + report);
    }

    private static String summary(List<RaptorJourneyLeg> legs) {
        var parts = new ArrayList<String>();
        for (RaptorJourneyLeg leg : legs) {
            switch (leg) {
                case RaptorTransitLeg transit -> parts.add(transit.routeId().toString());
                case RaptorWalkLeg walk -> parts.add("W" + walk.durationSeconds() + "s");
            }
        }
        return String.join(" ", parts);
    }

    private static Map<String, JsonNode> byId(JsonNode document) {
        var result = new HashMap<String, JsonNode>();
        document.path("cases").forEach(node -> result.put(node.path("id").asText(), node));
        return result;
    }

    private static Instant instant(JsonNode node) {
        return OffsetDateTime.parse(node.asText()).toInstant();
    }

    private static String clock(Instant instant) {
        return CLOCK.format(instant.atZone(NEW_YORK));
    }

    private static PlanPlace coordinate(JsonNode node, String label) {
        return new PlanPlace.Coordinate(
            new GeoPoint(node.path("lat").asDouble(), node.path("lon").asDouble()),
            label
        );
    }

    private static Path property(String name) {
        String value = System.getProperty(name);
        assumeTrue(value != null && !value.isBlank(), "system property " + name + " is not set");
        return Path.of(value);
    }
}
