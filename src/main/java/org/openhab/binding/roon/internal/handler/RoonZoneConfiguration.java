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
 * Configuration of a {@code roon:zone} Thing.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneConfiguration {

    /** Id of the zone on the core; filled by discovery. */
    public String zoneId = "";

    /** Returns the configured zone id, or {@code null} if not configured. */
    public @Nullable String zoneIdOrNull() {
        String value = zoneId.trim();
        return value.isEmpty() ? null : value;
    }
}
