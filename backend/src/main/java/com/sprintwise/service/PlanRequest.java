package com.sprintwise.service;

import com.sprintwise.walking.WalkTime;
import java.time.Instant;
import java.util.Objects;

/** One door-to-door, time-only planning request. */
public record PlanRequest(
    PlanPlace from,
    PlanPlace to,
    Instant departAt,
    double walkSpeedMetersPerSecond,
    int maxRounds
) {
    public PlanRequest {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(departAt, "departAt");
        WalkTime.requireSpeed(walkSpeedMetersPerSecond);
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds must be positive");
        }
    }
}
