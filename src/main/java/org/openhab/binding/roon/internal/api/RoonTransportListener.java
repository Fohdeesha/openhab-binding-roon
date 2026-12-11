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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Receives {@link RoonTransport}'s state changes. Calls arrive on the session's receive thread and must not
 * block; a listener outlives sessions — it keeps receiving across reconnects without re-registering. Every
 * event defaults to doing nothing, so a listener implements just the ones it acts on.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface RoonTransportListener {

    /**
     * A zone appeared or changed; {@code zone} is its complete new state.
     *
     * @param zone the zone's state
     */
    default void zoneUpdated(RoonZone zone) {
    }

    /**
     * A playing zone's position ticked — this fires about once a second per playing zone, so listeners that
     * only care about substance can cheaply ignore it. Everything but the seek fields is unchanged.
     *
     * @param zone the zone's state with the tick applied
     */
    default void zoneSeekChanged(RoonZone zone) {
    }

    /**
     * A zone is gone — its device vanished, or a regrouping dissolved it.
     *
     * @param zoneId the id the zone had
     */
    default void zoneRemoved(String zoneId) {
    }

    /**
     * An output appeared or changed; volume changes arrive this way.
     *
     * @param output the output's state
     */
    default void outputUpdated(RoonOutput output) {
    }

    /**
     * An output is gone.
     *
     * @param outputId the id the output had
     */
    default void outputRemoved(String outputId) {
    }

    /**
     * The connection to the core is gone and the state with it: every zone and output previously reported is
     * no longer known. After a reconnect the state streams in again through the update events.
     */
    default void cleared() {
    }
}
