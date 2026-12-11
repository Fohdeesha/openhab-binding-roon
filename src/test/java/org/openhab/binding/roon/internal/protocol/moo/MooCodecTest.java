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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link MooCodec} and {@link MooMessage}, working on hand-constructed frames.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class MooCodecTest {

    // ---- encoding -------------------------------------------------------------------------------------------

    @Test
    public void encodeRequestWithoutBody() {
        MooMessage message = MooMessage.request("com.roonlabs.transport:2", "get_zones").requestId(0).build();
        assertArrayEquals(bytes("MOO/1 REQUEST com.roonlabs.transport:2/get_zones\nRequest-Id: 0\n\n"),
                MooCodec.encode(message));
    }

    @Test
    public void encodeContentLengthCountsBytesNotCharacters() {
        // the classic MOO pitfall: non-ASCII metadata makes byte count and character count diverge
        String json = "{\"display_name\":\"Büro\"}";
        assertEquals(23, json.length()); // 23 UTF-16 characters ...
        assertEquals(24, json.getBytes(StandardCharsets.UTF_8).length); // ... but 24 bytes on the wire

        MooMessage message = MooMessage.request("com.roonlabs.settings:1", "save_settings").requestId(12).jsonBody(json)
                .build();
        byte[] expected = concat(bytes("MOO/1 REQUEST com.roonlabs.settings:1/save_settings\nRequest-Id: 12\n"
                + "Content-Length: 24\nContent-Type: application/json\n\n"), bytes(json));
        assertArrayEquals(expected, MooCodec.encode(message));
    }

    @Test
    public void encodeCompleteWithoutBody() {
        assertArrayEquals(bytes("MOO/1 COMPLETE Success\nRequest-Id: 9\n\n"),
                MooCodec.encode(MooMessage.complete("Success").requestId(9).build()));
    }

    @Test
    public void encodeContinueWithJsonBody() {
        String json = "{\"zones_seek_changed\":[]}";
        MooMessage message = MooMessage.continuation("Changed").requestId(3).jsonBody(json).build();
        byte[] expected = concat(bytes("MOO/1 CONTINUE Changed\nRequest-Id: 3\nContent-Length: " + json.length()
                + "\nContent-Type: application/json\n\n"), bytes(json));
        assertArrayEquals(expected, MooCodec.encode(message));
    }

    @Test
    public void encodeBinaryBodyBitExact() {
        // JPEG SOI marker plus bytes that are not valid UTF-8, including a line feed inside the body
        byte[] image = new byte[] { (byte) 0xFF, (byte) 0xD8, 0x00, 0x0A, 0x7F, (byte) 0x80 };
        MooMessage message = MooMessage.complete("Success").requestId(4).body(image, "image/jpeg").build();
        byte[] expected = concat(
                bytes("MOO/1 COMPLETE Success\nRequest-Id: 4\nContent-Length: 6\nContent-Type: image/jpeg\n\n"), image);
        assertArrayEquals(expected, MooCodec.encode(message));
    }

    @Test
    public void encodeExtraHeader() {
        MooMessage message = MooMessage.continuation("Changed").requestId(5).header("Logging", "quiet").jsonBody("{}")
                .build();
        byte[] expected = concat(bytes("MOO/1 CONTINUE Changed\nRequest-Id: 5\nLogging: quiet\n"
                + "Content-Length: 2\nContent-Type: application/json\n\n"), bytes("{}"));
        assertArrayEquals(expected, MooCodec.encode(message));
    }

    // ---- decoding -------------------------------------------------------------------------------------------

    @Test
    public void decodeCompleteWithoutBody() throws MooDecodeException {
        MooMessage message = decode("MOO/1 COMPLETE Success\nRequest-Id: 7\n\n");
        assertEquals(MooVerb.COMPLETE, message.getVerb());
        assertEquals("Success", message.getName());
        assertNull(message.getService());
        assertEquals("Success", message.getPath());
        assertEquals(7, message.getRequestId());
        assertFalse(message.hasBody());
        assertNull(message.getBody());
        assertNull(message.getContentType());
        assertNull(message.bodyAsUtf8());
        assertTrue(message.getHeaders().isEmpty());
    }

    @Test
    public void decodeRequestSplitsServiceAndNameAtFirstSlash() throws MooDecodeException {
        MooMessage ping = decode("MOO/1 REQUEST com.roonlabs.ping:1/ping\nRequest-Id: 0\n\n");
        assertEquals(MooVerb.REQUEST, ping.getVerb());
        assertEquals("com.roonlabs.ping:1", ping.getService());
        assertEquals("ping", ping.getName());
        assertEquals("com.roonlabs.ping:1/ping", ping.getPath());

        // only the first slash separates; the rest belongs to the name
        MooMessage nested = decode("MOO/1 REQUEST svc/sub/path\nRequest-Id: 1\n\n");
        assertEquals("svc", nested.getService());
        assertEquals("sub/path", nested.getName());

        // an empty name is wire-legal
        assertEquals("", decode("MOO/1 REQUEST svc/\nRequest-Id: 2\n\n").getName());
    }

    @Test
    public void decodeJsonBodyWithMultiByteCharacters() throws MooDecodeException {
        String json = "{\"line1\":\"Jóga — Björk 🎵\"}";
        byte[] body = bytes(json);
        byte[] frame = concat(bytes("MOO/1 CONTINUE Changed\nRequest-Id: 3\nContent-Length: " + body.length
                + "\nContent-Type: application/json\n\n"), body);
        MooMessage message = MooCodec.decode(frame);
        assertTrue(message.hasBody());
        assertTrue(message.hasJsonBody());
        assertEquals(MooMessage.CONTENT_TYPE_JSON, message.getContentType());
        assertArrayEquals(body, message.getBody());
        assertEquals(json, message.bodyAsUtf8());
    }

    @Test
    public void decodeTakesContentLengthAsBytesAndIgnoresTrailingData() throws MooDecodeException {
        // "Büro" is 4 characters but 5 bytes; a parser counting characters would grab "BüroX".
        // The trailing bytes beyond Content-Length are ignored, matching the first-party parser.
        MooMessage message = decode(
                "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: 5\n" + "Content-Type: text/plain\n\nBüroXY");
        assertEquals("Büro", message.bodyAsUtf8());
        byte[] body = message.getBody();
        assertNotNull(body);
        assertEquals(5, body.length);
        assertFalse(message.hasJsonBody());
    }

    @Test
    public void decodeBinaryBodyBitExact() throws MooDecodeException {
        byte[] image = new byte[256];
        for (int i = 0; i < image.length; i++) {
            image[i] = (byte) i; // includes 0x0A and sequences that are not valid UTF-8
        }
        byte[] frame = concat(
                bytes("MOO/1 COMPLETE Success\nRequest-Id: 2\nContent-Length: 256\nContent-Type: image/jpeg\n\n"),
                image);
        MooMessage message = MooCodec.decode(frame);
        assertFalse(message.hasJsonBody());
        assertEquals("image/jpeg", message.getContentType());
        assertArrayEquals(image, message.getBody());
    }

    @Test
    public void decodeContentLengthZeroMeansNoBody() throws MooDecodeException {
        MooMessage message = decode(
                "MOO/1 COMPLETE Success\nRequest-Id: 5\nContent-Length: 0\nContent-Type: application/json\n\n");
        assertFalse(message.hasBody());
        assertNull(message.getBody());
        assertNull(message.getContentType());
    }

    @Test
    public void decodeExtraHeaders() throws MooDecodeException {
        MooMessage message = decode("MOO/1 CONTINUE Changed\nRequest-Id: 6\nLogging: quiet\n"
                + "X-Colons:a:b: c\nX-Spaces:     wide\nX-Empty:\n\n");
        Map<String, String> headers = message.getHeaders();
        assertEquals("quiet", headers.get("Logging"));
        assertEquals("a:b: c", headers.get("X-Colons")); // value may contain colons; no space needed after ':'
        assertEquals("wide", headers.get("X-Spaces")); // leading spaces of a value are stripped
        assertEquals("", headers.get("X-Empty")); // an empty value is legal
        assertEquals(4, headers.size());
    }

    @Test
    public void decodeDuplicateHeaderLastWins() throws MooDecodeException {
        MooMessage message = decode("MOO/1 COMPLETE Success\nRequest-Id: 1\nLogging: quiet\nLogging: verbose\n\n");
        assertEquals("verbose", message.getHeaders().get("Logging"));
    }

    @Test
    public void decodeAcceptsAnyDeclaredVersion() throws MooDecodeException {
        // the first-party parser ignores the version number, and so do we: every frame is read the same way
        assertEquals("Success", decode("MOO/2 COMPLETE Success\nRequest-Id: 1\n\n").getName());
    }

    @Test
    public void tooManyHeadersAreRejected() {
        // a frame may run to 16 MiB; one made of tiny distinct headers would otherwise build a map of millions
        StringBuilder frame = new StringBuilder("MOO/1 COMPLETE Success\nRequest-Id: 1\n");
        for (int i = 0; i < 64; i++) {
            frame.append('h').append(i).append(": x\n");
        }
        assertThrows(MooDecodeException.class, () -> MooCodec.decode(bytes(frame + "\n")));
    }

    // ---- frames as observed from a live core (Roon 2.71 build 1683, 2026-08-26; identifying values replaced)

    @Test
    public void decodeInfoResponseWithLiveHeaderOrder() throws MooDecodeException {
        // the core writes Content-Type before Request-Id and Content-Length last; header order is free
        String json = "{\"core_id\":\"1b2d3f40-5566-7788-99aa-bbccddeeff00\",\"display_name\":\"Living Room\","
                + "\"display_version\":\"2.71 (build 1683) production\"}";
        MooMessage message = decode("MOO/1 COMPLETE Success\nContent-Type: application/json\nRequest-Id: 0\n"
                + "Content-Length: " + bytes(json).length + "\n\n" + json);
        assertEquals(MooVerb.COMPLETE, message.getVerb());
        assertEquals("Success", message.getName());
        assertEquals(0, message.getRequestId());
        assertTrue(message.hasJsonBody());
        assertEquals(json, message.bodyAsUtf8());
        assertTrue(message.getHeaders().isEmpty());
    }

    @Test
    public void bodylessErrorResponsesMatchTheCoreByteForByte() throws MooDecodeException {
        // an unauthenticated request to an unknown service earns Unauthorized, an unknown name on a known
        // service InvalidRequest — both bodyless, and both re-encode to the exact bytes the core sent
        for (String frame : List.of("MOO/1 COMPLETE Unauthorized\nRequest-Id: 1\n\n",
                "MOO/1 COMPLETE InvalidRequest\nRequest-Id: 0\n\n")) {
            MooMessage message = decode(frame);
            assertEquals(MooVerb.COMPLETE, message.getVerb());
            assertFalse(message.hasBody());
            assertArrayEquals(bytes(frame), MooCodec.encode(message));
        }
    }

    // ---- round trips ----------------------------------------------------------------------------------------

    @Test
    public void roundTripPreservesEveryField() throws MooDecodeException {
        List<MooMessage> messages = List.of( //
                MooMessage.complete("Success").requestId(0).build(), //
                MooMessage.request("com.roonlabs.registry:1", "info").requestId(1).build(), //
                MooMessage.request("com.roonlabs.transport:2", "subscribe_zones").requestId(2)
                        .jsonBody("{\"subscription_key\":0}").build(), //
                MooMessage.continuation("Changed").requestId(2).jsonBody("{\"title\":\"Jóga 🎵\"}").build(), //
                MooMessage.complete("Success").requestId(3).body(new byte[] { 0, 10, -1 }, "image/png").build(), //
                MooMessage.continuation("Changed").requestId(4).header("Logging", "quiet").jsonBody("{}").build());
        for (MooMessage original : messages) {
            MooMessage decoded = MooCodec.decode(MooCodec.encode(original));
            assertEquals(original, decoded);
            assertEquals(original.hashCode(), decoded.hashCode());
        }
    }

    // ---- malformed frames -----------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = { //
            "", // empty frame
            "MOO/1 COMPLETE Success", // no line feed at all
            "MOO/1 COMPLETE Success\nRequest-Id: 1\n", // headers never terminated by a blank line
            "HTTP/1.1 200 OK\r\n\r\n", // not MOO (and CR LF line endings)
            "MOO/x COMPLETE Success\nRequest-Id: 1\n\n", // version is not a number
            "MOO/ COMPLETE Success\nRequest-Id: 1\n\n", // version missing
            "MOO/1 complete Success\nRequest-Id: 1\n\n", // verbs are case sensitive
            "MOO/1 NOTAVERB Success\nRequest-Id: 1\n\n", // unknown verb
            "MOO/1 COMPLETE\nRequest-Id: 1\n\n", // no path after the verb
            "MOO/1 REQUEST no_slash_here\nRequest-Id: 1\n\n", // REQUEST path without a service
            "MOO/1 REQUEST /name\nRequest-Id: 1\n\n", // empty service
            "MOO/1 COMPLETE Success\n\n", // missing Request-Id
            "MOO/1 COMPLETE Success\nRequest-Id: abc\n\n", // Request-Id is not a number
            "MOO/1 COMPLETE Success\nRequest-Id: -5\n\n", // negative Request-Id
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Type: application/json\n\n", // type without length
            "MOO/1 COMPLETE Success\nRequest-Id: 1\n\ntrailing", // data after headers but no Content-Length
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: 5\n\nhello", // length without type
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: 2\nContent-Type:\n\n{}", // empty type
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: 10\nContent-Type: application/json\n\nshort", // truncated
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: x\nContent-Type: application/json\n\nhello", // bad
                                                                                                                 // length
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nContent-Length: -1\nContent-Type: application/json\n\n", // negative
            "MOO/1 COMPLETE Success\nRequest-Id: 1\nNoColonHere\n\n", // header line without a colon
            "MOO/1 COMPLETE Success\nRequest-Id: 1\n: novalue\n\n" // header line with an empty name
    })
    public void malformedFramesAreRejected(String frame) {
        assertThrows(MooDecodeException.class, () -> MooCodec.decode(bytes(frame)));
    }

    // ---- message construction rules -------------------------------------------------------------------------

    @Test
    public void verbResolvesFromExactWireTokenOnly() {
        assertEquals(MooVerb.REQUEST, MooVerb.fromWire("REQUEST"));
        assertEquals(MooVerb.CONTINUE, MooVerb.fromWire("CONTINUE"));
        assertEquals(MooVerb.COMPLETE, MooVerb.fromWire("COMPLETE"));
        assertNull(MooVerb.fromWire("request"));
        assertNull(MooVerb.fromWire(""));
    }

    @Test
    public void builderRejectsUnframeableInput() {
        assertThrows(IllegalArgumentException.class, () -> MooMessage.request("bad/service", "name"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.request("", "name"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.request("bad\nservice", "name"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.request("svc", "bad\nname"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.complete("bad\nname"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.complete("Success").requestId(-1));
        assertThrows(IllegalStateException.class, () -> MooMessage.complete("Success").build());
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).body(new byte[0], "image/png"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).body(new byte[] { 1 }, ""));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).body(new byte[] { 1 }, "bad\ntype"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Request-Id", "7"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Content-Length", "7"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Content-Type", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Bad:Name", "x"));
        assertThrows(IllegalArgumentException.class, () -> MooMessage.complete("Success").requestId(1).header("", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Bad\nName", "x"));
        assertThrows(IllegalArgumentException.class,
                () -> MooMessage.complete("Success").requestId(1).header("Name", "bad\nvalue"));
    }

    @Test
    public void equalsDistinguishesBodies() {
        MooMessage a = MooMessage.complete("Success").requestId(1).jsonBody("{\"a\":1}").build();
        MooMessage b = MooMessage.complete("Success").requestId(1).jsonBody("{\"a\":2}").build();
        MooMessage c = MooMessage.complete("Success").requestId(1).jsonBody("{\"a\":1}").build();
        assertEquals(a, c);
        assertEquals(a.hashCode(), c.hashCode());
        assertNotEquals(a, b);
        assertNotEquals(a, MooMessage.complete("Success").requestId(1).build());
        assertNotEquals(a, MooMessage.continuation("Success").requestId(1).jsonBody("{\"a\":1}").build());
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private static MooMessage decode(String frame) throws MooDecodeException {
        return MooCodec.decode(bytes(frame));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] joined = Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, joined, head.length, tail.length);
        return joined;
    }
}
