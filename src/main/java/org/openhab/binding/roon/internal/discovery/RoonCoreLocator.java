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
package org.openhab.binding.roon.internal.discovery;

import java.io.IOException;
import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;

/**
 * Finds the current network address of one specific core. The Bridge handler uses this when its core has no
 * configured address, or is no longer where its address says; in production it is
 * {@link org.openhab.binding.roon.internal.protocol.sood.SoodDiscoveryClient#locate}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
@FunctionalInterface
public interface RoonCoreLocator {

    /**
     * Looks for the core with the given unique id.
     *
     * @param uniqueId the core's unique id
     * @param timeout how long to look; the call blocks for up to this long
     * @return the core as discovered, or {@code null} if it did not answer in time
     * @throws IOException if the discovery mechanism itself fails
     */
    @Nullable
    DiscoveredCore locate(String uniqueId, Duration timeout) throws IOException;
}
