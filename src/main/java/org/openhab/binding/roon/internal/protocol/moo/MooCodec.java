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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Encodes {@link MooMessage}s to wire frames and decodes received frames back into messages.
 *
 * <p>
 * MOO is the message protocol a Roon core speaks over its WebSocket API endpoint. Each WebSocket binary frame
 * carries exactly one complete message, so there is no cross-frame reassembly. A frame looks like a bare-bones
 * HTTP exchange, with LF (never CR LF) line endings:
 *
 * <pre>
 * MOO/1 REQUEST com.roonlabs.registry:1/info
 * Request-Id: 0
 * Content-Length: 15
 * Content-Type: application/json
 *
 * {"some":"json"}
 * </pre>
 *
 * <p>
 * The blank line ends the headers; if a {@code Content-Length} header is present, exactly that many body bytes
 * follow. Two wire facts drive the shape of this codec: {@code Content-Length} counts <em>bytes</em>, not
 * characters (multi-byte UTF-8 track metadata is the classic way to get that wrong), and bodies are not always
 * text (the image service responds with raw JPEG/PNG bodies). Decoded bodies therefore stay {@code byte[]}, and
 * character decoding is always an explicit caller decision.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public final class MooCodec {

    private static final byte LINE_FEED = '\n';
    /** Cap on quoted offending input in exception messages, so a malformed megabyte frame stays loggable. */
    private static final int MAX_QUOTED = 120;
    /** Real frames carry three or four headers; a frame of millions of tiny ones would cost hundreds of MB. */
    private static final int MAX_HEADERS = 64;

    private MooCodec() {
    }

    /**
     * Encodes a message into the frame to send as one WebSocket binary message.
     *
     * @param message the message to encode
     * @return the frame bytes
     */
    public static byte[] encode(MooMessage message) {
        StringBuilder head = new StringBuilder(96);
        head.append("MOO/1 ").append(message.getVerb().name()).append(' ').append(message.getPath()).append('\n');
        head.append(MooMessage.HEADER_REQUEST_ID).append(": ").append(message.getRequestId()).append('\n');
        message.getHeaders().forEach((name, value) -> head.append(name).append(": ").append(value).append('\n'));
        byte[] body = message.getBody();
        String contentType = message.getContentType();
        if (body != null && contentType != null) {
            head.append(MooMessage.HEADER_CONTENT_LENGTH).append(": ").append(body.length).append('\n');
            head.append(MooMessage.HEADER_CONTENT_TYPE).append(": ").append(contentType).append('\n');
        }
        head.append('\n');
        byte[] headBytes = head.toString().getBytes(StandardCharsets.UTF_8);
        if (body == null) {
            return headBytes;
        }
        byte[] frame = Arrays.copyOf(headBytes, headBytes.length + body.length);
        System.arraycopy(body, 0, frame, headBytes.length, body.length);
        return frame;
    }

    /**
     * Decodes one received WebSocket frame into a message.
     *
     * @param frame the complete frame
     * @return the decoded message
     * @throws MooDecodeException if the frame is not a well-formed MOO message
     */
    public static MooMessage decode(byte[] frame) throws MooDecodeException {
        if (frame.length == 0) {
            throw new MooDecodeException("Empty frame");
        }
        int firstLineEnd = indexOfLineFeed(frame, 0);
        if (firstLineEnd < 0) {
            throw new MooDecodeException("Frame contains no line feed: " + excerpt(frame));
        }
        MooMessage.Builder builder = parseFirstLine(text(frame, 0, firstLineEnd));

        int requestId = -1;
        int contentLength = -1;
        String contentType = null;
        int lineStart = firstLineEnd + 1;
        int bodyStart = -1;
        int headerCount = 0;
        while (bodyStart < 0) {
            int lineEnd = indexOfLineFeed(frame, lineStart);
            if (lineEnd < 0) {
                throw new MooDecodeException("Headers are not terminated by a blank line");
            }
            if (lineEnd == lineStart) {
                bodyStart = lineEnd + 1;
                continue;
            }
            if (++headerCount > MAX_HEADERS) {
                throw new MooDecodeException("More than " + MAX_HEADERS + " headers");
            }
            String line = text(frame, lineStart, lineEnd);
            int colon = line.indexOf(':');
            if (colon < 1) {
                throw new MooDecodeException("Malformed header line: " + excerpt(line));
            }
            String headerName = line.substring(0, colon);
            int valueStart = colon + 1;
            while (valueStart < line.length() && line.charAt(valueStart) == ' ') {
                valueStart++;
            }
            String value = line.substring(valueStart);
            switch (headerName) {
                case MooMessage.HEADER_REQUEST_ID -> requestId = parseNonNegative(headerName, value);
                case MooMessage.HEADER_CONTENT_LENGTH -> contentLength = parseNonNegative(headerName, value);
                case MooMessage.HEADER_CONTENT_TYPE -> contentType = value;
                default -> builder.header(headerName, value);
            }
            lineStart = lineEnd + 1;
        }
        if (requestId < 0) {
            throw new MooDecodeException("Missing " + MooMessage.HEADER_REQUEST_ID + " header");
        }
        builder.requestId(requestId);

        if (contentLength < 0) {
            // no Content-Length header: the blank line must have been the end of the frame
            if (contentType != null) {
                throw new MooDecodeException("Content-Type header without Content-Length");
            }
            if (bodyStart != frame.length) {
                throw new MooDecodeException("Data after the headers but no Content-Length header");
            }
        } else if (contentLength > 0) {
            if (contentType == null || contentType.isEmpty()) {
                throw new MooDecodeException("Content-Length header without Content-Type");
            }
            if (contentLength > frame.length - bodyStart) {
                throw new MooDecodeException("Body truncated: Content-Length is " + contentLength + " but only "
                        + (frame.length - bodyStart) + " bytes follow the headers");
            }
            // bytes beyond Content-Length are ignored, matching the first-party parser
            builder.body(Arrays.copyOfRange(frame, bodyStart, bodyStart + contentLength), contentType);
        }
        // Content-Length: 0 means no body; the first-party parser ignores a Content-Type there, and so do we
        return builder.build();
    }

    private static MooMessage.Builder parseFirstLine(String line) throws MooDecodeException {
        if (!line.startsWith("MOO/")) {
            throw new MooDecodeException("First line does not start with MOO/: " + excerpt(line));
        }
        int versionEnd = line.indexOf(' ', 4);
        if (versionEnd < 0) {
            throw new MooDecodeException("Malformed first line: " + excerpt(line));
        }
        // the version is always 1, and the first-party parser ignores it; it only has to be a number
        parseNonNegative("version", line.substring(4, versionEnd));
        int verbEnd = line.indexOf(' ', versionEnd + 1);
        if (verbEnd < 0) {
            throw new MooDecodeException("Malformed first line: " + excerpt(line));
        }
        MooVerb verb = MooVerb.fromWire(line.substring(versionEnd + 1, verbEnd));
        if (verb == null) {
            throw new MooDecodeException("Unknown verb in first line: " + excerpt(line));
        }
        String path = line.substring(verbEnd + 1);
        MooMessage.Builder builder;
        if (verb == MooVerb.REQUEST) {
            int slash = path.indexOf('/');
            if (slash < 1) {
                throw new MooDecodeException("REQUEST path does not contain a service: " + excerpt(line));
            }
            builder = MooMessage.request(path.substring(0, slash), path.substring(slash + 1));
        } else if (verb == MooVerb.CONTINUE) {
            builder = MooMessage.continuation(path);
        } else {
            builder = MooMessage.complete(path);
        }
        return builder;
    }

    private static int parseNonNegative(String what, String value) throws MooDecodeException {
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new MooDecodeException(what + " is not a number: " + excerpt(value), e);
        }
        if (parsed < 0) {
            throw new MooDecodeException(what + " must not be negative: " + value);
        }
        return parsed;
    }

    private static int indexOfLineFeed(byte[] frame, int from) {
        for (int i = from; i < frame.length; i++) {
            if (frame[i] == LINE_FEED) {
                return i;
            }
        }
        return -1;
    }

    private static String text(byte[] frame, int start, int end) {
        return new String(frame, start, end - start, StandardCharsets.UTF_8);
    }

    private static String excerpt(byte[] frame) {
        return excerpt(text(frame, 0, Math.min(frame.length, MAX_QUOTED)));
    }

    private static String excerpt(String value) {
        String oneLine = value.replace("\n", "\\n");
        return oneLine.length() <= MAX_QUOTED ? oneLine : oneLine.substring(0, MAX_QUOTED) + "...";
    }
}
