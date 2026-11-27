package com.sprintwise.walking;

/** The SprintWise speed model: walking seconds from GraphHopper meters and the user's speed. */
public final class WalkTime {

    public static final double MIN_SPEED_METERS_PER_SECOND = 0.3;
    public static final double MAX_SPEED_METERS_PER_SECOND = 3.0;

    private WalkTime() {}

    /**
     * Whole seconds, rounded up so a walk is never shorter than the distance allows.
     * A tiny epsilon keeps exact divisions (120 m at 1 m/s) from rounding up to 121 s.
     */
    public static int seconds(double meters, double speedMetersPerSecond) {
        requireSpeed(speedMetersPerSecond);
        if (!Double.isFinite(meters) || meters < 0) {
            throw new IllegalArgumentException("meters must be finite and non-negative");
        }
        return (int) Math.ceil(meters / speedMetersPerSecond - 1e-9);
    }

    /** Walking seconds for a footpath: its street and station-access meters at this speed, plus fixed seconds. */
    public static int seconds(Footpath path, double speedMetersPerSecond) {
        return seconds(path.walkedMeters(), speedMetersPerSecond) + path.fixedSeconds();
    }

    public static double requireSpeed(double speedMetersPerSecond) {
        if (!Double.isFinite(speedMetersPerSecond)
            || speedMetersPerSecond < MIN_SPEED_METERS_PER_SECOND
            || speedMetersPerSecond > MAX_SPEED_METERS_PER_SECOND) {
            throw new IllegalArgumentException(
                "walking speed must be between " + MIN_SPEED_METERS_PER_SECOND + " and "
                    + MAX_SPEED_METERS_PER_SECOND + " m/s; received " + speedMetersPerSecond
            );
        }
        return speedMetersPerSecond;
    }
}
