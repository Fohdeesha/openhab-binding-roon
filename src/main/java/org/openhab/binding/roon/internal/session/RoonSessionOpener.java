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
package org.openhab.binding.roon.internal.session;

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Opens {@link RoonSession}s for the Bridge handler, hiding the transport stack behind the seam. Implementations
 * hold the network resources; {@link #dispose()} releases them, and a later {@code open} provisions them again.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonSessionOpener {

    /**
     * Connects to a core and starts a session.
     *
     * <p>
     * If this throws, nothing was started and the listener stays silent. Once it returns, the session is live
     * and fires {@link RoonSessionListener#onEnded} exactly once, whenever it ends.
     *
     * @param host host name or IP address of the core
     * @param port port of the core's HTTP API
     * @param expectedCoreId the configured core id to verify against, or {@code null} to accept any core
     * @param tokenSource supplies the persisted token once the core's id is known
     * @param listener receives the session's events
     * @return the live session
     * @throws IOException if connecting or the initial request fails
     */
    RoonSession open(String host, int port, @Nullable String expectedCoreId, RoonTokenSource tokenSource,
            RoonSessionListener listener) throws IOException;

    /**
     * Releases the held network resources. Close the open sessions first: they may not survive the release.
     * A later {@code open} provisions the resources again.
     */
    void dispose();
}
