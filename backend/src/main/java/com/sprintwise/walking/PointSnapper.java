package com.sprintwise.walking;

/** Measures how far a point is from the walkable street graph. */
public interface PointSnapper {

    /** Meters to the nearest walkable edge, or {@link Double#POSITIVE_INFINITY} when nothing is in range. */
    double snapMeters(GeoPoint point);
}
