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
import org.openhab.binding.roon.internal.api.RoonOutput;
import org.openhab.binding.roon.internal.api.RoonTransport;
import org.openhab.binding.roon.internal.api.RoonTransportListener;
import org.openhab.binding.roon.internal.api.RoonVolume;
import org.openhab.binding.roon.internal.api.RoonZone;
import org.openhab.core.library.types.IncreaseDecreaseType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handler of a {@code roon:output} Thing: renders one output's volume and mute state from the Bridge's
 * transport mirror.
 *
 * <p>
 * Like the zone handler, it holds no connection — it listens on the Bridge's {@link RoonTransport} for its
 * output and stays registered across reconnects, and commands are handed to the mirror to send, their effect
 * confirmed by the outputs stream rather than echoed locally. A volume percentage physically needs the
 * output's scale to be computed, so it is the one command refused locally when there is none — a fixed-volume
 * output has no volume control at all and shows both channels as undefined, an {@code incremental} one has no
 * absolute scale. Everything else goes out as commanded — the core is the authority on what an output can do,
 * and answers {@code Success} even for a mute it ignores (observed live on a fixed-volume output), which is
 * why such a command re-renders the true state afterwards.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class RoonOutputHandler extends BaseThingHandler implements RoonTransportListener {

    private final Logger logger = LoggerFactory.getLogger(RoonOutputHandler.class);

    private @Nullable String outputId; // set in initialize()
    private @Nullable RoonTransport transport; // set while initialized under a working Bridge

    public RoonOutputHandler(Thing thing) {
        super(thing);
    }

    @Override
    public void initialize() {
        String outputId = getConfigAs(RoonOutputConfiguration.class).outputIdOrNull();
        this.outputId = outputId;
        if (outputId == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Configure the output's id (use discovery)");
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
        RoonTransport transport = this.transport;
        String outputId = this.outputId;
        if (transport == null || outputId == null) {
            logger.debug("Ignoring command {} on {}: no Roon Core Bridge", command, channelUID);
            return;
        }
        switch (channelUID.getId()) {
            case RoonBindingConstants.CHANNEL_VOLUME:
                handleVolumeCommand(transport, outputId, channelUID, command);
                break;
            case RoonBindingConstants.CHANNEL_MUTE:
                if (command instanceof OnOffType onOff) {
                    transport.setMute(outputId, onOff == OnOffType.ON);
                    RoonOutput output = transport.getOutput(outputId);
                    if (output != null && output.getVolume() == null) {
                        // live-observed: the core answers Success yet ignores a mute on an output
                        // without a volume control, so no event will correct the framework's
                        // optimistic ON/OFF — put the true state back
                        renderFromMirror();
                    }
                } else {
                    logger.debug("Ignoring command {} on {}: not a mute command", command, channelUID);
                }
                break;
            default:
                logger.debug("Ignoring command {} on {}: the channel takes no commands", command, channelUID);
                break;
        }
    }

    private void handleVolumeCommand(RoonTransport transport, String outputId, ChannelUID channelUID, Command command) {
        if (command instanceof PercentType percent) {
            RoonOutput output = transport.getOutput(outputId);
            RoonVolume volume = output == null ? null : output.getVolume();
            Number value = volume == null ? null : volume.nativeForPercent(percent.doubleValue());
            if (value == null) {
                logger.warn("Ignoring volume {} on {}: the output has no absolute volume scale", percent, channelUID);
                // the framework has optimistically shown the commanded percent; put the real state back,
                // since no output event will arrive to do it
                renderFromMirror();
                return;
            }
            transport.setVolume(outputId, value);
        } else if (command instanceof IncreaseDecreaseType increaseDecrease) {
            // one native device step, what Roon's own volume arrows do — and the only change an
            // incremental control understands
            transport.stepVolume(outputId, increaseDecrease == IncreaseDecreaseType.INCREASE ? 1 : -1);
        } else if (command instanceof OnOffType onOff) {
            // dimmer items send ON/OFF too; the safe media mapping is the mute switch, never 0/100 volume
            transport.setMute(outputId, onOff == OnOffType.OFF);
            // the framework has optimistically shown 0/100; the level did not change, so put it back —
            // the outputs stream corrects only the mute flag, and only when it actually changed
            renderFromMirror();
        } else {
            logger.debug("Ignoring command {} on {}: not a volume command", command, channelUID);
        }
    }

    /** Re-renders the mirror's current state onto the channels, undoing an optimistic framework update. */
    private void renderFromMirror() {
        RoonTransport transport = this.transport;
        String outputId = this.outputId;
        if (transport == null || outputId == null) {
            return;
        }
        RoonOutput output = transport.getOutput(outputId);
        if (output != null) {
            updateOutputChannels(output);
        }
    }

    @Override
    public void bridgeStatusChanged(ThingStatusInfo bridgeStatusInfo) {
        if (bridgeStatusInfo.getStatus() == ThingStatus.OFFLINE) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE);
        } else {
            // the Bridge is up again; whether this output is back too is the mirror's call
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

    /** Renders the mirror's current knowledge of the output: its state, or its absence. */
    private void refresh() {
        RoonTransport transport = this.transport;
        String outputId = this.outputId;
        if (transport == null || outputId == null) {
            return;
        }
        RoonOutput output = transport.getOutput(outputId);
        if (output != null) {
            updateStatus(ThingStatus.ONLINE);
            updateOutputChannels(output);
        } else {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR,
                    "The core does not report this output");
        }
    }

    // RoonTransportListener — called for every output; each handler picks out its own

    @Override
    public void zoneUpdated(RoonZone zone) {
        // zones are the zone Things' concern
    }

    @Override
    public void zoneSeekChanged(RoonZone zone) {
        // zones are the zone Things' concern
    }

    @Override
    public void zoneRemoved(String zoneId) {
        // zones are the zone Things' concern
    }

    @Override
    public void outputUpdated(RoonOutput output) {
        if (output.getOutputId().equals(outputId)) {
            updateStatus(ThingStatus.ONLINE);
            updateOutputChannels(output);
        }
    }

    @Override
    public void outputRemoved(String removedOutputId) {
        if (removedOutputId.equals(outputId)) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.GONE, "The core no longer reports this output");
        }
    }

    @Override
    public void cleared() {
        updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, "Connection to the core lost");
    }

    private void updateOutputChannels(RoonOutput output) {
        RoonVolume volume = output.getVolume();
        Integer percent = volume == null ? null : volume.asPercent();
        updateState(RoonBindingConstants.CHANNEL_VOLUME, percent == null ? UnDefType.UNDEF : new PercentType(percent));
        updateState(RoonBindingConstants.CHANNEL_MUTE,
                volume == null ? UnDefType.UNDEF : OnOffType.from(volume.isMuted()));
    }
}
