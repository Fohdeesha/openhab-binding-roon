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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.RoonBindingConstants;
import org.openhab.binding.roon.internal.api.RoonControl;
import org.openhab.binding.roon.internal.api.RoonImageCallback;
import org.openhab.binding.roon.internal.api.RoonNowPlaying;
import org.openhab.binding.roon.internal.api.RoonOutput;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.api.RoonTransportListener;
import org.openhab.binding.roon.internal.api.RoonZone;
import org.openhab.binding.roon.internal.api.RoonZoneSettings;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.NextPreviousType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PlayPauseType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.RawType;
import org.openhab.core.library.types.RewindFastforwardType;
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
 * connection loss. Commands go the same way: they are handed to the mirror to send, and their effect comes
 * back through the zone stream rather than being echoed locally — the core answers a granted command with the
 * changed zone within milliseconds. Commands are sent as given, without checking the zone's
 * {@code is_*_allowed} flags first: the flags can lag reality, and the core refuses harmlessly.
 *
 * <p>
 * The album art channel is the exception to pure event rendering: the zone events carry only an
 * {@code image_key}, and the bytes behind it are fetched from the core's image service when the key changes —
 * see {@link #renderAlbumArt}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonZoneHandler extends BaseThingHandler implements RoonTransportListener {

    /** How far one REWIND/FASTFORWARD command skips. Roon has no scan speeds, only discrete seeks. */
    private static final long SKIP_SECONDS = 10;

    /** The command vocabulary of the {@code change_settings} loop field; {@code next} cycles the modes. */
    private static final Set<String> LOOP_COMMANDS = Set.of(RoonZoneSettings.LOOP_DISABLED, RoonZoneSettings.LOOP_ALL,
            RoonZoneSettings.LOOP_ONE, "next");

    private final Logger logger = LoggerFactory.getLogger(RoonZoneHandler.class);

    private @Nullable String zoneId; // set in initialize()
    private int albumArtSize = RoonZoneConfiguration.DEFAULT_ALBUM_ART_SIZE; // set in initialize()
    private @Nullable RoonTransport transport; // set while initialized under a working Bridge

    // The album art channel is the one channel not re-rendered wholesale on every zone event: a fetch plus a
    // multi-kilobyte state update per event would be waste, so this bookkeeping decides when the channel
    // actually changes. The keys mean: what the channel should show, what it does show, what the core refused
    // (not asked again until the zone moves on), and what is being fetched right now.
    private final Object artLock = new Object();
    private @Nullable String artTargetKey; // guarded by artLock
    private @Nullable String artShownKey; // guarded by artLock
    private @Nullable String artFailedKey; // guarded by artLock
    private @Nullable String artFetchKey; // guarded by artLock

    public RoonZoneHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        RoonZoneConfiguration config = getConfigAs(RoonZoneConfiguration.class);
        String zoneId = config.zoneIdOrNull();
        this.zoneId = zoneId;
        this.albumArtSize = config.albumArtSizeOrDefault();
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
            if (RoonBindingConstants.CHANNEL_ALBUM_ART.equals(channelUID.getId())) {
                // a REFRESH must re-deliver the bytes — the handler keeps no copy to answer from, so forget
                // what is shown (and any earlier refusal) to make the render below fetch again
                synchronized (artLock) {
                    artShownKey = null;
                    artFailedKey = null;
                }
            }
            refresh();
            return;
        }
        RoonTransport transport = this.transport;
        String zoneId = this.zoneId;
        if (transport == null || zoneId == null) {
            logger.debug("Ignoring command {} on {}: no Roon Core Bridge", command, channelUID);
            return;
        }
        switch (channelUID.getId()) {
            case RoonBindingConstants.CHANNEL_CONTROL:
                handleControlCommand(transport, zoneId, command);
                break;
            case RoonBindingConstants.CHANNEL_POSITION:
                handlePositionCommand(transport, zoneId, command);
                break;
            case RoonBindingConstants.CHANNEL_SHUFFLE:
                if (command instanceof OnOffType onOff) {
                    transport.setShuffle(zoneId, onOff == OnOffType.ON);
                } else {
                    logger.debug("Ignoring command {} on {}: not a shuffle command", command, channelUID);
                }
                break;
            case RoonBindingConstants.CHANNEL_REPEAT:
                if (command instanceof StringType && LOOP_COMMANDS.contains(command.toString())) {
                    transport.setLoop(zoneId, command.toString());
                } else {
                    logger.warn("Ignoring command {} on {}: the repeat modes are {}", command, channelUID,
                            LOOP_COMMANDS);
                    // the framework has optimistically shown the invalid value on the channel; put the real
                    // mode back, since no zone event will arrive to do it
                    RoonZone zone = transport.getZone(zoneId);
                    RoonZoneSettings settings = zone == null ? null : zone.getSettings();
                    updateState(RoonBindingConstants.CHANNEL_REPEAT,
                            settings == null ? UnDefType.UNDEF : string(settings.getLoop()));
                }
                break;
            case RoonBindingConstants.CHANNEL_STOP:
                // a momentary channel: ON stops — there is nothing an OFF could mean
                if (command == OnOffType.ON) {
                    transport.control(zoneId, RoonControl.STOP);
                } else {
                    logger.debug("Ignoring command {} on {}: only ON stops", command, channelUID);
                }
                break;
            default:
                logger.debug("Ignoring command {} on {}: the channel takes no commands", command, channelUID);
                break;
        }
    }

    private void handleControlCommand(RoonTransport transport, String zoneId, Command command) {
        if (command instanceof PlayPauseType playPause) {
            transport.control(zoneId, playPause == PlayPauseType.PLAY ? RoonControl.PLAY : RoonControl.PAUSE);
        } else if (command instanceof NextPreviousType nextPrevious) {
            transport.control(zoneId, nextPrevious == NextPreviousType.NEXT ? RoonControl.NEXT : RoonControl.PREVIOUS);
        } else if (command instanceof RewindFastforwardType rewindFastforward) {
            // Roon has no scan speeds; the nearest honest rendering is a discrete skip
            transport.seekRelative(zoneId,
                    rewindFastforward == RewindFastforwardType.FASTFORWARD ? SKIP_SECONDS : -SKIP_SECONDS);
        } else {
            logger.debug("Ignoring command {} on the control channel: not a transport command", command);
        }
    }

    private void handlePositionCommand(RoonTransport transport, String zoneId, Command command) {
        Long seconds = commandAsSeconds(command);
        if (seconds == null) {
            logger.warn("Ignoring command {} on the position channel: not a time", command);
            return;
        }
        transport.seek(zoneId, seconds);
    }

    private static @Nullable Long commandAsSeconds(Command command) {
        if (command instanceof QuantityType<?> quantity) {
            QuantityType<?> inSeconds = quantity.toUnit(Units.SECOND);
            return inSeconds == null ? null : inSeconds.longValue();
        }
        if (command instanceof DecimalType decimal) {
            return decimal.longValue();
        }
        return null;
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
            renderAlbumArt(null);
        } else {
            updateState(RoonBindingConstants.CHANNEL_TITLE, string(nowPlaying.getTitle()));
            updateState(RoonBindingConstants.CHANNEL_ARTIST, string(nowPlaying.getArtist()));
            updateState(RoonBindingConstants.CHANNEL_ALBUM, string(nowPlaying.getAlbum()));
            updateState(RoonBindingConstants.CHANNEL_DURATION, seconds(nowPlaying.getLengthSeconds()));
            updateState(RoonBindingConstants.CHANNEL_POSITION, seconds(nowPlaying.getSeekPositionSeconds()));
            renderAlbumArt(nowPlaying.getImageKey());
        }

        RoonZoneSettings settings = zone.getSettings();
        updateState(RoonBindingConstants.CHANNEL_SHUFFLE,
                settings == null ? UnDefType.UNDEF : OnOffType.from(settings.isShuffle()));
        updateState(RoonBindingConstants.CHANNEL_REPEAT,
                settings == null ? UnDefType.UNDEF : string(settings.getLoop()));
    }

    @Override
    public void channelLinked(ChannelUID channelUID) {
        if (RoonBindingConstants.CHANNEL_ALBUM_ART.equals(channelUID.getId())) {
            // art is only fetched while something consumes it; the first link has a render to catch up on
            RoonTransport transport = this.transport;
            String zoneId = this.zoneId;
            RoonZone zone = transport == null || zoneId == null ? null : transport.getZone(zoneId);
            RoonNowPlaying nowPlaying = zone == null ? null : zone.getNowPlaying();
            renderAlbumArt(nowPlaying == null ? null : nowPlaying.getImageKey());
        }
    }

    /**
     * Brings the album art channel to the given image key: nothing to show renders UNDEF, and a new key is
     * fetched from the core — unless it is already shown, already on its way, refused by the core before, or
     * nothing consumes the channel (fetching art nobody sees would tax the core for naught; a later link
     * catches up through {@link #channelLinked}).
     */
    private void renderAlbumArt(@Nullable String imageKey) {
        if (imageKey == null) {
            synchronized (artLock) {
                artTargetKey = null;
                artShownKey = null;
                artFailedKey = null; // a refusal binds to a key; when the zone moves on, the slate is clean
            }
            updateState(RoonBindingConstants.CHANNEL_ALBUM_ART, UnDefType.UNDEF);
            return;
        }
        RoonTransport transport = this.transport;
        if (transport == null || !isLinked(RoonBindingConstants.CHANNEL_ALBUM_ART)) {
            synchronized (artLock) {
                artTargetKey = imageKey;
            }
            return;
        }
        boolean fetch;
        synchronized (artLock) {
            artTargetKey = imageKey;
            fetch = !imageKey.equals(artShownKey) && !imageKey.equals(artFailedKey) && !imageKey.equals(artFetchKey);
            if (fetch) {
                artFetchKey = imageKey;
            }
        }
        if (fetch) {
            fetchArt(transport, imageKey);
        }
    }

    private void fetchArt(RoonTransport transport, String imageKey) {
        transport.fetchImage(imageKey, albumArtSize, new RoonImageCallback() {
            @Override
            public void onImage(byte[] bytes, String contentType) {
                boolean current;
                String targetKey;
                synchronized (artLock) {
                    clearFetchMarker(imageKey);
                    targetKey = artTargetKey;
                    current = imageKey.equals(targetKey);
                    if (current) {
                        artShownKey = imageKey;
                        artFailedKey = null;
                    }
                }
                if (current) {
                    updateState(RoonBindingConstants.CHANNEL_ALBUM_ART, new RawType(bytes, contentType));
                } else if (targetKey != null) {
                    // the zone moved on while this was in flight; the current art still needs fetching
                    renderAlbumArt(targetKey);
                }
            }

            @Override
            public void onRefused(String reason) {
                boolean current;
                String targetKey;
                synchronized (artLock) {
                    clearFetchMarker(imageKey);
                    targetKey = artTargetKey;
                    current = imageKey.equals(targetKey);
                    if (current) {
                        // asking again for the same key would get the same answer; wait for the zone to move on
                        artFailedKey = imageKey;
                        artShownKey = null;
                    }
                }
                if (current) {
                    logger.warn("The core did not serve album art {}: {}", imageKey, reason);
                    updateState(RoonBindingConstants.CHANNEL_ALBUM_ART, UnDefType.UNDEF);
                } else if (targetKey != null) {
                    renderAlbumArt(targetKey);
                }
            }

            @Override
            public void onUnavailable() {
                // no connection (any more): nothing to render — the reconnected zone stream re-drives the art
                synchronized (artLock) {
                    clearFetchMarker(imageKey);
                }
            }
        });
    }

    /**
     * Releases the in-flight marker, but only when this fetch still owns it: a fetch for a newer key may
     * already have taken the slot while this one was on the wire, and its marker must survive this
     * completion — clearing it blindly would let the stale-response re-drive fetch that key a second time.
     * Callers hold {@code artLock}.
     */
    private void clearFetchMarker(String imageKey) {
        if (imageKey.equals(artFetchKey)) {
            artFetchKey = null;
        }
    }

    private static State string(@Nullable String value) {
        return value == null ? UnDefType.UNDEF : new StringType(value);
    }

    private static State seconds(@Nullable Long value) {
        return value == null ? UnDefType.UNDEF : new QuantityType<>(value, Units.SECOND);
    }
}
