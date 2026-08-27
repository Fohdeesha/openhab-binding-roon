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
package org.openhab.binding.roon.internal.protocol.rpc;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.roon.internal.protocol.moo.MooCodec;
import org.openhab.binding.roon.internal.protocol.moo.MooDecodeException;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;

/**
 * In-memory {@link MooTransport} for tests: records what is sent and lets the test play the core's side.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class FakeMooTransport implements MooTransport {

    public final List<byte[]> sentFrames = new CopyOnWriteArrayList<>();
    public final AtomicInteger pingsSent = new AtomicInteger();

    private final MooTransportListener listener;

    public volatile boolean failSends;
    public volatile boolean closeCalled;
    public volatile boolean abortCalled;

    /** When set, runs synchronously inside the next {@link #send} — before it returns — then clears itself. */
    public volatile @Nullable Runnable onNextSend;

    public FakeMooTransport(MooTransportListener listener) {
        this.listener = listener;
    }

    @Override
    public void send(byte[] frame) throws IOException {
        if (failSends) {
            throw new IOException("send failure (test)");
        }
        sentFrames.add(frame);
        Runnable hook = onNextSend;
        if (hook != null) {
            onNextSend = null;
            hook.run();
        }
    }

    @Override
    public void sendPing() throws IOException {
        if (failSends) {
            throw new IOException("ping failure (test)");
        }
        pingsSent.incrementAndGet();
    }

    @Override
    public void close() {
        closeCalled = true;
        listener.onClosed("closed locally");
    }

    @Override
    public void abort() {
        abortCalled = true;
        listener.onClosed("aborted locally");
    }

    /** Plays a frame from the core. */
    public void deliver(MooMessage message) {
        listener.onFrame(MooCodec.encode(message));
    }

    /** Plays raw bytes from the core. */
    public void deliverRaw(byte[] frame) {
        listener.onFrame(frame);
    }

    /** Plays the transport dying (e.g. the core closing the connection). */
    public void deliverClosed(@Nullable String reason) {
        listener.onClosed(reason);
    }

    /** Decodes the {@code index}th sent frame. */
    public MooMessage sent(int index) throws MooDecodeException {
        return MooCodec.decode(sentFrames.get(index));
    }

    /** Decodes the most recently sent frame. */
    public MooMessage lastSent() throws MooDecodeException {
        return MooCodec.decode(sentFrames.get(sentFrames.size() - 1));
    }
}
