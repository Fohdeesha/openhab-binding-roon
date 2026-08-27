/**
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.roon.internal.api;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.JsonObject;

/**
 * An output's volume control state. Only volume-capable outputs carry one at all, and the scale depends on the
 * device: type {@code number} (typically 0..100), {@code db} (e.g. -80..0), or {@code incremental}
 * (up/down steps only — no absolute value or range).
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonVolume {

    private final @Nullable String type;
    private final @Nullable Double min;
    private final @Nullable Double max;
    private final @Nullable Double value;
    private final @Nullable Double step;
    private final boolean muted;

    RoonVolume(@Nullable String type, @Nullable Double min, @Nullable Double max, @Nullable Double value,
            @Nullable Double step, boolean muted) {
        this.type = type;
        this.min = min;
        this.max = max;
        this.value = value;
        this.step = step;
        this.muted = muted;
    }

    /** Parses a {@code volume} object. */
    static RoonVolume fromJson(JsonObject json) {
        return new RoonVolume(JsonFields.string(json, "type"), JsonFields.decimal(json, "min"),
                JsonFields.decimal(json, "max"), JsonFields.decimal(json, "value"), JsonFields.decimal(json, "step"),
                JsonFields.bool(json, "is_muted", false));
    }

    /** Returns the scale type: {@code number}, {@code db}, or {@code incremental}; {@code null} if unstated. */
    public @Nullable String getType() {
        return type;
    }

    /** Returns the lowest settable value in the output's native scale, or {@code null} if it has no range. */
    public @Nullable Double getMin() {
        return min;
    }

    /** Returns the highest settable value in the output's native scale, or {@code null} if it has no range. */
    public @Nullable Double getMax() {
        return max;
    }

    /** Returns the current value in the output's native scale, or {@code null} if it has none. */
    public @Nullable Double getValue() {
        return value;
    }

    /** Returns the device's step size in its native scale, or {@code null} if unstated. */
    public @Nullable Double getStep() {
        return step;
    }

    /** Returns whether the output is muted. */
    public boolean isMuted() {
        return muted;
    }

    /**
     * Returns the current value mapped onto 0..100, or {@code null} when the scale does not permit it —
     * an {@code incremental} control has no absolute value to map.
     */
    public @Nullable Integer asPercent() {
        Double min = this.min;
        Double max = this.max;
        Double value = this.value;
        if (min == null || max == null || value == null || max <= min) {
            return null;
        }
        long percent = Math.round((value - min) / (max - min) * 100.0);
        return (int) Math.max(0, Math.min(100, percent));
    }

    /**
     * Maps a 0..100 percentage onto the output's native scale — the value an absolute volume change takes.
     * A device stepping in whole numbers gets a whole number; fractional-stepped devices take the exact
     * scaled value, which the core snaps to its grid.
     *
     * @param percent the level as a percentage; values outside 0..100 are clamped
     * @return the native value, integral whenever its wire rendering should be, or {@code null} when the
     *         scale has no range to map onto — an {@code incremental} control takes only steps
     */
    public @Nullable Number nativeForPercent(double percent) {
        Double min = this.min;
        Double max = this.max;
        if (min == null || max == null || max <= min) {
            return null;
        }
        double value = min + Math.max(0.0, Math.min(100.0, percent)) * (max - min) / 100.0;
        Double step = this.step;
        if (step == null || step.doubleValue() == Math.rint(step.doubleValue())) {
            // whole-number rounding must not step past a fractional device bound
            value = Math.max(min, Math.min(max, Math.round(value)));
        }
        if (value == Math.rint(value)) {
            return (long) value;
        }
        return value;
    }

    @Override
    public String toString() {
        return "RoonVolume [type=" + type + ", value=" + value + " (" + min + ".." + max + "), muted=" + muted + "]";
    }
}
