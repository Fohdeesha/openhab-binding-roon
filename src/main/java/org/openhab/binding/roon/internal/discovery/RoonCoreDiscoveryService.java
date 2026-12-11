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

import static org.openhab.binding.roon.internal.RoonBindingConstants.CONFIG_UNIQUE_ID;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_NAME;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_DISPLAY_VERSION;
import static org.openhab.binding.roon.internal.RoonBindingConstants.PROPERTY_LAST_SEEN_ADDRESS;
import static org.openhab.binding.roon.internal.RoonBindingConstants.THING_TYPE_CORE;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.sood.DiscoveredCore;
import org.openhab.binding.roon.internal.protocol.sood.SoodDiscoveryClient;
import org.openhab.core.config.discovery.AbstractDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.config.discovery.DiscoveryService;
import org.openhab.core.thing.ThingUID;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds Roon Cores on the local network and offers them as {@code roon:core} Bridges.
 *
 * <p>
 * Each scan is one SOOD sweep. The discovery result carries only the core's unique id as configuration — the
 * address a core was seen at is deliberately just an informational property, since the Bridge handler locates
 * the core by id at connection time. The unique id is also the representation property, so a core reappearing
 * at a new address updates its existing inbox entry instead of duplicating it.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
@Component(service = DiscoveryService.class, immediate = true, configurationPid = "discovery.roon")
public class RoonCoreDiscoveryService extends AbstractDiscoveryService {

    private static final int SCAN_TIMEOUT_SECONDS = 10;
    private static final Duration SWEEP_DURATION = Duration.ofSeconds(4);
    private static final long BACKGROUND_INTERVAL_SECONDS = 60;

    private final Logger logger = LoggerFactory.getLogger(RoonCoreDiscoveryService.class);
    private final SoodDiscoveryClient client;

    private @Nullable ScheduledFuture<?> backgroundJob;

    public RoonCoreDiscoveryService() {
        this(new SoodDiscoveryClient());
    }

    // package-private so tests can stand in for the network
    RoonCoreDiscoveryService(SoodDiscoveryClient client) {
        super(Set.of(THING_TYPE_CORE), SCAN_TIMEOUT_SECONDS, true);
        this.client = client;
    }

    @Override
    protected void startScan() {
        // a sweep takes seconds, and whoever asks for a scan — a REST request, typically — is owed a prompt return
        scheduler.execute(this::sweep);
    }

    @Override
    protected synchronized void stopScan() {
        super.stopScan();
        removeOlderResults(getTimestampOfLastScan());
    }

    @Override
    protected synchronized void startBackgroundDiscovery() {
        ScheduledFuture<?> job = backgroundJob;
        if (job == null || job.isCancelled()) {
            backgroundJob = scheduler.scheduleWithFixedDelay(this::sweep, 0, BACKGROUND_INTERVAL_SECONDS,
                    TimeUnit.SECONDS);
        }
    }

    @Override
    protected synchronized void stopBackgroundDiscovery() {
        ScheduledFuture<?> job = backgroundJob;
        if (job != null) {
            job.cancel(true);
            backgroundJob = null;
        }
    }

    // package-private so tests can run one sweep
    void sweep() {
        try {
            client.sweep(SWEEP_DURATION, core -> {
                thingDiscovered(toDiscoveryResult(core));
                return true;
            });
        } catch (IOException | RuntimeException e) {
            // nothing may escape: a run that throws would end the background job for good
            logger.debug("SOOD discovery sweep failed: {}", e.toString());
        }
    }

    /** Maps one discovered core to the inbox entry offered for it. */
    static DiscoveryResult toDiscoveryResult(DiscoveredCore core) {
        // a Roon unique id is a UUID, which is already a valid UID segment; anything else is made one
        ThingUID thingUID = new ThingUID(THING_TYPE_CORE, core.uniqueId().replaceAll("[^A-Za-z0-9_-]", "-"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(CONFIG_UNIQUE_ID, core.uniqueId());
        properties.put(PROPERTY_LAST_SEEN_ADDRESS, core.host() + ":" + core.httpPort());
        String displayName = core.displayName();
        if (displayName != null) {
            properties.put(PROPERTY_DISPLAY_NAME, displayName);
        }
        String displayVersion = core.displayVersion();
        if (displayVersion != null) {
            properties.put(PROPERTY_DISPLAY_VERSION, displayVersion);
        }
        return DiscoveryResultBuilder.create(thingUID) //
                .withThingType(THING_TYPE_CORE) //
                .withProperties(properties) //
                .withRepresentationProperty(CONFIG_UNIQUE_ID) //
                .withLabel(displayName == null ? "Roon Core" : "Roon Core \"" + displayName + "\"") //
                .build();
    }
}
