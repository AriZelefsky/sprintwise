package com.sprintwise.service;

import com.sprintwise.model.FeedScopedId;
import com.sprintwise.walking.GeoPoint;
import java.util.Objects;

/** A journey endpoint: a coordinate (walked to or from) or a GTFS stop or parent station. */
public sealed interface PlanPlace {

    /** A stable label used for walk endpoints and diagnostics. */
    String label();

    record Coordinate(GeoPoint point, String label) implements PlanPlace {
        public Coordinate {
            Objects.requireNonNull(point, "point");
            Objects.requireNonNull(label, "label");
        }
    }

    /** A boardable stop, or a parent station expanding to its boardable platforms, entered with no walk. */
    record Stop(FeedScopedId stopId) implements PlanPlace {
        public Stop {
            Objects.requireNonNull(stopId, "stopId");
        }

        @Override
        public String label() {
            return stopId.toString();
        }
    }
}
