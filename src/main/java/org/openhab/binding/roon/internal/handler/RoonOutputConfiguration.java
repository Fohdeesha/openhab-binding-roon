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
package org.openhab.binding.roon.internal.handler;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Configuration of a {@code roon:output} Thing.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonOutputConfiguration {

    /** Id of the output on the core; filled by discovery. */
    public String outputId = "";

    /** Returns the configured output id, or {@code null} if not configured. */
    public @Nullable String outputIdOrNull() {
        String value = outputId.trim();
        return value.isEmpty() ? null : value;
    }
}
