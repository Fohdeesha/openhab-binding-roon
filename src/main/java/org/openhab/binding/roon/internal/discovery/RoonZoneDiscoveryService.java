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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.api.RoonOutput;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.api.RoonTransportListener;
import org.openhab.binding.roon.internal.api.RoonZone;
import org.openhab.binding.roon.internal.handler.RoonCoreBridgeHandler;
import org.openhab.core.config.discovery.AbstractThingHandlerDiscoveryService;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.DiscoveryResultBuilder;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;

/**
 * Discovers the zones and outputs of one Roon Core as Things under its Bridge.
 *
 * <p>
 * There is nothing to scan for: the Bridge's transport mirror always holds the core's current zones and
 * outputs. A manual scan reads the mirror; background discovery listens to it, so devices appear in the inbox
 * the moment Roon learns of them. A transient connection loss removes nothing — inbox entries only leave when
 * the core itself reports a zone or output gone.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneDiscoveryService extends AbstractThingHandlerDiscoveryService<RoonCoreBridgeHandler>
        implements RoonTransportListener {

    private static final Set<ThingTypeUID> SUPPORTED_THING_TYPES = Set.of(RoonBindingConstants.THING_TYPE_ZONE,
            RoonBindingConstants.THING_TYPE_OUTPUT);
    private static final int SCAN_TIMEOUT_SECONDS = 5;

    public RoonZoneDiscoveryService() {
        super(RoonCoreBridgeHandler.class, SUPPORTED_THING_TYPES, SCAN_TIMEOUT_SECONDS, true);
    }

    @Override
    protected void startScan() {
        RoonTransport transport = thingHandler.getTransport();
        for (RoonZone zone : transport.getZones()) {
            zoneUpdated(zone);
        }
        for (RoonOutput output : transport.getOutputs()) {
            outputUpdated(output);
        }
    }

    @Override
    protected void startBackgroundDiscovery() {
        thingHandler.getTransport().addListener(this);
    }

    @Override
    protected void stopBackgroundDiscovery() {
        thingHandler.getTransport().removeListener(this);
    }

    // RoonTransportListener — the mirror's changes stream into the inbox

    @Override
    public void zoneUpdated(RoonZone zone) {
        thingDiscovered(toZoneResult(thingHandler.getThing().getUID(), zone));
    }

    @Override
    public void zoneSeekChanged(RoonZone zone) {
        // a ticking position changes nothing about the zone's existence
    }

    @Override
    public void zoneRemoved(String zoneId) {
        thingRemoved(zoneThingUID(thingHandler.getThing().getUID(), zoneId));
    }

    @Override
    public void outputUpdated(RoonOutput output) {
        thingDiscovered(toOutputResult(thingHandler.getThing().getUID(), output));
    }

    @Override
    public void outputRemoved(String outputId) {
        thingRemoved(outputThingUID(thingHandler.getThing().getUID(), outputId));
    }

    @Override
    public void cleared() {
        // losing the connection says nothing about which zones exist; the inbox keeps what it has
    }

    // static mapping, kept framework-free for the tests

    static DiscoveryResult toZoneResult(ThingUID bridgeUID, RoonZone zone) {
        return DiscoveryResultBuilder.create(zoneThingUID(bridgeUID, zone.getZoneId())).withBridge(bridgeUID)
                .withProperty(RoonBindingConstants.CONFIG_ZONE_ID, zone.getZoneId())
                .withRepresentationProperty(RoonBindingConstants.CONFIG_ZONE_ID)
                .withLabel(label("Roon Zone", zone.getDisplayName())).build();
    }

    static DiscoveryResult toOutputResult(ThingUID bridgeUID, RoonOutput output) {
        return DiscoveryResultBuilder.create(outputThingUID(bridgeUID, output.getOutputId())).withBridge(bridgeUID)
                .withProperty(RoonBindingConstants.CONFIG_OUTPUT_ID, output.getOutputId())
                .withRepresentationProperty(RoonBindingConstants.CONFIG_OUTPUT_ID)
                .withLabel(label("Roon Output", output.getDisplayName())).build();
    }

    static ThingUID zoneThingUID(ThingUID bridgeUID, String zoneId) {
        return new ThingUID(RoonBindingConstants.THING_TYPE_ZONE, bridgeUID, uidSegment(zoneId));
    }

    static ThingUID outputThingUID(ThingUID bridgeUID, String outputId) {
        return new ThingUID(RoonBindingConstants.THING_TYPE_OUTPUT, bridgeUID, uidSegment(outputId));
    }

    private static String uidSegment(String id) {
        // a Roon zone/output id is hex, which is already a valid UID segment; anything else is made one
        return id.replaceAll("[^A-Za-z0-9_-]", "-");
    }

    private static String label(String prefix, @Nullable String displayName) {
        return displayName == null ? prefix : prefix + " \"" + displayName + "\"";
    }
}
