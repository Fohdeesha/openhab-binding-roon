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
package org.openhab.binding.roon.internal.protocol.moo;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * One MOO message — the unit of communication with a Roon core, carried as one WebSocket binary frame.
 *
 * <p>
 * A message pairs a {@link MooVerb} with a path and a request id. For a {@link MooVerb#REQUEST} the path is
 * {@code service/name} (the name may itself contain further slashes); for responses it is just a name such as
 * {@code Success} or {@code Changed}. A message may carry a body, and a body always travels together with its
 * content type. Bodies are kept as raw bytes: the core sends JSON almost everywhere but raw JPEG/PNG on the
 * image service, so deciding how to interpret the bytes is deliberately left to the caller.
 *
 * <p>
 * Messages are immutable; obtain one through {@link #request}, {@link #continuation} or {@link #complete}.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class MooMessage {

    /** Content type of JSON bodies — the only content type the core uses outside of the image service. */
    public static final String CONTENT_TYPE_JSON = "application/json";

    // Header names with framing semantics. They are read and written only by the codec, which is why
    // Builder#header(String, String) refuses them.
    static final String HEADER_REQUEST_ID = "Request-Id";
    static final String HEADER_CONTENT_LENGTH = "Content-Length";
    static final String HEADER_CONTENT_TYPE = "Content-Type";

    private final int version;
    private final MooVerb verb;
    private final @Nullable String service;
    private final String name;
    private final int requestId;
    private final Map<String, String> headers;
    private final @Nullable String contentType;
    private final byte @Nullable [] body;

    private MooMessage(Builder builder) {
        this.version = builder.version;
        this.verb = builder.verb;
        this.service = builder.service;
        this.name = builder.name;
        this.requestId = builder.requestId;
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(builder.headers));
        this.contentType = builder.contentType;
        this.body = builder.body;
    }

    /**
     * Starts a {@link MooVerb#REQUEST} addressed to a service endpoint, e.g.
     * {@code request("com.roonlabs.transport:2", "subscribe_zones")}.
     *
     * @param service the service, e.g. {@code com.roonlabs.registry:1}; must be non-empty and must not contain
     *            {@code '/'}
     * @param name the endpoint name within the service; may contain further slashes
     * @return a builder for the message
     */
    public static Builder request(String service, String name) {
        return new Builder(MooVerb.REQUEST, service, name);
    }

    /**
     * Starts a {@link MooVerb#CONTINUE} response, e.g. {@code continuation("Changed")}.
     *
     * @param name the response name
     * @return a builder for the message
     */
    public static Builder continuation(String name) {
        return new Builder(MooVerb.CONTINUE, null, name);
    }

    /**
     * Starts a {@link MooVerb#COMPLETE} response, e.g. {@code complete("Success")}.
     *
     * @param name the response name
     * @return a builder for the message
     */
    public static Builder complete(String name) {
        return new Builder(MooVerb.COMPLETE, null, name);
    }

    /** Returns the protocol version from the first line of the frame; {@code 1} for every Roon release so far. */
    public int getVersion() {
        return version;
    }

    /** Returns the message verb. */
    public MooVerb getVerb() {
        return verb;
    }

    /** Returns the service part of the path, or {@code null} for responses (which carry no service). */
    public @Nullable String getService() {
        return service;
    }

    /** Returns the endpoint name (requests) or response name (responses). */
    public String getName() {
        return name;
    }

    /** Returns the path as it appears on the first line: {@code service/name} for requests, the name otherwise. */
    public String getPath() {
        String service = this.service;
        return service == null ? name : service + "/" + name;
    }

    /** Returns the request id: fresh for a request, echoed from the answered request for a response. */
    public int getRequestId() {
        return requestId;
    }

    /**
     * Returns the headers beyond the ones with framing semantics, in wire order. The core uses these sparingly;
     * the known example is {@code Logging: quiet} on ping traffic, a hint not to log the message.
     *
     * @return an unmodifiable name-to-value map, empty if there are none
     */
    public Map<String, String> getHeaders() {
        return headers;
    }

    /** Returns the body's content type, or {@code null} when the message has no body. */
    public @Nullable String getContentType() {
        return contentType;
    }

    /**
     * Returns the raw body bytes, or {@code null} when the message has no body.
     *
     * <p>
     * The array is not copied. The decoder allocates a fresh array per decoded frame, so callers own the returned
     * array but must treat it as read-only if the message is shared.
     *
     * @return the body bytes, never empty, or {@code null}
     */
    public byte @Nullable [] getBody() {
        return body;
    }

    /** Returns whether the message carries a body. */
    public boolean hasBody() {
        return body != null;
    }

    /** Returns whether the message carries a body of type {@value #CONTENT_TYPE_JSON}. */
    public boolean hasJsonBody() {
        return CONTENT_TYPE_JSON.equals(contentType);
    }

    /**
     * Returns the body decoded as UTF-8 text, or {@code null} when the message has no body. Only meaningful for
     * textual content types such as {@value #CONTENT_TYPE_JSON}.
     *
     * @return the body as text, or {@code null}
     */
    public @Nullable String bodyAsUtf8() {
        byte[] body = this.body;
        return body == null ? null : new String(body, StandardCharsets.UTF_8);
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof MooMessage other)) {
            return false;
        }
        return version == other.version && verb == other.verb && requestId == other.requestId
                && Objects.equals(service, other.service) && name.equals(other.name) && headers.equals(other.headers)
                && Objects.equals(contentType, other.contentType) && Arrays.equals(body, other.body);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(version, verb, service, name, requestId, headers, contentType) + Arrays.hashCode(body);
    }

    @Override
    public String toString() {
        // deliberately omits the body content: bodies can be megabytes of binary image data
        StringBuilder text = new StringBuilder("MOO/").append(version).append(' ').append(verb).append(' ')
                .append(getPath()).append(" [id=").append(requestId);
        byte[] body = this.body;
        if (body != null) {
            text.append(", ").append(contentType).append(", ").append(body.length).append(" bytes");
        }
        return text.append(']').toString();
    }

    /**
     * Builder for {@link MooMessage}. Not thread-safe.
     *
     * @author Fohdeesha - Initial contribution
     */
    public static final class Builder {

        private int version = 1;
        private final MooVerb verb;
        private final @Nullable String service;
        private final String name;
        private int requestId = -1;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private @Nullable String contentType;
        private byte @Nullable [] body;

        private Builder(MooVerb verb, @Nullable String service, String name) {
            if (service != null) {
                if (service.isEmpty()) {
                    throw new IllegalArgumentException("service must not be empty");
                }
                if (service.indexOf('/') >= 0 || service.indexOf('\n') >= 0) {
                    throw new IllegalArgumentException("service must not contain '/' or a line feed: " + service);
                }
            }
            if (name.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("name must not contain a line feed: " + name);
            }
            this.verb = verb;
            this.service = service;
            this.name = name;
        }

        /**
         * Overrides the protocol version written to the first line. Defaults to {@code 1}, which is correct for
         * every message we originate; the decoder uses this to preserve whatever version a frame declared.
         *
         * @param version the version, at least {@code 0}
         * @return this builder
         */
        public Builder version(int version) {
            if (version < 0) {
                throw new IllegalArgumentException("version must not be negative: " + version);
            }
            this.version = version;
            return this;
        }

        /**
         * Sets the request id. Mandatory: every MOO message carries one.
         *
         * @param requestId the id, at least {@code 0}
         * @return this builder
         */
        public Builder requestId(int requestId) {
            if (requestId < 0) {
                throw new IllegalArgumentException("requestId must not be negative: " + requestId);
            }
            this.requestId = requestId;
            return this;
        }

        /**
         * Adds a header beyond the ones with framing semantics. Setting a name again overwrites the earlier value.
         * Note that leading spaces of a value do not survive the wire: decoders strip them.
         *
         * @param name the header name; non-empty, without {@code ':'} or line feeds, and not one of the
         *            codec-managed names ({@code Request-Id}, {@code Content-Length}, {@code Content-Type})
         * @param value the header value, without line feeds
         * @return this builder
         */
        public Builder header(String name, String value) {
            if (name.isEmpty() || name.indexOf(':') >= 0 || name.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("illegal header name: " + name);
            }
            if (HEADER_REQUEST_ID.equals(name) || HEADER_CONTENT_LENGTH.equals(name)
                    || HEADER_CONTENT_TYPE.equals(name)) {
                throw new IllegalArgumentException("header " + name + " is managed by the codec");
            }
            if (value.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("header value must not contain a line feed: " + value);
            }
            headers.put(name, value);
            return this;
        }

        /**
         * Sets the body and its content type. The array is not copied; the builder takes ownership, so do not
         * modify it afterwards.
         *
         * @param body the body bytes; must not be empty (omit the body instead — a zero-length body does not
         *            survive a round trip, as decoders treat {@code Content-Length: 0} as "no body")
         * @param contentType the content type, e.g. {@value MooMessage#CONTENT_TYPE_JSON}; non-empty, without line
         *            feeds
         * @return this builder
         */
        public Builder body(byte[] body, String contentType) {
            if (body.length == 0) {
                throw new IllegalArgumentException("body must not be empty; omit it instead");
            }
            if (contentType.isEmpty() || contentType.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("illegal content type: " + contentType);
            }
            this.body = body;
            this.contentType = contentType;
            return this;
        }

        /**
         * Sets a JSON body: the text is encoded as UTF-8 and the content type becomes
         * {@value MooMessage#CONTENT_TYPE_JSON}.
         *
         * @param json the JSON text; must not be empty
         * @return this builder
         */
        public Builder jsonBody(String json) {
            return body(json.getBytes(StandardCharsets.UTF_8), CONTENT_TYPE_JSON);
        }

        /**
         * Builds the message.
         *
         * @return the immutable message
         * @throws IllegalStateException if no request id was set
         */
        public MooMessage build() {
            if (requestId < 0) {
                throw new IllegalStateException("requestId was not set");
            }
            return new MooMessage(this);
        }
    }
}
