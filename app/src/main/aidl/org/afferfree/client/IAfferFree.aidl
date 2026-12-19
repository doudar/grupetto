package org.afferfree.client;

import android.os.Bundle;
import org.afferfree.client.IMetricsListener;

/** Stable API for a single active machine. Append new methods to preserve transaction numbers. */
interface IAfferFree {
    /** Null when offline or when the latest sample has expired. */
    @nullable Bundle getLatest();
    void subscribe(IMetricsListener listener);
    void unsubscribe(IMetricsListener listener);

    // Bike+. Values use the controller's native units.
    void setResistance(int percent);
    // Keep the first four v0.3.0 transaction numbers. Grupetto uses no other controls.
}
