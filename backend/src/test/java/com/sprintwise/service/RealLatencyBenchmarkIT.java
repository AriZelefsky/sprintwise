package com.sprintwise.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sprintwise.config.GtfsProperties;
import com.sprintwise.config.GtfsProperties.FeedProperties;
import com.sprintwise.config.WalkingProperties;
import com.sprintwise.gtfs.onebusaway.OneBusAwayGtfsLoader;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorNetworkBuilder;
import com.sprintwise.raptor.RaptorTransferGraph;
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
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Phase 4.5 latency benchmark: a fixed, seeded sample of door-to-door trips on
 * the frozen snapshot with production settings. It reports latency and asserts
 * nothing, so it can be run before and after a change and the numbers compared.
 *
 * <p>Run with {@code mvn verify -Preal-latency}.</p>
 */
class RealLatencyBenchmarkIT {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final long SEED = 20261127L;
    private static final int TRIPS = 200;
    private static final int WARM_UP = 20;

    @Test
    void reportsDoorToDoorLatencyOverAFixedSample() throws Exception {
        Path mta = property("mta.gtfs.path");
        Path lirr = property("lirr.gtfs.path");
        Path osm = property("osm.path");
        Path cache = property("graphhopper.cache.path");
        assumeTrue(Files.isDirectory(mta) && Files.isDirectory(lirr), "frozen GTFS unavailable");

        var properties = new GtfsProperties();
        properties.setFeeds(List.of(new FeedProperties("mta", mta, true), new FeedProperties("lirr", lirr, true)));
        TransitFeedCatalog catalog = new TransitFeedCatalog(new OneBusAwayGtfsLoader(), properties);
        RaptorNetwork network = new RaptorNetworkBuilder().build(catalog);
        var walking = new WalkingProperties();
        try (var graphHopper = new GraphHopperFootpathRouter(osm, cache)) {
            var router = new CachingFootpathRouter(graphHopper, 200_000);
            Stations stations = Stations.of(network);
            StationEntrances entrances = StationEntrances.assign(
                stations,
                OsmEntranceReader.read(osm, osm.toAbsolutePath().getParent().resolve("station-entrances.csv")),
                walking.getMaxEntranceDistanceMeters(),
                walking.getEntranceTieMarginMeters()
            );
            Path mtaStations = osm.toAbsolutePath().getParent().resolve("mta-stations/mta-subway-stations.csv");
            StationAccess access = StationAccess.load(
                stations,
                Files.isRegularFile(mtaStations) ? Optional.of(mtaStations) : Optional.empty(),
                walking.getGtfsReferenceSpeedMetersPerSecond(),
                walking.getStationEntryExitMeters(),
                walking.getStationEntryExitFixedSeconds()
            );
            RaptorTransferGraph transfers = new TransferGraphBuilder(TransferGraphBuilder.Settings.from(walking))
                .build(stations, Optional.of(router), entrances, access);
            var planner = new JourneyPlanner(
                catalog, network, transfers, WalkingNetwork.available(router), walking, entrances, access
            );

            var unpruned = planner.withoutTargetPruning();
            List<PlanRequest> sample = sample(network, stations);
            var unprunedSearches = new ArrayList<Long>();
            var differences = new ArrayList<String>();
            var unreachable = new ArrayList<String>();
            var totals = new ArrayList<Long>();
            var searches = new ArrayList<Long>();
            var walks = new ArrayList<Long>();
            int reachable = 0;
            for (int index = 0; index < sample.size(); index++) {
                long started = System.nanoTime();
                PlanOutcome outcome = planner.plan(sample.get(index));
                long micros = (System.nanoTime() - started) / 1_000;
                if (index < WARM_UP) {
                    continue;
                }
                totals.add(micros);
                searches.add(outcome.diagnostics().searchMillis());
                walks.add(outcome.diagnostics().walkRoutingMillis());
                reachable += outcome.reachable() ? 1 : 0;
                if (!outcome.reachable()) {
                    unreachable.add(describe(sample.get(index)) + " " + outcome.diagnostics());
                }
                PlanOutcome reference = unpruned.plan(sample.get(index));
                unprunedSearches.add(reference.diagnostics().searchMillis());
                if (!outcome.itinerary().equals(reference.itinerary())) {
                    differences.add(describe(sample.get(index)));
                }
            }
            System.out.printf(
                "%nLatency over %d trips (after %d warm-up, seed %d): reachable %d%n"
                    + "  total ms:  p50 %.0f  p90 %.0f  p95 %.0f  max %.0f%n"
                    + "  search ms: p50 %d  p95 %d   walk routing ms: p50 %d  p95 %d%n%n",
                totals.size(), WARM_UP, SEED, reachable,
                percentile(totals, 50) / 1000.0, percentile(totals, 90) / 1000.0,
                percentile(totals, 95) / 1000.0, percentile(totals, 100) / 1000.0,
                percentile(searches, 50), percentile(searches, 95),
                percentile(walks, 50), percentile(walks, 95)
            );
            System.out.printf(
                "Without target pruning: search ms p50 %d  p95 %d; itineraries that differ: %d %s%n",
                percentile(unprunedSearches, 50), percentile(unprunedSearches, 95), differences.size(), differences
            );
            unreachable.stream().limit(30).forEach(line -> System.out.println("  unreachable: " + line));
            assertTrue(differences.isEmpty(), "target pruning changed answers: " + differences);
        }
    }

    /**
     * Pairs of served stations at least 2 km apart; each endpoint is moved 100-600 m
     * from its station in a random direction (so walks are real); departures are
     * random minutes between 06:00 and 22:00 on Thursday 2026-08-13.
     */
    private static List<PlanRequest> sample(RaptorNetwork network, Stations stations) {
        var random = new Random(SEED);
        List<Integer> stationIndexes = new ArrayList<>(stations.platformsByStation().keySet());
        var requests = new ArrayList<PlanRequest>();
        while (requests.size() < TRIPS + WARM_UP) {
            GeoPoint from = stations.stationPoint(stationIndexes.get(random.nextInt(stationIndexes.size())));
            GeoPoint to = stations.stationPoint(stationIndexes.get(random.nextInt(stationIndexes.size())));
            if (from.straightLineMetersTo(to) < 2_000) {
                continue;
            }
            var departAt = ZonedDateTime.of(
                LocalDate.of(2026, 8, 13),
                LocalTime.of(6, 0).plusMinutes(random.nextInt(16 * 60)),
                NEW_YORK
            ).toInstant();
            requests.add(new PlanRequest(
                new PlanPlace.Coordinate(offset(from, random), "origin"),
                new PlanPlace.Coordinate(offset(to, random), "destination"),
                departAt,
                1.33,
                6
            ));
        }
        return requests;
    }

    private static String describe(PlanRequest request) {
        return request.from() + " -> " + request.to() + " at " + request.departAt();
    }

    private static GeoPoint offset(GeoPoint point, Random random) {
        double meters = 100 + random.nextDouble() * 500;
        double bearing = random.nextDouble() * 2 * Math.PI;
        double dLat = meters * Math.cos(bearing) / 111_320.0;
        double dLon = meters * Math.sin(bearing) / (111_320.0 * Math.cos(Math.toRadians(point.latitude())));
        return new GeoPoint(point.latitude() + dLat, point.longitude() + dLon);
    }

    private static long percentile(List<Long> values, int percentile) {
        long[] sorted = values.stream().mapToLong(Long::longValue).sorted().toArray();
        int index = (int) Math.ceil(percentile / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    private static Path property(String name) {
        String value = System.getProperty(name);
        assumeTrue(value != null && !value.isBlank(), "system property " + name + " is not set");
        return Path.of(value);
    }
}
