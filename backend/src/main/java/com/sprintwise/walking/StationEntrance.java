package com.sprintwise.walking;

import java.util.Objects;

/**
 * One mapped way into a station, from OpenStreetMap ({@code railway=subway_entrance},
 * {@code railway=train_station_entrance}, or {@code public_transport=entrance}).
 * The name is optional and only used for display.
 */
public record StationEntrance(long osmNodeId, GeoPoint point, String name) {

    public StationEntrance {
        Objects.requireNonNull(point, "point");
        name = name == null || name.isBlank() ? null : name.strip();
    }

    /** Stable key for footpath routers and caches. */
    public String key() {
        return "osm-entrance:" + osmNodeId;
    }

    public WalkEndpoint endpoint() {
        return new WalkEndpoint(key(), point);
    }
}
