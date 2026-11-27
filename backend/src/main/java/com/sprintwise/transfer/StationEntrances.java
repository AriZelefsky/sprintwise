package com.sprintwise.transfer;

import com.sprintwise.walking.GeoPoint;
import com.sprintwise.walking.StationEntrance;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * OSM entrances assigned to stations (ROUTING-PLAN Phase 4.3).
 *
 * <p>Each entrance goes to its nearest station within {@code maxDistanceMeters}
 * (straight line to the station's point), and also to any other station whose
 * distance is within {@code tieMarginMeters} of that nearest one. The production
 * margin is 0 (nearest only): a shared entrance between two separate stations
 * would make the street transfer between them 0 m.
 * Matching is by location only: OSM tags Grand Central Madison and Penn Station
 * LIRR entrances as subway entrances.</p>
 */
public final class StationEntrances {

    private static final Logger LOG = LoggerFactory.getLogger(StationEntrances.class);

    private final Map<Integer, List<StationEntrance>> byStation;

    private StationEntrances(Map<Integer, List<StationEntrance>> byStation) {
        this.byStation = Map.copyOf(byStation);
    }

    public static StationEntrances none() {
        return new StationEntrances(Map.of());
    }

    public static StationEntrances assign(
        Stations stations,
        List<StationEntrance> entrances,
        double maxDistanceMeters,
        double tieMarginMeters
    ) {
        Objects.requireNonNull(stations, "stations");
        Objects.requireNonNull(entrances, "entrances");
        List<Integer> stationIndexes = List.copyOf(stations.platformsByStation().keySet());
        var assigned = new HashMap<Integer, List<StationEntrance>>();
        int unassigned = 0;
        for (StationEntrance entrance : entrances) {
            double nearest = Double.POSITIVE_INFINITY;
            int nearestIndex = -1;
            var distances = new double[stationIndexes.size()];
            for (int index = 0; index < stationIndexes.size(); index++) {
                distances[index] = entrance.point().straightLineMetersTo(
                    stations.stationPoint(stationIndexes.get(index))
                );
                if (distances[index] < nearest) {
                    nearest = distances[index];
                    nearestIndex = index; // exact ties keep the lowest station index
                }
            }
            if (nearest > maxDistanceMeters) {
                unassigned++;
                continue;
            }
            for (int index = 0; index < stationIndexes.size(); index++) {
                boolean shared = tieMarginMeters > 0
                    && distances[index] <= maxDistanceMeters
                    && distances[index] <= nearest + tieMarginMeters;
                if (index == nearestIndex || shared) {
                    assigned.computeIfAbsent(stationIndexes.get(index), ignored -> new ArrayList<>()).add(entrance);
                }
            }
        }
        var frozen = new HashMap<Integer, List<StationEntrance>>();
        assigned.forEach((station, list) -> frozen.put(
            station,
            list.stream().sorted(Comparator.comparingLong(StationEntrance::osmNodeId)).toList()
        ));
        long covered = stationIndexes.stream().filter(frozen::containsKey).count();
        LOG.info(
            "Assigned {} of {} OSM entrances to stations ({} unmatched beyond {} m); {} of {} stations have entrances",
            entrances.size() - unassigned,
            entrances.size(),
            unassigned,
            Math.round(maxDistanceMeters),
            covered,
            stationIndexes.size()
        );
        return new StationEntrances(frozen);
    }

    public List<StationEntrance> of(int stationIndex) {
        return byStation.getOrDefault(stationIndex, List.of());
    }

    public boolean hasEntrances(int stationIndex) {
        return byStation.containsKey(stationIndex);
    }

    /** Up to {@code limit} of the station's entrances nearest to a point. */
    public List<StationEntrance> nearestTo(int stationIndex, GeoPoint point, int limit) {
        return of(stationIndex).stream()
            .sorted(Comparator.comparingDouble((StationEntrance entrance) ->
                entrance.point().straightLineMetersTo(point)).thenComparingLong(StationEntrance::osmNodeId))
            .limit(limit)
            .toList();
    }
}
