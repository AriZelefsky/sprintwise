package com.sprintwise.walking;

import java.util.Objects;

/**
 * One end of a requested walk. The key is a stable label (a feed-scoped stop ID
 * such as {@code mta:127}, or a request label such as {@code origin}) so that
 * test routers can answer by identity; GraphHopper uses only the point.
 */
public record WalkEndpoint(String key, GeoPoint point) {

    public WalkEndpoint {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(point, "point");
    }
}
