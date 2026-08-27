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
import org.openhab.binding.roon.internal.RoonBindingConstants;

/**
 * Configuration of a {@code roon:core} Bridge. At least one of {@link #uniqueId} and {@link #host} must be set:
 * discovery fills only the id (the core is then located on the network at connect time), manual setup fills the
 * host. With both set, the host is tried first and location by id is the fallback.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonCoreConfiguration {

    /** Unique id of the core to pair with; empty when configured manually by host. */
    public String uniqueId = "";

    /** Host name or IP address of the core; empty when relying on discovery by id. */
    public String host = "";

    /** Port of the core's HTTP API; only meaningful together with {@link #host}. */
    public int port = RoonBindingConstants.DEFAULT_HTTP_PORT;

    /** Returns the configured unique id, or {@code null} if not configured. */
    public @Nullable String uniqueIdOrNull() {
        String value = uniqueId.trim();
        return value.isEmpty() ? null : value;
    }

    /** Returns the configured host, or {@code null} if not configured. */
    public @Nullable String hostOrNull() {
        String value = host.trim();
        return value.isEmpty() ? null : value;
    }
}
