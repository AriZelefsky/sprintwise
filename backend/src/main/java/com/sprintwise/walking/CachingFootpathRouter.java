package com.sprintwise.walking;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Memoizes speed-independent footpaths by endpoint coordinates (rounded to about
 * one meter). Because paths do not depend on walking speed, one cached path
 * serves every request. The cache is cleared wholesale if it grows past its cap.
 */
public final class CachingFootpathRouter implements FootpathRouter {

    private static final double COORDINATE_SCALE = 100_000.0;

    private final FootpathRouter delegate;
    private final int maxEntries;
    private final ConcurrentHashMap<Key, Optional<Footpath>> cache = new ConcurrentHashMap<>();

    public CachingFootpathRouter(FootpathRouter delegate, int maxEntries) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be positive");
        }
        this.maxEntries = maxEntries;
    }

    @Override
    public Optional<Footpath> route(WalkEndpoint from, WalkEndpoint to) {
        if (cache.size() >= maxEntries) {
            cache.clear();
        }
        return cache.computeIfAbsent(
            new Key(round(from.point().latitude()), round(from.point().longitude()),
                round(to.point().latitude()), round(to.point().longitude())),
            ignored -> delegate.route(from, to)
        );
    }

    public int size() {
        return cache.size();
    }

    public FootpathRouter delegate() {
        return delegate;
    }

    private static long round(double coordinate) {
        return Math.round(coordinate * COORDINATE_SCALE);
    }

    private record Key(long fromLat, long fromLon, long toLat, long toLon) {}
}
