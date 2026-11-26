package com.sprintwise.raptor;

import com.sprintwise.walking.Footpath;
import java.util.Optional;

/**
 * Leaving the network after the last ride. An exact-stop destination is a
 * zero-second egress with no footpath; a coordinate destination has a routed walk.
 */
public record RaptorEgress(int stopIndex, int durationSeconds, Footpath footpath) {

    public RaptorEgress {
        if (stopIndex < 0) {
            throw new IllegalArgumentException("Egress stop index must not be negative");
        }
        if (durationSeconds < 0) {
            throw new IllegalArgumentException("Egress duration must not be negative");
        }
    }

    public static RaptorEgress atStop(int stopIndex) {
        return new RaptorEgress(stopIndex, 0, null);
    }

    public Optional<Footpath> walk() {
        return Optional.ofNullable(footpath);
    }

    /**
     * True when leaving requires walking. A walking egress may only follow a ride
     * (no walk-to-walk), while arriving at an exact destination stop on foot after
     * a transfer walk is allowed.
     */
    public boolean isWalk() {
        return footpath != null || durationSeconds > 0;
    }
}
