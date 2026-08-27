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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.binding.roon.internal.protocol.moo.MooMessage;

/**
 * Lets tests outside this package construct the package-private RPC types.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class RpcTestSupport {

    private RpcTestSupport() {
    }

    /** Wraps a message as the response object an exchange callback would receive. */
    public static MooRpcResponse response(MooMessage message) {
        return new MooRpcResponse(message);
    }
}
