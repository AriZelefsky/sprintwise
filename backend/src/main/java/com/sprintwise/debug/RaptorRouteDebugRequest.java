package com.sprintwise.debug;

/** Raw HTTP request fields for one exact-stop RAPTOR query (transit plus transfer walks). */
public record RaptorRouteDebugRequest(
    String fromStopId,
    String toStopId,
    String departAt,
    Integer maxRounds,
    Double walkSpeedMetersPerSecond
) {

    /** Stage 2 shape: transfers use the configured default walking speed. */
    public RaptorRouteDebugRequest(String fromStopId, String toStopId, String departAt, Integer maxRounds) {
        this(fromStopId, toStopId, departAt, maxRounds, null);
    }
}
