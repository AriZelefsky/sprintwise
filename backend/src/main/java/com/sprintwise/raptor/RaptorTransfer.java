package com.sprintwise.raptor;

import com.sprintwise.walking.Footpath;
import java.util.Objects;

/**
 * A directed walk between two different boardable stops. Its length is stored in
 * meters and turned into seconds with each request's walking speed.
 */
public record RaptorTransfer(int fromStopIndex, int toStopIndex, Footpath footpath) {

    public RaptorTransfer {
        if (fromStopIndex < 0 || toStopIndex < 0) {
            throw new IllegalArgumentException("Transfer stop indexes must not be negative");
        }
        if (fromStopIndex == toStopIndex) {
            throw new IllegalArgumentException(
                "Same-stop reboarding is a stop slack, not a transfer edge"
            );
        }
        Objects.requireNonNull(footpath, "footpath");
    }

    public double meters() {
        return footpath.meters();
    }
}
