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
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.binding.roon.internal.protocol.sood.SoodDiscoveryClient;

/**
 * {@link RoonCoreLocator} over a SOOD sweep: query every interface, keep the response whose {@code unique_id}
 * matches.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodCoreLocator implements RoonCoreLocator {

    private final SoodDiscoveryClient client = new SoodDiscoveryClient();

    @Override
    public @Nullable DiscoveredCore locate(String uniqueId, Duration timeout) throws IOException {
        AtomicReference<@Nullable DiscoveredCore> match = new AtomicReference<>();
        client.sweep(timeout, core -> {
            if (uniqueId.equals(core.getUniqueId())) {
                match.set(core);
            }
        });
        return match.get();
    }
}
