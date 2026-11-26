package com.sprintwise.walking;

import java.util.Objects;
import java.util.Optional;

/**
 * The application's pedestrian router, or the reason it is unavailable.
 *
 * <p>Like an unavailable GTFS feed, a missing or broken OSM graph does not stop
 * the application: exact-stop transit routing keeps working with GTFS-derived
 * and default in-station transfers, and coordinate requests fail with a
 * structured error.</p>
 */
public final class WalkingNetwork implements AutoCloseable {

    private final FootpathRouter router;
    private final PointSnapper snapper;
    private final String unavailableReason;
    private final AutoCloseable resource;

    private WalkingNetwork(
        FootpathRouter router,
        PointSnapper snapper,
        String unavailableReason,
        AutoCloseable resource
    ) {
        this.router = router;
        this.snapper = snapper;
        this.unavailableReason = unavailableReason;
        this.resource = resource;
    }

    public static WalkingNetwork available(
        FootpathRouter router,
        PointSnapper snapper,
        AutoCloseable resource
    ) {
        return new WalkingNetwork(Objects.requireNonNull(router, "router"), snapper, null, resource);
    }

    public static WalkingNetwork available(FootpathRouter router, AutoCloseable resource) {
        return available(router, null, resource);
    }

    public static WalkingNetwork available(FootpathRouter router) {
        return available(router, null, null);
    }

    public static WalkingNetwork unavailable(String reason) {
        return new WalkingNetwork(null, null, Objects.requireNonNull(reason, "reason"), null);
    }

    public boolean isAvailable() {
        return router != null;
    }

    public Optional<FootpathRouter> router() {
        return Optional.ofNullable(router);
    }

    /** Present when the street graph can also measure snap distances (GraphHopper). */
    public Optional<PointSnapper> snapper() {
        return Optional.ofNullable(snapper);
    }

    public FootpathRouter requireRouter() {
        if (router == null) {
            throw new WalkingUnavailableException(unavailableReason);
        }
        return router;
    }

    public Optional<String> unavailableReason() {
        return Optional.ofNullable(unavailableReason);
    }

    @Override
    public void close() throws Exception {
        if (resource != null) {
            resource.close();
        }
    }
}
