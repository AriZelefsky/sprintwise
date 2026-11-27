package com.sprintwise.transfer;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.Stop;
import com.sprintwise.model.TransferRule;
import com.sprintwise.model.TransferType;
import com.sprintwise.raptor.RaptorFeedContext;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.raptor.RaptorTransfer;
import com.sprintwise.raptor.RaptorTransferGraph;
import com.sprintwise.walking.Footpath;
import com.sprintwise.walking.FootpathRouter;
import com.sprintwise.walking.FootpathSource;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.WalkEndpoint;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the immutable {@link RaptorTransferGraph} once at startup.
 *
 * <p>Rules, in precedence order, for two different boardable stops {@code a -> b}:</p>
 * <ol>
 *   <li>A GTFS rule naming those exact stops, else a rule naming their parent
 *   stations. {@code transfer_type=2} becomes an edge whose length is
 *   {@code min_transfer_time} times the reference walking speed; type 1 (timed,
 *   stop-level) is a zero-length edge; type 3 forbids the transfer outright; type 0
 *   adds no constraint and falls through to the next rules.</li>
 *   <li>Same parent station, no rule: the footpath router's path if it reports a
 *   positive length (GraphHopper cannot see inside stations, so it usually returns
 *   about zero), else the default in-station platform change.</li>
 *   <li>Different stations within the straight-line limit (including MTA&harr;LIRR):
 *   a routed GraphHopper footpath between station coordinates, if its routed length
 *   is within the path limit. Station pairs already linked by any GTFS rule are not
 *   street-routed: the agency's rule wins. A provisional fixed allowance for stairs
 *   and fare control is added at each station end.</li>
 * </ol>
 * <p>A provisional fixed floor ({@code minimumTransferSeconds}) applies to every
 * resulting change of vehicle except timed transfers; the router enforces it.</p>
 * <p>Same-stop reboarding slack comes from a type-2 rule whose from and to are that
 * exact stop (for example LIRR {@code 102,102,300} at Jamaica), otherwise from the
 * configured default. A parent-level self rule (MTA {@code 101,101,180}) is read as
 * the time to change between that station's platforms, not as a penalty for
 * staying on one platform.
 * Trip-specific type-1 rules at one stop become timed transfers that waive the
 * slack; other trip-specific rules are ignored and counted.</p>
 */
public final class TransferGraphBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(TransferGraphBuilder.class);
    private static final double MIN_ROUTED_IN_STATION_METERS = 1.0;

    private final double referenceSpeedMetersPerSecond;
    private final int defaultInStationTransferSeconds;
    private final int defaultSameStopReboardSeconds;
    private final double stationEntryExitMeters;
    private final int stationEntryExitFixedSeconds;
    private final int minimumTransferSeconds;
    private final double maxTransferMeters;
    private final double maxTransferPathMeters;

    /**
     * Transfer policy settings. The two fixed-second values are provisional:
     * station entry/exit (equivalent meters plus fixed seconds) is added at each end of a street transfer
     * between stations (stairs, fare control), and {@code minimumTransferSeconds}
     * floors every non-timed change of vehicle.
     */
    public record Settings(
        double referenceSpeedMetersPerSecond,
        int defaultInStationTransferSeconds,
        int defaultSameStopReboardSeconds,
        double stationEntryExitMeters,
        int stationEntryExitFixedSeconds,
        int minimumTransferSeconds,
        double maxTransferMeters,
        double maxTransferPathMeters
    ) {
        public Settings {
            if (referenceSpeedMetersPerSecond <= 0 || defaultInStationTransferSeconds < 0
                || defaultSameStopReboardSeconds < 0 || stationEntryExitMeters < 0
                || stationEntryExitFixedSeconds < 0
                || minimumTransferSeconds < 0 || maxTransferMeters < 0 || maxTransferPathMeters < 0) {
                throw new IllegalArgumentException("Transfer settings must be non-negative");
            }
        }

        public static Settings from(com.sprintwise.config.WalkingProperties walking) {
            return new Settings(
                walking.getGtfsReferenceSpeedMetersPerSecond(),
                walking.getDefaultInStationTransferSeconds(),
                walking.getDefaultSameStopReboardSeconds(),
                walking.getStationEntryExitMeters(),
                walking.getStationEntryExitFixedSeconds(),
                walking.getMinimumTransferSeconds(),
                walking.getMaxTransferMeters(),
                walking.getMaxTransferPathMeters()
            );
        }
    }

    public TransferGraphBuilder(Settings settings) {
        this.referenceSpeedMetersPerSecond = settings.referenceSpeedMetersPerSecond();
        this.defaultInStationTransferSeconds = settings.defaultInStationTransferSeconds();
        this.defaultSameStopReboardSeconds = settings.defaultSameStopReboardSeconds();
        this.stationEntryExitMeters = settings.stationEntryExitMeters();
        this.stationEntryExitFixedSeconds = settings.stationEntryExitFixedSeconds();
        this.minimumTransferSeconds = settings.minimumTransferSeconds();
        this.maxTransferMeters = settings.maxTransferMeters();
        this.maxTransferPathMeters = settings.maxTransferPathMeters();
    }

    /** No same-stop slack, station allowance, or floor: the Stage 2 reboarding rule. */
    public TransferGraphBuilder(
        double referenceSpeedMetersPerSecond,
        int defaultInStationTransferSeconds,
        double maxTransferMeters,
        double maxTransferPathMeters
    ) {
        this(referenceSpeedMetersPerSecond, defaultInStationTransferSeconds, 0,
            maxTransferMeters, maxTransferPathMeters);
    }

    /** No station allowance or floor. */
    public TransferGraphBuilder(
        double referenceSpeedMetersPerSecond,
        int defaultInStationTransferSeconds,
        int defaultSameStopReboardSeconds,
        double maxTransferMeters,
        double maxTransferPathMeters
    ) {
        this(new Settings(referenceSpeedMetersPerSecond, defaultInStationTransferSeconds,
            defaultSameStopReboardSeconds, 0, 0, 0, maxTransferMeters, maxTransferPathMeters));
    }

    /** @param router empty when walking is disabled: only GTFS and in-station defaults apply. */
    public RaptorTransferGraph build(RaptorNetwork network, Optional<FootpathRouter> router) {
        return build(Stations.of(Objects.requireNonNull(network, "network")), router, StationEntrances.none());
    }

    /**
     * @param entrances street transfers between stations route entrance to entrance
     *     where both stations have mapped entrances (Phase 4.3), otherwise from the
     *     station points
     */
    public RaptorTransferGraph build(
        Stations stations,
        Optional<FootpathRouter> router,
        StationEntrances entrances
    ) {
        return build(stations, router, entrances,
            StationAccess.uniform(stationEntryExitMeters, stationEntryExitFixedSeconds));
    }

    /** @param access entry/exit time per station end, by station type (Phase 4.4) */
    public RaptorTransferGraph build(
        Stations stations,
        Optional<FootpathRouter> router,
        StationEntrances entrances,
        StationAccess access
    ) {
        Objects.requireNonNull(stations, "stations");
        Objects.requireNonNull(access, "access");
        Objects.requireNonNull(router, "router");
        Objects.requireNonNull(entrances, "entrances");
        RaptorNetwork network = stations.network();
        Instant started = Instant.now();
        var builder = RaptorTransferGraph.builder(network.stops().size())
            .minimumTransferSeconds(minimumTransferSeconds);
        double defaultReboardMeters = defaultSameStopReboardSeconds * referenceSpeedMetersPerSecond;
        if (defaultReboardMeters > 0) {
            for (int stop = 0; stop < network.stops().size(); stop++) {
                if (network.isServed(stop)) {
                    builder.sameStopReboardMeters(stop, defaultReboardMeters);
                }
            }
        }
        var ruled = new HashMap<Long, RuleChoice>();
        var ruledStationPairs = new HashSet<Long>();
        int ignoredTripRules = 0;

        for (String feedId : network.feedIds()) {
            RaptorFeedContext context = network.feedContext(feedId).orElseThrow();
            for (TransferRule rule : context.feed().transfers()) {
                if (rule.isTripSpecific()) {
                    if (!addTimedTransfer(network, stations, builder, rule)) {
                        ignoredTripRules++;
                    }
                    continue;
                }
                applyStopRule(network, stations, builder, ruled, ruledStationPairs, rule);
            }
        }

        var forbidden = new HashSet<Long>();
        ruled.forEach((pair, choice) -> {
            if (choice.rule().type() == TransferType.NOT_POSSIBLE) {
                forbidden.add(pair);
            } else if (choice.rule().type() != TransferType.RECOMMENDED) {
                builder.addTransfer(new RaptorTransfer(
                    from(pair), to(pair), Footpath.synthetic(choice.meters(), FootpathSource.GTFS_TRANSFER)
                ));
            }
        });

        int inStation = addInStationTransfers(stations, builder, ruled, forbidden, router);
        int street = addStreetTransfers(stations, entrances, access, builder, ruledStationPairs, forbidden, router);

        RaptorTransferGraph graph = builder.build();
        LOG.info(
            "Built transfer graph in {} ms: {} edges {} ({} in-station default/routed pairs, "
                + "{} street station pairs), {} stops with reboard slack, {} timed trip transfers, "
                + "{} trip-specific rules ignored",
            Duration.between(started, Instant.now()).toMillis(),
            graph.transferCount(),
            graph.transferCountsBySource(),
            inStation,
            street,
            graph.stopsWithReboardSlack(),
            graph.timedTransferCount(),
            ignoredTripRules
        );
        return graph;
    }

    private void applyStopRule(
        RaptorNetwork network,
        Stations stations,
        RaptorTransferGraph.Builder builder,
        Map<Long, RuleChoice> ruled,
        Set<Long> ruledStationPairs,
        TransferRule rule
    ) {
        OptionalInt fromIndex = network.stopIndex(rule.fromStopId());
        OptionalInt toIndex = network.stopIndex(rule.toStopId());
        if (fromIndex.isEmpty() || toIndex.isEmpty()) {
            return;
        }
        boolean exactFrom = network.isServed(fromIndex.getAsInt());
        boolean exactTo = network.isServed(toIndex.getAsInt());
        double meters = rule.minTransferTime().orElse(0) * referenceSpeedMetersPerSecond;

        if (fromIndex.getAsInt() == toIndex.getAsInt() && exactFrom) {
            if (rule.type() == TransferType.MINIMUM_TIME) {
                builder.sameStopReboardMeters(fromIndex.getAsInt(), meters);
            }
            return;
        }

        int specificity = (exactFrom ? 1 : 0) + (exactTo ? 1 : 0);
        for (int a : stations.boardableStopsFor(fromIndex.getAsInt())) {
            for (int b : stations.boardableStopsFor(toIndex.getAsInt())) {
                if (a == b) {
                    continue;
                }
                ruledStationPairs.add(pair(stations.stationOf(a), stations.stationOf(b)));
                ruled.merge(pair(a, b), new RuleChoice(rule, specificity, meters), RuleChoice::stronger);
            }
        }
    }

    private static boolean addTimedTransfer(
        RaptorNetwork network,
        Stations stations,
        RaptorTransferGraph.Builder builder,
        TransferRule rule
    ) {
        if (rule.type() != TransferType.TIMED) {
            return false;
        }
        OptionalInt fromStop = network.stopIndex(rule.fromStopId());
        OptionalInt toStop = network.stopIndex(rule.toStopId());
        OptionalInt fromTrip = network.tripIndex(rule.fromTripId());
        OptionalInt toTrip = network.tripIndex(rule.toTripId());
        if (fromStop.isEmpty() || toStop.isEmpty() || fromTrip.isEmpty() || toTrip.isEmpty()
            || fromStop.getAsInt() != toStop.getAsInt()) {
            return false;
        }
        for (int stop : stations.boardableStopsFor(fromStop.getAsInt())) {
            builder.addTimedTransfer(stop, fromTrip.getAsInt(), toTrip.getAsInt());
        }
        return true;
    }

    private int addInStationTransfers(
        Stations stations,
        RaptorTransferGraph.Builder builder,
        Map<Long, RuleChoice> ruled,
        Set<Long> forbidden,
        Optional<FootpathRouter> router
    ) {
        int pairs = 0;
        double defaultMeters = defaultInStationTransferSeconds * referenceSpeedMetersPerSecond;
        for (List<Integer> platforms : stations.platformsByStation().values()) {
            for (int a : platforms) {
                for (int b : platforms) {
                    long key = pair(a, b);
                    if (a == b || forbidden.contains(key) || hasConstrainingRule(ruled.get(key))) {
                        continue;
                    }
                    Footpath path = router
                        .flatMap(r -> r.route(stations.platformEndpoint(a), stations.platformEndpoint(b)))
                        .filter(found -> found.meters() >= MIN_ROUTED_IN_STATION_METERS)
                        .orElseGet(() -> Footpath.synthetic(defaultMeters, FootpathSource.IN_STATION_DEFAULT));
                    builder.addTransfer(new RaptorTransfer(a, b, path));
                    pairs++;
                }
            }
        }
        return pairs;
    }

    private int addStreetTransfers(
        Stations stations,
        StationEntrances entrances,
        StationAccess access,
        RaptorTransferGraph.Builder builder,
        Set<Long> ruledStationPairs,
        Set<Long> forbidden,
        Optional<FootpathRouter> router
    ) {
        if (router.isEmpty()) {
            return 0;
        }
        List<Integer> stationIndexes = new ArrayList<>(stations.platformsByStation().keySet());
        var candidates = new ArrayList<long[]>();
        for (int i = 0; i < stationIndexes.size(); i++) {
            int x = stationIndexes.get(i);
            GeoPoint px = stations.stationPoint(x);
            for (int j = i + 1; j < stationIndexes.size(); j++) {
                int y = stationIndexes.get(j);
                if (ruledStationPairs.contains(pair(x, y)) || ruledStationPairs.contains(pair(y, x))) {
                    continue;
                }
                if (px.straightLineMetersTo(stations.stationPoint(y)) <= maxTransferMeters) {
                    candidates.add(new long[] {x, y});
                }
            }
        }

        FootpathRouter streets = router.orElseThrow();
        List<Optional<Footpath>> paths = candidates.parallelStream()
            .map(c -> shortestStreetPath(stations, entrances, streets, (int) c[0], (int) c[1]))
            .toList();

        int added = 0;
        for (int index = 0; index < candidates.size(); index++) {
            Optional<Footpath> path = paths.get(index)
                .filter(found -> found.meters() <= maxTransferPathMeters);
            if (path.isEmpty()) {
                continue;
            }
            int x = (int) candidates.get(index)[0];
            int y = (int) candidates.get(index)[1];
            // Leaving one station and entering another: two provisional stair/fare allowances.
            // Leaving station x and entering station y; the reverse leaves y and enters x (same total).
            Footpath forward = access.bothEnds(path.get(), x, y);
            Footpath backward = access.bothEnds(path.get(), y, x).reversed();
            for (int a : stations.platformsByStation().get(x)) {
                for (int b : stations.platformsByStation().get(y)) {
                    if (!forbidden.contains(pair(a, b))) {
                        builder.addTransfer(new RaptorTransfer(a, b, forward));
                    }
                    if (!forbidden.contains(pair(b, a))) {
                        builder.addTransfer(new RaptorTransfer(b, a, backward));
                    }
                }
            }
            added++;
        }
        LOG.info(
            "Street-routed {} of {} candidate station pairs within {} m (path limit {} m)",
            added,
            candidates.size(),
            maxTransferMeters,
            maxTransferPathMeters
        );
        return added;
    }

    /** Entrance to entrance where mapped (the two nearest the other station on each side), else station points. */
    private static Optional<Footpath> shortestStreetPath(
        Stations stations,
        StationEntrances entrances,
        FootpathRouter streets,
        int x,
        int y
    ) {
        List<WalkEndpoint> fromX = streetEnds(stations, entrances, x, stations.stationPoint(y));
        List<WalkEndpoint> toY = streetEnds(stations, entrances, y, stations.stationPoint(x));
        Optional<Footpath> best = Optional.empty();
        for (WalkEndpoint a : fromX) {
            for (WalkEndpoint b : toY) {
                if (a.key().equals(b.key())) {
                    continue; // one entrance cannot be both the exit and the entry of a street transfer
                }
                Optional<Footpath> path = streets.route(a, b);
                if (path.isPresent() && (best.isEmpty() || path.get().meters() < best.get().meters())) {
                    best = path;
                }
            }
        }
        if (best.isEmpty() && fromX.stream().anyMatch(a -> toY.stream().anyMatch(b -> a.key().equals(b.key())))) {
            // The stations only share one entrance: route between their points instead.
            best = streets.route(stations.stationEndpoint(x), stations.stationEndpoint(y));
        }
        return best;
    }

    private static List<WalkEndpoint> streetEnds(
        Stations stations,
        StationEntrances entrances,
        int station,
        GeoPoint toward
    ) {
        List<WalkEndpoint> ends = entrances.nearestTo(station, toward, 2).stream()
            .map(com.sprintwise.walking.StationEntrance::endpoint)
            .toList();
        return ends.isEmpty() ? List.of(stations.stationEndpoint(station)) : ends;
    }

    private static boolean hasConstrainingRule(RuleChoice choice) {
        return choice != null && choice.rule().type() != TransferType.RECOMMENDED;
    }

    private static long pair(int from, int to) {
        return ((long) from << 32) | (to & 0xffffffffL);
    }

    private static int from(long pair) {
        return (int) (pair >>> 32);
    }

    private static int to(long pair) {
        return (int) pair;
    }

    /** A rule naming exact stops beats one naming parent stations; ties keep the longer time. */
    private record RuleChoice(TransferRule rule, int specificity, double meters) {
        static RuleChoice stronger(RuleChoice current, RuleChoice candidate) {
            if (candidate.specificity != current.specificity) {
                return candidate.specificity > current.specificity ? candidate : current;
            }
            if (candidate.rule.type() == TransferType.NOT_POSSIBLE) {
                return candidate;
            }
            return candidate.meters > current.meters ? candidate : current;
        }
    }
}
