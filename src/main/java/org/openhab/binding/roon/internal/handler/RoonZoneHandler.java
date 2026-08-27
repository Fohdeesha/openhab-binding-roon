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
import org.openhab.binding.roon.internal.api.RoonNowPlaying;
import org.openhab.binding.roon.internal.api.RoonOutput;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.api.RoonTransportListener;
import org.openhab.binding.roon.internal.api.RoonZone;
import org.openhab.binding.roon.internal.api.RoonZoneSettings;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handler of a {@code roon:zone} Thing: renders one zone's state from the Bridge's transport mirror onto the
 * zone channels.
 *
 * <p>
 * The handler holds no connection of its own — it registers once as a listener on the Bridge's
 * {@link RoonTransport} and stays registered across reconnects, so state streams back in by itself after every
 * connection loss. Commands toward the zone are a later step; today only {@code REFRESH} is served, from the
 * mirror.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneHandler extends BaseThingHandler implements RoonTransportListener {

    private final Logger logger = LoggerFactory.getLogger(RoonZoneHandler.class);

    private @Nullable String zoneId; // set in initialize()
    private @Nullable RoonTransport transport; // set while initialized under a working Bridge

    public RoonZoneHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        String zoneId = getConfigAs(RoonZoneConfiguration.class).zoneIdOrNull();
        this.zoneId = zoneId;
        if (zoneId == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Configure the zone's id (use discovery)");
            return;
        }
        RoonTransport transport = transportFromBridge();
        this.transport = transport;
        if (transport == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_UNINITIALIZED,
                    "The Thing needs a Roon Core Bridge");
            return;
        }
        transport.addListener(this);
        refresh();
    }

    @Override
    public void dispose() {
        RoonTransport transport = this.transport;
        if (transport != null) {
            transport.removeListener(this);
        }
        this.transport = null;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            refresh();
            return;
        }
        logger.debug("Ignoring command {} on {}: sending commands to the zone is not implemented yet", command,
                channelUID);
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.OFFLINE) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
        } else {
            // the Bridge is up again; whether this zone is back too is the mirror's call
            refresh();
        }
    }

    private @Nullable RoonTransport transportFromBridge() {
        Bridge bridge = getBridge();
        if (bridge == null) {
            return null;
        }
        return bridge.getHandler() instanceof RoonCoreBridgeHandler coreHandler ? coreHandler.getTransport() : null;
    }

    /** Renders the mirror's current knowledge of the zone: its state, or its absence. */
    private void refresh() {
        RoonTransport transport = this.transport;
        String zoneId = this.zoneId;
        if (transport == null || zoneId == null) {
            return;
        }
        RoonZone zone = transport.getZone(zoneId);
        if (zone != null) {
            updateStatus(ThingStatus.ONLINE);
            updateZoneChannels(zone);
        } else {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "The core does not report this zone");
        }
    }

    // RoonTransportListener — called for every zone; each handler picks out its own

    @Override
    public void zoneUpdated(RoonZone zone) {
        if (zone.getZoneId().equals(zoneId)) {
            updateStatus(ThingStatus.ONLINE);
            updateZoneChannels(zone);
        }
    }

    @Override
    public void zoneSeekChanged(RoonZone zone) {
        if (zone.getZoneId().equals(zoneId)) {
            // only the position ticks; re-rendering everything once a second would be noise
            RoonNowPlaying nowPlaying = zone.getNowPlaying();
            updateState(RoonBindingConstants.CHANNEL_POSITION,
                    nowPlaying == null ? UnDefType.UNDEF : seconds(nowPlaying.getSeekPositionSeconds()));
        }
    }

    @Override
    public void zoneRemoved(String removedZoneId) {
        if (removedZoneId.equals(zoneId)) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.GONE, "The core no longer reports this zone");
        }
    }

    @Override
    public void outputUpdated(RoonOutput output) {
        // outputs are the output Things' concern
    }

    @Override
    public void outputRemoved(String outputId) {
        // outputs are the output Things' concern
    }

    @Override
    public void cleared() {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "Connection to the core lost");
    }

    private void updateZoneChannels(RoonZone zone) {
        updateState(RoonBindingConstants.CHANNEL_CONTROL, zone.isPlaying() ? PlayPauseType.PLAY : PlayPauseType.PAUSE);
        updateState(RoonBindingConstants.CHANNEL_STATE, string(zone.getState()));
        updateState(RoonBindingConstants.CHANNEL_ZONE_NAME, string(zone.getDisplayName()));

        RoonNowPlaying nowPlaying = zone.getNowPlaying();
        if (nowPlaying == null) {
            // nothing is current: stale metadata must not linger on the channels
            updateState(RoonBindingConstants.CHANNEL_TITLE, UnDefType.UNDEF);
            updateState(RoonBindingConstants.CHANNEL_ARTIST, UnDefType.UNDEF);
            updateState(RoonBindingConstants.CHANNEL_ALBUM, UnDefType.UNDEF);
            updateState(RoonBindingConstants.CHANNEL_DURATION, UnDefType.UNDEF);
            updateState(RoonBindingConstants.CHANNEL_POSITION, UnDefType.UNDEF);
        } else {
            updateState(RoonBindingConstants.CHANNEL_TITLE, string(nowPlaying.getTitle()));
            updateState(RoonBindingConstants.CHANNEL_ARTIST, string(nowPlaying.getArtist()));
            updateState(RoonBindingConstants.CHANNEL_ALBUM, string(nowPlaying.getAlbum()));
            updateState(RoonBindingConstants.CHANNEL_DURATION, seconds(nowPlaying.getLengthSeconds()));
            updateState(RoonBindingConstants.CHANNEL_POSITION, seconds(nowPlaying.getSeekPositionSeconds()));
        }

        RoonZoneSettings settings = zone.getSettings();
        updateState(RoonBindingConstants.CHANNEL_SHUFFLE,
                settings == null ? UnDefType.UNDEF : OnOffType.from(settings.isShuffle()));
        updateState(RoonBindingConstants.CHANNEL_REPEAT,
                settings == null ? UnDefType.UNDEF : string(settings.getLoop()));
    }

    private static State string(@Nullable String value) {
        return value == null ? UnDefType.UNDEF : new StringType(value);
    }

    private static State seconds(@Nullable Long value) {
        return value == null ? UnDefType.UNDEF : new QuantityType<>(value, Units.SECOND);
    }
}
