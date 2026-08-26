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

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * One SOOD message: a single discovery datagram, either a query or a response.
 *
 * <p>
 * A message is a one-character type plus an ordered list of named properties. A property value is a string,
 * possibly empty — or {@code null}, which is a distinct state on the wire (a dedicated length sentinel).
 * Messages are immutable; obtain one through {@link #query()}, {@link #response()} or {@link #ofType(char)}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class SoodMessage {

    private final char type;
    private final Map<String, @Nullable String> properties;

    private SoodMessage(Builder builder) {
        this.type = builder.type;
        this.properties = Collections.unmodifiableMap(new LinkedHashMap<>(builder.properties));
    }

    /** Starts a message of type {@link SoodProtocol#TYPE_QUERY}. */
    public static Builder query() {
        return new Builder(SoodProtocol.TYPE_QUERY);
    }

    /** Starts a message of type {@link SoodProtocol#TYPE_RESPONSE}. */
    public static Builder response() {
        return new Builder(SoodProtocol.TYPE_RESPONSE);
    }

    /**
     * Starts a message of an arbitrary type. The decoder uses this to represent any type a datagram declares.
     *
     * @param type the type character; must fit one wire byte, i.e. be at most {@code 0xFF}
     * @return a builder for the message
     */
    public static Builder ofType(char type) {
        return new Builder(type);
    }

    /** Returns the message type character, usually {@code 'Q'} or {@code 'R'}. */
    public char getType() {
        return type;
    }

    /** Returns whether this is a {@link SoodProtocol#TYPE_QUERY} message. */
    public boolean isQuery() {
        return type == SoodProtocol.TYPE_QUERY;
    }

    /** Returns whether this is a {@link SoodProtocol#TYPE_RESPONSE} message. */
    public boolean isResponse() {
        return type == SoodProtocol.TYPE_RESPONSE;
    }

    /**
     * Returns the properties in wire order. Values may be {@code null}: the wire encodes a null value
     * differently from an empty string.
     *
     * @return an unmodifiable name-to-value map
     */
    public Map<String, @Nullable String> getProperties() {
        return properties;
    }

    /**
     * Returns a property value, or {@code null} if the property is absent or carries a null value. Use
     * {@link #getProperties()} to tell those two states apart — nothing in discovery needs the distinction.
     *
     * @param name the property name
     * @return the value, or {@code null}
     */
    public @Nullable String getProperty(String name) {
        return properties.get(name);
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof SoodMessage other)) {
            return false;
        }
        return type == other.type && properties.equals(other.properties);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, properties);
    }

    @Override
    public String toString() {
        // SOOD datagrams are tiny, so listing the properties is affordable and helps discovery debugging
        return "SOOD " + (type >= ' ' && type < 0x7F ? String.valueOf(type) : "0x" + Integer.toHexString(type)) + " "
                + properties;
    }

    /**
     * Builder for {@link SoodMessage}. Not thread-safe.
     *
     * @author Fohdeesha - Initial contribution
     */
    public static final class Builder {

        private final char type;
        private final Map<String, @Nullable String> properties = new LinkedHashMap<>();

        private Builder(char type) {
            if (type > 0xFF) {
                throw new IllegalArgumentException("type must fit one wire byte: " + (int) type);
            }
            this.type = type;
        }

        /**
         * Sets a property. Setting a name again overwrites the earlier value.
         *
         * @param name the property name; 1 to 255 bytes of UTF-8
         * @param value the value, at most 65534 bytes of UTF-8 — or {@code null}, which the wire encodes as a
         *            distinct state
         * @return this builder
         */
        public Builder property(String name, @Nullable String value) {
            int nameBytes = name.getBytes(StandardCharsets.UTF_8).length;
            if (nameBytes < 1 || nameBytes > 255) {
                throw new IllegalArgumentException("property name must be 1 to 255 bytes of UTF-8: " + name);
            }
            if (value != null) {
                int valueBytes = value.getBytes(StandardCharsets.UTF_8).length;
                if (valueBytes > 65534) {
                    throw new IllegalArgumentException(
                            "property value must be at most 65534 bytes of UTF-8, got " + valueBytes);
                }
            }
            properties.put(name, value);
            return this;
        }

        /**
         * Builds the message.
         *
         * @return the immutable message
         */
        public SoodMessage build() {
            return new SoodMessage(this);
        }
    }
}
