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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Serves one service this extension provides to the core (registered per service name with
 * {@link MooRpcConnection#registerService}).
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public interface MooIncomingRequestHandler {

    /**
     * Handles one incoming request, normally by answering it. Runs on the connection's receive thread and must
     * not block.
     *
     * @param request the request to answer
     * @throws IOException if answering fails because the connection cannot send
     */
    void handle(MooIncomingRequest request) throws IOException;
}
