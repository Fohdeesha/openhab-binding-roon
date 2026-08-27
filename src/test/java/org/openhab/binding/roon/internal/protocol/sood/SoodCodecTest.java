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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link SoodCodec} and {@link SoodMessage}, working on hand-constructed datagrams.
 *
 * <p>
 * Datagram fixtures are written as ISO-8859-1 strings, where every character is exactly one byte. Raw bytes
 * such as the version byte and the length bytes are spelled as explicit numbers via {@link #chr(int)}, so
 * each fixture states its framing byte by byte: {@code header('Q') + chr(16) + "query_service_id" + ...} is
 * the SOOD header followed by a 16-byte property name.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
public class SoodCodecTest {

    @Test
    public void encodeCoreDiscoveryQuery() {
        String tid = "5f34e2b1-77c8-4b6f-9a01-3d6a8be2c410"; // 36 characters, like every UUID
        SoodMessage query = SoodMessage.query() //
                .property(SoodProtocol.PROP_QUERY_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID) //
                .property(SoodProtocol.PROP_TID, tid) //
                .build();
        byte[] expected = latin1(header('Q') //
                + chr(16) + "query_service_id" + chr(0) + chr(36) + SoodProtocol.CORE_SERVICE_ID //
                + chr(4) + "_tid" + chr(0) + chr(36) + tid);
        assertArrayEquals(expected, SoodCodec.encode(query));
    }

    @Test
    public void decodeTypicalCoreResponse() throws SoodDecodeException {
        byte[] packet = latin1(header('R') //
                + chr(10) + "service_id" + chr(0) + chr(36) + SoodProtocol.CORE_SERVICE_ID //
                + chr(9) + "unique_id" + chr(0) + chr(36) + "1b2d3f40-5566-7788-99aa-bbccddeeff00" //
                + chr(9) + "http_port" + chr(0) + chr(4) + "9330" //
                + chr(4) + "_tid" + chr(0) + chr(36) + "5f34e2b1-77c8-4b6f-9a01-3d6a8be2c410");
        SoodMessage message = SoodCodec.decode(packet);
        assertTrue(message.isResponse());
        assertFalse(message.isQuery());
        assertEquals('R', message.getType());
        assertEquals(SoodProtocol.CORE_SERVICE_ID, message.getProperty(SoodProtocol.PROP_SERVICE_ID));
        assertEquals("1b2d3f40-5566-7788-99aa-bbccddeeff00", message.getProperty(SoodProtocol.PROP_UNIQUE_ID));
        assertEquals("9330", message.getProperty(SoodProtocol.PROP_HTTP_PORT));
        assertEquals(4, message.getProperties().size());
    }

    @Test
    public void decodeCoreResponseAsObservedLive() throws SoodDecodeException {
        // property set and wire order as captured from a live core (Roon 2.71 build 1683, 2026-08-26;
        // identifying values replaced). The nil _tid is real: one of the core's two replies zeroes it, so
        // the echo must never be relied upon.
        byte[] packet = latin1(header('R') //
                + chr(4) + "name" + chr(0) + chr(11) + "Living Room" //
                + chr(15) + "display_version" + chr(0) + chr(28) + "2.71 (build 1683) production" //
                + chr(9) + "unique_id" + chr(0) + chr(36) + "1b2d3f40-5566-7788-99aa-bbccddeeff00" //
                + chr(10) + "service_id" + chr(0) + chr(36) + SoodProtocol.CORE_SERVICE_ID //
                + chr(8) + "tcp_port" + chr(0) + chr(4) + "9150" //
                + chr(9) + "http_port" + chr(0) + chr(4) + "9330" //
                + chr(10) + "https_port" + chr(0) + chr(5) + "45091" //
                + chr(4) + "_tid" + chr(0) + chr(36) + "00000000-0000-0000-0000-000000000000");
        SoodMessage message = SoodCodec.decode(packet);
        assertTrue(message.isResponse());
        assertEquals(SoodProtocol.CORE_SERVICE_ID, message.getProperty(SoodProtocol.PROP_SERVICE_ID));
        assertEquals("9330", message.getProperty(SoodProtocol.PROP_HTTP_PORT));
        assertEquals("1b2d3f40-5566-7788-99aa-bbccddeeff00", message.getProperty(SoodProtocol.PROP_UNIQUE_ID));
        assertEquals(List.of("name", "display_version", "unique_id", "service_id", "tcp_port", "http_port",
                "https_port", "_tid"), List.copyOf(message.getProperties().keySet()));
        assertArrayEquals(packet, SoodCodec.encode(message));
    }

    @Test
    public void nullValueAndEmptyValueAreDistinctStates() throws SoodDecodeException {
        // value length 0xFFFF is the null sentinel, 0x0000 an empty string; neither is followed by value bytes
        byte[] packet = latin1(header('R') //
                + chr(4) + "nul1" + chr(255) + chr(255) //
                + chr(5) + "empty" + chr(0) + chr(0));
        SoodMessage message = SoodCodec.decode(packet);
        assertNull(message.getProperty("nul1"));
        assertTrue(message.getProperties().containsKey("nul1"));
        assertEquals("", message.getProperty("empty"));
        assertTrue(message.getProperties().containsKey("empty"));

        assertArrayEquals(packet, SoodCodec.encode(message));
    }

    @Test
    public void valueLengthCountsBytesNotCharacters() throws SoodDecodeException {
        String value = "Büro 🎵";
        assertEquals(6, value.codePointCount(0, value.length())); // 6 code points ...
        assertEquals(10, value.getBytes(StandardCharsets.UTF_8).length); // ... but 10 bytes on the wire

        SoodMessage message = SoodMessage.response().property("name", value).build();
        byte[] encoded = SoodCodec.encode(message);
        assertEquals(6 + 1 + 4 + 2 + 10, encoded.length); // header, name length, name, value length, value
        assertEquals(0x00, encoded[11] & 0xFF); // value length high byte
        assertEquals(0x0a, encoded[12] & 0xFF); // value length low byte: 10 bytes, not 6 or 7
        assertEquals(value, SoodCodec.decode(encoded).getProperty("name"));
    }

    @Test
    public void decodeMessageWithoutProperties() throws SoodDecodeException {
        SoodMessage message = SoodCodec.decode(latin1(header('R')));
        assertTrue(message.isResponse());
        assertTrue(message.getProperties().isEmpty());
    }

    @Test
    public void decodeAcceptsUnknownType() throws SoodDecodeException {
        SoodMessage message = SoodCodec.decode(latin1(header('X')));
        assertEquals('X', message.getType());
        assertFalse(message.isQuery());
        assertFalse(message.isResponse());
    }

    @Test
    public void decodeKeepsReplyOverridePropertiesAsPlainProperties() throws SoodDecodeException {
        // honouring _replyaddr/_replyport is the discovery client's job; the codec just surfaces them
        byte[] packet = latin1(header('R') //
                + chr(10) + "_replyaddr" + chr(0) + chr(9) + "10.0.0.42" //
                + chr(10) + "_replyport" + chr(0) + chr(4) + "9003");
        SoodMessage message = SoodCodec.decode(packet);
        assertEquals("10.0.0.42", message.getProperty(SoodProtocol.PROP_REPLY_ADDRESS));
        assertEquals("9003", message.getProperty(SoodProtocol.PROP_REPLY_PORT));
    }

    @Test
    public void decodeDuplicatePropertyLastWins() throws SoodDecodeException {
        byte[] packet = latin1(header('R') //
                + chr(4) + "name" + chr(0) + chr(1) + "a" //
                + chr(4) + "name" + chr(0) + chr(1) + "b");
        assertEquals("b", SoodCodec.decode(packet).getProperty("name"));
    }

    @Test
    public void roundTripPreservesEveryField() throws SoodDecodeException {
        List<SoodMessage> messages = List.of( //
                SoodMessage.query().property(SoodProtocol.PROP_QUERY_SERVICE_ID, SoodProtocol.CORE_SERVICE_ID)
                        .property(SoodProtocol.PROP_TID, "5f34e2b1-77c8-4b6f-9a01-3d6a8be2c410").build(), //
                SoodMessage.response().property("nul1", null).property("empty", "").property("unicode", "Büro — 🎵")
                        .build(), //
                SoodMessage.ofType('Z').build());
        for (SoodMessage original : messages) {
            SoodMessage decoded = SoodCodec.decode(SoodCodec.encode(original));
            assertEquals(original, decoded);
            assertEquals(original.hashCode(), decoded.hashCode());
        }
    }

    @Test
    public void malformedDatagramsAreRejected() {
        assertRejected(""); // empty
        assertRejected("SOOD"); // too short: no version, no type
        assertRejected("SOOD" + chr(2)); // too short: no type
        assertRejected("SOOP" + chr(2) + "Q"); // wrong magic
        assertRejected("MOO/1 REQUEST x/y" + chr(10) + "Request-Id: 1" + chr(10) + chr(10)); // MOO, not SOOD
        assertRejected("SOOD" + chr(1) + "Q"); // unsupported version 1
        assertRejected("SOOD" + chr(3) + "Q"); // unsupported version 3
        assertRejected(header('Q') + chr(0)); // zero-length property name
        assertRejected(header('Q') + chr(5) + "abc"); // name truncated: 5 declared, 3 present
        assertRejected(header('Q') + chr(4) + "name"); // value length missing entirely
        assertRejected(header('Q') + chr(4) + "name" + chr(0)); // value length cut in half
        assertRejected(header('Q') + chr(4) + "name" + chr(0) + chr(10) + "abc"); // value truncated
    }

    @Test
    public void decodeRejectsPropertyBytesThatAreNotText() {
        // structurally sound, but the name is 255 bytes of 0xFF — not valid UTF-8. Decoding yields 255
        // replacement characters, which cannot be re-encoded within the 255-byte name limit, so the datagram
        // is rejected as a whole rather than kept in a lossy, unencodable form.
        assertRejected(header('Q') + chr(255) + chr(255).repeat(255) + chr(0) + chr(0));
    }

    @Test
    public void builderRejectsUnencodableInput() {
        assertThrows(IllegalArgumentException.class, () -> SoodMessage.query().property("", "x"));
        assertThrows(IllegalArgumentException.class, () -> SoodMessage.query().property("a".repeat(256), "x"));
        // 128 two-byte characters: 128 characters but 256 bytes — the limit counts bytes
        assertThrows(IllegalArgumentException.class, () -> SoodMessage.query().property("ü".repeat(128), "x"));
        assertThrows(IllegalArgumentException.class, () -> SoodMessage.query().property("name", "v".repeat(65535)));
        assertThrows(IllegalArgumentException.class, () -> SoodMessage.ofType((char) 0x100)); // not one byte

        // the boundary cases are legal
        SoodMessage.query().property("a".repeat(255), "v".repeat(65534)).build();
    }

    @Test
    public void equalsIgnoresPropertyOrderButNotContent() {
        SoodMessage a = SoodMessage.response().property("x", "1").property("y", null).build();
        SoodMessage b = SoodMessage.response().property("y", null).property("x", "1").build();
        SoodMessage c = SoodMessage.response().property("x", "2").property("y", null).build();
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, c);
        assertNotEquals(a, SoodMessage.query().property("x", "1").property("y", null).build());
    }

    // ---- fixture helpers ------------------------------------------------------------------------------------

    /** The 6-byte SOOD header: magic, version 2, and the type character. */
    private static String header(char type) {
        return "SOOD" + chr(2) + type;
    }

    /** One raw byte, spelled as a number, as a one-character ISO-8859-1 string. */
    private static String chr(int code) {
        return String.valueOf((char) code);
    }

    private static void assertRejected(String latin1Datagram) {
        assertThrows(SoodDecodeException.class, () -> SoodCodec.decode(latin1(latin1Datagram)));
    }

    private static byte[] latin1(String data) {
        return data.getBytes(StandardCharsets.ISO_8859_1);
    }
}
