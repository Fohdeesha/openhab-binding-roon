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
 * The transport control actions a zone accepts. This is the complete vocabulary of the {@code control}
 * endpoint; the wire names are protocol constants.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public enum RoonControl {

    /** If paused or stopped, start playback. */
    PLAY("play"),
    /** If playing or loading, pause playback. */
    PAUSE("pause"),
    /** Toggle between the two states above. */
    PLAY_PAUSE("playpause"),
    /** Stop playback and release the audio device immediately. */
    STOP("stop"),
    /** Go to the start of the current track, or to the previous track. */
    PREVIOUS("previous"),
    /** Advance to the next track. */
    NEXT("next");

    private final String wireName;

    RoonControl(String wireName) {
        this.wireName = wireName;
    }

    /** Returns the action's name on the wire. */
    public String getWireName() {
        return wireName;
    }
}
