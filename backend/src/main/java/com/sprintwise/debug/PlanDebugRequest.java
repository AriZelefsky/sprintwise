package com.sprintwise.debug;

/** Raw HTTP request for one door-to-door, time-only plan. */
public record PlanDebugRequest(
    Place from,
    Place to,
    String departAt,
    Double walkSpeedMetersPerSecond,
    Integer maxRounds,
    Boolean includeGeometry
) {

    /** Exactly one of a namespaced {@code stopId} or a {@code lat}/{@code lon} pair. */
    public record Place(String stopId, Double lat, Double lon, String name) {}
}
