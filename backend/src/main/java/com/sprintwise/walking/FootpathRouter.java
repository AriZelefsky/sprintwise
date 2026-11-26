package com.sprintwise.walking;

import java.util.Optional;

/**
 * Finds a pedestrian path between two endpoints. Implementations must be
 * thread-safe; the transfer-graph builder and planner call them in parallel.
 */
public interface FootpathRouter {

    /** Empty when no walkable connection exists (for example, a snap failure). */
    Optional<Footpath> route(WalkEndpoint from, WalkEndpoint to);
}
