package com.sprintwise.walking;

/** A request needs street walking, but the GraphHopper foot graph is not available. */
public final class WalkingUnavailableException extends RuntimeException {

    public WalkingUnavailableException(String reason) {
        super("Street walking is unavailable: " + reason);
    }
}
