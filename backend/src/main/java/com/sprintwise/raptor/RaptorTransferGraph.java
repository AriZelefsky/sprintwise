package com.sprintwise.raptor;

import com.sprintwise.walking.FootpathSource;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Immutable walking and reboarding rules between boardable stops.
 *
 * <ul>
 *   <li><b>Transfer edges</b> connect two different stops (another platform,
 *   another station, or another feed). A rider may take exactly one edge after
 *   alighting and before boarding again; walk-to-walk chaining is not allowed.</li>
 *   <li><b>Same-stop reboarding</b> needs an equivalent walking distance before
 *   another trip may be boarded at the stop where the rider alighted (zero unless
 *   GTFS names that exact stop with a minimum time, such as LIRR Jamaica).</li>
 *   <li><b>Timed transfers</b> (GTFS {@code transfer_type=1} between two specific
 *   trips) waive that slack for the named trip pair.</li>
 *   <li><b>Minimum transfer seconds</b> is a fixed floor on every change of vehicle,
 *   walked or same-stop, except timed transfers (the departing train is held).</li>
 * </ul>
 */
public final class RaptorTransferGraph {

    private static final int[] NO_TRIPS = new int[0];

    private final RaptorTransfer[][] transfersByFromStop;
    private final double[] sameStopReboardMeters;
    private final Map<Long, int[]> timedTargets;
    private final Map<FootpathSource, Integer> transferCountsBySource;
    private final int timedTransferCount;
    private final int minimumTransferSeconds;

    private RaptorTransferGraph(Builder builder) {
        int stopCount = builder.stopCount;
        this.transfersByFromStop = new RaptorTransfer[stopCount][];
        var counts = new EnumMap<FootpathSource, Integer>(FootpathSource.class);
        for (int stop = 0; stop < stopCount; stop++) {
            Map<Integer, RaptorTransfer> byTarget = builder.edges.get(stop);
            if (byTarget == null) {
                transfersByFromStop[stop] = new RaptorTransfer[0];
                continue;
            }
            RaptorTransfer[] edges = byTarget.values().stream()
                .sorted(Comparator.comparingInt(RaptorTransfer::toStopIndex))
                .toArray(RaptorTransfer[]::new);
            for (RaptorTransfer edge : edges) {
                counts.merge(edge.footpath().source(), 1, Integer::sum);
            }
            transfersByFromStop[stop] = edges;
        }
        this.sameStopReboardMeters = builder.sameStopReboardMeters.clone();
        var timed = new HashMap<Long, int[]>();
        int timedCount = 0;
        for (Map.Entry<Long, TreeSet<Integer>> entry : builder.timed.entrySet()) {
            int[] targets = entry.getValue().stream().mapToInt(Integer::intValue).toArray();
            timed.put(entry.getKey(), targets);
            timedCount += targets.length;
        }
        this.timedTargets = Map.copyOf(timed);
        this.transferCountsBySource = Collections.unmodifiableMap(counts);
        this.timedTransferCount = timedCount;
        this.minimumTransferSeconds = builder.minimumTransferSeconds;
    }

    /** No transfer edges, zero reboarding slack: the Stage 2 exact-stop behavior. */
    public static RaptorTransferGraph none(int stopCount) {
        return builder(stopCount).build();
    }

    public static Builder builder(int stopCount) {
        return new Builder(stopCount);
    }

    public int stopCount() {
        return transfersByFromStop.length;
    }

    public List<RaptorTransfer> transfersFrom(int stopIndex) {
        return List.of(transfersByFromStop[stopIndex]);
    }

    RaptorTransfer[] transferArrayFrom(int stopIndex) {
        return transfersByFromStop[stopIndex];
    }

    public double sameStopReboardMeters(int stopIndex) {
        return sameStopReboardMeters[stopIndex];
    }

    /** Trip indexes that a rider arriving on {@code fromTripIndex} may board here with no slack. */
    public int[] timedTransferTargets(int stopIndex, int fromTripIndex) {
        int[] targets = timedTargets.get(key(stopIndex, fromTripIndex));
        return targets == null ? NO_TRIPS : targets;
    }

    /** Fixed floor on every non-timed change of vehicle; zero reproduces Stage 2. */
    public int minimumTransferSeconds() {
        return minimumTransferSeconds;
    }

    public int transferCount() {
        return Arrays.stream(transfersByFromStop).mapToInt(edges -> edges.length).sum();
    }

    public Map<FootpathSource, Integer> transferCountsBySource() {
        return transferCountsBySource;
    }

    public int timedTransferCount() {
        return timedTransferCount;
    }

    public int stopsWithReboardSlack() {
        return (int) Arrays.stream(sameStopReboardMeters).filter(meters -> meters > 0).count();
    }

    private static long key(int stopIndex, int tripIndex) {
        return ((long) stopIndex << 32) | (tripIndex & 0xffffffffL);
    }

    /** Mutable, single-threaded builder. Duplicate edges keep the shorter footpath. */
    public static final class Builder {

        private final int stopCount;
        private final Map<Integer, Map<Integer, RaptorTransfer>> edges = new HashMap<>();
        private final double[] sameStopReboardMeters;
        private final Map<Long, TreeSet<Integer>> timed = new HashMap<>();
        private int minimumTransferSeconds;

        private Builder(int stopCount) {
            if (stopCount < 0) {
                throw new IllegalArgumentException("stopCount must not be negative");
            }
            this.stopCount = stopCount;
            this.sameStopReboardMeters = new double[stopCount];
        }

        public Builder addTransfer(RaptorTransfer transfer) {
            requireStop(transfer.fromStopIndex());
            requireStop(transfer.toStopIndex());
            edges.computeIfAbsent(transfer.fromStopIndex(), ignored -> new HashMap<>())
                .merge(transfer.toStopIndex(), transfer, (existing, candidate) ->
                    candidate.meters() < existing.meters() ? candidate : existing
                );
            return this;
        }

        public Builder sameStopReboardMeters(int stopIndex, double meters) {
            requireStop(stopIndex);
            if (!Double.isFinite(meters) || meters < 0) {
                throw new IllegalArgumentException("Reboard meters must be finite and non-negative");
            }
            sameStopReboardMeters[stopIndex] = meters;
            return this;
        }

        public Builder addTimedTransfer(int stopIndex, int fromTripIndex, int toTripIndex) {
            requireStop(stopIndex);
            if (fromTripIndex < 0 || toTripIndex < 0) {
                throw new IllegalArgumentException("Timed-transfer trip indexes must not be negative");
            }
            timed.computeIfAbsent(key(stopIndex, fromTripIndex), ignored -> new TreeSet<>())
                .add(toTripIndex);
            return this;
        }

        public Builder minimumTransferSeconds(int seconds) {
            if (seconds < 0) {
                throw new IllegalArgumentException("Minimum transfer seconds must not be negative");
            }
            this.minimumTransferSeconds = seconds;
            return this;
        }

        public RaptorTransferGraph build() {
            return new RaptorTransferGraph(this);
        }

        private void requireStop(int stopIndex) {
            if (stopIndex < 0 || stopIndex >= stopCount) {
                throw new IllegalArgumentException("Unknown RAPTOR stop index " + stopIndex);
            }
        }
    }
}
