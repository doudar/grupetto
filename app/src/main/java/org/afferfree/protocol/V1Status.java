package org.afferfree.protocol;

/** One coherent original Bike sample. Power uses BikeData hundredths of a watt. */
public final class V1Status {
    public final int rpm, powerRaw, resistance, adc;

    V1Status(int rpm, int powerRaw, int resistance, int adc) {
        if (rpm < 0 || rpm > 199 || powerRaw < 0 || powerRaw > 200_000
                || resistance < 0 || resistance > 100) {
            throw new IllegalArgumentException("Original Bike reading outside sensor range");
        }
        this.rpm = rpm;
        this.powerRaw = powerRaw;
        this.resistance = resistance;
        this.adc = adc;
    }
}
