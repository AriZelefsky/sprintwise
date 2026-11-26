package com.sprintwise.diagnostics;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.Stop;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.PointSnapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How far each served station's coordinate is from the walkable street graph
 * (ROUTING-PLAN Phase 4.2).
 *
 * <p>A station is a served stop's parent station when the network has one,
 * otherwise the stop itself (every LIRR stop). Its coordinate is the one walks
 * and street transfers start from. A large snap distance means GraphHopper starts
 * the walk from a street far from the station, so walking times there are
 * suspect; an infinite distance means nothing walkable is in range.</p>
 *
 * <p>Not detected here: a point that is close to <em>a</em> street but on the
 * wrong side of tracks or a highway (Woodmere LIRR). That needs entrance-level
 * modeling (Phase 4.3).</p>
 */
public final class StationSnapReport {

    private static final Logger LOG = LoggerFactory.getLogger(StationSnapReport.class);
    private static final int MAX_LOGGED_WARNINGS = 50;

    /** One measured station. {@code snapMeters} is infinite when unsnappable. */
    public record Entry(
        FeedScopedId stationId,
        String name,
        double latitude,
        double longitude,
        double snapMeters,
        int servedStopCount
    ) {
        public boolean unsnappable() {
            return Double.isInfinite(snapMeters);
        }
    }

    private final double thresholdMeters;
    private final List<Entry> entries;
    private final List<Entry> flagged;
    private final String unavailableReason;

    private StationSnapReport(double thresholdMeters, List<Entry> entries, String unavailableReason) {
        this.thresholdMeters = thresholdMeters;
        this.unavailableReason = unavailableReason;
        this.entries = entries.stream()
            .sorted(Comparator.comparingDouble(Entry::snapMeters).reversed()
                .thenComparing(Entry::stationId))
            .toList();
        this.flagged = this.entries.stream()
            .filter(entry -> entry.snapMeters() > thresholdMeters)
            .toList();
    }

    /** Measures every served station once. */
    public static StationSnapReport measure(
        RaptorNetwork network,
        PointSnapper snapper,
        double thresholdMeters
    ) {
        Objects.requireNonNull(network, "network");
        Objects.requireNonNull(snapper, "snapper");
        if (!Double.isFinite(thresholdMeters) || thresholdMeters < 0) {
            throw new IllegalArgumentException("thresholdMeters must be finite and non-negative");
        }
        var servedByStation = new TreeMap<Integer, Integer>();
        for (int stopIndex = 0; stopIndex < network.stops().size(); stopIndex++) {
            if (network.isServed(stopIndex)) {
                servedByStation.merge(stationOf(network, stopIndex), 1, Integer::sum);
            }
        }
        var entries = new ArrayList<Entry>(servedByStation.size());
        servedByStation.forEach((stationIndex, servedStops) -> {
            Stop station = network.stop(stationIndex);
            double snap = snapper.snapMeters(new GeoPoint(station.latitude(), station.longitude()));
            entries.add(new Entry(
                station.id(),
                station.name(),
                station.latitude(),
                station.longitude(),
                snap,
                servedStops
            ));
        });
        return new StationSnapReport(thresholdMeters, entries, null);
    }

    /** No street graph to measure against (walking disabled or failed to load). */
    public static StationSnapReport unavailable(String reason) {
        return new StationSnapReport(0, List.of(), Objects.requireNonNull(reason, "reason"));
    }

    public boolean isAvailable() {
        return unavailableReason == null;
    }

    public java.util.Optional<String> unavailableReason() {
        return java.util.Optional.ofNullable(unavailableReason);
    }

    private static int stationOf(RaptorNetwork network, int stopIndex) {
        FeedScopedId parent = network.stop(stopIndex).parentStationId();
        if (parent == null) {
            return stopIndex;
        }
        OptionalInt parentIndex = network.stopIndex(parent);
        return parentIndex.isPresent() ? parentIndex.getAsInt() : stopIndex;
    }

    public double thresholdMeters() {
        return thresholdMeters;
    }

    /** Every measured station, worst first. */
    public List<Entry> entries() {
        return entries;
    }

    /** Stations farther than the threshold from the walkable graph (including unsnappable), worst first. */
    public List<Entry> flagged() {
        return flagged;
    }

    public long unsnappableCount() {
        return entries.stream().filter(Entry::unsnappable).count();
    }

    /** The given percentile (0–100) of finite snap distances, or 0 when there are none. */
    public double percentileMeters(double percentile) {
        double[] finite = entries.stream()
            .mapToDouble(Entry::snapMeters)
            .filter(Double::isFinite)
            .sorted()
            .toArray();
        if (finite.length == 0) {
            return 0;
        }
        int index = (int) Math.ceil(percentile / 100.0 * finite.length) - 1;
        return finite[Math.max(0, Math.min(finite.length - 1, index))];
    }

    /** Logs a one-line summary and a warning per flagged station (capped). */
    public StationSnapReport log() {
        if (!isAvailable()) {
            LOG.info("Station snap report skipped: {}", unavailableReason);
            return this;
        }
        LOG.info(
            "Station snap report: {} stations; median {} m, 95th percentile {} m; {} beyond {} m, {} unsnappable",
            entries.size(),
            Math.round(percentileMeters(50)),
            Math.round(percentileMeters(95)),
            flagged.size(),
            Math.round(thresholdMeters),
            unsnappableCount()
        );
        flagged.stream().limit(MAX_LOGGED_WARNINGS).forEach(entry -> LOG.warn(
            "Station {} ({}) at {},{} is {} from the walkable street graph",
            entry.stationId(),
            entry.name(),
            entry.latitude(),
            entry.longitude(),
            entry.unsnappable() ? "unsnappable" : Math.round(entry.snapMeters()) + " m"
        ));
        if (flagged.size() > MAX_LOGGED_WARNINGS) {
            LOG.warn("... and {} more; see GET /debug/stations/snap-report", flagged.size() - MAX_LOGGED_WARNINGS);
        }
        return this;
    }
}
