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
package org.openhab.binding.roon.internal.transport;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A minimal RFC 6455 WebSocket server on the loopback interface, one connection at a time: just enough to drive
 * the JDK client through handshakes, frames and closes in tests, without Jetty or a network.
 *
 * @author Fohdeesha - Initial contribution
 */
@NonNullByDefault
final class TinyWebSocketServer implements AutoCloseable {

    static final int OP_CONTINUATION = 0;
    static final int OP_TEXT = 1;
    static final int OP_BINARY = 2;
    static final int OP_CLOSE = 8;
    static final int OP_PING = 9;
    static final int OP_PONG = 10;

    private static final String ACCEPT_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int READ_TIMEOUT_MILLIS = 5000;

    /** One received frame, unmasked. */
    record Frame(int opcode, boolean fin, byte[] payload) {
    }

    private final ServerSocket serverSocket;
    private @Nullable Socket socket;

    TinyWebSocketServer() throws IOException {
        serverSocket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        serverSocket.setSoTimeout(READ_TIMEOUT_MILLIS);
    }

    int port() {
        return serverSocket.getLocalPort();
    }

    /** Accepts the next TCP connection without answering its handshake yet. */
    void acceptConnection() throws IOException {
        Socket socket = serverSocket.accept();
        socket.setSoTimeout(READ_TIMEOUT_MILLIS);
        socket.setTcpNoDelay(true);
        this.socket = socket;
    }

    /** Reads the client's opening handshake and accepts it. */
    void completeHandshake() throws IOException {
        String head = readHttpHead();
        String key = null;
        for (String line : head.split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(':') + 1).trim();
            }
        }
        if (key == null) {
            throw new IOException("no Sec-WebSocket-Key in: " + head);
        }
        String accept;
        try {
            accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest((key + ACCEPT_GUID).getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    /** Accepts the next connection and its handshake. */
    void accept() throws IOException {
        acceptConnection();
        completeHandshake();
    }

    /** Reads the next frame the client sent. */
    Frame readFrame() throws IOException {
        int b0 = readByte();
        int b1 = readByte();
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long length = b1 & 0x7F;
        if (length == 126) {
            length = (readByte() << 8) | readByte();
        } else if (length == 127) {
            length = 0;
            for (int i = 0; i < 8; i++) {
                length = (length << 8) | readByte();
            }
        }
        byte[] mask = masked ? readFully(4) : new byte[4];
        byte[] payload = readFully((int) length);
        for (int i = 0; i < payload.length; i++) {
            payload[i] ^= mask[i % 4];
        }
        return new Frame(opcode, fin, payload);
    }

    /** Sends one unmasked frame, as a server does. */
    void sendFrame(int opcode, boolean fin, byte[] payload) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 10);
        frame.write((fin ? 0x80 : 0) | opcode);
        if (payload.length < 126) {
            frame.write(payload.length);
        } else if (payload.length < 65536) {
            frame.write(126);
            frame.write(payload.length >>> 8);
            frame.write(payload.length & 0xFF);
        } else {
            frame.write(127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) (((long) payload.length >>> (8 * i)) & 0xFF));
            }
        }
        frame.write(payload, 0, payload.length);
        write(frame.toByteArray());
    }

    void sendClose(int code, String reason) throws IOException {
        byte[] text = reason.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[2 + text.length];
        payload[0] = (byte) (code >>> 8);
        payload[1] = (byte) code;
        System.arraycopy(text, 0, payload, 2, text.length);
        sendFrame(OP_CLOSE, true, payload);
    }

    /**
     * Reads (and discards) until the client has closed the TCP connection.
     *
     * @return true if it did within the timeout
     */
    boolean awaitEndOfStream(long timeoutMillis) throws IOException {
        Socket socket = requireSocket();
        long deadline = System.currentTimeMillis() + timeoutMillis;
        socket.setSoTimeout(100);
        InputStream in = socket.getInputStream();
        byte[] sink = new byte[8192];
        try {
            while (System.currentTimeMillis() < deadline) {
                try {
                    if (in.read(sink) < 0) {
                        return true;
                    }
                } catch (SocketTimeoutException e) {
                    // nothing yet; keep waiting
                }
            }
            return false;
        } catch (SocketException e) {
            return true; // reset by the peer: closed as well
        } finally {
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
        }
    }

    @Override
    public void close() throws IOException {
        Socket socket = this.socket;
        if (socket != null) {
            socket.close();
        }
        serverSocket.close();
    }

    private Socket requireSocket() throws IOException {
        Socket socket = this.socket;
        if (socket == null) {
            throw new IOException("no connection accepted");
        }
        return socket;
    }

    private String readHttpHead() throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = readByte();
            head.write(b);
            matched = (b == (matched % 2 == 0 ? '\r' : '\n')) ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        return head.toString(StandardCharsets.US_ASCII);
    }

    private int readByte() throws IOException {
        int b = requireSocket().getInputStream().read();
        if (b < 0) {
            throw new EOFException("client closed the connection");
        }
        return b;
    }

    private byte[] readFully(int length) throws IOException {
        byte[] bytes = requireSocket().getInputStream().readNBytes(length);
        if (bytes.length < length) {
            throw new EOFException("client closed the connection mid-frame");
        }
        return bytes;
    }

    private void write(byte[] bytes) throws IOException {
        OutputStream out = requireSocket().getOutputStream();
        out.write(bytes);
        out.flush();
    }
}
