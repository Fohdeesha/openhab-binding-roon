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
package org.openhab.binding.roon.internal.protocol.sood;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Encodes {@link SoodMessage}s to datagram payloads and decodes received datagrams back into messages.
 *
 * <p>
 * A SOOD datagram is the four ASCII bytes {@code SOOD}, a version byte (always {@code 2}), one type byte,
 * and then properties until the end of the datagram. Each property is: one length byte (1–255) and that many
 * bytes of UTF-8 for the name, then a big-endian 16-bit length and that many bytes of UTF-8 for the value.
 * Two value lengths are sentinels carrying no bytes: {@code 0xFFFF} means a null value, {@code 0} an empty
 * string.
 *
 * <p>
 * Anything malformed rejects the whole datagram via {@link SoodDecodeException} — the listener sees arbitrary
 * traffic and must simply drop what it cannot read. One deliberate divergence from the first-party parser: a
 * property whose 16-bit value length is cut off by the end of the datagram is an error here, where the
 * first-party parser's unchecked read happens to yield an empty value and accepts the datagram.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class SoodCodec {

    private static final byte[] MAGIC = { 'S', 'O', 'O', 'D' };
    private static final int VERSION = 2;
    /** Wire value length meaning "the value is null (and no value bytes follow)". */
    private static final int NULL_VALUE_LENGTH = 0xFFFF;

    private SoodCodec() {
    }

    /**
     * Encodes a message into the payload to send as one UDP datagram.
     *
     * @param message the message to encode
     * @return the datagram payload
     */
    public static byte[] encode(SoodMessage message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        out.write(MAGIC, 0, MAGIC.length);
        out.write(VERSION);
        out.write(message.getType());
        for (Map.Entry<String, @Nullable String> property : message.getProperties().entrySet()) {
            byte[] name = property.getKey().getBytes(StandardCharsets.UTF_8);
            out.write(name.length); // 1..255, enforced by the builder
            out.write(name, 0, name.length);
            String value = property.getValue();
            if (value == null) {
                out.write(0xFF);
                out.write(0xFF);
            } else {
                byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
                out.write(valueBytes.length >> 8); // <= 65534, enforced by the builder
                out.write(valueBytes.length & 0xFF);
                out.write(valueBytes, 0, valueBytes.length);
            }
        }
        return out.toByteArray();
    }

    /**
     * Decodes one received datagram into a message. Pass exactly the datagram's bytes (trimmed to its length,
     * not the whole receive buffer): the property list runs to the end of the array.
     *
     * @param packet the datagram payload
     * @return the decoded message
     * @throws SoodDecodeException if the datagram is not a well-formed SOOD message
     */
    public static SoodMessage decode(byte[] packet) throws SoodDecodeException {
        if (packet.length < 6) {
            throw new SoodDecodeException("Datagram too short for a SOOD header: " + packet.length + " bytes");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (packet[i] != MAGIC[i]) {
                throw new SoodDecodeException("Datagram does not start with SOOD");
            }
        }
        if (packet[4] != VERSION) {
            throw new SoodDecodeException("Unsupported SOOD version: " + (packet[4] & 0xFF));
        }
        SoodMessage.Builder builder = SoodMessage.ofType((char) (packet[5] & 0xFF));
        int pos = 6;
        while (pos < packet.length) {
            int nameLength = packet[pos] & 0xFF;
            pos++;
            if (nameLength == 0) {
                throw new SoodDecodeException("Property name length is zero");
            }
            if (nameLength > packet.length - pos) {
                throw new SoodDecodeException("Property name truncated by the end of the datagram");
            }
            String name = new String(packet, pos, nameLength, StandardCharsets.UTF_8);
            pos += nameLength;
            if (packet.length - pos < 2) {
                throw new SoodDecodeException("Property value length truncated by the end of the datagram");
            }
            int valueLength = ((packet[pos] & 0xFF) << 8) | (packet[pos + 1] & 0xFF);
            pos += 2;
            String value;
            if (valueLength == NULL_VALUE_LENGTH) {
                value = null;
            } else if (valueLength == 0) {
                value = "";
            } else {
                if (valueLength > packet.length - pos) {
                    throw new SoodDecodeException("Property value truncated by the end of the datagram");
                }
                value = new String(packet, pos, valueLength, StandardCharsets.UTF_8);
                pos += valueLength;
            }
            try {
                builder.property(name, value);
            } catch (IllegalArgumentException e) {
                // invalid UTF-8 inflates when re-encoded (replacement characters are three bytes each), so a
                // wire-legal name or value can exceed the builder's encodability limits; such a datagram was
                // never really text and is rejected as a whole
                throw new SoodDecodeException("Property is not representable: " + e.getMessage());
            }
        }
        return builder.build();
    }
}
