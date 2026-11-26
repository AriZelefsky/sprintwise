package com.sprintwise.raptor;

import com.sprintwise.walking.Footpath;
import java.util.Optional;

/**
 * Reaching a boardable stop before the first ride. An exact-stop origin is a
 * zero-second access with no footpath; a coordinate origin has a routed walk.
 */
public record RaptorAccess(int stopIndex, int durationSeconds, Footpath footpath) {

    public RaptorAccess {
        if (stopIndex < 0) {
            throw new IllegalArgumentException("Access stop index must not be negative");
        }
        if (durationSeconds < 0) {
            throw new IllegalArgumentException("Access duration must not be negative");
        }
    }

    public static RaptorAccess atStop(int stopIndex) {
        return new RaptorAccess(stopIndex, 0, null);
    }

    public Optional<Footpath> walk() {
        return Optional.ofNullable(footpath);
    }

    /** True when the rider walks (a leg is shown), as opposed to starting at the stop. */
    public boolean isWalk() {
        return footpath != null || durationSeconds > 0;
    }
}
