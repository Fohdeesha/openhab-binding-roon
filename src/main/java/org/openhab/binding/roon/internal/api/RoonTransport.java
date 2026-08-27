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
package org.openhab.binding.roon.internal.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcException;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcResponse;
import org.openhab.binding.roon.internal.session.RoonExtension;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Live mirror of the core's transport state: subscribes to the zone and output streams of one session at a
 * time and keeps the last reported state of every zone and output, publishing each change to listeners.
 *
 * <p>
 * The instance outlives sessions. {@link #attach} points it at a freshly registered session — subscriptions do
 * not survive a reconnect, so this must happen on every registration; on the same session it is a no-op,
 * because a re-{@code Registered} on a live connection leaves the existing subscriptions streaming.
 * {@link #detach} drops the ended session and empties the mirror: stale zone state must not be served while
 * disconnected. Listeners stay registered through all of it.
 *
 * <p>
 * The event protocol, validated against the reference implementations: the subscribe exchange first answers
 * {@code Subscribed} carrying the full state ({@code zones}/{@code outputs}), then streams {@code Changed}
 * bodies whose keys say what happened. {@code zones_added}, {@code zones_changed} and the like carry complete
 * replacement objects — a zone that stopped playing loses its {@code now_playing} only if the whole object is
 * replaced, so merging would serve stale metadata. The exception is {@code zones_seek_changed}, which resends
 * just the ticking position fields and patches the cached zone. {@code zones_removed}/{@code outputs_removed}
 * carry bare id arrays. Unknown keys are logged and skipped, never fatal: they appear whenever a Roon release
 * extends the protocol.
 *
 * <p>
 * Commands toward the core ({@link #control}, {@link #seek}, the settings, volume and mute setters) ride on
 * the same attached session. They are asynchronous fire-and-forget: the effect of a granted command streams
 * back through the subscriptions — the core confirms every change there within milliseconds, so nothing is
 * echoed locally — and
 * a refusal is logged, because there is no caller to report it to by the time it arrives. While no session is
 * attached commands are dropped with a log line; the Things sit OFFLINE then anyway. {@link #fetchImage}
 * rides the same session but reports its outcome to its caller — an image is a result, not a state change.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RoonTransport {

    private static final String SUBSCRIPTION_ZONES = "zones";
    private static final String SUBSCRIPTION_OUTPUTS = "outputs";

    private final Logger logger = LoggerFactory.getLogger(RoonTransport.class);

    private final Object lock = new Object();
    private final Map<String, RoonZone> zones = new LinkedHashMap<>(); // guarded by lock
    private final Map<String, RoonOutput> outputs = new LinkedHashMap<>(); // guarded by lock
    private @Nullable RoonSession session; // guarded by lock

    private final List<RoonTransportListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * Adds a listener. It receives changes from now on; the current state is not replayed — read it via the
     * getters, under no lock that the events also take.
     *
     * @param listener the listener to add
     */
    public void addListener(RoonTransportListener listener) {
        listeners.add(listener);
    }

    /**
     * Removes a listener.
     *
     * @param listener the listener to remove
     */
    public void removeListener(RoonTransportListener listener) {
        listeners.remove(listener);
    }

    /**
     * Starts mirroring a registered session, replacing whatever was mirrored before. Calling again with the
     * session already mirrored does nothing.
     *
     * @param newSession the session to subscribe on
     */
    public void attach(RoonSession newSession) {
        if (newSession.isEnded()) {
            // a Registered can still be in delivery while its session already ended on another thread; adopting
            // the spent session would at best subscribe into a closed connection, and at worst replace a live
            // session a newer registration attached meanwhile
            return;
        }
        boolean hadState;
        synchronized (lock) {
            if (session == newSession) { // NOPMD — identity is the semantic: same instance = same streams
                return;
            }
            hadState = session != null;
            session = newSession;
            zones.clear();
            outputs.clear();
        }
        if (hadState) {
            dispatch(List.of(RoonTransportListener::cleared));
        }
        subscribe(newSession, SUBSCRIPTION_ZONES, response -> onSubscriptionResponse(newSession, true, response));
        subscribe(newSession, SUBSCRIPTION_OUTPUTS, response -> onSubscriptionResponse(newSession, false, response));
    }

    /** Drops the mirrored session and empties the mirror. */
    public void detach() {
        boolean hadState;
        synchronized (lock) {
            hadState = session != null || !zones.isEmpty() || !outputs.isEmpty();
            session = null;
            zones.clear();
            outputs.clear();
        }
        if (hadState) {
            dispatch(List.of(RoonTransportListener::cleared));
        }
    }

    /** Returns the zone with the given id, or {@code null} while the core reports no such zone. */
    public @Nullable RoonZone getZone(String zoneId) {
        synchronized (lock) {
            return zones.get(zoneId);
        }
    }

    /** Returns all zones the core currently reports. */
    public List<RoonZone> getZones() {
        synchronized (lock) {
            return new ArrayList<>(zones.values());
        }
    }

    /** Returns the output with the given id, or {@code null} while the core reports no such output. */
    public @Nullable RoonOutput getOutput(String outputId) {
        synchronized (lock) {
            return outputs.get(outputId);
        }
    }

    /** Returns all outputs the core currently reports. */
    public List<RoonOutput> getOutputs() {
        synchronized (lock) {
            return new ArrayList<>(outputs.values());
        }
    }

    /**
     * Executes a transport control action on a zone or output.
     *
     * @param zoneOrOutputId the zone or output to control
     * @param action the action
     */
    public void control(String zoneOrOutputId, RoonControl action) {
        JsonObject body = new JsonObject();
        body.addProperty("zone_or_output_id", zoneOrOutputId);
        body.addProperty("control", action.getWireName());
        sendCommand("control", body, action.getWireName() + " to zone " + zoneOrOutputId);
    }

    /**
     * Seeks to a position within the now-playing media.
     *
     * @param zoneOrOutputId the zone or output to seek in
     * @param seconds the target position, in seconds from the start
     */
    public void seek(String zoneOrOutputId, long seconds) {
        sendSeek(zoneOrOutputId, "absolute", seconds);
    }

    /**
     * Seeks by an offset from the current position within the now-playing media.
     *
     * @param zoneOrOutputId the zone or output to seek in
     * @param seconds the offset in seconds; negative skips backward
     */
    public void seekRelative(String zoneOrOutputId, long seconds) {
        sendSeek(zoneOrOutputId, "relative", seconds);
    }

    private void sendSeek(String zoneOrOutputId, String how, long seconds) {
        JsonObject body = new JsonObject();
        body.addProperty("zone_or_output_id", zoneOrOutputId);
        body.addProperty("how", how);
        body.addProperty("seconds", seconds);
        sendCommand("seek", body, how + " seek to " + seconds + " s in zone " + zoneOrOutputId);
    }

    /**
     * Turns shuffle on or off for a zone. The settings not sent keep their values — the endpoint changes
     * exactly what the body carries.
     *
     * @param zoneOrOutputId the zone or output whose zone is adjusted
     * @param shuffle whether to play the queue in random order
     */
    public void setShuffle(String zoneOrOutputId, boolean shuffle) {
        JsonObject body = new JsonObject();
        body.addProperty("zone_or_output_id", zoneOrOutputId);
        body.addProperty("shuffle", shuffle);
        sendCommand("change_settings", body, "shuffle " + shuffle + " on zone " + zoneOrOutputId);
    }

    /**
     * Sets the loop mode of a zone. The settings not sent keep their values — the endpoint changes exactly
     * what the body carries.
     *
     * @param zoneOrOutputId the zone or output whose zone is adjusted
     * @param loop the wire vocabulary: {@code disabled}, {@code loop}, {@code loop_one}, or {@code next} to
     *            cycle through them; the value is passed through as given
     */
    public void setLoop(String zoneOrOutputId, String loop) {
        JsonObject body = new JsonObject();
        body.addProperty("zone_or_output_id", zoneOrOutputId);
        body.addProperty("loop", loop);
        sendCommand("change_settings", body, "loop " + loop + " on zone " + zoneOrOutputId);
    }

    /**
     * Sets an output's volume to an absolute value in the output's native scale — see
     * {@link RoonVolume#nativeForPercent} for the mapping from a percentage.
     *
     * @param outputId the output to adjust
     * @param value the target value in the output's native scale
     */
    public void setVolume(String outputId, Number value) {
        JsonObject body = new JsonObject();
        body.addProperty("output_id", outputId);
        body.addProperty("how", "absolute");
        body.addProperty("value", value);
        sendCommand("change_volume", body, "volume " + value + " on output " + outputId);
    }

    /**
     * Moves an output's volume by whole device steps — the only volume change an {@code incremental} control
     * understands, and one native step ({@link RoonVolume#getStep}) each on the other scales.
     *
     * @param outputId the output to adjust
     * @param steps how many steps to move; negative steps down
     */
    public void stepVolume(String outputId, int steps) {
        JsonObject body = new JsonObject();
        body.addProperty("output_id", outputId);
        body.addProperty("how", "relative_step");
        body.addProperty("value", steps);
        sendCommand("change_volume", body, "volume step " + steps + " on output " + outputId);
    }

    /**
     * Mutes or unmutes an output.
     *
     * @param outputId the output to adjust
     * @param mute whether the output should be muted
     */
    public void setMute(String outputId, boolean mute) {
        String how = mute ? "mute" : "unmute";
        JsonObject body = new JsonObject();
        body.addProperty("output_id", outputId);
        body.addProperty("how", how);
        sendCommand("mute", body, how + " on output " + outputId);
    }

    /**
     * Fetches an image from the core's image service, scaled to fit within a square of the given size. The
     * result arrives asynchronously on the given callback; unlike the transport commands there is no
     * confirming event stream for images, so the response body is the whole result.
     *
     * @param imageKey the image's key, as another service (e.g. {@code now_playing}) named it
     * @param size the bounding square in pixels; the core scales the image to fit it, preserving the aspect
     *            ratio
     * @param callback receives the image, or the reason there is none
     */
    public void fetchImage(String imageKey, int size, RoonImageCallback callback) {
        RoonSession target;
        synchronized (lock) {
            target = session;
        }
        if (target == null) {
            callback.onUnavailable();
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("image_key", imageKey);
        body.addProperty("scale", "fit"); // fit never crops or distorts; width/height are mandatory with scale
        body.addProperty("width", size);
        body.addProperty("height", size);
        // no format property: the core then picks JPEG or PNG as suits the source material
        try {
            target.request(RoonExtension.SERVICE_IMAGE, "get_image", body, new MooRpcCallback() {
                @Override
                public void onResponse(MooRpcResponse response) {
                    if (!response.isComplete()) {
                        // get_image is a single-answer exchange; hold out for the COMPLETE
                        logger.debug("Ignoring an unexpected {} while fetching image {}", response.getName(), imageKey);
                        return;
                    }
                    if (!response.isSuccess()) {
                        callback.onRefused(imageRefusalReason(response));
                        return;
                    }
                    byte[] bytes = response.getMessage().getBody();
                    if (bytes == null) {
                        callback.onRefused("Success without image data");
                        return;
                    }
                    // the codec guarantees a body always travels with its content type; the fallback merely
                    // satisfies the type system
                    String contentType = response.getMessage().getContentType();
                    callback.onImage(bytes, contentType == null ? "application/octet-stream" : contentType);
                }

                @Override
                public void onConnectionLost() {
                    callback.onUnavailable();
                }
            });
        } catch (IOException e) {
            // a failed send has torn the connection down already; the session end handles the rest
            logger.debug("Fetching image {} failed: {}", imageKey, e.getMessage());
            callback.onUnavailable();
        }
    }

    /**
     * Unlike the transport's bodyless errors, the image service's refusals can carry a JSON body whose
     * {@code message} explains the problem (live-observed on {@code InvalidRequest}); worth carrying into the
     * log.
     */
    private static String imageRefusalReason(MooRpcResponse response) {
        try {
            JsonObject body = response.jsonBody();
            String message = body == null ? null : JsonFields.string(body, "message");
            return message == null ? response.getName() : response.getName() + " (" + message + ")";
        } catch (MooRpcException e) {
            return response.getName();
        }
    }

    private void sendCommand(String endpoint, JsonObject body, String description) {
        RoonSession target;
        synchronized (lock) {
            target = session;
        }
        if (target == null) {
            logger.warn("Dropping {}: not connected to the core", description);
            return;
        }
        try {
            target.request(RoonExtension.SERVICE_TRANSPORT, endpoint, body, new MooRpcCallback() {
                @Override
                public void onResponse(MooRpcResponse response) {
                    // Success confirms delivery only; the actual state change streams in as a zone event
                    if (response.isComplete() && !response.isSuccess()) {
                        logger.warn("The core refused {}: {}", description, response.getName());
                    } else {
                        logger.debug("Sent {}: {}", description, response.getName());
                    }
                }

                @Override
                public void onConnectionLost() {
                    // the command may or may not have taken effect; the reconnected state will tell
                    logger.debug("Connection lost before {} was answered", description);
                }
            });
        } catch (IOException e) {
            // a failed send has torn the connection down already; the session end handles the rest
            logger.warn("Sending {} failed: {}", description, e.getMessage());
        }
    }

    private void subscribe(RoonSession target, String name, Consumer<MooRpcResponse> handler) {
        try {
            target.subscribe(RoonExtension.SERVICE_TRANSPORT, name, null, new MooRpcCallback() {
                @Override
                public void onResponse(MooRpcResponse response) {
                    handler.accept(response);
                }

                @Override
                public void onConnectionLost() {
                    // the session's end brings the handler here through detach()
                }
            });
        } catch (IOException e) {
            // a failed send has torn the connection down already; the session end handles the rest
            logger.debug("Subscribing to {} failed: {}", name, e.getMessage());
        }
    }

    private void onSubscriptionResponse(RoonSession source, boolean zoneStream, MooRpcResponse response) {
        if (response.isComplete()) {
            if ("Unsubscribed".equals(response.getName())) {
                logger.debug("The {} subscription ended", zoneStream ? SUBSCRIPTION_ZONES : SUBSCRIPTION_OUTPUTS);
            } else {
                // the core granted us the transport service at registration, so this is not expected
                logger.warn("The core refused the {} subscription: {}",
                        zoneStream ? SUBSCRIPTION_ZONES : SUBSCRIPTION_OUTPUTS, response.getName());
            }
            return;
        }
        JsonObject body;
        try {
            body = response.jsonBody();
        } catch (MooRpcException e) {
            logger.warn("Ignoring a malformed transport event: {}", e.getMessage());
            return;
        }
        if (body == null) {
            return;
        }
        List<Consumer<RoonTransportListener>> events = new ArrayList<>();
        synchronized (lock) {
            if (session != source) { // NOPMD — a late event from a replaced session must not pollute the state
                return;
            }
            for (Map.Entry<String, JsonElement> entry : body.entrySet()) {
                if (zoneStream) {
                    applyZoneEvent(entry.getKey(), entry.getValue(), events);
                } else {
                    applyOutputEvent(entry.getKey(), entry.getValue(), events);
                }
            }
        }
        dispatch(events);
    }

    // callers hold the lock
    private void applyZoneEvent(String key, JsonElement value, List<Consumer<RoonTransportListener>> events) {
        switch (key) {
            case "zones": // the Subscribed body: the full state
            case "zones_added":
            case "zones_changed":
                for (JsonObject object : objectsOf(key, value)) {
                    RoonZone zone = RoonZone.fromJson(object);
                    if (zone == null) {
                        logger.warn("Ignoring a zone without an id in {}", key);
                        continue;
                    }
                    zones.put(zone.getZoneId(), zone);
                    events.add(listener -> listener.zoneUpdated(zone));
                }
                break;
            case "zones_seek_changed":
                for (JsonObject object : objectsOf(key, value)) {
                    String zoneId = JsonFields.string(object, "zone_id");
                    RoonZone current = zoneId == null ? null : zones.get(zoneId);
                    if (current == null) {
                        // seek ticks for a zone we have not (yet) seen carry nothing worth keeping
                        continue;
                    }
                    RoonZone patched = current.withSeek(JsonFields.number(object, "seek_position"),
                            JsonFields.number(object, "queue_time_remaining"));
                    zones.put(patched.getZoneId(), patched);
                    events.add(listener -> listener.zoneSeekChanged(patched));
                }
                break;
            case "zones_removed":
                for (String zoneId : idsOf(key, value)) {
                    if (zones.remove(zoneId) != null) {
                        events.add(listener -> listener.zoneRemoved(zoneId));
                    }
                }
                break;
            default:
                logger.warn("Ignoring an unknown zone event \"{}\"", key);
                break;
        }
    }

    // callers hold the lock
    private void applyOutputEvent(String key, JsonElement value, List<Consumer<RoonTransportListener>> events) {
        switch (key) {
            case "outputs": // the Subscribed body: the full state
            case "outputs_added":
            case "outputs_changed":
                for (JsonObject object : objectsOf(key, value)) {
                    RoonOutput output = RoonOutput.fromJson(object);
                    if (output == null) {
                        logger.warn("Ignoring an output without an id in {}", key);
                        continue;
                    }
                    outputs.put(output.getOutputId(), output);
                    events.add(listener -> listener.outputUpdated(output));
                }
                break;
            case "outputs_removed":
                for (String outputId : idsOf(key, value)) {
                    if (outputs.remove(outputId) != null) {
                        events.add(listener -> listener.outputRemoved(outputId));
                    }
                }
                break;
            default:
                logger.warn("Ignoring an unknown output event \"{}\"", key);
                break;
        }
    }

    private List<JsonObject> objectsOf(String key, JsonElement value) {
        if (!value.isJsonArray()) {
            logger.warn("Ignoring {}: expected an array, got {}", key, value.getClass().getSimpleName());
            return List.of();
        }
        List<JsonObject> objects = new ArrayList<>();
        for (JsonElement element : (JsonArray) value) {
            if (element.isJsonObject()) {
                objects.add(element.getAsJsonObject());
            } else {
                logger.warn("Ignoring a non-object entry in {}", key);
            }
        }
        return objects;
    }

    private List<String> idsOf(String key, JsonElement value) {
        if (!value.isJsonArray()) {
            logger.warn("Ignoring {}: expected an array, got {}", key, value.getClass().getSimpleName());
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (JsonElement element : (JsonArray) value) {
            if (element.isJsonPrimitive()) {
                ids.add(element.getAsString());
            } else {
                logger.warn("Ignoring a non-id entry in {}", key);
            }
        }
        return ids;
    }

    private void dispatch(List<Consumer<RoonTransportListener>> events) {
        for (Consumer<RoonTransportListener> event : events) {
            for (RoonTransportListener listener : listeners) {
                try {
                    event.accept(listener);
                } catch (RuntimeException e) {
                    logger.warn("Transport listener failed", e);
                }
            }
        }
    }
}
