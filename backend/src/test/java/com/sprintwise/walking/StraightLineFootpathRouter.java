package com.sprintwise.walking;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** Test router: path length is the straight-line distance times a detour factor. */
public final class StraightLineFootpathRouter implements FootpathRouter {

    private final double detourFactor;
    private final AtomicInteger calls = new AtomicInteger();

    public StraightLineFootpathRouter(double detourFactor) {
        this.detourFactor = detourFactor;
    }

    @Override
    public Optional<Footpath> route(WalkEndpoint from, WalkEndpoint to) {
        calls.incrementAndGet();
        double meters = from.point().straightLineMetersTo(to.point()) * detourFactor;
        return Optional.of(new Footpath(meters, FootpathSource.FIXTURE, List.of(from.point(), to.point()), 0, 0));
    }

    public int calls() {
        return calls.get();
    }
}
