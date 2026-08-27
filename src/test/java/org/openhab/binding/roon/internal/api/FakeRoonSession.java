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
 * In-memory {@link RoonSession} for tests: records subscriptions and lets the test play the core's side of
 * their streams.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class FakeRoonSession implements RoonSession {

    /** One recorded call to {@link #subscribe}. */
    public record Subscribed(String service, String name, @Nullable JsonObject args, MooRpcCallback callback) {
    }

    public final List<Subscribed> subscriptions = new CopyOnWriteArrayList<>();

    @Override
    public @Nullable RoonCoreInfo getCoreInfo() {
        return null;
    }

    @Override
    public boolean isRegistered() {
        return true;
    }

    @Override
    public boolean isEnded() {
        return false;
    }

    @Override
    public void request(String service, String name, @Nullable JsonObject body, MooRpcCallback callback) {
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
}
