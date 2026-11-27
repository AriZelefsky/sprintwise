package com.sprintwise.transfer;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.model.Stop;
import com.sprintwise.raptor.RaptorNetwork;
import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.WalkEndpoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;

/**
 * Served platforms grouped by station: a stop's parent station when the network
 * has one, otherwise the stop itself (every LIRR stop, for example). Immutable
 * after construction; shared by the transfer graph, the planner, and diagnostics.
 */
public final class Stations {

    private final RaptorNetwork network;
    private final int[] stationOfStop;
    private final TreeMap<Integer, List<Integer>> platformsByStation;
    private final Map<Integer, List<Integer>> childrenByParent;

    private Stations(RaptorNetwork network) {
        this.network = network;
        int count = network.stops().size();
        this.stationOfStop = new int[count];
        var platforms = new TreeMap<Integer, List<Integer>>();
        var children = new HashMap<Integer, List<Integer>>();
        for (int index = 0; index < count; index++) {
            stationOfStop[index] = index;
            if (!network.isServed(index)) {
                continue;
            }
            Stop stop = network.stop(index);
            int station = index;
            FeedScopedId parentId = stop.parentStationId();
            if (parentId != null) {
                OptionalInt parent = network.stopIndex(parentId);
                if (parent.isPresent()) {
                    station = parent.getAsInt();
                    children.computeIfAbsent(station, ignored -> new ArrayList<>()).add(index);
                }
            }
            stationOfStop[index] = station;
            platforms.computeIfAbsent(station, ignored -> new ArrayList<>()).add(index);
        }
        var frozen = new TreeMap<Integer, List<Integer>>();
        platforms.forEach((station, list) -> frozen.put(station, List.copyOf(list)));
        this.platformsByStation = frozen;
        var frozenChildren = new HashMap<Integer, List<Integer>>();
        children.forEach((parent, list) -> frozenChildren.put(parent, List.copyOf(list)));
        this.childrenByParent = Map.copyOf(frozenChildren);
    }

    public static Stations of(RaptorNetwork network) {
        return new Stations(Objects.requireNonNull(network, "network"));
    }

    public RaptorNetwork network() {
        return network;
    }

    /** The station a stop belongs to (itself when it has no parent in the network). */
    public int stationOf(int stopIndex) {
        return stationOfStop[stopIndex];
    }

    /** Station index -> its served platforms, in index order. */
    public Map<Integer, List<Integer>> platformsByStation() {
        return java.util.Collections.unmodifiableMap(platformsByStation);
    }

    public List<Integer> platformsOf(int stationIndex) {
        return platformsByStation.getOrDefault(stationIndex, List.of());
    }

    /** A boardable stop is itself; a parent station expands to its served children. */
    public List<Integer> boardableStopsFor(int stopIndex) {
        if (network.isServed(stopIndex)) {
            return List.of(stopIndex);
        }
        return childrenByParent.getOrDefault(stopIndex, List.of());
    }

    public GeoPoint stationPoint(int stationIndex) {
        return point(network.stop(stationIndex));
    }

    public WalkEndpoint stationEndpoint(int stationIndex) {
        return new WalkEndpoint(network.stop(stationIndex).id().toString(), stationPoint(stationIndex));
    }

    public WalkEndpoint platformEndpoint(int stopIndex) {
        Stop stop = network.stop(stopIndex);
        return new WalkEndpoint(stop.id().toString(), point(stop));
    }

    private static GeoPoint point(Stop stop) {
        return new GeoPoint(stop.latitude(), stop.longitude());
    }
}
