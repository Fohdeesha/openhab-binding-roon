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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;
import org.openhab.binding.roon.internal.protocol.rpc.MooRpcCallback;
import org.openhab.binding.roon.internal.protocol.rpc.RpcTestSupport;
import org.openhab.binding.roon.internal.session.RoonCoreInfo;
import org.openhab.binding.roon.internal.session.RoonSession;
import org.openhab.binding.roon.internal.session.RoonSubscription;

import com.google.gson.JsonObject;

/**
 * In-memory {@link RoonSession} for tests: records subscriptions and requests, and lets the test play the
 * core's side of the exchanges.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class FakeRoonSession implements RoonSession {

    /** One recorded call to {@link #subscribe}. */
    public record Subscribed(String service, String name, @Nullable JsonObject args, MooRpcCallback callback) {
    }

    /** One recorded call to {@link #request}. */
    public record Requested(String service, String name, @Nullable JsonObject body, MooRpcCallback callback) {
    }

    public final List<Subscribed> subscriptions = new CopyOnWriteArrayList<>();
    public final List<Requested> requests = new CopyOnWriteArrayList<>();

    /** When set, {@link #request} throws instead of recording, as a session with a dead connection would. */
    public boolean failRequests;

    /** When set, the session reports itself as ended. */
    public boolean ended;

    @Override
    public @Nullable RoonCoreInfo getCoreInfo() {
        return null;
    }

    @Override
    public boolean isRegistered() {
        return !ended;
    }

    @Override
    public boolean isEnded() {
        return ended;
    }

    @Override
    public void request(String service, String name, @Nullable JsonObject body, MooRpcCallback callback)
            throws IOException {
        if (failRequests) {
            throw new IOException("request refused by the test");
        }
        requests.add(new Requested(service, name, body, callback));
    }

    @Override
    public RoonSubscription subscribe(String service, String name, @Nullable JsonObject args, MooRpcCallback callback) {
        subscriptions.add(new Subscribed(service, name, args, callback));
        return () -> {
        };
    }

    @Override
    public void close() {
    }

    /** Returns the callback of the first subscription with the given name. */
    public MooRpcCallback callbackFor(String name) {
        return subscriptions.stream().filter(subscription -> name.equals(subscription.name())).findFirst().orElseThrow()
                .callback();
    }

    /** Plays one {@code CONTINUE} of the given subscription's stream. */
    public void stream(String name, String responseName, String jsonBody) {
        callbackFor(name).onResponse(
                RpcTestSupport.response(MooMessage.continuation(responseName).requestId(9).jsonBody(jsonBody).build()));
    }

    /** Returns the single recorded request, insisting there is exactly one. */
    public Requested onlyRequest() {
        if (requests.size() != 1) {
            throw new AssertionError("expected exactly one request, saw " + requests);
        }
        return requests.get(0);
    }

    /** Answers a recorded request the way the core answers a command: with a bodyless {@code COMPLETE}. */
    public void answer(Requested request, String responseName) {
        request.callback().onResponse(RpcTestSupport.response(MooMessage.complete(responseName).requestId(9).build()));
    }
}
